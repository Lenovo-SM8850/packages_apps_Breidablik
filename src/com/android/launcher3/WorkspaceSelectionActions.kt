/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import android.graphics.Point
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.apppairs.AppPairIcon
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.folder.FolderGridOrganizer
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.homeedit.GroupDropPlanner
import com.android.launcher3.homeedit.HomeEditController.Mode
import com.android.launcher3.homeedit.SelectionDrag
import com.android.launcher3.homeedit.SelectionMark
import com.android.launcher3.logging.StatsLogManager.LauncherEvent
import com.android.launcher3.model.HomeIconSpan
import com.android.launcher3.model.ModelWriter
import com.android.launcher3.model.TransactionContext
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.CollectionInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.GridOccupancy
import com.android.launcher3.views.Snackbar
import com.android.launcher3.widget.LauncherWidgetHolder
import java.util.WeakHashMap

/** Activity-local edit mode. Only ids, in tap order, survive a bind or rotation. */
class WorkspaceSelectionActions
@JvmOverloads
constructor(
    private val launcher: Launcher,
    private val showPageFull: () -> Unit = {
        Toast.makeText(launcher, R.string.page_full, Toast.LENGTH_SHORT).show()
    },
) {
    private val workspace
        get() = launcher.workspace

    private val ids = linkedSetOf<Int>()
    val selectedIds
        get() = ids.toIntArray()

    val count
        get() = ids.size

    val showMove
        get() = !WorkspaceFreeMode.isEnabled(launcher)

    val canCreateFolder
        get() = canGroup(selectedViews().map { it.tag as ItemInfo })

    // The selection bar observes these properties and calls the four actions below.
    var onChanged: (() -> Unit)? = null
    var isActive = false
        private set

    // start() enters EDIT_MODE directly if the home editor is not open.
    val isSelecting
        get() = isActive && launcher.homeEditController.mode != Mode.PAGES

    /** Whether items show a check box. The first one that is checked starts the selecting mode. */
    private val canSelect
        get() = isSelecting || (isActive && Utilities.isWorkspaceEditAllowed(launcher))

    fun start() {
        if (launcher.homeEditController.isActive) {
            launcher.homeEditController.startSelecting()
        } else if (Utilities.isWorkspaceEditAllowed(launcher) && !launcher.isWorkspaceLocked) {
            launcher.stateManager.goToState(LauncherState.EDIT_MODE)
        }
    }

    fun close() {
        if (!isActive) return
        if (launcher.homeEditController.isActive) launcher.homeEditController.stopSelecting()
        else launcher.stateManager.goToState(LauncherState.NORMAL)
    }

    fun restore(saved: IntArray?) {
        saved?.forEach { ids.add(it) }
    }

    fun onStateChanged(active: Boolean) {
        if (isActive == active) return
        isActive = active
        if (active) {
            AbstractFloatingView.closeOpenViews(launcher, false, AbstractFloatingView.TYPE_SNACKBAR)
        } else {
            workspace.resumePageCompaction()
        }
        onModeChanged()
    }

    fun onModeChanged() {
        if (!isSelecting) ids.clear()
        workspace.mapOverItems { _, view ->
            bind(view)
            false
        }
        onChanged?.invoke()
    }

    private fun selectable(view: View): ItemInfo? {
        val item = view.tag as? ItemInfo ?: return null
        if (item.id < 0 || item.container !in containers) return null
        if (launcher.homeEditController.isActive && item.container != CONTAINER_DESKTOP) return null
        return when {
            view is BubbleTextView &&
                item is WorkspaceItemInfo &&
                FolderInfo.willAcceptItemType(item.itemType) -> item
            view is FolderIcon && item is FolderInfo -> item
            view is AppPairIcon && item is AppPairInfo -> item
            else -> null
        }
    }

    // Expose both states to TalkBack and suppress normal shortcut actions while selecting.
    class SelectionDelegate(val original: View.AccessibilityDelegate?) :
        View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.isCheckable = true
            info.isChecked = host.isSelected
            info.isSelected = host.isSelected
        }
    }

    private data class WidgetFlags(
        val accessibility: Int,
        val focus: Int,
        val focusInTouchMode: Boolean,
        val descendants: Int?,
    )

    private val blockedWidgets = WeakHashMap<View, WidgetFlags>()

    fun bind(view: View) {
        if (
            isSelecting &&
                launcher.homeEditController.isActive &&
                (view.tag == null || view.tag is LauncherAppWidgetInfo)
        ) {
            // A widget can expose its own actions even when its parent intercepts all touches.
            blockedWidgets.getOrPut(view) {
                WidgetFlags(
                    view.importantForAccessibility,
                    view.getFocusable(),
                    view.isFocusableInTouchMode,
                    (view as? ViewGroup)?.descendantFocusability,
                )
            }
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (view.hasFocus()) view.clearFocus()
            view.setFocusable(View.NOT_FOCUSABLE)
            if (view is ViewGroup) view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else {
            blockedWidgets.remove(view)?.let { flags ->
                view.importantForAccessibility = flags.accessibility
                view.isFocusableInTouchMode = flags.focusInTouchMode
                view.setFocusable(flags.focus)
                flags.descendants?.let { (view as ViewGroup).descendantFocusability = it }
            }
        }
        val item = if (canSelect) selectable(view) else null
        if (item == null) {
            unbind(view)
            return
        }
        val previous = view.accessibilityDelegate
        if (previous !is SelectionDelegate) {
            view.accessibilityDelegate = SelectionDelegate(previous)
        }
        val selected = item.id in ids
        view.isSelected = selected
        SelectionMark.show(view, selected, launcher.homeEditController.controlsProgress.value)
    }

    fun setMarkAlpha(alpha: Float) {
        for (i in 0 until workspace.childCount) {
            val items = (workspace.getChildAt(i) as? CellLayout)?.shortcutsAndWidgets ?: continue
            for (j in 0 until items.childCount) {
                (items.getChildAt(j) as? SelectionMark.Host)?.selectionMark?.alpha = alpha
            }
        }
    }

    /** Returns whether [view] can be selected, so that a touch of it is used up. */
    fun toggle(view: View): Boolean {
        val item = selectable(view)
        if (!canSelect || item == null || workspace.getParentCellLayoutForView(view) == null) {
            return false
        }
        if (!isSelecting) launcher.homeEditController.startSelecting()
        if (!ready()) return true
        if (!ids.add(item.id)) ids.remove(item.id)
        bind(view)
        if (!closeIfEmpty()) onChanged?.invoke()
        return true
    }

    fun refresh() {
        if (!isActive || launcher.isWorkspaceLoading) return
        val hadSelection = ids.isNotEmpty()
        ids.removeAll { workspace.getViewByItemId(it)?.let(::selectable) == null }
        if (!hadSelection || !closeIfEmpty()) onModeChanged()
    }

    private fun closeIfEmpty(): Boolean {
        if (ids.isNotEmpty() || !launcher.homeEditController.isActive) return false
        close()
        return true
    }

    private fun ready() =
        isSelecting &&
            launcher.model.isModelLoaded() &&
            Utilities.isWorkspaceEditAllowed(launcher) &&
            !launcher.isWorkspaceLocked &&
            !workspace.isPageInTransition &&
            !launcher.dragController.isDragging &&
            launcher.stateManager.isInStableState(LauncherState.EDIT_MODE)

    private fun selectedViews(): List<View> =
        ids.map { id ->
            val view = workspace.getViewByItemId(id) ?: return emptyList()
            if (selectable(view) == null) return emptyList()
            view
        }

    fun moveHere() {
        val loadId = launcher.model.lastLoadId
        if (!ready() || !showMove) return
        val page = workspace.getPageAt(workspace.currentPage) as? CellLayout ?: return
        val views = selectedViews()
        if (views.isEmpty()) return
        val pages =
            if (launcher.homeEditController.isActive) {
                listOfNotNull(page, workspace.getScreenPair(page))
            } else listOf(page)
        move(views, pages, plan(views, pages), loadId)
        finishMove()
    }

    /** Moves the items to the page or pair of [screenIds] as [moveHere] does, and shows it. */
    fun moveToPage(screenIds: List<Int>) {
        val loadId = launcher.model.lastLoadId
        if (!ready() || !showMove) return
        val pages = pagesOf(screenIds) ?: return
        val views = selectedViews()
        if (views.isEmpty()) return
        val plan = plan(views, pages)
        if (plan.isFull || !move(views, pages, plan, loadId)) {
            showPageFull()
            return
        }
        // Pages were added or removed if there is no scroll position before the next layout.
        workspace.runOnPageScrollsInitialized {
            val index = workspace.indexOfChild(pages[0])
            if (index >= 0 && index != workspace.nextPage) workspace.snapToPage(index)
            // After the scroll has started, as the focus goes to the page in sight.
            workspace.post { if (isSelecting) finishMove() }
        }
    }

    /** What [moveToPage] would do. Null if the page or a selected item is gone. Only reads. */
    fun planFor(screenIds: List<Int>): PagePlan? {
        val pages = pagesOf(screenIds) ?: return null
        val views = selectedViews()
        return if (views.isEmpty()) null else plan(views, pages)
    }

    private fun pagesOf(screenIds: List<Int>): List<CellLayout>? =
        screenIds.map { workspace.getScreenWithId(it) ?: return null }.ifEmpty { null }

    private fun plan(views: List<View>, pages: List<CellLayout>): PagePlan {
        val onPage =
            views.filter {
                val parent = workspace.getParentCellLayoutForView(it)
                parent != null && parent in pages
            }
        return planPage(
            views.map { it.tag as ItemInfo },
            onPage.mapTo(mutableSetOf()) { (it.tag as ItemInfo).id },
            pages.map { page ->
                val rtl =
                    Utilities.isRtl(launcher.resources) &&
                        !page.shortcutsAndWidgets.invertLayoutHorizontally()
                Panel(page.occupied, page.countX, page.countY, rtl)
            },
        )
    }

    private fun move(
        views: List<View>,
        pages: List<CellLayout>,
        plan: PagePlan,
        loadId: Int,
    ): Boolean {
        val targets = plan.places.mapValues { pages[it.value.first] }
        val moved = moveTo(views, targets, loadId) { item, _ ->
            item.clearFreePosition()
            plan.places.getValue(item.id).second
        }
        if (!moved) return false
        ids.removeAll(plan.staying)
        views.filter { (it.tag as ItemInfo).id in plan.staying }.forEach(::bind)
        return true
    }

    /** Leaves the selecting mode if everything found a place. */
    private fun finishMove() {
        if (ids.isNotEmpty()) showPageFull()
        if (ids.isEmpty()) close() else onChanged?.invoke()
    }

    /**
     * Moves those of [views] that have a page in [pages]. [place] sets a free position, if any, and
     * returns the cell.
     */
    private fun moveTo(
        views: List<View>,
        pages: Map<Int, CellLayout>,
        loadId: Int,
        place: (ItemInfo, CellLayout) -> Point,
    ): Boolean {
        if (pages.isEmpty()) return true
        val needsPage =
            pages.values.any {
                WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_IDS.contains(
                    workspace.getCellLayoutId(it)
                )
            }
        if (needsPage && workspace.commitExtraEmptyScreens().isEmpty) return false
        // Undo of an earlier removal drops every write that waits behind it.
        launcher.undoDeleteController.commit()
        val moving = views.filter { (it.tag as ItemInfo).id in pages }
        // An item can go to the cells of another one that moves too.
        moving.forEach(workspace::detachWorkspaceItem)
        val moved =
            moving.map { view ->
                val item = view.tag as ItemInfo
                val page = pages.getValue(item.id)
                val cell = place(item, page)
                val pos =
                    launcher.cellPosMapper.mapPresenterToModel(
                        cell.x,
                        cell.y,
                        workspace.getCellLayoutId(page),
                        CONTAINER_DESKTOP,
                    )
                item.container = CONTAINER_DESKTOP
                item.screenId = pos.screenId
                item.cellX = pos.cellX
                item.cellY = pos.cellY
                ids.remove(item.id)
                bind(view)
                workspace.addInScreen(view, item)
                item
            }
        // Coordinates are already mapped, including the second panel.
        writeBatch(loadId, ModelWriter.withPlacements(moved) {
            it.moveItemsInDatabase(moved, CONTAINER_DESKTOP, moved.first().screenId)
        })
        workspace.stripEmptyScreens()
        return true
    }

    /** Where the items that are held go when they are let go. */
    sealed interface Drop {
        /** To [places] on [panels], by the id of the item. Those without room are missing. */
        class Cells(val panels: List<CellLayout>, val places: Map<Int, GroupDropPlanner.Place>) :
            Drop {
            fun placeOf(view: View): Pair<CellLayout, GroupDropPlanner.Place>? =
                places[(view.tag as ItemInfo).id]?.let { panels[it.panel] to it }
        }

        /** To any point of [page]: the top left corners of the views on it. */
        class Free(val page: CellLayout, val corners: List<Point>) : Drop
    }

    /** The cells of a page, or of one of two that are beside each other. */
    class Panel(val occupied: GridOccupancy, val columns: Int, val rows: Int, val rtl: Boolean)

    /**
     * Where items go on a page: those [staying] are there already, the others get [places], the
     * index of the panel and the cell. Those without room are in neither.
     */
    class PagePlan(
        val staying: Set<Int>,
        val places: Map<Int, Pair<Int, Point>>,
        val isFull: Boolean,
    )

    val drag = SelectionDrag(launcher)

    /** Picks up the selected items by [view], which is selected as well if it was not. */
    fun startDrag(view: View): Boolean {
        val item = selectable(view) ?: return false
        if (!ready() || !drag.canStart || workspace.getParentCellLayoutForView(view) == null) {
            return false
        }
        if (ids.add(item.id)) {
            bind(view)
            onChanged?.invoke()
        }
        return drag.start(listOf(view) + selectedViews().filter { it !== view })
    }

    fun canContinueDrag() =
        isSelecting &&
            !launcher.isWorkspaceLoading &&
            Utilities.isWorkspaceEditAllowed(launcher) &&
            launcher.stateManager.isInStableState(LauncherState.EDIT_MODE)

    /** The page in sight, or both that are beside each other, from left to right. */
    fun currentPanels(): List<CellLayout> = panelsOf(workspace.getPageAt(workspace.nextPage))

    private fun panelsOf(view: View?): List<CellLayout> {
        val page = view as? CellLayout ?: return emptyList()
        return listOfNotNull(page, workspace.getScreenPair(page)).sortedBy { it.left }
    }

    /** Finds places for [views] with the first of them at a cell of [page]. */
    fun planDrop(views: List<View>, page: CellLayout, cellX: Int, cellY: Int): Drop.Cells {
        val panels = panelsOf(page)
        val columns = page.countX
        val column = panels.indexOf(page) * columns + cellX
        val cells =
            views.map { view ->
                val lp = view.layoutParams as CellLayoutLayoutParams
                val parent = workspace.getParentCellLayoutForView(view)
                Point(panelsOf(parent).indexOf(parent) * columns + lp.cellX, lp.cellY)
            }
        val items =
            views.mapIndexed { i, view ->
                val item = view.tag as ItemInfo
                GroupDropPlanner.Item(
                    item.id,
                    cells[i].x - cells[0].x,
                    cells[i].y - cells[0].y,
                    item.spanX,
                    item.spanY,
                )
            }
        val staying = mutableSetOf<Int>()
        while (true) {
            val occupied =
                panels.map { panel ->
                    GridOccupancy(panel.countX, panel.countY).also { panel.occupied.copyTo(it) }
                }
            // The cells of the items that move are free for the others.
            val fromHere = mutableSetOf<Int>()
            views.forEach { view ->
                val item = view.tag as ItemInfo
                val index = panels.indexOf(workspace.getParentCellLayoutForView(view))
                if (index < 0 || item.id in staying) return@forEach
                val lp = view.layoutParams as CellLayoutLayoutParams
                occupied[index].markCells(lp.cellX, lp.cellY, item.spanX, item.spanY, false)
                fromHere.add(item.id)
            }
            val moving = items.filter { it.id !in staying }
            val places =
                GroupDropPlanner.plan(moving, column, cellY, occupied, columns, page.countY)
            // One without a new place keeps its cells, which can be the place of another one.
            if (!staying.addAll(fromHere - places.keys)) return Drop.Cells(panels, places)
        }
    }

    /** Puts [views] down. What finds no place stays where it was, and stays selected. */
    fun dropSelection(views: List<View>, drop: Drop) {
        val loadId = launcher.model.lastLoadId
        if (!ready()) return
        when (drop) {
            is Drop.Cells -> {
                val stays =
                    views.all { view ->
                        val lp = view.layoutParams as CellLayoutLayoutParams
                        val (page, place) = drop.placeOf(view) ?: return@all false
                        page === workspace.getParentCellLayoutForView(view) &&
                            place.x == lp.cellX &&
                            place.y == lp.cellY
                    }
                if (stays) return
                moveTo(views, drop.places.mapValues { drop.panels[it.value.panel] }, loadId) {
                    item,
                    _ ->
                    val place = drop.places.getValue(item.id)
                    item.clearFreePosition()
                    Point(place.x, place.y)
                }
            }
            is Drop.Free -> {
                val corners =
                    views.indices.associate { (views[it].tag as ItemInfo).id to drop.corners[it] }
                moveTo(views, corners.mapValues { drop.page }, loadId) { item, page ->
                    val corner = corners.getValue(item.id)
                    WorkspaceFreeMode.setFromTopLeft(
                        item,
                        page,
                        corner.x - page.shortcutsAndWidgets.left,
                        corner.y - page.shortcutsAndWidgets.top,
                        item.spanX,
                        item.spanY,
                    )
                    item.rank = WorkspaceFreeMode.nextDesktopRank(page)
                    Point(item.cellX, item.cellY)
                }
            }
        }
        finishMove()
    }

    fun createFolder() {
        val loadId = launcher.model.lastLoadId
        if (!ready()) return
        val views = selectedViews()
        val items = views.map { it.tag as ItemInfo }
        if (!canGroup(items)) return
        // Undo of an earlier removal drops every write that waits behind it.
        launcher.undoDeleteController.commit()
        val first = views.first()
        val anchor = items.first()
        val page = workspace.getParentCellLayoutForView(first) ?: return
        val lp = first.layoutParams as CellLayoutLayoutParams
        val pos =
            launcher.cellPosMapper.mapPresenterToModel(
                lp.cellX,
                lp.cellY,
                workspace.getCellLayoutId(page),
                anchor.container,
            )
        if (WorkspaceFreeMode.isActive(page) && !anchor.hasFreePosition()) {
            WorkspaceFreeMode.setFromView(anchor, first)
        }
        val folder =
            FolderInfo().apply {
                id = launcher.model.modelDbController.generateNewItemId()
                container = anchor.container
                screenId = pos.screenId
                cellX = pos.cellX
                cellY = pos.cellY
                freeX = anchor.freeX
                freeY = anchor.freeY
                rank = anchor.rank
                if (HomeIconSpan.isLarge(anchor)) {
                    spanX = anchor.spanX
                    spanY = anchor.spanY
                    minSpanX = spanX
                    minSpanY = spanY
                }
                items.forEach { add(it) }
            }
        views.forEach { workspace.detachWorkspaceItem(it) }
        val grid =
            FolderGridOrganizer.createFolderGridOrganizer(launcher.deviceProfile)
                .setFolderInfo(folder)
        items.forEachIndexed { index, item ->
            item.clearFreePosition()
            item.container = folder.id
            HomeIconSpan.setSpan(item, 1)
            item.screenId = 0
            item.rank = index
            val cell = grid.getPosForRank(index)
            item.cellX = cell.x
            item.cellY = cell.y
        }
        writeBatch(loadId, ModelWriter.withPlacements(items + folder) {
            it.addItemToDatabase(folder)
            it.moveItemsInDatabase(items, folder.id, 0)
        })
        launcher.addFolder(page, folder)
        workspace.stripEmptyScreens()
        close()
    }

    @androidx.annotation.VisibleForTesting
    fun writeBatch(loadId: Int, block: (TransactionContext) -> Unit) {
        launcher.modelWriter.scheduleTransaction(
            { success, _ ->
                // A loader queued before this transaction may have bound pre-write coordinates.
                if (!success || launcher.model.lastLoadId != loadId) {
                    launcher.model.reloadIfActive("WorkspaceSelection")
                }
            },
            block,
        )
    }

    fun remove() {
        if (!ready()) return
        val views = selectedViews()
        if (views.isEmpty()) return
        val pages = workspace.currentPageScreenIds
        val undo = launcher.undoDeleteController
        val items = withStackMembers(views.map { it.tag as ItemInfo }, launcher.model) ?: return
        val token = prepareRemoval(undo, items, launcher.appWidgetHolder)
        views.forEach { launcher.removeItem(it, it.tag as ItemInfo, false) }
        workspace.stripEmptyScreens()
        close()
        Snackbar.show(launcher, R.string.item_removed, R.string.undo, { undo.commit(token) }) {
            if (undo.isCurrent(token)) {
                launcher.setPagesToBindSynchronously(pages)
                undo.abort(token)
                launcher.statsLogManager.logger().log(LauncherEvent.LAUNCHER_UNDO)
            }
        }
    }

    companion object {
        private val containers = setOf(CONTAINER_DESKTOP, CONTAINER_HOTSEAT)

        /** Returns an item to its state outside the small view. */
        @JvmStatic
        fun unbind(view: View) {
            SelectionMark.clear(view)
            val delegate = view.accessibilityDelegate as? SelectionDelegate ?: return
            view.isSelected = false
            view.accessibilityDelegate = delegate.original
        }

        fun canGroup(items: List<ItemInfo>) =
            items.size >= 2 &&
                items.all { it is WorkspaceItemInfo && FolderInfo.willAcceptItemType(it.itemType) }

        internal fun withStackMembers(
            items: List<ItemInfo>,
            model: LauncherModel,
        ): List<ItemInfo>? =
            buildList {
                for (item in items) {
                    if (item is LauncherAppWidgetInfo) {
                        addAll(model.widgetStackMembers(item) ?: return null)
                    }
                    add(item)
                }
            }

        @JvmOverloads
        fun prepareRemoval(
            undo: UndoDeleteController,
            items: List<ItemInfo>,
            holder: LauncherWidgetHolder? = null,
        ): Int {
            val token = undo.begin()
            // The model can add apps to a linked folder until this is written.
            val (linked, others) = items.partition { it is FolderInfo && it.sourceId != null }
            val (widgets, rest) = others.partition { it is LauncherAppWidgetInfo && holder != null }
            widgets.forEach {
                undo.deleteWidget(it as LauncherAppWidgetInfo, holder, "Workspace selection")
            }
            if (rest.isNotEmpty()) undo.deleteItems(removalBatch(rest), "Workspace selection")
            linked.forEach { undo.deleteCollection(it as FolderInfo) }
            return token
        }

        // A folder can itself contain an app pair. Include every descendant in the same undo.
        fun removalBatch(items: List<ItemInfo>): List<ItemInfo> = buildList {
            for (item in items) {
                if (item is CollectionInfo) addAll(removalBatch(item.getContents()))
                add(item)
            }
        }

        /** Finds places for all but the [staying] items. The cells of [panels] do not change. */
        fun planPage(items: List<ItemInfo>, staying: Set<Int>, panels: List<Panel>): PagePlan {
            val places = mutableMapOf<Int, Pair<Int, Point>>()
            panels.forEachIndexed { index, panel ->
                val occupied = GridOccupancy(panel.columns, panel.rows)
                panel.occupied.copyTo(occupied)
                planMoves(
                        items,
                        occupied,
                        panel.columns,
                        panel.rows,
                        panel.rtl,
                        staying + places.keys,
                    )
                    .forEach { (id, cell) -> places[id] = index to cell }
            }
            return PagePlan(staying, places, places.isEmpty() && items.any { it.id !in staying })
        }

        /** Reserve entire spans on a copy. A skipped item keeps its original cells. */
        @JvmOverloads
        fun planMoves(
            items: List<ItemInfo>,
            occupied: GridOccupancy,
            columns: Int,
            rows: Int,
            rtl: Boolean,
            stationary: Set<Int> = emptySet(),
        ): Map<Int, Point> = buildMap {
            itemLoop@ for (item in items) {
                if (item.id in stationary) continue
                val last = columns - item.spanX
                val xs = if (rtl) last downTo 0 else 0..last
                for (y in 0..rows - item.spanY) {
                    for (x in xs) {
                        if (!occupied.isRegionVacant(x, y, item.spanX, item.spanY)) continue
                        occupied.markCells(x, y, item.spanX, item.spanY, true)
                        put(item.id, Point(x, y))
                        continue@itemLoop
                    }
                }
            }
        }
    }
}
