/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import android.graphics.Rect
import android.os.Looper
import android.util.Log
import android.view.View
import androidx.annotation.VisibleForTesting
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.celllayout.CellPosMapper.TwoPanelCellPosMapper
import com.android.launcher3.homescreenfiles.isFileSystemItem
import com.android.launcher3.logging.StatsLogManager.LauncherEvent
import com.android.launcher3.model.HomePages
import com.android.launcher3.model.HomePages.MoveResult
import com.android.launcher3.model.ModelWriter
import com.android.launcher3.model.ResizeGuard
import com.android.launcher3.model.StackAddResult
import com.android.launcher3.model.StackEditResult
import com.android.launcher3.model.StackWidget
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.IntSet
import com.android.launcher3.views.Snackbar
import com.android.launcher3.widget.Cells
import com.android.launcher3.widget.StackSheetState
import com.android.launcher3.widget.WidgetManagerHelper
import com.android.launcher3.widget.WidgetStackAddController
import com.android.launcher3.widget.WidgetStackView
import java.util.concurrent.Executor

internal fun Launcher.stackEditBusy(): Boolean {
    val frames =
        AbstractFloatingView.TYPE_WIDGET_RESIZE_FRAME or
            AbstractFloatingView.TYPE_FREE_ICON_TRANSFORM
    return model.stackEditPending ||
        dragController?.isDragging == true ||
        isInState(LauncherState.EDIT_MODE) ||
        workspace.dragInfo != null ||
        AbstractFloatingView.getAnyView<AbstractFloatingView>(this, frames) != null ||
        (0 until workspace.childCount).any {
            (workspace.getChildAt(it) as? CellLayout)?.isDropPending == true
        } ||
        model.writeReloads.resizes?.hasPendingResize() == true
}

/** The launcher that replaced this one, which can still be there for a moment, or this one. */
private fun Launcher.current(): Launcher? =
    listOf(Launcher.ACTIVITY_TRACKER.getCreatedContext<Launcher>(), this).firstOrNull {
        it != null && !it.isDestroyed && it.model === model
    }

/** Ends an edit of a stack, also if it began before the launcher was recreated. */
internal fun Launcher.releaseStackEdit() {
    model.stackEditPending = false
    current()?.widgetStackRestore?.onEditEnded()
}

/** Tells how an addition at [place] ended, also if it began before the launcher was recreated. */
internal fun Launcher.endStackAddition(place: StackSheetState, result: StackAddResult) {
    current()?.widgetStackRestore?.onAdditionEnded(place, result)
}

/** Edits of whole home pages. */
class HomePageActions
@VisibleForTesting
constructor(
    private val launcher: Launcher,
    private val modelExecutor: Executor,
    private val mainExecutor: Executor,
    // Not read before it is used: the launcher has no context yet when this is made.
    private val prefs: () -> LauncherPrefs = { LauncherPrefs.get(launcher) },
    private val showUndo: (onDismissed: Runnable, onUndo: Runnable) -> Unit,
) {
    constructor(
        launcher: Launcher
    ) : this(
        launcher,
        MODEL_EXECUTOR,
        MAIN_EXECUTOR,
        showUndo = { onDismissed, onUndo ->
            Snackbar.show(launcher, R.string.page_removed, R.string.undo, onDismissed, onUndo)
        },
    )

    // The page operations that still run, on the main thread. A move and the others exclude each
    // other.
    private var isMoving = false
    private var removals = 0

    private val workspace
        get() = launcher.workspace

    val stackAdd =
        WidgetStackAddController(
            launcher,
            modelExecutor,
            mainExecutor,
            prefs,
            { !isMoving && removals == 0 && launcher.isStarted && canEdit() },
        )

    fun canEdit(): Boolean =
        Utilities.isWorkspaceEditAllowed(launcher) &&
            !launcher.isWorkspaceLocked &&
            launcher.model.isModelLoaded() &&
            !workspace.isPageInTransition &&
            !launcher.dragController.isDragging

    @VisibleForTesting
    internal var showMemberUndo: (Runnable, Runnable) -> Unit = { dismiss, undo ->
        Snackbar.show(launcher, R.string.item_removed, R.string.undo, dismiss, undo)
    }

    private fun currentStack(view: WidgetStackView): List<LauncherAppWidgetInfo>? {
        if (isMoving || removals != 0 || !canEdit() || !launcher.isStarted) return null
        val rows = view.members
        if (rows.size < 2 || workspace.getViewByItemId(rows.first().id) !== view) return null
        return rows.takeIf { launcher.model.stackRows(rows.first().id) == it }
    }

    /** DONE means that the member is hidden and the user can still undo the removal. */
    fun removeStackMember(view: WidgetStackView, rowId: Int, done: (StackEditResult) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainExecutor.execute { removeStackMember(view, rowId, done) }
            return
        }
        if (launcher.isDestroyed) return
        if (view.members.none { it.id == rowId }) {
            done(StackEditResult.REFUSED)
            return
        }
        val undo = launcher.undoDeleteController
        if (undo.hasPending()) {
            // Wait for the previous promotion and its UI notification before taking the snapshot.
            undo.commit()
            modelExecutor.execute {
                mainExecutor.execute {
                    if (!launcher.isDestroyed) {
                        if (undo.hasPending()) done(StackEditResult.REFUSED)
                        else startMemberRemoval(view, rowId, done)
                    }
                }
            }
        } else startMemberRemoval(view, rowId, done)
    }

    private fun startMemberRemoval(
        view: WidgetStackView,
        rowId: Int,
        done: (StackEditResult) -> Unit,
    ) {
        val rows = currentStack(view)
        val row = rows?.singleOrNull { it.id == rowId }
        val holder = launcher.appWidgetHolder
        if (rows == null || row == null || holder == null || launcher.modelWriter !is ModelWriter) {
            done(StackEditResult.REFUSED)
            return
        }
        val model = launcher.model
        val pages = model.widgetStackPages
        val shown = view.shownIndex
        val undo = launcher.undoDeleteController
        val token = undo.begin()
        val widget = StackWidget(row, model.modelDbController.openStoreName)
        undo.deleteMember(widget, holder) {
            view.hidden = null
            if (widget.store == model.modelDbController.openStoreName) pages.remember(rows, shown)
        }
        view.hidden = row
        if (rows.size == 2) {
            val survivor = rows.single { it !== row }
            undo.showSurvivor(survivor, rows.first())
            val plain = view.asPlainWidget(survivor)
            if (plain == null) workspace.removeWorkspaceItem(view)
            else workspace.replaceStack(view, plain)
        } else view.rebind(rows, emptyList())
        showMemberUndo({ undo.commit(token) }) {
            if (undo.isCurrent(token)) {
                launcher.setPagesToBindSynchronously(workspace.currentPageScreenIds)
                undo.abort(token)
                launcher.statsLogManager.logger().log(LauncherEvent.LAUNCHER_UNDO)
            }
        }
        done(StackEditResult.DONE)
    }

    fun reorderStack(view: WidgetStackView, order: List<Int>, done: (StackEditResult) -> Unit) {
        editStack(view, order.toList(), null, null, done)
    }

    fun takeOutStackMember(view: WidgetStackView, rowId: Int, done: (StackEditResult) -> Unit) {
        editStack(view, null, rowId, null, done)
    }

    @VisibleForTesting
    internal fun editStack(
        view: WidgetStackView,
        order: List<Int>?,
        takeOut: Int?,
        providers: WidgetManagerHelper?,
        done: (StackEditResult) -> Unit,
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainExecutor.execute { editStack(view, order, takeOut, providers, done) }
            return
        }
        if (launcher.isDestroyed) return
        val rows = currentStack(view)
        if (
            rows == null || launcher.undoDeleteController.hasPending() || launcher.stackEditBusy()
        ) {
            done(StackEditResult.REFUSED)
            return
        }
        val model = launcher.model
        val store = model.modelDbController.openStoreName
        val requested = order ?: rows.map { it.id }.filterNot { it == takeOut }
        val widgets = rows.map { StackWidget(it, store) }
        val shown = if (takeOut == null) IntSet() else pagesAt(workspace.currentPage)
        if (
            takeOut != null &&
                (shown.isEmpty || shown.any { workspace.getScreenWithId(it) == null })
        ) {
            done(StackEditResult.NO_ROOM)
            return
        }
        val pages = storedScreens(shown).toSet()
        val occupied = occupiedCells(shown, WorkspaceFreeMode.isFreeDb(store))
        val writer = launcher.modelWriter
        val guard = (writer as? ModelWriter)?.resizeGuard() ?: ResizeGuard()
        val position = guard.capture(listOf(rows.first())).getValue(rows.first())
        if (takeOut != null) view.takingOut = takeOut
        model.stackEditPending = true
        var isRunning = true
        fun finish(status: StackEditResult) {
            if (!isRunning) return
            isRunning = false
            try {
                if (status != StackEditResult.DONE && view.takingOut == takeOut)
                    view.takingOut = null
                if (status == StackEditResult.DONE && takeOut != null)
                    bindTakenOut(view, rows, takeOut)
                if (!launcher.isDestroyed) done(status)
            } finally {
                launcher.releaseStackEdit()
            }
        }
        try {
            writer.scheduleTransaction<StackEditResult>({ success, result ->
                mainExecutor.execute {
                    finish(if (success && result != null) result else StackEditResult.REFUSED)
                }
            }) {
                (it as? ModelWriter.TransactionContextImpl)?.editStack(
                    widgets,
                    requested,
                    takeOut,
                    pages,
                    occupied,
                    guard,
                    position,
                    providers,
                ) ?: StackEditResult.REFUSED
            }
        } catch (e: RuntimeException) {
            if (!isRunning) throw e
            Log.e(TAG, "Unable to start a stack edit", e)
            finish(StackEditResult.REFUSED)
        }
    }

    private fun bindTakenOut(view: WidgetStackView, rows: List<LauncherAppWidgetInfo>, id: Int) {
        val home = launcher.current() ?: return
        val detached = home.model.stackRows(id)?.singleOrNull() ?: return
        if (rows.none { it === detached }) return
        if (home.isWorkspaceLoading) {
            home.modelCallbacks.pendingTakeOut = detached
            return
        }
        // A repository notification can still be waiting behind this callback.
        if (home === launcher && view.parent != null && detached in view.storedMembers)
            home.modelCallbacks.refreshStack(view, rows, false)
        if (home.workspace.getViewByItemId(id) == null)
            home.modelCallbacks.bindItems(listOf(detached), false)
    }

    // Check the visible cells as well as stored rows. Free placement can cover other cells.
    private fun occupiedCells(shown: IntSet, free: Boolean): List<Cells> = buildList {
        for (screen in shown) {
            val layout = workspace.getScreenWithId(screen) ?: continue
            val children = layout.shortcutsAndWidgets
            val bounds =
                if (free)
                    List(children.childCount) { index ->
                        Rect().also { children.getChildAt(index).getHitRect(it) }
                    }
                else emptyList()
            val cell = Rect()
            for (y in 0 until layout.countY) {
                for (x in 0 until layout.countX) {
                    if (layout.isRegionVacant(x, y, 1, 1)) {
                        if (!free) continue
                        layout.cellToRect(x, y, 1, 1, cell)
                        cell.offset(-children.left, -children.top)
                        if (bounds.none { Rect.intersects(it, cell) }) continue
                    }
                    val pos =
                        launcher.cellPosMapper.mapPresenterToModel(
                            x,
                            y,
                            screen,
                            Favorites.CONTAINER_DESKTOP,
                        )
                    add(Cells(pos.screenId, pos.cellX, pos.cellY, 1, 1))
                }
            }
        }
    }

    private fun openPages() = homePages(launcher.model.modelDbController.openStoreName)

    internal fun mainScreenId(): Int = openPages().main()

    fun mainPageIndex(): Int {
        val main = mainScreenId()
        if (main < 0) return 0
        val id = if (launcher.cellPosMapper is TwoPanelCellPosMapper) main - main % 2 else main
        val index = workspace.getPageIndexForScreenId(id)
        return if (index < 0) 0 else workspace.getLeftmostVisiblePageForIndex(index)
    }

    fun setMain(pageIndex: Int) {
        if (isMoving || !canEdit() || pageIndex !in 0 until workspace.pageCount) return
        val left = workspace.getLeftmostVisiblePageForIndex(pageIndex)
        val id = workspace.getScreenIdForPageIndex(left)
        // Without a mark the first page is the main one. The stored first page can still have
        // another place on the screen.
        val isFirst = left == 0 && !workspace.isPageSortPending
        if (id >= 0) openPages().setMain(if (isFirst) -1 else id)
    }

    fun add() {
        if (isMoving || !canEdit() || !workspace.hasExtraEmptyScreens()) return
        val pageCount = workspace.pageCount / workspace.panelCount - 1
        if (pageCount >= MAX_PAGES) return

        val pages = openPages()
        val ids = workspace.commitExtraEmptyScreens()
        if (ids.isEmpty) return
        pages.keep(storedScreens(ids))
        workspace.addExtraEmptyScreens()
        // The new pages have no scroll position before the next layout.
        workspace.runOnPageScrollsInitialized {
            val index = workspace.getPageIndexForScreenId(ids.first())
            if (index >= 0) workspace.snapToPage(index)
        }
    }

    fun canMove(pageIndex: Int): Boolean {
        if (!canEdit() || isMoving || removals > 0 || workspace.isPageSortPending) return false
        if (launcher.undoDeleteController.hasPending()) return false
        val pages = realPages()
        // Two panels are one page.
        return pageIndex in pages && pages.size > workspace.panelCount
    }

    /**
     * Moves the page at [pageIndex] to the place of the page at [toIndex]. Only the stored order
     * changes, and the main page mark with it; no row is written. [onDone] is called on the main
     * thread, unless the launcher is destroyed meanwhile.
     */
    fun move(pageIndex: Int, toIndex: Int, onDone: (MoveResult) -> Unit) {
        val real = realPages()
        if (!canMove(pageIndex) || toIndex !in real) {
            onDone(MoveResult.REFUSED)
            return
        }
        val from = real.indexOf(pageIndex) / workspace.panelCount
        val to = real.indexOf(toIndex) / workspace.panelCount
        if (from == to) {
            onDone(MoveResult.UNCHANGED)
            return
        }
        val shown =
            real.flatMap { storedScreens(IntSet.wrap(workspace.getScreenIdForPageIndex(it))) }
        val moved = storedScreens(pagesAt(pageIndex)).toSet()
        val pairs = launcher.deviceProfile.deviceProperties.isTwoPanels
        val db = launcher.model.modelDbController.openStoreName
        val loadId = launcher.model.lastLoadId
        isMoving = true
        modelExecutor.execute {
            val result =
                try {
                    if (
                        launcher.model.lastLoadId != loadId ||
                            launcher.model.modelDbController.openStoreName != db
                    ) {
                        MoveResult.REFUSED
                    } else {
                        val withRows =
                            queryIds(
                                "${Favorites.CONTAINER} = ${Favorites.CONTAINER_DESKTOP}",
                                Favorites.SCREEN,
                            )
                        homePages(db).move(shown, moved, to, IntSet.wrap(withRows), pairs, db)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Page not moved", e)
                    MoveResult.FAILED
                }
            mainExecutor.execute { finishMove(result, onDone) }
        }
    }

    private fun finishMove(result: MoveResult, onDone: (MoveResult) -> Unit) {
        isMoving = false
        if (launcher.isDestroyed) return
        // Pages added during a commit that failed can have been sorted by the lost order.
        if (result == MoveResult.STORED || result == MoveResult.FAILED) {
            workspace.sortPagesWhenPossible()
        }
        launcher.homeEditController.onPagesChanged()
        onDone(result)
    }

    /** The number of items on the page, or on both pages in two panels. */
    fun itemCount(pageIndex: Int): Int = viewsOn(pagesAt(pageIndex)).size

    /** Rows that are not shown are only known from the store, so [remove] checks for them. */
    fun canRemove(pageIndex: Int): Boolean {
        if (!canEdit()) return false
        val pages = pagesAt(pageIndex)
        if (pages.isEmpty || pages.contains(Workspace.FIRST_SCREEN_ID)) return false
        return viewsOn(pages).all {
            val item = it.tag as? ItemInfo
            // Removing only the row of a file would not remove the file.
            item != null && !item.isFileSystemItem()
        }
    }

    /**
     * Removes a page and what is on it, with undo when it has items. The store is read on the model
     * thread first, and a page with rows that are not shown is left alone.
     */
    fun remove(pageIndex: Int) {
        if (isMoving || !canRemove(pageIndex)) return
        val pages = pagesAt(pageIndex)
        val request =
            Request(
                pages,
                storedScreens(pages),
                launcher.model.lastLoadId,
                launcher.model.modelDbController.openStoreName,
            )
        // Write a waiting deletion first, so that the store matches what is shown.
        launcher.undoDeleteController.commit()
        AbstractFloatingView.closeOpenViews(launcher, true, AbstractFloatingView.TYPE_SNACKBAR)
        removals++
        modelExecutor.execute {
            val rows = rowsOn(request.stored)
            mainExecutor.execute {
                start(request, rows)
                endRemoval()
            }
        }
    }

    private fun endRemoval() {
        removals--
        if (!launcher.isDestroyed) launcher.homeEditController.onPagesChanged()
    }

    private fun start(request: Request, rows: Set<Int>) {
        if (
            launcher.isDestroyed ||
                !canEdit() ||
                launcher.model.lastLoadId != request.loadId ||
                launcher.model.modelDbController.openStoreName != request.db ||
                request.pages.all { workspace.getScreenWithId(it) == null }
        ) {
            return
        }
        val views = viewsOn(request.pages)
        val items = views.map { it.tag as? ItemInfo ?: return }
        val expanded = WorkspaceSelectionActions.withStackMembers(items, launcher.model) ?: return
        val batch = WorkspaceSelectionActions.removalBatch(expanded)
        val ids = batch.mapTo(HashSet()) { it.id }
        if (ids != rows) {
            Log.w(TAG, "Page not removed: shown items $ids, stored rows $rows")
            return
        }
        if (items.isEmpty()) {
            // At once, since the next new page can get the same id.
            homePages(request.db).forget(request.stored)
            workspace.removePage(request.pages)
            return
        }

        val marks = homePages(request.db).reserved()
        val removal =
            Removal(request, ids, batch, IntSet.wrap(request.stored.filter(marks::contains)))
        val undo = launcher.undoDeleteController
        val token = undo.begin()
        undo.onCommit { delete(removal) }
        views.forEach { launcher.removeItem(it, it.tag as ItemInfo, false) }
        workspace.removePage(request.pages)
        launcher.workspaceSelection.refresh()
        showUndo({ undo.commit(token) }, { undoRemoval(removal, token) })
    }

    private fun undoRemoval(removal: Removal, token: Int) {
        val undo = launcher.undoDeleteController
        if (!undo.isCurrent(token)) return
        launcher.setPagesToBindSynchronously(removal.request.pages)
        launcher.homeEditController.showAfterRebind(removal.request.pages.first())
        undo.abort(token)
        launcher.statsLogManager.logger().log(LauncherEvent.LAUNCHER_UNDO)
    }

    private fun delete(removal: Removal) {
        val request = removal.request
        removals++
        val delete =
            ModelWriter.withRemovals(removal.items) {
                check(launcher.model.lastLoadId == request.loadId) {
                    "The workspace was loaded again"
                }
                check(launcher.model.modelDbController.openStoreName == request.db) {
                    "Another store is open"
                }
                check(rowsOn(request.stored) == removal.ids) { "The page changed" }
                it.deleteItemsFromDatabase(removal.items, "Home page removal")
                check(
                    rowsOn(request.stored).isEmpty() && queryIds(matching(removal.ids)).isEmpty()
                ) {
                    "Rows are left"
                }
            }
        launcher.modelWriter.scheduleTransaction({ success, _ -> finish(removal, success) }, delete)
    }

    // On the model thread, after the transaction.
    private fun finish(removal: Removal, success: Boolean) {
        if (success) {
            // Only now: until the rows are gone, Undo and a dead process keep the page.
            // A new page can have the id of one that was not reserved by now.
            if (!removal.marked.isEmpty) homePages(removal.request.db).forget(removal.marked)
            releaseWidgets(removal)
        }
        mainExecutor.execute {
            // A bind without a load can have shown the items again.
            if (!success || removal.ids.any { workspace.getViewByItemId(it) != null }) {
                launcher.model.reloadIfActive("HomePageRemoval")
            }
            endRemoval()
        }
    }

    private fun releaseWidgets(removal: Removal) {
        val ids =
            removal.items
                .filterIsInstance<LauncherAppWidgetInfo>()
                .filter { !it.isCustomWidget && it.isWidgetIdAllocated }
                .map { it.appWidgetId }
        if (ids.isEmpty()) return
        val holder = launcher.appWidgetHolder
        if (holder == null) {
            Log.e(TAG, "No widget host to release $ids")
            return
        }
        val controller = launcher.model.modelDbController
        for (id in ids.distinct()) {
            try {
                controller.releaseWidgetId(id, holder)
            } catch (e: Exception) {
                Log.e(TAG, "Widget not released: $id", e)
            }
        }
    }

    /** The stored pages of one store, whichever is open. */
    private fun homePages(db: String) = HomePages(prefs()) { db }

    /** The indices of the pages, without the temporary empty ones, which have negative ids. */
    private fun realPages(): List<Int> =
        (0 until workspace.pageCount).filter { workspace.getScreenIdForPageIndex(it) >= 0 }

    private fun pagesAt(pageIndex: Int): IntSet {
        val id = workspace.getScreenIdForPageIndex(pageIndex)
        // Also the temporary empty pages, which have negative ids.
        if (id < 0) return IntSet()
        return if (workspace.panelCount > 1) {
            IntSet.wrap(id, workspace.getScreenPair(id))
        } else {
            IntSet.wrap(id)
        }
    }

    // A fold can show two stored screens on one page, the second one right of the first columns.
    private fun storedScreens(pages: IntSet): IntSet {
        val screens = IntSet()
        for (page in pages) {
            for (x in intArrayOf(0, Int.MAX_VALUE)) {
                screens.add(
                    launcher.cellPosMapper
                        .mapPresenterToModel(x, 0, page, Favorites.CONTAINER_DESKTOP)
                        .screenId
                )
            }
        }
        return screens
    }

    private fun viewsOn(pages: IntSet): List<View> =
        pages
            .flatMap { id ->
                val container = workspace.getScreenWithId(id)?.shortcutsAndWidgets
                if (container == null) {
                    emptyList<View>()
                } else {
                    (0 until container.childCount).map { container.getChildAt(it) }
                }
            }
            // At a Glance is pinned and has no row.
            .filter { it.id != R.id.search_container_workspace }

    /** The ids of the rows on [screens], with what is inside their folders and app pairs. */
    private fun rowsOn(screens: IntSet): Set<Int> {
        val found = HashSet<Int>()
        var selection =
            "${Favorites.CONTAINER} = ${Favorites.CONTAINER_DESKTOP} AND " +
                "${Favorites.SCREEN} IN (${screens.joinToString()})"
        while (true) {
            val next = queryIds(selection).filter(found::add)
            if (next.isEmpty()) return found
            selection = "${Favorites.CONTAINER} IN (${next.joinToString()})"
        }
    }

    private fun matching(ids: Set<Int>) = "${Favorites._ID} IN (${ids.joinToString()})"

    private fun queryIds(selection: String, column: String = Favorites._ID): List<Int> =
        launcher.model.modelDbController.query(arrayOf(column), selection, null, null).use { cursor
            ->
            buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
        }

    private class Request(val pages: IntSet, val stored: IntSet, val loadId: Int, val db: String)

    /** [marked] are the stored pages with a reserved id. */
    private class Removal(
        val request: Request,
        val ids: Set<Int>,
        val items: List<ItemInfo>,
        val marked: IntSet,
    )

    private companion object {
        const val MAX_PAGES = 20
        const val TAG = "HomePageActions"
    }
}
