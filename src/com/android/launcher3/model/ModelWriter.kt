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
import com.android.launcher3.widget.StackSize
import com.android.launcher3.widget.WidgetManagerHelper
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
            promoted.removeAll(deleted.keys)
            promoted.addAll(promotions.values)
            synchronized(data) {
                survivors.forEach { (item, row) -> ModelWriter.restoreWidget(item, row) }
                for ((old, next) in promotions) {
                    val anchor = data.itemsIdMap[old] as? LauncherAppWidgetInfo ?: continue
                    anchor.placementSuccessor = data.itemsIdMap[next] as? LauncherAppWidgetInfo
                }
                data.removeItems(context, deleted.values.toList(), source)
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
        private var pendingDeletes: MutableMap<Int, ItemInfo>? = null
        private var promotions: Map<Int, Int> = emptyMap()
        private var publishRemoval: (() -> Unit)? = null
        private var wrote = false
        private var placed = false
        private val widgetReleases = mutableMapOf<Int, LauncherWidgetHolder>()

        override fun addItemToDatabase(item: ItemInfo) {
            this.addItemsToDatabase(listOf(item))
        }

        override fun addItemsToDatabase(items: List<ItemInfo>) {
            items.forEach {
                if (it.id == ItemInfo.NO_ID) {
                    it.id = model.modelDbController.generateNewItemId()
                }
            }
            outChangeLog.itemsAdded.addAll(items)
            val stackTrace = Throwable().stackTrace
            for (item in items) {
                val writer = ContentWriter(context)
                item.onAddToDatabase(writer)
                writer.put(Favorites._ID, item.id)
                check(model.modelDbController.insert(writer.getValues(context)) >= 0) {
                    "Failed to insert item ${item.id}"
                }
                wrote = true
                if (item.container == Favorites.CONTAINER_DESKTOP) placed = true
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
            if (
                target.spanX != item.spanX || target.spanY != item.spanY ||
                    item.container != Favorites.CONTAINER_DESKTOP
            ) throw RejectedPlacement()
            target.screenId = item.screenId
            target.cellX = item.cellX
            target.cellY = item.cellY
            target.freeX = item.freeX
            target.freeY = item.freeY
            target.freeScale = item.freeScale
            target.freeRotation = item.freeRotation
            target.rank = item.rank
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
            val contentValues =
                movable.map { item ->
                    ContentValues().apply {
                        put(Favorites.CONTAINER, item.container)
                        put(Favorites.CELLX, item.cellX)
                        put(Favorites.CELLY, item.cellY)
                        put(Favorites.SPANX, item.spanX)
                        put(Favorites.SPANY, item.spanY)
                        put(Favorites.FREEX, item.freeX)
                        put(Favorites.FREEY, item.freeY)
                        if (item.id in model.writeReloads.promoted) {
                            put(Favorites.FREE_SCALE, item.freeScale)
                            put(Favorites.FREE_ROTATION, item.freeRotation)
                        }
                        put(Favorites.RANK, item.rank)
                        put(Favorites.SCREEN, item.screenId)
                    }
                }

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
            if (table.update(values, where) > 0) {
                wrote = true
                if (item.container == Favorites.CONTAINER_DESKTOP) placed = true
            }
        }

        private fun checkAnchorPlaces() {
            // A live reorder writes displaced items before the drop vacates its old cells.
            // Only a suspended edit can predate a promotion on an occupied workspace.
            val previous = if (queued) model.writeReloads.promoted else emptySet()
            val protect = placed && (previous.isNotEmpty() || promotions.isNotEmpty())
            if (!protect && staleAnchors == null) return
            val anchors = if (protect) previous + promotions.values else emptySet()
            val additions = outChangeLog.itemsAdded.associateBy { it.id }
            val fits =
                placesFit(
                    model.modelDbController, anchors, staleAnchors.orEmpty(), additions.keys,
                    outChangeLog.itemsModified.mapTo(mutableSetOf()) { it.id },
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
            Log.d(
                TAG,
                "removing items from db ${items.map { it.targetPackage ?: "" }}. Reason: [${reason ?: "unknown"}]",
            )
            outChangeLog.itemsRemoved.addAll(items)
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
            providers: WidgetManagerHelper = WidgetManagerHelper(context),
        ) {
            outChangeLog.itemsModified.add(item)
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
                    }
                }
                val where = itemIdMatch(row.id) +
                    " AND ${Favorites.CONTAINER} = ${Favorites.CONTAINER_DESKTOP}"
                if (table.update(values, where) != 1) throw RejectedPlacement()
                cells.copy(page = pos.screenId, x = pos.cellX, y = pos.cellY)
            }
            val ids = places.keys.map { it.id }.toSet()
            if (!placesFit(controller, ids, changed = ids)) throw RejectedPlacement()
            wrote = true
            outChangeLog.itemsModified.addAll(moved.keys)
            publishResize = {
                synchronized(bgDataModel) {
                    for ((row, cells) in places) {
                        row.screenId = cells.page
                        row.cellX = cells.x
                        row.cellY = cells.y
                        row.spanX = cells.spanX
                        row.spanY = cells.spanY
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

        internal fun committed() {
            publishResize?.invoke()
            val reloads = model.writeReloads
            if (cleared) reloads.promoted.clear()
            if (reloads.promoted.isNotEmpty()) {
                outChangeLog.itemsRemoved.forEach { reloads.promoted.remove(it.id) }
            }
            publishRemoval?.invoke()
            if (wrote || cleared) reloads.writeSucceeded()
        }

        private fun deleteIds(ids: Collection<Int>) {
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

        override fun deleteCollectionAndContentsFromDatabase(info: CollectionInfo) {
            outChangeLog.itemsRemoved.add(info)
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

    override fun <T> scheduleTransaction(
        onComplete: ((success: Boolean, result: T?) -> Unit)?,
        block: (TransactionContext) -> T,
    ) {
        if (isSuspended) {
            transactionQueue.add(
                object : QueuedTransaction {
                    override fun execute() {
                        runWrite(true, onComplete, block, queued = true)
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
    ) {
        modelExecutor.execute {
            var failure: Exception? = null
            var result: T? = null
            val outChangeLog = ChangeLog()
            var writer: TransactionContextImpl? = null
            var started = false
            var committing: SQLiteDatabase? = null
            try {
                val transaction =
                    if (
                        transactional || bgDataModel.itemsIdMap.widgetStacks.isNotEmpty()
                    ) {
                        model.modelDbController.newTransaction()
                    } else null
                transaction.use { t ->
                    val context = createTransactionContext(outChangeLog)
                    writer = context as? TransactionContextImpl
                    writer?.batchDeletes = t != null
                    writer?.queued = queued
                    started = true
                    result = block(context)
                    writer?.finishWrites()
                    t?.commit()
                    committing = t?.db
                }
            } catch (e: Exception) {
                failure = e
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
                writer?.reloadReason?.let { model.writeReloads.request(it) }
            } else if (failure is RejectedPlacement) {
                // A rejected drop will not be repeated by the loader.
                model.writeReloads.request("Rejected widget placement")
            } else if (
                // Moves and resizes can already be visible before the transaction starts.
                !started ||
                    writer?.cleared == true ||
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

    override fun suspendWrites() {
        if (!isSuspended) model.writeReloads.suspend()
        isSuspended = true
    }

    override fun resumeWrites(
        pendingTransaction: Consumer<TransactionContext>?,
        discardPending: Boolean,
    ) {
        val wasSuspended = isSuspended
        isSuspended = false

        if (pendingTransaction != null) {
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
        if (isMember(item)) return
        val modelPos = cellPosMapper.mapPresenterToModel(cellX, cellY, screenId, container)
        item.container = container
        item.cellX = modelPos.cellX
        item.cellY = modelPos.cellY
        item.screenId = modelPos.screenId
        if (container != Favorites.CONTAINER_DESKTOP && HomeIconSpan.supports(item)) {
            HomeIconSpan.setSpan(item, 1)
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
        updateItemModel(item, container, screenId, cellX, cellY)
        if (item.id == ItemInfo.NO_ID) {
            item.id = model.modelDbController.generateNewItemId()
            execute { it.addItemToDatabase(item) }
        } else {
            execute { it.moveItemInDatabase(item, container, screenId, cellX, cellY) }
        }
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
        updateItemModel(item, container, screenId, cellX, cellY)
        execute { it.moveItemInDatabase(item, container, screenId, cellX, cellY) }
    }

    /**
     * Move items in the DB to a new <container></container>, screen, cellX, cellY>. We assume that
     * the cellX, cellY have already been updated on the ItemInfos.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun moveItemsInDatabase(items: List<ItemInfo>, container: Int, screen: Int) {
        items.forEach { updateItemModel(it, container, screen, it.cellX, it.cellY) }
        execute { it.moveItemsInDatabase(items, container, screen) }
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
        updateItemModel(item, container, screenId, cellX, cellY)
        if (!isMember(item)) {
            item.spanX = spanX
            item.spanY = spanY
        }
        execute { it.modifyItemInDatabase(item, container, screenId, cellX, cellY, spanX, spanY) }
    }

    /**
     * Update an item to the database in a specified container.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun updateItemInDatabase(item: ItemInfo) {
        if (item is LauncherAppWidgetInfo && isMember(item)) {
            // A package deletion can refresh this same object before the queued edit runs.
            val options = item.options and WidgetStackRows.POSITION_MASK.inv()
            execute {
                item.options = options or (item.options and WidgetStackRows.POSITION_MASK)
                it.updateItemInDatabase(item)
            }
        } else {
            execute { it.updateItemInDatabase(item) }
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
        updateItemModel(item, container, screenId, cellX, cellY)
        if (item.id == ItemInfo.NO_ID) {
            item.id = model.modelDbController.generateNewItemId()
        }
        execute { it.addItemToDatabase(item) }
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
        execute { it.addItemsToDatabase(items) }
    }

    /**
     * Removes the specified item from the database
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteItemFromDatabase(item: ItemInfo, reason: String?) {
        execute { it.deleteItemFromDatabase(item, reason) }
    }

    /**
     * Removes all the items from the database matching {@param matcher}.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteItemsFromDatabase(matcher: Predicate<ItemInfo?>, reason: String?) {
        execute { it.deleteItemsFromDatabase(matcher, reason) }
    }

    /**
     * Removes the specified items from the database
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteItemsFromDatabase(items: List<ItemInfo>, reason: String?) {
        execute { it.deleteItemsFromDatabase(items, reason) }
    }

    /**
     * Remove the specified folder and all its contents from the database.
     *
     * TODO(b/457449059): Remove this method.
     */
    override fun deleteCollectionAndContentsFromDatabase(info: CollectionInfo) {
        scheduleTransaction { it.deleteCollectionAndContentsFromDatabase(info) }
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
        execute { it.deleteWidgetInfo(info, holder, reason) }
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

        internal fun placesFit(
            controller: ModelDbController,
            anchors: Set<Int>,
            stale: Set<Int> = emptySet(),
            added: Collection<Int> = emptyList(),
            changed: Set<Int> = emptySet(),
            moved: (Int, Cells) -> Unit = { _, _ -> },
        ): Boolean {
            if (anchors.isEmpty() && stale.isEmpty()) return true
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
            if (!free && anchors.isNotEmpty()) {
                for (addedId in added) {
                    val cells = items[addedId] ?: continue
                    if (anchors.none { id -> items[id]?.overlaps(cells) == true }) continue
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
            item.readFromValues(row)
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
