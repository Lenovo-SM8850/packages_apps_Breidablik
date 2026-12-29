/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.material3.Text
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.LauncherState.EDIT_MODE
import com.android.launcher3.LockedDragNotice
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_IDS
import com.android.launcher3.WorkspaceLayoutManager.FIRST_SCREEN_ID
import com.android.launcher3.homeedit.HomeEditController.Mode
import com.android.launcher3.model.HomePages.MoveResult
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.statemanager.StateManager.StateListener
import com.android.launcher3.util.PluralMessageFormat
import com.android.launcher3.util.Themes
import com.android.launcher3.views.BaseDragLayer
import com.android.launcher3.views.SimpleDialog
import com.android.launcher3.views.SimpleDialogViewModel
import com.android.launcher3.views.Snackbar

private const val FADE_MS = 150L

internal fun fade(view: View, show: Boolean) {
    val target = if (show) 1f else 0f
    view.animate().cancel()
    if (view.isVisible == show && view.alpha == target) return
    if (show) view.visibility = View.VISIBLE
    view.animate().alpha(target).setDuration(FADE_MS).withEndAction {
        if (!show) view.visibility = View.INVISIBLE
    }
}

/** What is shown for one page, or for one pair of pages in two panels. */
data class HomeEditPage(
    val screenIds: List<Int>,
    val number: Int,
    val isPlus: Boolean,
    val isMain: Boolean,
    val hasButtons: Boolean,
    val canRemove: Boolean,
    val isLocked: Boolean,
    /** Whether there is another place for the page. */
    val hasMove: Boolean,
    /** False while something has to end first. */
    val canMove: Boolean,
    private val isLast: Boolean,
) {
    val canMoveBack
        get() = canMove && number > 1

    val canMoveForward
        get() = canMove && !isLast

    companion object {
        /** [canMove] and [canRemove] get the index of the first screen of a page. */
        fun list(
            screenIds: List<Int>,
            panels: Int,
            mainIndex: Int,
            locked: Boolean,
            selecting: Boolean,
            canMove: (Int) -> Boolean,
            canRemove: (Int) -> Boolean,
        ): List<HomeEditPage> {
            val pages = screenIds.chunked(panels)
            val realCount = pages.count { !isPlus(it) }
            return pages.mapIndexed { i, ids ->
                val isPlus = isPlus(ids)
                val hasButtons = !isPlus && !locked && !selecting
                val hasMove = hasButtons && realCount > 1
                HomeEditPage(
                    screenIds = ids,
                    number = i + 1,
                    isPlus = isPlus,
                    isMain = !isPlus && mainIndex == i * panels,
                    hasButtons = hasButtons,
                    canRemove = hasButtons && FIRST_SCREEN_ID !in ids && canRemove(i * panels),
                    isLocked = locked && !isPlus,
                    hasMove = hasMove,
                    canMove = hasMove && canMove(i * panels),
                    isLast = i == realCount - 1,
                )
            }
        }

        private fun isPlus(screenIds: List<Int>) = screenIds.any(EXTRA_EMPTY_SCREEN_IDS::contains)
    }
}

/**
 * The buttons around the small pages, and the row in the place of the dock. The pages themselves
 * stay in the workspace: this view only follows them, and leaves every touch beside its buttons to
 * them.
 */
@SuppressLint("ViewConstructor")
class HomeEditView(private val launcher: Launcher) :
    FrameLayout(launcher),
    HomeEditController.Listener,
    StateListener<LauncherState>,
    ViewTreeObserver.OnPreDrawListener {

    private val controller = launcher.homeEditController
    private val workspace = launcher.workspace
    private val actions = launcher.homePageActions
    private val headerSize = resources.getDimension(R.dimen.home_edit_header_size)
    private val gap = resources.getDimension(R.dimen.home_edit_gap)
    private val usualButtons = HeaderButtons(headerSize.toInt(), gap.toInt())
    private val leastButtons =
        with(resources.displayMetrics) {
            HeaderButtons((MIN_BUTTON_DP * density).toInt(), (MIN_BUTTON_GAP_DP * density).toInt())
        }
    private val isRtl = Utilities.isRtl(resources)
    private val pageRadius = Themes.getDialogCornerRadius(launcher)

    private val card =
        launcher.layoutInflater.inflate(R.layout.home_edit_side_card, this, false) as SidePageCard
    private var pages: List<PageControls> = emptyList()

    private var row = createRow()
    private var rowLayout: HomeEditLayout? = null
    private val selectionListener: () -> Unit = { row.bindSelection() }

    // Posted, as another deletion can begin at once.
    private val undoListener = Runnable { post { if (isAttachedToWindow) refresh() } }

    private val dropTarget =
        object : PageDropTarget {
            override val screenIds
                get() = row.dropScreenIds

            override fun open() = row.startDropping()

            override fun aim(x: Float, y: Float, canScroll: Boolean) = row.aimDrop(x, y, canScroll)

            override fun readBounds(out: RectF) = row.readStripBounds(out)

            override fun close() = row.stopDropping()
        }

    private var geometry: HomeEditLayout? = null
    private var tileWidth = 0
    private var tileHeight = 0

    private var dialog: SimpleDialog? = null
    private var removing: Removing? = null

    // The bounds of a page as it is drawn, in fields because they are read for every frame.
    private val corners = FloatArray(4)
    private var pageLeft = 0f
    private var pageTop = 0f
    private var pageRight = 0f
    private var pageBottom = 0f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        clipChildren = false
        addView(card)
        addView(row)
        card.onAvailabilityChanged = { showCard() }
        card.switch.setOnFocusChangeListener { _, focused ->
            if (focused && !isInTouchMode) workspace.snapToSidePage()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        controller.listener = this
        launcher.workspaceSelection.onChanged = selectionListener
        launcher.workspaceSelection.drag.pageTarget = dropTarget
        launcher.undoDeleteController.onEnded = undoListener
        launcher.stateManager.addStateListener(this)
        viewTreeObserver.addOnPreDrawListener(this)
        placeRow()
        row.bind()
        refresh()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        launcher.stateManager.removeStateListener(this)
        if (controller.listener === this) controller.listener = null
        val selection = launcher.workspaceSelection
        if (selection.onChanged === selectionListener) selection.onChanged = null
        if (selection.drag.pageTarget === dropTarget) selection.drag.pageTarget = null
        val undo = launcher.undoDeleteController
        if (undo.onEnded === undoListener) undo.onEnded = null
        closeDialog()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // The layout lock or the Google app can have changed in the settings.
        if (hasWindowFocus) {
            row.bind()
            refresh()
            launcher.workspaceSelection.refresh()
            card.loadApp()
        }
    }

    override fun onModeChanged(mode: Mode) {
        if (mode != Mode.PAGES) closeDialog()
        row.bind()
        refresh()
        // The button that had the focus is gone.
        when (mode) {
            Mode.PAGES -> pageAt(workspace.nextPage)?.let(::focusLater)
            Mode.SELECTING -> row.focusSelection()
            Mode.NONE -> Unit
        }
    }

    override fun onPagesChanged() {
        row.bind()
        refresh()
    }

    override fun onBackInvoked() = row.closeStrip()

    override fun onStateTransitionComplete(finalState: LauncherState) {
        if (finalState != EDIT_MODE) return
        refresh()
        // The items on the pages, one of which may have had the focus, are out of reach here.
        if (controller.mode == Mode.PAGES) pageAt(workspace.nextPage)?.let(::focus)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        // The second finger can be beside the row.
        if (action == MotionEvent.ACTION_POINTER_DOWN) row.cancelPageDrag()
        return (action != MotionEvent.ACTION_DOWN || isStable()) && super.dispatchTouchEvent(ev)
    }

    // It is only seen while fading, when the few parts over each other do not stand out.
    override fun hasOverlappingRendering() = false

    private fun isStable() =
        launcher.stateManager.isInStableState(EDIT_MODE) &&
            !launcher.stateManager.isInTransition &&
            !launcher.isWorkspaceLoading

    private fun canClick() = isStable() && controller.mode == Mode.PAGES

    private fun pageAt(index: Int) = pages.getOrNull(index / workspace.panelCount)

    private fun refresh() {
        if (!controller.isActive || launcher.isWorkspaceLoading) return
        val locked = !Utilities.isWorkspaceEditAllowed(launcher)
        // While pages move, none can be removed. The bins stay until that can be asked again.
        val settled = locked || actions.canEdit()
        if (workspace.isPageInTransition) {
            workspace.setOnPageTransitionEndCallback { if (isAttachedToWindow) refresh() }
        }
        val old = pages.associateBy { it.state.screenIds }
        val states =
            HomeEditPage.list(
                (0 until workspace.pageCount).map { workspace.getScreenIdForPageIndex(it) },
                workspace.panelCount,
                actions.mainPageIndex(),
                locked,
                controller.mode == Mode.SELECTING,
                // Only what is followed by a refresh turns it off, unlike a load.
                canMove = { !settled || actions.canMove(it) },
            ) { index ->
                if (settled) actions.canRemove(index)
                else
                    pages
                        .find { it.screenId == workspace.getScreenIdForPageIndex(index) }
                        ?.state
                        ?.canRemove ?: true
            }
        val shown = states.map { old[it.screenIds] ?: PageControls(it) }
        old.values.filterNot(shown::contains).forEach { it.detach() }
        pages = shown
        shown.forEachIndexed { i, page -> page.bind(states[i]) }
        row.bindPages(states)
        showCard()

        val removed = removing ?: return
        if (shown.none { it.screenId == removed.screenId }) {
            removing = null
            val left = shown.filterNot { it.state.isPlus }
            (left.getOrNull(removed.position) ?: left.lastOrNull())?.let(::focusLater)
        }
    }

    private fun showCard() {
        controller.hasSidePage = card.isAvailable && controller.mode == Mode.PAGES
        fade(card, controller.hasSidePage)
    }

    private fun createRow(): HomeEditRow =
        HomeEditRow(
            launcher,
            launcher.deviceProfile.isVerticalBarLayout,
            ::isStable,
            { page, place ->
                val index = workspace.getPageIndexForScreenId(place[0])
                movePage(page[0], index) { row.onPageNotMoved() }
            },
            ::focusMoveButton,
        )

    private fun placeRow() {
        val layout = controller.layout
        if (rowLayout === layout) return
        rowLayout = layout
        if (row.vertical != launcher.deviceProfile.isVerticalBarLayout) {
            removeView(row)
            row = createRow()
            addView(row)
            row.bindPages(pages.map { it.state })
            row.bind()
        }
        row.place(layout)
    }

    override fun onPreDraw(): Boolean {
        placeRow()
        row.follow(controller.rowProgress.value)
        // Apart from their own alpha, which changes with the mode.
        val shown = controller.controlsProgress.value
        card.transitionAlpha = shown
        for (i in pages.indices) {
            pages[i].tile.transitionAlpha = shown
            pages[i].buttons.transitionAlpha = shown
        }
        if (geometry !== controller.layout) resize()
        for (i in pages.indices) pages[i].followPage()
        followFirstPage()
        return true
    }

    private fun readBounds(screenIds: IntArray): Boolean {
        for (i in screenIds.indices) {
            val cell = workspace.getScreenWithId(screenIds[i]) ?: return false
            if (cell.width == 0) return false
            corners[0] = 0f
            corners[1] = 0f
            corners[2] = cell.width.toFloat()
            corners[3] = cell.height.toFloat()
            launcher.dragLayer.getDescendantCoordRelativeToSelf(cell, corners)
            pageLeft = if (i == 0) corners[0] else minOf(pageLeft, corners[0])
            pageTop = if (i == 0) corners[1] else minOf(pageTop, corners[1])
            pageRight = if (i == 0) corners[2] else maxOf(pageRight, corners[2])
            pageBottom = if (i == 0) corners[3] else maxOf(pageBottom, corners[3])
        }
        val overScroll = workspace.homeEditOverScroll * workspace.scaleX
        pageLeft += overScroll
        pageRight += overScroll
        return true
    }

    private fun followFirstPage() {
        if (pages.isEmpty() || !readBounds(pages[0].ids)) return
        val distance = workspace.homeEditPageDistance * workspace.scaleX
        card.x = if (isRtl) pageRight + distance - card.width else pageLeft - distance
        card.y = (pageTop + pageBottom - tileHeight) / 2 - gap - headerSize
    }

    /** The sizes only change with the window, never while the pages move. */
    private fun resize() {
        val first = pages.firstOrNull() ?: return
        val cells = first.ids.map { workspace.getScreenWithId(it) ?: return }
        if (cells.any { it.width == 0 }) return
        val layout = controller.layout
        geometry = layout
        val newWidth = ((cells.maxOf { it.right } - cells.minOf { it.left }) * layout.scale).toInt()
        val newHeight = layout.tile.height.toInt()
        if (newWidth == tileWidth && newHeight == tileHeight) return
        tileWidth = newWidth
        tileHeight = newHeight
        pages.forEach { it.resize() }
        card.layoutParams =
            card.layoutParams.apply {
                width = tileWidth
                height = (headerSize + gap).toInt() + tileHeight
            }
        card.setCornerRadius(pageRadius * layout.scale)
    }

    private fun openPage(page: PageControls) {
        if (!canClick()) return
        val index = workspace.getPageIndexForScreenId(page.screenId)
        if (index < 0) return
        if (!page.state.isPlus) {
            controller.exit(index)
            return
        }
        actions.add()
        pageAt(index)?.takeUnless { it.state.isPlus }?.let(::focusLater)
    }

    private fun setMain(page: PageControls) {
        val index = workspace.getPageIndexForScreenId(page.screenId)
        if (!canClick() || index < 0 || page.state.isMain) return
        actions.setMain(index)
        refresh()
        if (page.state.isMain) {
            page.main.announceForAccessibility(context.getString(R.string.page_main_set))
        }
    }

    private fun startMoving(page: PageControls) {
        if (!canClick() || !page.state.hasMove) return
        showPage(page.screenId)
        row.startMovingPage(page.state.screenIds)
    }

    /** Moves the page of [screenId] to the place of the page at [toIndex]. */
    private fun movePage(screenId: Int, toIndex: Int, onNotMoved: () -> Unit = {}) {
        val index = workspace.getPageIndexForScreenId(screenId)
        if (!canClick() || index < 0) {
            onNotMoved()
            return
        }
        val position = toIndex / workspace.panelCount + 1
        actions.move(index, toIndex) { result ->
            if (!isAttachedToWindow) return@move
            if (result == MoveResult.FAILED) {
                Snackbar.show(launcher, R.string.something_went_wrong, /* onDismissed= */ {})
            }
            if (result != MoveResult.STORED) {
                onNotMoved()
                return@move
            }
            showPage(screenId)
            row.onPageMoved(screenId)
            pages
                .find { it.screenId == screenId }
                ?.tile
                ?.announceForAccessibility(context.getString(R.string.page_moved, position))
        }
    }

    private fun askToRemove(page: PageControls) {
        val index = workspace.getPageIndexForScreenId(page.screenId)
        if (!canClick() || index < 0 || dialog?.isShowing() == true) return
        if (!actions.canRemove(index)) return
        val count = actions.itemCount(index)
        if (count == 0) {
            remove(page, index)
            return
        }
        val asked = contentsOf(page)
        val message =
            PluralMessageFormat.getIcuPluralString(context, R.string.page_remove_message, count)
        val model =
            SimpleDialogViewModel(
                title = context.getString(R.string.page_remove_title),
                content = { Text(message) },
                neutralButton = context.getString(android.R.string.cancel),
                positiveButton = context.getString(R.string.dialog_remove),
                onPositiveButtonClick = {
                    val now = workspace.getPageIndexForScreenId(page.screenId)
                    // The home screen can have changed or been bound again behind the dialog.
                    if (canClick() && now >= 0 && contentsOf(page) == asked) remove(page, now)
                    true
                },
            )
        dialog = SimpleDialog(launcher, model).also { it.show() }
    }

    private fun remove(page: PageControls, index: Int) {
        // The page is still there until its rows were read.
        removing = Removing(page.screenId, index / workspace.panelCount)
        actions.remove(index)
    }

    private fun closeDialog() {
        dialog?.dismiss(false)
        dialog = null
    }

    private fun contentsOf(page: PageControls): Contents {
        val items = HashSet<Int>()
        for (id in page.ids) {
            val container = workspace.getScreenWithId(id)?.shortcutsAndWidgets ?: continue
            for (i in 0 until container.childCount) {
                (container.getChildAt(i).tag as? ItemInfo)?.let { items.add(it.id) }
            }
        }
        val model = launcher.model
        return Contents(model.modelDbController.openStoreName, model.lastLoadId, items)
    }

    private fun focusLater(page: PageControls) {
        post { if (page in pages && controller.mode == Mode.PAGES) focus(page) }
    }

    private fun focus(page: PageControls) {
        if (!isInTouchMode) page.tile.requestFocus()
        page.tile.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
    }

    /** Focuses the page itself if its button cannot be, or the one in sight if it is gone. */
    private fun focusMoveButton(screenIds: List<Int>) {
        post {
            if (controller.mode != Mode.PAGES) return@post
            val page =
                pages.find { it.state.screenIds == screenIds }
                    ?: pageAt(workspace.nextPage)
                    ?: return@post
            if (!canFocus(page.move)) {
                focus(page)
                return@post
            }
            if (!isInTouchMode) page.move.requestFocus()
            if (page.move.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)) {
                onFocused(page)
            }
        }
    }

    private fun onFocused(page: PageControls) {
        if (canClick()) showPage(page.screenId)
    }

    private fun showPage(screenId: Int) {
        val index = workspace.getPageIndexForScreenId(screenId)
        if (index >= 0 && (index != workspace.nextPage || workspace.isOnSidePage))
            workspace.snapToPage(index)
    }

    // In the order of the pages. By default it would be that of the places on the screen.
    override fun addChildrenForAccessibility(outChildren: ArrayList<View>) {
        addForAccessibility(card, outChildren)
        for (page in pages) {
            addForAccessibility(page.tile, outChildren)
            addForAccessibility(page.buttons, outChildren)
        }
        addForAccessibility(row, outChildren)
    }

    private fun addForAccessibility(view: View, outChildren: ArrayList<View>) {
        if (!view.isVisible) return
        if (view.isImportantForAccessibility) outChildren.add(view)
        else view.addChildrenForAccessibility(outChildren)
    }

    // The default search leaves out translations, so to it all pages are in the same place.
    override fun focusSearch(focused: View?, direction: Int): View? =
        focused?.let { nextFocus(it, direction) } ?: super.focusSearch(focused, direction)

    private fun nextFocus(focused: View, direction: Int): View? {
        val page = pages.find { focused === it.tile || focused in it.buttonViews }
        val rowButtons = row.buttons
        val inRow = focused in rowButtons
        val current = pageAt(workspace.nextPage)?.tile
        val start = listOf<View>(card.switch)
        val tiles = start + pages.map { it.tile }
        fun List<View>.next(step: Int): View? {
            val from = indexOf(focused)
            if (from < 0) return null
            var i = from + step
            while (i in indices && !canFocus(this[i])) i += step
            return getOrNull(i)
        }
        return when (direction) {
            FOCUS_FORWARD,
            FOCUS_BACKWARD ->
                (start + pages.flatMap { listOf<View>(it.tile) + it.buttonViews } + rowButtons)
                    .next(if (direction == FOCUS_FORWARD) 1 else -1)
            FOCUS_LEFT,
            FOCUS_RIGHT -> {
                val step = if ((direction == FOCUS_RIGHT) != isRtl) 1 else -1
                if (inRow) {
                    if (row.vertical) current?.takeIf(::canFocus) else rowButtons.next(step)
                } else if (focused is PageTile) {
                    tiles.next(step)
                        ?: if (row.vertical) rowButtons.firstOrNull(::canFocus) else null
                } else {
                    (start + pages.flatMap { it.buttonViews }).next(step) ?: tiles.next(step)
                }
            }
            FOCUS_UP ->
                if (inRow) {
                    if (row.vertical) rowButtons.next(-1) else current?.takeIf(::canFocus)
                } else {
                    page?.takeIf { focused === it.tile }?.buttonViews?.firstOrNull { it.isShown }
                }
            FOCUS_DOWN ->
                if (inRow) {
                    if (row.vertical) rowButtons.next(1) else null
                } else if (page == null) {
                    pages.firstOrNull()?.tile
                } else if (focused === page.tile) {
                    rowButtons.firstOrNull(::canFocus)
                } else {
                    page.tile
                }
            else -> null
        }
    }

    private fun canFocus(view: View) = view.isShown && view.isFocusable && view.isEnabled

    private class Removing(val screenId: Int, val position: Int)

    private data class Contents(val store: String, val loadId: Int, val items: Set<Int>)

    private inner class PageControls(var state: HomeEditPage) {
        val ids = state.screenIds.toIntArray()
        val screenId = ids[0]
        val tile = PageTile(context, { onFocused(this) }, ::moveBy)
        val buttons: View =
            launcher.layoutInflater.inflate(
                R.layout.home_edit_page_buttons,
                this@HomeEditView,
                false,
            )
        val main: View = buttons.requireViewById(R.id.home_edit_main)
        val move: View = buttons.requireViewById(R.id.home_edit_move)
        private val tidy: View = buttons.requireViewById(R.id.home_edit_tidy)
        private val remove: View = buttons.requireViewById(R.id.home_edit_remove)
        private val locked: TextView = buttons.requireViewById(R.id.home_edit_locked)
        private val plus: TextView? =
            if (state.isPlus) {
                launcher.layoutInflater.inflate(R.layout.home_edit_plus, tile, false) as TextView
            } else {
                null
            }
        val buttonViews = listOf(main, move, tidy, remove, locked)
        private var buttonSize = usualButtons

        /** The side of the screen, -1 or 1, that the page was last put beyond. 0 if in sight. */
        private var side = 0

        init {
            plus?.let {
                it.setText(R.string.page_add)
                tile.addView(it)
            }
            tile.setOnClickListener { openPage(this) }
            // The items are out of reach of the keyboard and screen readers until then.
            tile.setOnLongClickListener {
                controller.startSelecting()
                controller.mode == Mode.SELECTING
            }
            main.setOnClickListener { setMain(this) }
            move.setOnClickListener { startMoving(this) }
            tidy.setOnClickListener { if (canClick()) workspace.tidyPages(ids) }
            remove.setOnClickListener { askToRemove(this) }
            locked.setOnClickListener { if (canClick()) LockedDragNotice.openSetting(launcher) }
            locked.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = Button::class.java.name
                        info.addAction(
                            AccessibilityAction(
                                AccessibilityAction.ACTION_CLICK.id,
                                host.context.getString(R.string.home_edit_settings),
                            )
                        )
                    }
                }
            buttonViews.forEach {
                it.setOnFocusChangeListener { _, focused -> if (focused) onFocused(this) }
            }
            addView(tile)
            addView(buttons)
            resize()
        }

        fun detach() {
            removeView(tile)
            removeView(buttons)
        }

        fun bind(newState: HomeEditPage) {
            state = newState
            val number = newState.number
            val editing = controller.mode != Mode.SELECTING
            // Touch exploration has to reach the items below while they are selected.
            tile.isClickable = editing
            tile.isLongClickable = editing && !newState.isPlus && !newState.isLocked
            tile.isFocusable = editing
            tile.importantForAccessibility =
                if (editing) IMPORTANT_FOR_ACCESSIBILITY_YES
                else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            tile.contentDescription =
                if (newState.isPlus) context.getString(R.string.page_add)
                else context.getString(R.string.page_open, number)
            tile.setMoves(newState.canMoveBack, newState.canMoveForward)

            val shown = newState.hasButtons || newState.isLocked
            // What is there stays while it fades out.
            if (shown) {
                main.isVisible = newState.hasButtons
                main.isActivated = newState.isMain
                main.contentDescription =
                    context.getString(
                        if (newState.isMain) R.string.page_is_main else R.string.page_set_main,
                        number,
                    )
                move.isVisible = newState.hasMove
                move.isEnabled = newState.canMove
                move.contentDescription = context.getString(R.string.page_move, number)
                val canTidy = newState.hasButtons && workspace.canTidyPages(ids)
                // The focus would be lost with the button.
                if (!canTidy && tidy.isFocused) focusLater(this)
                tidy.isVisible = canTidy
                tidy.contentDescription = context.getString(R.string.page_tidy, number)
                remove.isVisible = newState.canRemove
                remove.contentDescription = context.getString(R.string.page_remove, number)
                locked.isVisible = newState.isLocked
                fitButtons()
            }
            fade(buttons, shown)
        }

        /** The buttons must not reach over the next page. */
        private fun fitButtons() {
            if (tileWidth == 0) return
            val views = listOf(main, move, tidy, remove)
            val count = views.count { it.isVisible }
            val size = HeaderButtons.fit(tileWidth, count, usualButtons, leastButtons)
            if (size == buttonSize) return
            buttonSize = size
            for (view in views) {
                view.updateLayoutParams<MarginLayoutParams> {
                    width = size.width
                    if (view !== main) marginStart = size.gap
                }
            }
        }

        private fun moveBy(step: Int) {
            val index = workspace.getPageIndexForScreenId(screenId)
            movePage(screenId, index + step * workspace.panelCount)
        }

        fun resize() {
            if (tileWidth == 0) return
            side = 0
            tile.layoutParams = LayoutParams(tileWidth, tileHeight)
            tile.radius = pageRadius * controller.layout.scale
            locked.maxWidth = tileWidth
            plus?.maxWidth = tileWidth - (2 * gap).toInt()
            fitButtons()
        }

        fun followPage() {
            if (!readBounds(ids)) return
            val newSide =
                if (pageRight < 0) -1 else if (pageLeft > this@HomeEditView.width) 1 else 0
            if (newSide != 0 && newSide == side) return
            side = newSide
            val centerX = (pageLeft + pageRight) / 2
            val y = (pageTop + pageBottom - tileHeight) / 2
            tile.x = centerX - tile.width / 2f
            tile.y = y
            buttons.x = centerX - buttons.width / 2f
            buttons.y = pageTop - gap - headerSize
        }
    }

    /** Stands for a page for the keyboard and screen readers. Touches go on to the page. */
    private class PageTile(
        context: Context,
        private val onFocused: () -> Unit,
        /** Moves the page by a number of places. */
        private val onMove: (Int) -> Unit,
    ) : FrameLayout(context) {
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = FOCUS_WIDTH_DP * resources.displayMetrics.density
                color = context.getColor(R.color.materialColorPrimary)
            }
        var radius = 0f
        private var canMoveBack = false
        private var canMoveForward = false

        init {
            defaultFocusHighlightEnabled = false
            setWillNotDraw(false)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = false

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (canMoveBack) info.addAction(moveAction(MOVE_BACK, R.string.page_move_back))
            if (canMoveForward) {
                info.addAction(moveAction(MOVE_FORWARD, R.string.page_move_forward))
            }
            if (!isLongClickable) return
            info.addAction(
                AccessibilityAction(
                    AccessibilityAction.ACTION_LONG_CLICK.id,
                    context.getString(R.string.select_items),
                )
            )
        }

        fun setMoves(back: Boolean, forward: Boolean) {
            if (canMoveBack == back && canMoveForward == forward) return
            canMoveBack = back
            canMoveForward = forward
            // A screen reader keeps the old actions otherwise.
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }

        private fun moveAction(id: Int, label: Int) =
            AccessibilityAction(id, context.getString(label))

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (action == MOVE_BACK || action == MOVE_FORWARD) {
                val canMove = if (action == MOVE_BACK) canMoveBack else canMoveForward
                if (canMove) onMove(if (action == MOVE_BACK) -1 else 1)
                return canMove
            }
            val done = super.performAccessibilityAction(action, arguments)
            if (done && action == ACTION_ACCESSIBILITY_FOCUS) onFocused()
            return done
        }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previous: Rect?) {
            super.onFocusChanged(gainFocus, direction, previous)
            invalidate()
            if (gainFocus) onFocused()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!isFocused) return
            val inset = paint.strokeWidth / 2
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, paint)
        }
    }

    companion object {
        private const val FOCUS_WIDTH_DP = 3
        private const val MIN_BUTTON_DP = 40
        private val MOVE_BACK = R.id.action_move_screen_backwards
        private val MOVE_FORWARD = R.id.action_move_screen_forwards
        private const val MIN_BUTTON_GAP_DP = 4

        /** Adds the view above the workspace and below everything that opens over it. */
        fun show(launcher: Launcher): View {
            val dragLayer = launcher.dragLayer
            val view = HomeEditView(launcher)
            dragLayer.addView(
                view,
                dragLayer.indexOfChild(launcher.workspace.pageIndicator) + 1,
                BaseDragLayer.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                    .apply { ignoreInsets = true },
            )
            return view
        }
    }
}
