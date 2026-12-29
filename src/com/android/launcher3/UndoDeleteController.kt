/*
 * Copyright (C) 2026 The Android Open Source Project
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
package com.android.launcher3

import com.android.launcher3.dagger.ActivityContextSingleton
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.ModelWriter
import com.android.launcher3.model.StackWidget
import com.android.launcher3.model.TransactionContext
import com.android.launcher3.model.data.CollectionInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.LauncherWidgetHolder
import java.util.function.Consumer
import javax.inject.Inject

/**
 * Controller class to manage "Undo" delete operations.
 *
 * buffers delete operations locally until they are either committed (executed against the database)
 * or aborted (reverting the UI state).
 */
@ActivityContextSingleton
class UndoDeleteController
@Inject
constructor(
    private val activityContext: ActivityContext,
    private val modelReloader: ModelReloader,
) {
    private val removed = mutableListOf<ItemInfo>()
    private val pendingDeletes = mutableListOf<Consumer<TransactionContext>>()
    private val pendingCommits = mutableListOf<Runnable>()

    // The number of the waiting batch. Writing, dropping or replacing the batch ends it.
    private var batch = 0

    // An animation from before an undo must not submit a fresh write after it.
    @get:JvmName("getUndoGeneration")
    internal var undoGeneration = 0
        private set

    // Taskbar returns a new writer on every lookup. Resume the one we actually suspended.
    private var waitingWriter: IModelWriter? = null
    internal var singleSurvivor: LauncherAppWidgetInfo? = null
    private var pendingMember: StackWidget? = null

    internal fun hiddenMember(
        rows: List<LauncherAppWidgetInfo>,
        store: String,
    ): LauncherAppWidgetInfo? {
        val widget = pendingMember ?: return null
        if (widget.store != store) return null
        return rows.firstOrNull {
            it.id == widget.id &&
                it.appWidgetId == widget.widgetId &&
                it.providerName == widget.provider
        }
    }

    internal fun showSurvivor(row: LauncherAppWidgetInfo, anchor: LauncherAppWidgetInfo) {
        if (singleSurvivor === row) return
        singleSurvivor = row
        (waitingWriter as? ModelWriter)?.resizeGuard()?.trackSurvivor(row, anchor)
    }

    private var restoreMember: Runnable? = null
    private var destroyed = false

    init {
        activityContext.closeOnDestroy {
            destroyed = true
            if (hasPending()) commit()
        }
    }

    /** Called when a waiting batch was written or dropped, also right before the next one. */
    var onEnded: Runnable? = null

    /**
     * Prepares for a new delete operation by clearing any previously pending ones. This corresponds
     * to the start of a user interaction that might be undone.
     */
    fun prepareToUndoDelete() {
        batch++
        pendingDeletes.clear()
        removed.clear()
        pendingCommits.clear()
        pendingMember = null
        singleSurvivor = null
        restoreMember = null
        if (!destroyed && waitingWriter == null) {
            waitingWriter = activityContext.modelWriter.also { it.suspendWrites() }
        }
    }

    /**
     * Writes a waiting batch, then does what [prepareToUndoDelete] does. The returned token names
     * the new batch for [commit] and [abort].
     */
    fun begin(): Int {
        commit()
        prepareToUndoDelete()
        return batch
    }

    /** Whether a deletion can be waiting to be written. */
    fun hasPending() =
        waitingWriter != null || pendingDeletes.isNotEmpty() || pendingCommits.isNotEmpty()

    /** Whether the batch that [begin] returned [token] for is still waiting. */
    fun isCurrent(token: Int) = token == batch

    /** Like [commit], but does nothing for an old [token]. */
    fun commit(token: Int) {
        if (isCurrent(token)) commit()
    }

    /** Like [abort], but does nothing for an old [token]. */
    fun abort(token: Int) {
        if (isCurrent(token)) abort()
    }

    /** Runs [action] when the batch is written, for a deletion that needs its own transaction. */
    fun onCommit(action: Runnable) {
        pendingCommits.add(action)
    }

    /** Enqueues a raw transaction operation to be executed upon commit. */
    fun enqueueTransaction(op: Consumer<TransactionContext>) {
        pendingDeletes.add(op)
    }

    /**
     * Schedules the buffered transactions to be executed in the ModelWriter. Use this when the
     * "Undo" window has expired or the user explicitly dismissed it.
     */
    fun commit() {
        val wasPending = hasPending()
        batch++
        val writer = waitingWriter ?: activityContext.modelWriter
        waitingWriter = null
        pendingMember = null
        restoreMember = null
        val deletesToCommit = pendingDeletes.toList()
        val items = removed.toList()
        pendingDeletes.clear()
        removed.clear()
        val actions = pendingCommits.toList()
        pendingCommits.clear()

        writer.resumeWrites(
            if (deletesToCommit.isEmpty()) {
                null
            } else {
                ModelWriter.PendingRemovals(items) { context ->
                    deletesToCommit.forEach { it.accept(context) }
                }
            }
        )
        actions.forEach { it.run() }
        if (wasPending) onEnded?.run()
    }

    /**
     * Aborts the pending delete operations and forces a model reload to restore the UI to its state
     * before the optimistic deletions.
     */
    fun abort() {
        undoGeneration++
        (activityContext as? Launcher)?.modelCallbacks?.beforeUndo()
        val wasPending = hasPending()
        batch++
        val writer = waitingWriter ?: activityContext.modelWriter
        waitingWriter = null
        pendingDeletes.clear()
        removed.clear()
        pendingCommits.clear()
        restoreMember?.run()
        pendingMember = null
        singleSurvivor = null
        restoreMember = null
        writer.resumeWrites(null, discardPending = true)
        modelReloader.reloadIfActive()
        if (wasPending) onEnded?.run()
    }

    // Type-safe helper methods matching IModelWriter interfaces

    fun deleteItem(item: ItemInfo, reason: String?) {
        removed.add(item)
        enqueueTransaction { it.deleteItemFromDatabase(item, reason) }
    }

    fun deleteItems(items: List<ItemInfo>, reason: String?) {
        removed.addAll(items)
        enqueueTransaction { it.deleteItemsFromDatabase(items, reason) }
    }

    fun deleteCollection(info: CollectionInfo) {
        removed.addAll(info.getContents())
        removed.add(info)
        enqueueTransaction { it.deleteCollectionAndContentsFromDatabase(info) }
    }

    // Losing the last sibling can already have made the hidden row a plain widget.
    fun onWidgetIdRemoved(id: Int): Boolean {
        val widget = pendingMember ?: return false
        if (widget.widgetId != id) return false
        val writer = waitingWriter as? ModelWriter ?: return false
        writer.removeRetiredWidget(widget)
        return true
    }

    internal fun deleteMember(
        widget: StackWidget,
        holder: LauncherWidgetHolder,
        restore: Runnable,
    ) {
        removed.add(widget.row)
        pendingMember = widget
        restoreMember = restore
        enqueueTransaction {
            (it as ModelWriter.TransactionContextImpl).deleteStackWidget(
                widget,
                holder,
                "Widget stack removal",
            )
        }
    }

    fun deleteWidget(info: LauncherAppWidgetInfo, holder: LauncherWidgetHolder?, reason: String?) {
        removed.add(info)
        val widget = (waitingWriter as? ModelWriter)?.stackWidget(info)
        enqueueTransaction {
            if (widget != null && it is ModelWriter.TransactionContextImpl)
                it.deleteStackWidget(widget, holder, reason)
            else it.deleteWidgetInfo(info, holder, reason)
        }
    }

    private companion object {
        const val TAG = "UndoDeleteController"
    }
}
