/*
 * Copyright (C) 2017 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.model

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Point
import android.os.SystemClock
import android.util.Log
import com.android.launcher3.Flags
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.celllayout.CellPosMapper
import com.android.launcher3.config.FeatureFlags
import com.android.launcher3.model.BgDataModel.Callbacks
import com.android.launcher3.model.BgDataModel.ModificationSource
import com.android.launcher3.model.IModelWriter.ChangeLog
import com.android.launcher3.model.data.CollectionInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.provider.LauncherDbUtils.itemIdMatch
import com.android.launcher3.ui.DefaultLauncherUiStateNotifier
import com.android.launcher3.ui.LauncherUiStateNotifier
import com.android.launcher3.util.ContentWriter
import com.android.launcher3.util.Executors
import com.android.launcher3.widget.Cells
import com.android.launcher3.widget.LauncherWidgetHolder
import com.android.launcher3.widget.SpanLimits
import com.android.launcher3.widget.StackSize
import com.android.launcher3.widget.WidgetManagerHelper
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.function.Consumer
import java.util.function.Predicate

/** The activity and package tasks use different writers for the same model. */
internal class WriteReloads(
    private val model: LauncherModel,
    private val data: BgDataModel,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val post: Executor,
) {
    private var suspended = 0
    private var pending: String? = null
    private val failedWidgets = mutableSetOf<Int>()
    // Block while a repair is pending, then briefly while binding can repeat the same write.
    private var repairBlockedUntil = -1L
    private var repairSkipped = false

    // Queued writes keep the guard for the workspace on which they were submitted.
    @Volatile var resizes: ResizeGuard? = null

    // Already submitted writes can outlive the reload requested by a failed drop.
    class WorkspaceWrites {
        var needsRebind = false
        val unstored = mutableSetOf<Int>()
        // Only placements submitted against different bindings can race across a reload.
        val binding = Any()
        val placedBy = mutableMapOf<Int, Any>()
        var hasLateWrites = false

        fun otherBindings(origin: WorkspaceWrites): Set<Int> =
            if (this === origin && !hasLateWrites) emptySet()
            else placedBy.filterValues { it !== origin.binding }.keys

        fun inherit(old: Int, next: Int) {
            if (unstored.remove(old)) unstored.add(next)
        }
    }

    @Volatile var workspace = WorkspaceWrites()
        private set

    // A child the loader cannot display can survive every reload.
    val refusedFolders = ConcurrentHashMap<Int, Int>()

    // External coordinates and suspended writes need not come from the current workspace.
    val promoted = mutableSetOf<Int>()

    // Read final rows while still in the writer transaction. Publish the new links and the
    // removal together, only when close has succeeded. Provider deletes already committed.
    fun prepareRemoval(
        context: Context,
        source: ModificationSource,
        promotions: Map<Int, Int>,
        removed: Collection<ItemInfo> = emptyList(),
    ): () -> Unit {
        val deleted = removed.associateByTo(mutableMapOf()) { it.id }
        val survivors = mutableMapOf<LauncherAppWidgetInfo, ContentValues>()
        if (promotions.isNotEmpty()) {
            for (item in data.itemsIdMap) {
                if (item.id in promotions) deleted[item.id] = item
                if (item !is LauncherAppWidgetInfo || item.id in deleted) continue
                if (item.container !in promotions && item.id !in promotions.values) continue
                val row = ModelWriter.widgetRow(model.modelDbController, item.id)
                if (row == null) deleted[item.id] = item else survivors[item] = row
            }
        }
        return {
            promotions.forEach(workspace::inherit)
            workspace.unstored.removeAll(deleted.keys)
            promoted.removeAll(deleted.keys)
            promoted.addAll(promotions.values)
            synchronized(data) {
                val guard = resizes
                survivors.forEach { (item, row) ->
                    if (guard == null) ModelWriter.restoreWidget(item, row)
                    else guard.restoreSurvivor(item, row)
                }
                for ((old, next) in promotions) {
                    val anchor = data.itemsIdMap[old] as? LauncherAppWidgetInfo ?: continue
                    anchor.placementSuccessor = data.itemsIdMap[next] as? LauncherAppWidgetInfo
                }
                data.removeItems(context, deleted.values.toList(), source)
                if (guard != null) survivors.keys.forEach(guard::finishPromotion)
            }
        }
    }

    @Synchronized
    fun suspend() {
        suspended++
    }

    fun resume(discard: Boolean) {
        val reason = synchronized(this) {
            if (--suspended != 0) {
                // Undo rebinds even the other surfaces' pending deletions. Rebind again
                // after their writes, since the owner gets no removal notification.
                if (discard) pending = "Commit after undo"
                return
            }
            pending.also { pending = null }
        }
        // Abort already reloads. Post after commit's onCommit actions have queued their writes.
        if (!discard && reason != null) post.execute { request(reason) }
    }

    @Synchronized
    fun onLoadStarted(name: String) {
        if (name != REPAIR) failedWidgets.clear()
    }

    @Synchronized
    fun onLoadCompleted(name: String) {
        promoted.clear()
        resizes = null
        workspace = WorkspaceWrites()
        repairSkipped = false
        repairBlockedUntil = if (name == REPAIR) elapsedRealtime() + REPAIR_WINDOW_MS else -1L
    }

    fun writeSucceeded() {
        synchronized(this) {
            repairBlockedUntil = if (repairSkipped) Long.MAX_VALUE else -1L
            if (!repairSkipped) return
            repairSkipped = false
        }
        request(REPAIR)
    }

    @Synchronized
    fun failedWidget(id: Int) = id in failedWidgets

    fun repair(changes: ChangeLog) {
        synchronized(this) {
            for (item in changes.itemsModified + changes.itemsRemoved) {
                if (item is LauncherAppWidgetInfo) failedWidgets.add(item.id)
            }
            if (elapsedRealtime() <= repairBlockedUntil) {
                repairSkipped = true
                Log.w("ModelWriter", "Skipping repeated repair after a failed write")
                return
            }
            repairBlockedUntil = Long.MAX_VALUE
        }
        request(REPAIR)
    }

    fun request(reason: String) {
        synchronized(this) {
            if (suspended != 0) {
                pending = reason
                return
            }
        }
        model.reloadIfActive(reason)
    }

    companion object {
        const val REPAIR = "ModelWriter rollback"
        private const val REPAIR_WINDOW_MS = 10_000L
    }
}

enum class StackEditResult { DONE, NO_ROOM, REFUSED }

/** The identity at the start of undo. Neither the parent nor its place identifies a widget. */
class StackWidget(val row: LauncherAppWidgetInfo, val store: String) {
    val id = row.id
    val widgetId = row.appWidgetId
    val provider = row.providerName
}

internal class ResizeGuard(val rejected: MutableSet<Int> = mutableSetOf()) {
    private val positions = WeakHashMap<ItemInfo, Position>()

    // Consecutive resizes share the expected position until a new drop takes ownership.
    class Position(row: ItemInfo, survivor: Position? = null) {
        var page = row.screenId
        var x = row.cellX
        var y = row.cellY
        var planned: Cells? = null
        var moved = false
        var plain = survivor != null
        var successor: LauncherAppWidgetInfo? = null
        // A push needs a fresh position, but promotion must still replay the earlier drop.
        val movedBeforeCapture: Boolean =
            survivor?.let { it.moved || it.movedBeforeCapture } ?: false
        val width: Int = survivor?.width ?: row.spanX
        val height: Int = survivor?.height ?: row.spanY

        fun matches(row: ItemInfo) =
            !moved && row.container == Favorites.CONTAINER_DESKTOP &&
                page == row.screenId && x == row.cellX && y == row.cellY
    }

    @Synchronized
    fun capture(rows: Collection<ItemInfo>) = rows.associateWith { row ->
        positions[row]?.takeIf {
            it.matches(row) || (row.container > 0 && !it.moved && it.planned != null)
        } ?: Position(row, positions[row]?.takeIf { it.plain }).also { positions[row] = it }
    }

    @Synchronized
    fun position(row: ItemInfo) = positions[row]

    @Synchronized
    fun hasPendingResize() = positions.values.any { it.planned != null }

    @Synchronized
    fun inheritPlace(row: ItemInfo) {
        val position = positions[row] ?: return
        if (position.moved) return
        position.page = row.screenId
        position.x = row.cellX
        position.y = row.cellY
    }

    @Synchronized
    fun markPlainResize(row: ItemInfo): Boolean {
        val position = positions[row] ?: return false
        if (!position.plain || (row.spanX == position.width && row.spanY == position.height)) {
            return false
        }
        position.moved = true
        return true
    }

    @Synchronized
    fun trackSurvivor(row: LauncherAppWidgetInfo, anchor: LauncherAppWidgetInfo) {
        if (row === anchor) return
        copyPlace(anchor, row)
        val pending = positions[anchor]?.planned
        row.spanX = pending?.spanX ?: anchor.spanX
        row.spanY = pending?.spanY ?: anchor.spanY
        positions[row] = Position(row).apply { plain = true }
    }

    @Synchronized
    fun restoreSurvivor(row: LauncherAppWidgetInfo, stored: ContentValues) {
        val position = positions[row]
        val move =
            if (position?.plain == true && (position.moved || position.movedBeforeCapture))
                row.makeShallowCopy()
            else null
        ModelWriter.restoreWidget(row, stored)
        if (position == null) return
        if (row.container != Favorites.CONTAINER_DESKTOP) return
        if (move != null) {
            // A preceding resize supplies the spans unless the plain widget was resized.
            copyPlace(move, row)
            if (move.spanX != position.width || move.spanY != position.height) {
                row.spanX = move.spanX
                row.spanY = move.spanY
            }
        } else inheritPlace(row)
    }

    // Keep plain moves behind the model lock until the old membership is gone.
    @Synchronized
    fun finishPromotion(row: LauncherAppWidgetInfo) {
        val position = positions[row] ?: return
        if (!position.plain || row.container != Favorites.CONTAINER_DESKTOP) return
        if (position.moved) positions.remove(row) else position.plain = false
    }

    // Retarget only moves submitted for the old slot. A detached widget can move on its own.
    @Synchronized
    fun publishEdit(
        old: LauncherAppWidgetInfo,
        next: LauncherAppWidgetInfo,
        expected: Position,
        rows: Map<LauncherAppWidgetInfo, ContentValues>,
    ) {
        val move = if (!expected.matches(old)) old.makeShallowCopy() else null
        rows.forEach { (row, values) -> ModelWriter.restoreWidget(row, values) }
        if (move != null) copyPlace(move, next)
        if (old !== next) {
            expected.successor = next
            positions.remove(old)
        }
    }

    private fun copyPlace(from: ItemInfo, to: ItemInfo) {
        to.screenId = from.screenId
        to.cellX = from.cellX
        to.cellY = from.cellY
        to.freeX = from.freeX
        to.freeY = from.freeY
        to.freeScale = from.freeScale
        to.freeRotation = from.freeRotation
        to.rank = from.rank
    }

    @Synchronized
    fun publish(row: ItemInfo, expected: Position, cells: Cells) {
        if (positions[row] !== expected || !expected.matches(row)) return
        row.screenId = cells.page
        row.cellX = cells.x
        row.cellY = cells.y
        expected.page = cells.page
        expected.x = cells.x
        expected.y = cells.y
    }
}

open class ModelWriter(
    private val context: Context,
    private val model: LauncherModel,
    private val bgDataModel: BgDataModel,
    private val cellPosMapper: CellPosMapper,
    private val modificationSource: ModificationSource,
    private val launcherStateNotifier: LauncherUiStateNotifier,
    private val owner: Callbacks?,
    protected val modelExecutor: Executor = Executors.MODEL_EXECUTOR,
) : IModelWriter {

    private class RejectedPlacement :
        IllegalStateException("Stack outside grid or overlapping another item")

    private interface QueuedTransaction {
        fun execute()
    }

    private var isSuspended = false
    /** What was on screen when the writes were suspended. */
    private var suspendedIn: WriteReloads.WorkspaceWrites? = null
    private val transactionQueue = mutableListOf<QueuedTransaction>()

    open fun createTransactionContext(outChangeLog: ChangeLog): TransactionContext =
        TransactionContextImpl(outChangeLog, model, modificationSource, context, bgDataModel)

    open inner class TransactionContextImpl(
        private val outChangeLog: ChangeLog,
        private val model: LauncherModel,
        private val modificationSource: ModificationSource,
        private val context: Context,
        private val bgDataModel: BgDataModel,
    ) : TransactionContext {

        internal var reloadReason: String? = null
            private set
        private var staleAnchors: MutableSet<Int>? = null
        internal var cleared = false
            private set
        internal var batchDeletes = false
        internal var queued = false
        internal var workspace = model.writeReloads.workspace
        internal var submitted: Map<ItemInfo, ContentValues> = emptyMap()
        private var pendingDeletes: MutableMap<Int, ItemInfo>? = null
        private var promotions: Map<Int, Int> = emptyMap()
        private var publishRemoval: (() -> Unit)? = null
        internal var wrote = false
            private set

        private val stored = mutableSetOf<Int>()
        private var placed = false
        private var dock = false
        private val widgetReleases = mutableMapOf<Int, LauncherWidgetHolder>()

        override fun addItemToDatabase(item: ItemInfo) {
            this.addItemsToDatabase(listOf(item))
        }

        override fun addItemsToDatabase(items: List<ItemInfo>) {
            outChangeLog.itemsAdded.addAll(items)
            items.forEach {
                if (it.id == ItemInfo.NO_ID) {
                    it.id = model.modelDbController.generateNewItemId()
                }
            }
            val stackTrace = Throwable().stackTrace
            for (item in items) {
                val writer = ContentWriter(context)
                item.onAddToDatabase(writer)
                writer.put(Favorites._ID, item.id)
                val values = writer.getValues(context)
                submitted[item]?.let(values::putAll)
                checkParent(values)
                check(model.modelDbController.insert(values) >= 0) {
                    "Failed to insert item ${item.id}"
                }
                wrote = true
                stored.add(item.id)
                when (values.getAsInteger(Favorites.CONTAINER)) {
                    Favorites.CONTAINER_DESKTOP -> placed = true
                    Favorites.CONTAINER_HOTSEAT -> dock = true
                }
            }
            synchronized(bgDataModel) {
                for (item in items) {
                    checkItemInfoLocked(item.id, item, stackTrace)
                }
                bgDataModel.addItems(context, items, modificationSource)
            }
        }

        override fun moveItemInDatabase(
            item: ItemInfo,
            container: Int,
            screenId: Int,
            cellX: Int,
            cellY: Int,
        ) {
            moveWidgetOrItem(item)
        }

        // Only the destination follows a promotion, never the provider, id or restore flags.
        private fun placementTarget(item: ItemInfo): ItemInfo {
            if (item !is LauncherAppWidgetInfo) return item
            var target = item.placementSuccessor ?: return item
            while (true) target = target.placementSuccessor ?: break
            if (bgDataModel.itemsIdMap[target.id] !== target) throw RejectedPlacement()
            val place = submitted[item] ?: placement(item)
            if (target.spanX != place.getAsInteger(Favorites.SPANX) ||
                target.spanY != place.getAsInteger(Favorites.SPANY) ||
                place.getAsInteger(Favorites.CONTAINER) != Favorites.CONTAINER_DESKTOP
            ) throw RejectedPlacement()
            submitted = submitted + (target to place)
            target.screenId = item.screenId
            target.cellX = item.cellX
            target.cellY = item.cellY
            target.freeX = item.freeX
            target.freeY = item.freeY
            target.freeScale = item.freeScale
            target.freeRotation = item.freeRotation
            target.rank = item.rank
            model.writeReloads.resizes?.inheritPlace(target)
            return target
        }

        private fun moveWidgetOrItem(item: ItemInfo) {
            val target = placementTarget(item)
            if (target === item) updateItemInDatabase(item)
            else moveItemsInDatabase(listOf(target), target.container, target.screenId)
        }

        override fun moveItemsInDatabase(items: List<ItemInfo>, container: Int, screen: Int) {
            val targets =
                if (items.any { it is LauncherAppWidgetInfo && it.placementSuccessor != null })
                    items.map(::placementTarget)
                else items
            val movable =
                if (targets.none(::isMember)) targets
                else targets.filterNot { item ->
                    // Some callers set the destination coordinates before asking us to move.
                    if (item !is LauncherAppWidgetInfo || !isMember(item)) false
                    else {
                        readMember(item)
                        true
                    }
                }
            if (movable.isEmpty() && items.isNotEmpty()) return
            outChangeLog.itemsModified.addAll(movable)
            val contentValues = movable.map { submitted[it] ?: placement(it) }

            // All or none: a partly written batch can leave two items on one cell.
            model.modelDbController.newTransaction().use { t ->
                movable.zip(contentValues).forEach { (item, value) ->
                    update(item, value)
                }
                t.commit()
            }
            bgDataModel.updateItems(movable, modificationSource)
        }

        override fun modifyItemInDatabase(
            item: ItemInfo,
            container: Int,
            screenId: Int,
            cellX: Int,
            cellY: Int,
            spanX: Int,
            spanY: Int,
        ) {
            moveWidgetOrItem(item)
        }

        override fun updateItemInDatabase(item: ItemInfo) {
            if (item is LauncherAppWidgetInfo && item.placementSuccessor != null) return
            outChangeLog.itemsModified.add(item)
            if (item is LauncherAppWidgetInfo && isMember(item)) {
                updateMember(item)
            } else {
                val writer = ContentWriter(context)
                item.onAddToDatabase(writer)
                val values = writer.getValues(context)
                submitted[item]?.let(values::putAll)
                if (item is LauncherAppWidgetInfo && isAnchor(item)) {
                    item.options = item.options and WidgetStackRows.POSITION_MASK.inv()
                    values.put(Favorites.OPTIONS, item.options)
                    values.remove(Favorites.PROFILE_ID)
                }
                update(item, values)
            }
            bgDataModel.updateItems(listOf(item), modificationSource)
        }

        private fun update(item: ItemInfo, values: ContentValues) {
            val table = model.modelDbController.writerTable()
            val where = itemIdMatch(item.id)
            if (isAnchor(item)) {
                // Undo may have retained an object from before a grid change.
                val spans = arrayOf(Favorites.SPANX, Favorites.SPANY)
                table.query(spans, where) {
                    if (!moveToFirst()) return
                    val width = getInt(0)
                    val height = getInt(1)
                    if (
                        width != item.spanX ||
                            height != item.spanY ||
                            bgDataModel.itemsIdMap[item.id] !== item
                    ) {
                        item.spanX = width
                        item.spanY = height
                        if (staleAnchors == null) staleAnchors = mutableSetOf()
                        staleAnchors?.add(item.id)
                        reloadReason = "Stale widget stack placement"
                    }
                }
                check(item.container == Favorites.CONTAINER_DESKTOP)
                values.remove(Favorites.SPANX)
                values.remove(Favorites.SPANY)
            }
            // Another writer may have removed this row. Only an exception fails the batch.
            checkParent(values)
            if (table.update(values, where) > 0) {
                wrote = true
                if (values.containsKey(Favorites.CONTAINER)) stored.add(item.id)
                when (values.getAsInteger(Favorites.CONTAINER)) {
                    Favorites.CONTAINER_DESKTOP -> placed = true
                    Favorites.CONTAINER_HOTSEAT -> dock = true
                }
            }
        }

        // An insert can fail before the queued moves into the new folder run.
        private fun checkParent(values: ContentValues) {
            if (workspace.unstored.isEmpty()) return
            val parent = values.getAsInteger(Favorites.CONTAINER) ?: return
            if (parent !in workspace.unstored) return
            val table = model.modelDbController.writerTable()
            if (!table.query(arrayOf(Favorites._ID), itemIdMatch(parent)) { moveToFirst() }) {
                throw RejectedPlacement()
            }
        }

        private fun checkAnchorPlaces() {
            if (!placed && !dock && staleAnchors == null) return
            // A displacement can precede the write that frees its destination. Protect failed
            // moves and destinations taken on another binding, except for rows rewritten here.
            val previous = if (queued) model.writeReloads.promoted else emptySet()
            val current = model.writeReloads.workspace
            val other = current.otherBindings(workspace)
            if (previous.isEmpty() && promotions.isEmpty() && workspace.unstored.isEmpty() &&
                other.isEmpty() &&
                staleAnchors == null
            ) return
            val anchors = previous + promotions.values
            val failed = (workspace.unstored + other) - stored
            if (dock && failed.isNotEmpty()) {
                val table = model.modelDbController.writerTable()
                val where = "${Favorites.CONTAINER}=${Favorites.CONTAINER_HOTSEAT}"
                val occupied = mutableSetOf<Int>()
                val incoming = mutableSetOf<Int>()
                table.query(arrayOf(Favorites._ID, Favorites.SCREEN), where) {
                    while (moveToNext()) {
                        when (getInt(0)) {
                            in failed -> occupied.add(getInt(1))
                            in stored -> incoming.add(getInt(1))
                        }
                    }
                }
                if (incoming.any(occupied::contains)) throw RejectedPlacement()
            }
            if (!placed && staleAnchors == null) return
            val additions = outChangeLog.itemsAdded.associateBy { it.id }
            val fits =
                placesFit(
                    model.modelDbController, anchors, staleAnchors.orEmpty(),
                    additions.keys, stored, failed,
                ) { id, next ->
                    val item = additions.getValue(id)
                    item.screenId = next.page
                    item.cellX = next.x
                    item.cellY = next.y
                    reloadReason = "Moved addition away from promoted widget"
                }
            if (!fits) throw RejectedPlacement()
        }

        // A queued edit can follow a promotion. Never write the old link or placement back.
        private fun readMember(item: LauncherAppWidgetInfo): Boolean {
            val row = widgetRow(model.modelDbController, item.id) ?: return false
            restoreWidget(item, row)
            return true
        }

        private fun updateMember(item: LauncherAppWidgetInfo) {
            val mask = WidgetStackRows.POSITION_MASK
            val options = item.options
            if (!readMember(item)) return
            item.options = (options and mask.inv()) or (item.options and mask)
            val values = ContentValues()
            values.put(Favorites.OPTIONS, item.options)
            values.put(Favorites.RESTORED, item.restoreStatus)
            update(item, values)
        }

        override fun deleteItemsFromDatabase(matcher: Predicate<ItemInfo?>, reason: String?) {
            performDeleteItemsFromDatabase({ item -> matcher.test(item) }, reason)
        }

        private fun performDeleteItemsFromDatabase(
            matcher: (ItemInfo) -> Boolean,
            reason: String?,
        ) {
            val itemsToDelete = bgDataModel.itemsIdMap.filter(matcher)
            this.deleteItemsFromDatabase(itemsToDelete, reason)
        }

        override fun deleteItemsFromDatabase(items: List<ItemInfo>, reason: String?) {
            outChangeLog.itemsRemoved.addAll(items)
            Log.d(
                TAG,
                "removing items from db ${items.map { it.targetPackage ?: "" }}. Reason: [${reason ?: "unknown"}]",
            )
            if (items.isNotEmpty()) {
                val ids = items.map { it.id }
                if (batchDeletes && pendingDeletes == null) {
                    val stacks = bgDataModel.itemsIdMap.widgetStacks
                    // Keep page deletes immediately visible to their in-transaction checks.
                    if (
                        stacks.any { (anchor, members) ->
                            (anchor in ids || members.any(ids::contains)) &&
                                (anchor !in ids || !ids.containsAll(members))
                        }
                    ) {
                        pendingDeletes = mutableMapOf()
                    }
                }
                val pending = pendingDeletes
                if (pending != null) {
                    items.associateByTo(pending) { it.id }
                    return
                }
                deleteIds(ids)
            }
            bgDataModel.removeItems(context, items, modificationSource)
        }

        internal fun finishWrites() {
            pendingDeletes?.let { deleteIds(it.keys) }
            checkAnchorPlaces()
            if (pendingDeletes != null || promotions.isNotEmpty()) {
                publishRemoval = model.writeReloads.prepareRemoval(
                    context, modificationSource, promotions, pendingDeletes.orEmpty().values,
                )
            }
        }

        private var publishResize: (() -> Unit)? = null

        internal fun resizeWidgetStack(
            item: LauncherAppWidgetInfo,
            store: String,
            fromX: Int,
            fromY: Int,
            target: Cells,
            moved: Map<ItemInfo, Cells>,
            guard: ResizeGuard,
            positions: Map<ItemInfo, ResizeGuard.Position>,
            providers: WidgetManagerHelper = WidgetManagerHelper(context),
            free: Point? = null,
        ) {
            outChangeLog.itemsModified.add(item)
            outChangeLog.itemsModified.addAll(moved.keys)
            val controller = model.modelDbController
            if (controller.openStoreName != store || bgDataModel.itemsIdMap[item.id] !== item ||
                (fromX == target.spanX && fromY == target.spanY) ||
                item in moved || !storedSize(item, fromX, fromY, providers)
                    .allows(target.spanX, target.spanY)
            ) throw RejectedPlacement()

            val table = controller.writerTable()
            val places = (moved + (item to target)).mapValues { (row, cells) ->
                val pos = cellPosMapper.mapPresenterToModel(
                    cells.x, cells.y, cells.page, Favorites.CONTAINER_DESKTOP,
                )
                if (bgDataModel.itemsIdMap[row.id] !== row) throw RejectedPlacement()
                if (row !== item) {
                    val old = widgetRow(controller, row.id) ?: throw RejectedPlacement()
                    if (old.getAsInteger(Favorites.SPANX) != cells.spanX ||
                        old.getAsInteger(Favorites.SPANY) != cells.spanY
                    ) throw RejectedPlacement()
                }
                val values = ContentValues().apply {
                    put(Favorites.SCREEN, pos.screenId)
                    put(Favorites.CELLX, pos.cellX)
                    put(Favorites.CELLY, pos.cellY)
                    if (row === item) {
                        put(Favorites.SPANX, cells.spanX)
                        put(Favorites.SPANY, cells.spanY)
                        if (free != null) {
                            put(Favorites.FREEX, free.x)
                            put(Favorites.FREEY, free.y)
                        }
                    }
                }
                val where = itemIdMatch(row.id) +
                    " AND ${Favorites.CONTAINER} = ${Favorites.CONTAINER_DESKTOP}"
                if (table.update(values, where) != 1) throw RejectedPlacement()
                cells.copy(page = pos.screenId, x = pos.cellX, y = pos.cellY)
            }
            val ids = places.keys.map { it.id }.toSet()
            stored.addAll(ids)
            if (!placesFit(controller, ids, changed = ids)) throw RejectedPlacement()
            wrote = true
            publishResize = {
                synchronized(bgDataModel) {
                    for ((row, cells) in places) {
                        guard.publish(row, positions.getValue(row), cells)
                        if (row === item) {
                            row.spanX = cells.spanX
                            row.spanY = cells.spanY
                        }
                    }
                    bgDataModel.updateItems(places.keys.toList(), modificationSource)
                }
            }
        }

        private fun storedSize(
            item: LauncherAppWidgetInfo,
            width: Int,
            height: Int,
            providers: WidgetManagerHelper,
        ): StackSize {
            val table = model.modelDbController.writerTable()
            val groups = WidgetStackRows.read(table)
            val ids = groups.members[item.id] ?: throw RejectedPlacement()
            if (item.id in groups.brokenLinks) throw RejectedPlacement()
            val columns = arrayOf(
                Favorites._ID, Favorites.APPWIDGET_ID, Favorites.APPWIDGET_PROVIDER,
                Favorites.RESTORED, Favorites.SPANX, Favorites.SPANY,
            )
            val rows = ids + item.id
            val selection = "${Favorites._ID} IN (${rows.joinToString()})"
            val infos = table.query(columns, selection) {
                buildList {
                    while (moveToNext()) {
                        val id = getInt(0)
                        val widgetId = getInt(1)
                        if (id == item.id && (widgetId != item.appWidgetId ||
                            getInt(4) != width || getInt(5) != height)
                        ) throw RejectedPlacement()
                        if (widgetId <= 0 || getInt(3) != LauncherAppWidgetInfo.RESTORE_COMPLETED ||
                            (bgDataModel.itemsIdMap[id] as? LauncherAppWidgetInfo)
                                ?.deferWidgetRestore == true
                        ) throw RejectedPlacement()
                        val name = getString(2)?.let(ComponentName::unflattenFromString)
                            ?: throw RejectedPlacement()
                        val info = providers.getLauncherAppWidgetInfo(widgetId, name)
                        if (info?.provider != name) throw RejectedPlacement()
                        add(info)
                    }
                }
            }
            if (infos.size != rows.size) throw RejectedPlacement()
            return StackSize(width, height, infos)
        }

        private fun matches(widget: StackWidget): Boolean {
            val controller = model.modelDbController
            if (controller.openStoreName != widget.store) return false
            val columns = arrayOf(Favorites.APPWIDGET_PROVIDER)
            val where = itemIdMatch(widget.id) +
                " AND ${Favorites.ITEM_TYPE} = ${Favorites.ITEM_TYPE_APPWIDGET}" +
                " AND ${Favorites.APPWIDGET_ID} = ${widget.widgetId}"
            return controller.writerTable().query(columns, where) {
                moveToFirst() && getString(0)?.let(ComponentName::unflattenFromString) ==
                    widget.provider
            }
        }

        fun deleteStackWidget(
            widget: StackWidget,
            holder: LauncherWidgetHolder?,
            reason: String?,
        ) {
            // An uninstall or host callback may already have removed this exact row.
            if (!matches(widget)) {
                reloadReason = "Widget changed during removal"
                return
            }
            val current = bgDataModel.itemsIdMap[widget.id] as? LauncherAppWidgetInfo
            val row = current ?: widget.row
            if (row.appWidgetId != widget.widgetId || row.providerName != widget.provider) {
                reloadReason = "Widget changed during removal"
                return
            }
            deleteWidgetInfo(row, holder, reason)
        }

        private var publishStackEdit: (() -> Unit)? = null

        internal fun addToStack(addition: StackAddition): StackAddResult {
            val result = addition.write(context, model.modelDbController, bgDataModel)
            if (result != StackAddResult.Done) return result
            wrote = true
            stored.add(addition.added.id)
            val updated = addition.rows + addition.added
            if (addition.picked) outChangeLog.itemsAdded.add(addition.added)
            else outChangeLog.itemsModified.addAll(updated)
            publishStackEdit = {
                if (addition.picked) {
                    model.modelDbController.stackWidgetStored(addition.added.appWidgetId)
                }
                synchronized(bgDataModel) {
                    addition.publish(model)
                    if (addition.picked) {
                        bgDataModel.addItems(context, listOf(addition.added), modificationSource)
                    } else bgDataModel.updateItems(updated, modificationSource)
                }
            }
            return result
        }

        internal fun editStack(
            rows: List<StackWidget>,
            order: List<Int>,
            takeOut: Int?,
            pages: Set<Int>,
            occupied: List<Cells>,
            guard: ResizeGuard,
            position: ResizeGuard.Position,
            providers: WidgetManagerHelper? = null,
        ): StackEditResult {
            val refused = StackEditResult.REFUSED
            val controller = model.modelDbController
            val table = controller.writerTable()
            if (rows.size < 2) return refused
            val old = rows.first().id
            val ids = rows.map { it.id }
            if (rows.any { bgDataModel.itemsIdMap[it.id] !== it.row || !matches(it) }) {
                return refused
            }
            val groups = WidgetStackRows.read(table)
            if (groups.members[old] != ids.drop(1) ||
                (groups.brokenLinks.isNotEmpty() && table.query(
                    arrayOf(Favorites._ID),
                    "${Favorites.CONTAINER} IN (${ids.joinToString()}) AND " +
                        "${Favorites._ID} IN (${groups.brokenLinks.joinToString()})",
                ) { moveToFirst() }) ||
                WidgetStackRows.duplicateIds(table, groups).any { it in ids }
            ) return refused
            val remaining = ids.filterNot { it == takeOut }
            if (order.size != remaining.size || order.toSet() != remaining.toSet() ||
                order.isEmpty() || order.size > 8
            ) return refused

            val detached = if (takeOut != null) {
                val widget = rows.singleOrNull { it.id == takeOut } ?: return refused
                val info = widget.row
                if (info.deferWidgetRestore || info.appWidgetId <= 0 ||
                    info.restoreStatus != LauncherAppWidgetInfo.RESTORE_COMPLETED ||
                    !table.query(arrayOf(Favorites.RESTORED), itemIdMatch(takeOut)) {
                        moveToFirst() && getInt(0) == LauncherAppWidgetInfo.RESTORE_COMPLETED
                    }
                ) return refused
                val helper = providers ?: WidgetManagerHelper(context)
                val provider = helper.getLauncherAppWidgetInfo(widget.widgetId, widget.provider)
                    ?.takeIf { it.provider == widget.provider } ?: return refused
                val grid = controller.writerGrid()
                val x = SpanLimits.horizontal(provider)
                val y = SpanLimits.vertical(provider)
                val width = (1..grid.columns).firstOrNull(x::allows)
                    ?: return StackEditResult.NO_ROOM
                val height = (1..grid.rows).firstOrNull(y::allows)
                    ?: return StackEditResult.NO_ROOM
                val anchor = rows.first().row
                // A move or resize submitted behind the extraction already owns its preview.
                val used = synchronized(guard) {
                    val plan = position.planned
                    when {
                        !position.matches(anchor) -> occupied + Cells(anchor.screenId,
                            anchor.cellX, anchor.cellY, anchor.spanX, anchor.spanY)
                        plan == null -> occupied
                        else -> {
                            val pos = cellPosMapper.mapPresenterToModel(
                                plan.x, plan.y, plan.page, Favorites.CONTAINER_DESKTOP,
                            )
                            occupied + plan.copy(page = pos.screenId, x = pos.cellX, y = pos.cellY)
                        }
                    }
                }
                vacantOnPage(pages, x.default, y.default, width, height, grid, used)
                    ?: return StackEditResult.NO_ROOM
            } else null

            val next = order.first()
            if (next != old) {
                // Preserve NULLs and exact free-layout coordinates, just as on promotion.
                val place = widgetPlacement.joinToString()
                table.execSQL(
                    "UPDATE ${Favorites.TABLE_NAME} SET ($place) = " +
                        "(SELECT $place FROM ${Favorites.TABLE_NAME} WHERE ${itemIdMatch(old)}) " +
                        "WHERE ${itemIdMatch(next)}"
                )
            }
            val mask = WidgetStackRows.POSITION_MASK
            val updated = rows.associate { widget ->
                val id = widget.id
                val index = order.indexOf(id)
                val values = ContentValues()
                val stored = checkNotNull(widgetRow(controller, id))
                val oldOptions = stored.getAsInteger(Favorites.OPTIONS)
                val position = index.coerceAtLeast(0) shl mask.countTrailingZeroBits()
                values.put(Favorites.OPTIONS, (oldOptions and mask.inv()) or position)
                val parent = if (index > 0) next else Favorites.CONTAINER_DESKTOP
                values.put(Favorites.CONTAINER, parent)
                if (id == takeOut && detached != null) {
                    values.put(Favorites.SCREEN, detached.page)
                    values.put(Favorites.CELLX, detached.x)
                    values.put(Favorites.CELLY, detached.y)
                    values.put(Favorites.SPANX, detached.spanX)
                    values.put(Favorites.SPANY, detached.spanY)
                    values.put(Favorites.FREEX, WorkspaceFreeMode.UNSET)
                    values.put(Favorites.FREEY, WorkspaceFreeMode.UNSET)
                    values.put(Favorites.FREE_SCALE, 1f)
                    values.put(Favorites.FREE_ROTATION, 0f)
                    values.put(Favorites.RANK, 0)
                }
                check(table.update(values, itemIdMatch(id)) == 1)
                stored.putAll(values)
                widget.row to stored
            }
            check(WidgetStackRows.read(table).members[next].orEmpty() == order.drop(1))
            wrote = true
            outChangeLog.itemsModified.addAll(updated.keys)
            publishStackEdit = {
                // Reordering copies the old slot, even if its last move failed.
                workspace.inherit(old, next)
                synchronized(bgDataModel) {
                    guard.publishEdit(rows.first().row, rows.first { it.id == next }.row,
                        position, updated)
                    bgDataModel.updateItems(updated.keys.toList(), modificationSource)
                }
            }
            return StackEditResult.DONE
        }

        private fun vacantOnPage(
            pages: Set<Int>,
            defaultWidth: Int,
            defaultHeight: Int,
            minWidth: Int,
            minHeight: Int,
            grid: GridFit.Grid,
            occupied: List<Cells>,
        ): Cells? {
            val controller = model.modelDbController
            val columns = arrayOf(
                Favorites.SCREEN, Favorites.CELLX, Favorites.CELLY,
                Favorites.SPANX, Favorites.SPANY,
            )
            val used = occupied.toMutableList()
            synchronized(bgDataModel) {
                for (item in bgDataModel.itemsIdMap) {
                    if (item.container == Favorites.CONTAINER_DESKTOP && item.screenId in pages) {
                        used.add(
                            Cells(item.screenId, item.cellX, item.cellY, item.spanX, item.spanY)
                        )
                    }
                }
            }
            val desktop = "${Favorites.CONTAINER} = ${Favorites.CONTAINER_DESKTOP}"
            controller.writerTable().query(columns, desktop) {
                while (moveToNext()) {
                    used.add(Cells(getInt(0), getInt(1), getInt(2), getInt(3), getInt(4)))
                }
            }
            fun find(width: Int, height: Int): Cells? {
                if (width !in 1..grid.columns || height !in 1..grid.rows) return null
                for (page in pages) {
                    if (page < 0) continue
                    val top = if (page == 0 && grid.pinnedFirstRow) 1 else 0
                    for (y in top..grid.rows - height) {
                        for (x in 0..grid.columns - width) {
                            val cells = Cells(page, x, y, width, height)
                            if (used.none(cells::overlaps)) return cells
                        }
                    }
                }
                return null
            }
            return find(defaultWidth, defaultHeight) ?: find(minWidth, minHeight)
        }

        internal fun committed() {
            publishStackEdit?.invoke()
            publishResize?.invoke()
            val reloads = model.writeReloads
            if (cleared) {
                reloads.promoted.clear()
                workspace.unstored.clear()
                reloads.workspace.placedBy.clear()
                reloads.refusedFolders.clear()
            }
            if (workspace !== reloads.workspace && stored.isNotEmpty()) {
                reloads.workspace.hasLateWrites = true
            }
            val bindings = reloads.workspace.placedBy
            stored.forEach { bindings[it] = workspace.binding }
            outChangeLog.itemsRemoved.forEach { bindings.remove(it.id) }
            if (workspace.unstored.isNotEmpty()) {
                workspace.unstored.removeAll(stored)
                if (workspace !== reloads.workspace) promotions.forEach(workspace::inherit)
                outChangeLog.itemsRemoved.forEach {
                    if (it.id !in promotions) workspace.unstored.remove(it.id)
                }
            }
            if (reloads.promoted.isNotEmpty()) {
                outChangeLog.itemsRemoved.forEach { reloads.promoted.remove(it.id) }
            }
            if (reloads.refusedFolders.isNotEmpty()) {
                for (item in outChangeLog.itemsAdded + outChangeLog.itemsRemoved) {
                    reloads.refusedFolders.remove(item.container)
                    reloads.refusedFolders.remove(item.id)
                }
            }
            publishRemoval?.invoke()
            if (wrote || cleared) reloads.writeSucceeded()
        }

        private fun deleteIds(ids: Collection<Int>) {
            if (workspace.unstored.isNotEmpty()) {
                val parents = outChangeLog.itemsRemoved.filterIsInstance<CollectionInfo>()
                    .map { it.id }.filter { it in ids }
                if (parents.isNotEmpty()) checkChildren(parents, ids)
            }
            delete("${Favorites._ID} IN (${ids.joinToString()})")
        }

        private fun delete(selection: String) {
            val deletion = model.modelDbController.deleteForWriter(selection)
            if (deletion.count > 0) wrote = true
            if (deletion.promotions.isNotEmpty()) {
                promotions = promotions + deletion.promotions
            }
            // A promotion inherits the old anchor's placement, including a pending move.
            val anchors = staleAnchors ?: return
            for ((removed, promoted) in deletion.promotions) {
                if (anchors.remove(removed)) anchors.add(promoted)
            }
        }

        // A child dragged out on screen can still need its parent in the database.
        // Roll back the dissolution too, so the folder and the last icon don't share a cell.
        private fun checkChildren(parents: Collection<Int>, explicit: Collection<Int>) {
            if (workspace.unstored.isEmpty()) return
            val retained = workspace.unstored - explicit
            if (retained.isEmpty()) return
            val where = "${Favorites.CONTAINER} IN (${parents.joinToString()}) AND " +
                "${Favorites._ID} IN (${retained.joinToString()})"
            val table = model.modelDbController.writerTable()
            if (table.query(arrayOf(Favorites._ID), where) { moveToFirst() }) {
                throw RejectedPlacement()
            }
        }

        internal fun deleteEmptyFolder(info: CollectionInfo) {
            val where = "${Favorites.CONTAINER}=${info.id}"
            val table = model.modelDbController.writerTable()
            if (table.query(arrayOf(Favorites._ID), where) { moveToFirst() }) {
                throw RejectedPlacement()
            }
            deleteItemFromDatabase(info, "Folder replaced")
        }

        override fun deleteCollectionAndContentsFromDatabase(info: CollectionInfo) {
            outChangeLog.itemsRemoved.add(info)
            checkChildren(listOf(info.id), emptyList())
            // A repair can already have rebound the folder before its animation ends.
            if (bgDataModel.itemsIdMap[info.id] !== info) {
                val expected = info.getContents().map { it.id }
                val where = "${Favorites.CONTAINER}=${info.id}"
                val table = model.modelDbController.writerTable()
                table.query(arrayOf(Favorites._ID), where) {
                    while (moveToNext()) if (getInt(0) !in expected) throw RejectedPlacement()
                }
            }
            delete(Favorites.CONTAINER + "=" + info.id)
            delete(Favorites._ID + "=" + info.id)
            // A model task can have added items that are not in the contents yet.
            val children = bgDataModel.itemsIdMap.filter { it.container == info.id }
            val itemsToDelete = (info.getContents() + children + info).distinct()
            bgDataModel.removeItems(context, itemsToDelete, modificationSource)
        }

        override fun deleteWidgetInfo(
            info: LauncherAppWidgetInfo,
            holder: LauncherWidgetHolder?,
            reason: String?,
        ) {
            outChangeLog.itemsRemoved.add(info)
            if (holder != null && !info.isCustomWidget && info.isWidgetIdAllocated) {
                widgetReleases[info.appWidgetId] = holder
            }
            this.deleteItemFromDatabase(info, reason)
        }

        internal fun releaseWidgetIds() {
            widgetReleases.forEach { (id, holder) ->
                model.modelDbController.releaseWidgetId(id, holder)
            }
        }

        override fun deleteAllItems() {
            model.modelDbController.createEmptyDB()
            pendingDeletes = null
            promotions = emptyMap()
            cleared = true
            bgDataModel.clear()
        }
    }

    internal fun resizeGuard(): ResizeGuard {
        val reloads = model.writeReloads
        return reloads.resizes ?: ResizeGuard(reloads.workspace.unstored).also {
            reloads.resizes = it
        }
    }

    override fun <T> scheduleTransaction(
        onComplete: ((success: Boolean, result: T?) -> Unit)?,
        block: (TransactionContext) -> T,
    ) {
        if (isSuspended) {
            val workspace = model.writeReloads.workspace
            transactionQueue.add(
                object : QueuedTransaction {
                    override fun execute() {
                        runWrite(true, onComplete, block, true, workspace)
                    }
                }
            )
            return
        }

        runWrite(true, onComplete, block)
    }

    private fun <T> runWrite(
        transactional: Boolean,
        onComplete: ((Boolean, T?) -> Unit)?,
        block: (TransactionContext) -> T,
        queued: Boolean = false,
        workspace: WriteReloads.WorkspaceWrites = model.writeReloads.workspace,
        shownIn: WriteReloads.WorkspaceWrites = workspace,
    ) {
        modelExecutor.execute {
            var failure: Exception? = null
            var result: T? = null
            val outChangeLog = ChangeLog()
            var writer: TransactionContextImpl? = null
            var started = false
            var committing: SQLiteDatabase? = null
            val reloaded = workspace !== model.writeReloads.workspace
            // The reload has also brought back what this removes.
            val isRemovalUndone = shownIn !== model.writeReloads.workspace
            try {
                val transaction =
                    if (
                        transactional || workspace.unstored.isNotEmpty() ||
                            reloaded || model.writeReloads.workspace.hasLateWrites ||
                            bgDataModel.itemsIdMap.widgetStacks.isNotEmpty()
                    ) {
                        model.modelDbController.newTransaction()
                    } else null
                transaction.use { t ->
                    val context = createTransactionContext(outChangeLog)
                    writer = context as? TransactionContextImpl
                    writer?.batchDeletes = t != null
                    writer?.queued = queued
                    writer?.workspace = workspace
                    started = true
                    result = block(context)
                    writer?.finishWrites()
                    t?.commit()
                    committing = t?.db
                }
            } catch (e: Exception) {
                failure = e
                workspace.needsRebind = true
                // BEGIN can fail before the block runs, and a batch can fail partway through.
                val intent = block as? PlacementWrite
                intent?.removed?.mapTo(workspace.unstored) { it.id }
                if (!started && intent?.matcher != null) {
                    try {
                        bgDataModel.itemsIdMap.filter { intent.matcher.test(it) }
                            .mapTo(workspace.unstored) { it.id }
                    } catch (matchError: Exception) {
                        e.addSuppressed(matchError)
                    }
                }
                val submitted = writer?.submitted ?: intent?.places?.invoke()
                if (e is RejectedPlacement && intent?.replacement != null) {
                    model.writeReloads.refusedFolders[intent.replacement.id] =
                        submitted?.keys?.singleOrNull()?.id ?: ItemInfo.NO_ID
                }
                submitted?.keys?.mapTo(workspace.unstored) { it.id }
                outChangeLog.itemsModified.mapTo(workspace.unstored) { it.id }
                outChangeLog.itemsAdded.mapTo(workspace.unstored) { it.id }
                outChangeLog.itemsRemoved.mapTo(workspace.unstored) { it.id }
                Log.e(TAG, "Transaction failed", e)
                // A failed COMMIT can leave the native transaction open after endTransaction.
                // SQLiteOpenHelper will reopen the file instead of reading uncommitted rows.
                try {
                    committing?.close()
                } catch (closeError: Exception) {
                    Log.e(TAG, "Failed to close database after rollback", closeError)
                }
            }

            if (failure == null) {
                writer?.committed()
                writer?.releaseWidgetIds()
                launcherStateNotifier.notifyModelChanged(outChangeLog, this.owner)
                val reason = writer?.reloadReason
                if (reason != null) model.writeReloads.request(reason)
                else if (
                    isRemovalUndone &&
                        outChangeLog.itemsRemoved.isNotEmpty() &&
                        writer?.wrote == true ||
                        reloaded && workspace.needsRebind &&
                            writer?.submitted?.isNotEmpty() == true
                ) {
                    model.writeReloads.request("Write after reload")
                }
            } else if (failure is RejectedPlacement) {
                // Refused folder replacements are skipped on the next bind.
                model.writeReloads.request("Rejected widget placement")
            } else if (
                // Moves and resizes can already be visible before the transaction starts.
                !started ||
                    writer?.cleared == true ||
                    // These are already out of sight.
                    (block as? PlacementWrite)?.removed?.isNotEmpty() == true ||
                    outChangeLog.itemsAdded.isNotEmpty() ||
                    outChangeLog.itemsModified.isNotEmpty() ||
                    outChangeLog.itemsRemoved.isNotEmpty()
            ) {
                model.writeReloads.repair(outChangeLog)
            }
            onComplete?.invoke(failure == null, result)
        }
    }

    override fun swapWidget(swap: WidgetSwap, onComplete: (WidgetSwap.Result) -> Unit) {
        modelExecutor.execute {
            val result =
                try {
                    if (model.modelDbController.swapWidget(swap)) WidgetSwap.Result.DONE
                    else WidgetSwap.Result.REJECTED
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to exchange widgets", e)
                    WidgetSwap.Result.FAILED
                }
            if (result == WidgetSwap.Result.DONE) {
                model.writeReloads.workspace.unstored.remove(swap.removed.id)
                model.writeReloads.workspace.unstored.remove(swap.added.id)
                model.writeReloads.writeSucceeded()
                // A load since then has made another object for the same row.
                val removed = listOfNotNull(bgDataModel.itemsIdMap[swap.removed.id])
                val added = listOf(swap.added)
                bgDataModel.removeItems(context, removed, modificationSource)
                bgDataModel.addItems(context, added, modificationSource)
                // One log is told in the order added, removed. The new widget needs the free cells.
                val removal = ChangeLog()
                removal.itemsRemoved.addAll(removed)
                launcherStateNotifier.notifyModelChanged(removal, owner)
                val addition = ChangeLog()
                addition.itemsAdded.addAll(added)
                launcherStateNotifier.notifyModelChanged(addition, owner)
            }
            onComplete(result)
        }
    }

    internal fun stackWidget(info: LauncherAppWidgetInfo): StackWidget? =
        if (bgDataModel.itemsIdMap.isStackWidget(info))
            StackWidget(info, model.modelDbController.openStoreName)
        else null

    /** The host already retired this id. A UI undo must never discard its notification. */
    fun removeStackWidgetId(id: Int): Boolean {
        val data = bgDataModel.itemsIdMap
        if (data.widgetStacks.isEmpty()) return false
        val row = synchronized(bgDataModel) {
            data.firstOrNull {
                it is LauncherAppWidgetInfo && it.appWidgetId == id && data.isStackWidget(it)
            } as? LauncherAppWidgetInfo
        } ?: return false
        removeRetiredWidget(StackWidget(row, model.modelDbController.openStoreName))
        return true
    }

    internal fun removeRetiredWidget(widget: StackWidget) {
        runWrite(true, null, withRemovals(listOf(widget.row)) { transaction ->
            (transaction as TransactionContextImpl).deleteStackWidget(widget, null, "Host removal")
        })
    }

    override fun suspendWrites() {
        if (!isSuspended) {
            model.writeReloads.suspend()
            suspendedIn = model.writeReloads.workspace
        }
        isSuspended = true
    }

    internal class PendingRemovals(
        val items: List<ItemInfo>,
        private val operation: Consumer<TransactionContext>,
    ) : Consumer<TransactionContext> by operation

    override fun resumeWrites(
        pendingTransaction: Consumer<TransactionContext>?,
        discardPending: Boolean,
    ) {
        val wasSuspended = isSuspended
        val suspendedIn = suspendedIn
        this.suspendedIn = null
        isSuspended = false

        if (pendingTransaction is PendingRemovals) {
            val write = withRemovals(pendingTransaction.items, pendingTransaction::accept)
            val workspace = model.writeReloads.workspace
            runWrite(true, null, write, false, workspace, suspendedIn ?: workspace)
        } else if (pendingTransaction != null) {
            scheduleTransaction(null) { pendingTransaction.accept(it) }
        }

        val queue = transactionQueue.toList()
        transactionQueue.clear()

        if (!discardPending) {
            queue.forEach { it.execute() }
        }
        if (wasSuspended) model.writeReloads.resume(discardPending)
    }

    override fun getNotifier(): LauncherUiStateNotifier = launcherStateNotifier

    internal fun failedWidget(id: Int) = model.writeReloads.failedWidget(id)

    private fun isAnchor(item: ItemInfo) =
        item is LauncherAppWidgetInfo && item.id in bgDataModel.itemsIdMap.widgetStacks

    private fun isMember(item: ItemInfo): Boolean =
        item is LauncherAppWidgetInfo &&
            (item.container > 0 || bgDataModel.itemsIdMap.widgetStacks.values.any { item.id in it })

    /** Updates the location properties of the item */
    fun updateItemModel(item: ItemInfo, container: Int, screenId: Int, cellX: Int, cellY: Int) {
        prepareMove(item, container, screenId, cellX, cellY)
    }

    // The model and the views keep the live ItemInfo. Only the submitted placement is frozen.
    private class Move(
        val item: ItemInfo,
        val position: ResizeGuard.Position? = null,
        container: Int = item.container,
    ) {
        val values = placement(item, container)
        val target get() = position?.successor ?: item
    }

    private fun prepareMove(
        item: ItemInfo,
        container: Int,
        screenId: Int,
        cellX: Int,
        cellY: Int,
        spanX: Int? = null,
        spanY: Int? = null,
    ): Move {
        val guard = model.writeReloads.resizes
        fun apply(position: ResizeGuard.Position?): Move {
            if (isMember(item) && position?.plain != true) return Move(item)
            val pos = cellPosMapper.mapPresenterToModel(cellX, cellY, screenId, container)
            position?.moved = true
            // Until undo commits, the plain host still has a stored parent.
            if (position?.plain != true) item.container = container
            item.cellX = pos.cellX
            item.cellY = pos.cellY
            item.screenId = pos.screenId
            if (container != Favorites.CONTAINER_DESKTOP && HomeIconSpan.supports(item)) {
                HomeIconSpan.setSpan(item, 1)
            }
            if (spanX != null && spanY != null) {
                item.spanX = spanX
                item.spanY = spanY
            }
            return Move(item, position, container)
        }
        if (guard == null) return apply(null)
        synchronized(guard) {
            val position = guard.position(item)
            if (position?.plain != true) return apply(position)
        }
        // Promotion restores the row and removes its old membership under the model lock.
        return synchronized(bgDataModel) {
            synchronized(guard) { apply(guard.position(item)) }
        }
    }

    /** A reorder includes all displacements and the final drop or resize. */
    @JvmOverloads
    @JvmName("commitReorder")
    internal fun commitReorder(
        cells: Map<ItemInfo, Cells>,
        container: Int = Favorites.CONTAINER_DESKTOP,
    ) {
        val moves = cells.map { (row, c) ->
            prepareMove(row, container, c.page, c.x, c.y, c.spanX, c.spanY) to c
        }
        val places = { moves.associate { (m, _) -> m.target to m.values } }
        val write = PlacementWrite(places) { context ->
            for ((move, c) in moves) {
                val row = move.target
                if (row !== move.item || move.position?.plain == true) {
                    context.moveItemsInDatabase(listOf(row), container, c.page)
                } else {
                    context.modifyItemInDatabase(row, container, c.page, c.x, c.y, c.spanX, c.spanY)
                }
            }
        }
        scheduleTransaction(block = write)
    }

    // The destination must leave its desktop cell even if the subsequent folder sort fails.
    @JvmName("createFolderOnIcon")
    internal fun createFolderOnIcon(
        folder: CollectionInfo,
        icon: ItemInfo,
        container: Int,
        screen: Int,
        x: Int,
        y: Int,
    ) {
        prepareMove(folder, container, screen, x, y)
        if (folder.id == ItemInfo.NO_ID) folder.id = model.modelDbController.generateNewItemId()
        icon.clearFreePosition()
        icon.rank = 0
        prepareMove(icon, folder.id, 0, 0, 0)
        scheduleTransaction(block = withPlacements(listOf(folder, icon)) {
            it.addItemToDatabase(folder)
            it.moveItemsInDatabase(listOf(icon), folder.id, 0)
        })
    }

    @JvmName("canReplaceFolder")
    internal fun canReplaceFolder(folder: CollectionInfo): Boolean {
        val refused = model.writeReloads.refusedFolders
        val last = refused[folder.id] ?: return true
        val contents = folder.getContents()
        if (contents.size <= 1 && (contents.firstOrNull()?.id ?: ItemInfo.NO_ID) == last) {
            return false
        }
        // The attempt itself has emptied the contents that were bound then.
        if (contents.isNotEmpty()) refused.remove(folder.id, last)
        return true
    }

    @JvmName("replaceFolder")
    internal fun replaceFolder(folder: CollectionInfo, last: ItemInfo?) {
        val add = last?.id == ItemInfo.NO_ID
        val places = if (last == null) emptyMap() else {
            val move = prepareMove(
                last, folder.container, folder.screenId, folder.cellX, folder.cellY,
            )
            if (add) last.id = model.modelDbController.generateNewItemId()
            mapOf(last to move.values)
        }
        val write = PlacementWrite({ places }, listOf(folder), replacement = folder) {
            if (last != null) {
                if (add) it.addItemToDatabase(last) else it.updateItemInDatabase(last)
            }
            if (it is TransactionContextImpl) it.deleteEmptyFolder(folder)
            else it.deleteItemFromDatabase(folder, "Folder replaced")
        }
        scheduleTransaction(block = write)
    }

    private fun executeMove(move: Move, block: (TransactionContext) -> Unit) {
        execute(listOf(move)) {
            val target = move.target
            if (target === move.item && move.position?.plain != true) block(it)
            else it.moveItemsInDatabase(listOf(target), target.container, target.screenId)
        }
    }

    /**
     * Adds an item to the DB if it was not created previously, or move it to a new
     * <container></container>, screen, cellX, cellY>
     */
    override fun addOrMoveItemInDatabase(
        item: ItemInfo,
        container: Int,
        screenId: Int,
        cellX: Int,
        cellY: Int,
    ) {
        val move = prepareMove(item, container, screenId, cellX, cellY)
        if (item.id == ItemInfo.NO_ID) {
            item.id = model.modelDbController.generateNewItemId()
            execute(listOf(move)) { it.addItemToDatabase(item) }
        } else {
            executeMove(move) {
                it.moveItemInDatabase(item, container, screenId, cellX, cellY)
            }
        }
    }

    private class PlacementWrite(
        val places: () -> Map<ItemInfo, ContentValues>,
        val removed: List<ItemInfo> = emptyList(),
        val replacement: CollectionInfo? = null,
        val matcher: Predicate<ItemInfo?>? = null,
        private val block: (TransactionContext) -> Unit,
    ) : (TransactionContext) -> Unit {
        override fun invoke(context: TransactionContext) {
            if (context is TransactionContextImpl) context.submitted = places()
            block(context)
        }
    }

    private fun execute(moves: List<Move>, block: (TransactionContext) -> Unit) {
        execute(PlacementWrite({ moves.associate { it.target to it.values } }, block = block))
    }

    private fun execute(block: (TransactionContext) -> Unit) {
        if (Flags.enableTransactionalModelWriter() || isSuspended) {
            scheduleTransaction(block = block)
        } else {
            runWrite(false, null, block)
        }
    }

    private fun checkItemInfoLocked(
        itemId: Int,
        item: ItemInfo,
        stackTrace: Array<StackTraceElement>,
    ) {
        val modelItem = bgDataModel.itemsIdMap[itemId]
        if (modelItem != null && item !== modelItem) {
            // check all the data is consistent
            if (
                !Utilities.IS_DEBUG_DEVICE &&
                    !FeatureFlags.IS_STUDIO_BUILD &&
                    modelItem is WorkspaceItemInfo &&
                    item is WorkspaceItemInfo
            ) {
                if (
                    modelItem.title.toString() == item.title.toString() &&
                        modelItem.getIntent().filterEquals(item.getIntent()) &&
                        modelItem.id == item.id &&
                        modelItem.itemType == item.itemType &&
                        modelItem.container == item.container &&
                        modelItem.screenId == item.screenId &&
                        modelItem.cellX == item.cellX &&
                        modelItem.cellY == item.cellY &&
                        modelItem.spanX == item.spanX &&
                        modelItem.spanY == item.spanY
                ) {
                    // For all intents and purposes, this is the same object
                    return
                }
            }

            // the modelItem needs to match up perfectly with item if our model is
            // to be consistent with the database-- for now, just require
            // modelItem == item or the equality check above
            val e =
                RuntimeException(
                    "item: $item modelItem: $modelItem Error: ItemInfo passed to checkItemInfo doesn't match original"
                )
            e.stackTrace = stackTrace
            throw e
        }
    }

    /**
     * Move an item in the DB to a new <container></container>, screen, cellX, cellY>
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun moveItemInDatabase(
        item: ItemInfo,
        container: Int,
        screenId: Int,
        cellX: Int,
        cellY: Int,
    ) {
        val move = prepareMove(item, container, screenId, cellX, cellY)
        executeMove(move) {
            it.moveItemInDatabase(item, container, screenId, cellX, cellY)
        }
    }

    /**
     * Move items in the DB to a new <container></container>, screen, cellX, cellY>. We assume that
     * the cellX, cellY have already been updated on the ItemInfos.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun moveItemsInDatabase(items: List<ItemInfo>, container: Int, screen: Int) {
        val moves = items.map { prepareMove(it, container, screen, it.cellX, it.cellY) }
        execute(moves) { context ->
            context.moveItemsInDatabase(moves.map { it.target }, container, screen)
        }
    }

    /**
     * Move and/or resize item in the DB to a new <container></container>, screen, cellX, cellY,
     * spanX, spanY>
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun modifyItemInDatabase(
        item: ItemInfo,
        container: Int,
        screenId: Int,
        cellX: Int,
        cellY: Int,
        spanX: Int,
        spanY: Int,
    ) {
        val move = prepareMove(item, container, screenId, cellX, cellY, spanX, spanY)
        executeMove(move) {
            it.modifyItemInDatabase(item, container, screenId, cellX, cellY, spanX, spanY)
        }
    }

    /**
     * Update an item to the database in a specified container.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun updateItemInDatabase(item: ItemInfo) {
        if (item is LauncherAppWidgetInfo && isMember(item)) {
            // Free layout and accessibility apply a plain resize directly to the tag.
            if (model.writeReloads.resizes?.markPlainResize(item) == true) {
                val move = Move(item, container = Favorites.CONTAINER_DESKTOP)
                execute(listOf(move)) {
                    it.moveItemsInDatabase(listOf(item), item.container, item.screenId)
                }
                return
            }
            // A package deletion can refresh this same object before the queued edit runs.
            val options = item.options and WidgetStackRows.POSITION_MASK.inv()
            execute {
                item.options = options or (item.options and WidgetStackRows.POSITION_MASK)
                it.updateItemInDatabase(item)
            }
        } else {
            execute(listOf(Move(item))) { it.updateItemInDatabase(item) }
        }
    }

    /**
     * Add an item to the database in a specified container. Sets the container, screen, cellX and
     * cellY fields of the item. Also assigns an ID to the item.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun addItemToDatabase(
        item: ItemInfo,
        container: Int,
        screenId: Int,
        cellX: Int,
        cellY: Int,
    ) {
        val move = prepareMove(item, container, screenId, cellX, cellY)
        if (item.id == ItemInfo.NO_ID) {
            item.id = model.modelDbController.generateNewItemId()
        }
        execute(listOf(move)) { it.addItemToDatabase(item) }
    }

    /**
     * Add provided items to the database. Also assigns an ID to each item.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun addItemsToDatabase(items: List<ItemInfo>) {
        items.forEach {
            if (it.id == ItemInfo.NO_ID) {
                it.id = model.modelDbController.generateNewItemId()
            }
        }
        val moves = items.map { Move(it) }
        execute(moves) { it.addItemsToDatabase(moves.map { move -> move.item }) }
    }

    /**
     * Removes the specified item from the database
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteItemFromDatabase(item: ItemInfo, reason: String?) {
        deleteItemsFromDatabase(listOf(item), reason)
    }

    /**
     * Removes all the items from the database matching {@param matcher}.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteItemsFromDatabase(matcher: Predicate<ItemInfo?>, reason: String?) {
        execute(PlacementWrite({ emptyMap() }, matcher = matcher) {
            it.deleteItemsFromDatabase(matcher, reason)
        })
    }

    /**
     * Removes the specified items from the database
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteItemsFromDatabase(items: List<ItemInfo>, reason: String?) {
        execute(withRemovals(items) { it.deleteItemsFromDatabase(items, reason) })
    }

    /**
     * Remove the specified folder and all its contents from the database.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteCollectionAndContentsFromDatabase(info: CollectionInfo) {
        scheduleTransaction(block = withRemovals(info.getContents() + info) {
            it.deleteCollectionAndContentsFromDatabase(info)
        })
    }

    /**
     * Deletes the widget info and the widget id.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteWidgetInfo(
        info: LauncherAppWidgetInfo,
        holder: LauncherWidgetHolder?,
        reason: String?,
    ) {
        execute(withRemovals(listOf(info)) { it.deleteWidgetInfo(info, holder, reason) })
    }

    private abstract inner class ModelTask : Runnable {
        private val loadId = bgDataModel.lastLoadId

        override fun run() {
            if (loadId != model.lastLoadId) {
                Log.d(TAG, "Model changed before the task could execute")
                return
            }
            runImpl()
        }

        fun executeOnModelThread() {
            modelExecutor.execute(this)
        }

        abstract fun runImpl()
    }

    private fun newModelTask(r: Runnable): ModelTask {
        return object : ModelTask() {
            override fun runImpl() {
                r.run()
            }
        }
    }

    companion object {
        private const val TAG = "ModelWriter"

        // Keep explicit removals even if BEGIN fails or a previous operation throws.
        @JvmStatic
        @JvmName("withRemovals")
        internal fun withRemovals(
            items: List<ItemInfo>,
            block: (TransactionContext) -> Unit,
        ): (TransactionContext) -> Unit = PlacementWrite({ emptyMap() }, items, block = block)

        // Selection moves are already in model coordinates and can span both panels.
        internal fun withPlacements(
            items: List<ItemInfo>,
            block: (TransactionContext) -> Unit,
        ): (TransactionContext) -> Unit {
            val submitted = items.associateWith { placement(it) }
            return PlacementWrite({ submitted }, block = block)
        }

        private fun placement(item: ItemInfo, container: Int = item.container) =
            ContentValues().apply {
                put(Favorites.CONTAINER, container)
                put(Favorites.SCREEN, item.screenId)
                put(Favorites.CELLX, item.cellX)
                put(Favorites.CELLY, item.cellY)
                put(Favorites.SPANX, item.spanX)
                put(Favorites.SPANY, item.spanY)
                put(Favorites.FREEX, item.freeX)
                put(Favorites.FREEY, item.freeY)
                put(Favorites.FREE_SCALE, item.freeScale)
                put(Favorites.FREE_ROTATION, item.freeRotation)
                put(Favorites.RANK, item.rank)
            }

        internal fun placesFit(
            controller: ModelDbController,
            anchors: Set<Int>,
            stale: Set<Int> = emptySet(),
            added: Collection<Int> = emptyList(),
            changed: Set<Int> = emptySet(),
            failed: Set<Int> = emptySet(),
            moved: (Int, Cells) -> Unit = { _, _ -> },
        ): Boolean {
            if (anchors.isEmpty() && stale.isEmpty() && failed.isEmpty()) return true
            val grid = controller.writerGrid()
            val free = WorkspaceFreeMode.isFreeDb(controller.openStoreName)
            // Check the final destinations together. Another item may have vacated the cells.
            val desktop = "${Favorites.CONTAINER} = ${Favorites.CONTAINER_DESKTOP}"
            val columns =
                arrayOf(
                    Favorites._ID, Favorites.SCREEN, Favorites.CELLX, Favorites.CELLY,
                    Favorites.SPANX, Favorites.SPANY,
                )
            val items = mutableMapOf<Int, Cells>()
            controller.writerTable().query(columns, desktop) {
                while (moveToNext()) {
                    items[getInt(0)] = Cells(getInt(1), getInt(2), getInt(3), getInt(4), getInt(5))
                }
            }
            if (!free && failed.isNotEmpty()) {
                for (id in failed) {
                    val old = items[id] ?: continue
                    if (changed.any { items[it]?.overlaps(old) == true }) return false
                }
            }
            if (!free && anchors.isNotEmpty() && added.isNotEmpty()) {
                for (addedId in added) {
                    val cells = items[addedId] ?: continue
                    if (anchors.none { it != addedId && items[it]?.overlaps(cells) == true }) {
                        continue
                    }
                    val next = vacantPlace(controller, cells, grid, items.values)
                    val values = ContentValues().apply {
                        put(Favorites.SCREEN, next.page)
                        put(Favorites.CELLX, next.x)
                        put(Favorites.CELLY, next.y)
                    }
                    check(controller.writerTable().update(values, itemIdMatch(addedId)) == 1)
                    items[addedId] = next
                    moved(addedId, next)
                }
            }
            // Existing collisions elsewhere must not discard an unrelated install or move.
            for (id in anchors + stale) {
                if (id !in stale && id !in changed) {
                    val anchor = items[id] ?: continue
                    if (!free && changed.any { items[it]?.overlaps(anchor) == true }) return false
                    continue
                }
                val cells = items[id] ?: continue
                val place = with(cells) { GridFit.Item(id, page, x, y, spanX, spanY) }
                if (place.page < 0 || !place.fits(grid, free)) return false
                if (
                    !free && items.any { (other, occupied) ->
                        other != id && cells.overlaps(occupied)
                    }
                ) return false
            }
            return true
        }

        private fun vacantPlace(
            controller: ModelDbController,
            old: Cells,
            grid: GridFit.Grid,
            occupied: Collection<Cells>,
        ): Cells {
            check(old.spanX in 1..grid.columns && old.spanY in 1..grid.rows)
            for (page in setOf(old.page) + occupied.map { it.page }.sorted()) {
                val top = if (page == 0 && grid.pinnedFirstRow) 1 else 0
                for (y in top..grid.rows - old.spanY) {
                    for (x in 0..grid.columns - old.spanX) {
                        val candidate = old.copy(page = page, x = x, y = y)
                        if (occupied.none(candidate::overlaps)) return candidate
                    }
                }
            }
            val page = controller.writerNewPage(occupied.maxOf { it.page })
            return old.copy(page = page, x = 0, y = 0)
        }

        internal fun restoreWidget(item: LauncherAppWidgetInfo, row: ContentValues) {
            // A hidden member can have NULL placement. Only its link and order matter then.
            val parent = row.getAsInteger(Favorites.CONTAINER)
            if (parent > 0 && widgetPlacement.any { !row.containsKey(it) }) {
                item.container = parent
            } else item.readFromValues(row)
            item.options = row.getAsInteger(Favorites.OPTIONS)
        }

        internal fun widgetRow(controller: ModelDbController, id: Int): ContentValues? {
            val columns =
                widgetPlacement +
                    arrayOf(Favorites.CONTAINER, Favorites.ITEM_TYPE, Favorites.OPTIONS)
            return controller.writerTable().query(columns, itemIdMatch(id)) {
                if (!moveToFirst()) return@query null
                val row = ContentValues()
                for ((index, column) in columns.withIndex()) {
                    if (isNull(index)) continue
                    when (column) {
                        Favorites.FREE_SCALE,
                        Favorites.FREE_ROTATION -> row.put(column, getFloat(index))
                        else -> row.put(column, getInt(index))
                    }
                }
                row
            }
        }

        internal val widgetPlacement =
            arrayOf(
                Favorites.SCREEN,
                Favorites.CELLX,
                Favorites.CELLY,
                Favorites.SPANX,
                Favorites.SPANY,
                Favorites.FREEX,
                Favorites.FREEY,
                Favorites.FREE_SCALE,
                Favorites.FREE_ROTATION,
                Favorites.RANK,
            )
    }
}
