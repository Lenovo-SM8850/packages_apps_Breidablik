/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
import android.icu.text.BreakIterator
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.updateLayoutParams
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_ACTION_POPUP
import com.android.launcher3.AbstractFloatingView.TYPE_OPTIONS_POPUP
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.homeedit.HomeEditController.Mode
import com.android.launcher3.homeedit.HomeEditLayout.Bounds
import com.android.launcher3.logging.StatsLogManager.LauncherEvent.IGNORE
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.PopupData
import com.android.launcher3.popup.WorkspaceLongPressOptions
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** An entry of a [HomeEditBar]. [description] is its full name if the label is shorter. */
internal class RowButton(
    val label: Int,
    val icon: Int,
    val description: Int = label,
    val onClick: (HomeEditRowButton) -> Unit,
)

/** An icon in a round container with its label below. */
internal class HomeEditRowButton(context: Context, attrs: AttributeSet?) :
    LinearLayout(context, attrs) {

    lateinit var icon: HomeEditButton
        private set

    lateinit var label: TextView
        private set

    override fun onFinishInflate() {
        super.onFinishInflate()
        icon = requireViewById(R.id.home_edit_row_icon)
        label = requireViewById(R.id.home_edit_row_label)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    /** The least width at which the label takes no more than [lines], one or two, lines. */
    fun widthFor(lines: Int): Int {
        val text = label.text.toString()
        val paint = label.paint
        var width = paint.measureText(text)
        if (lines > 1) {
            val breaks = BreakIterator.getLineInstance()
            breaks.setText(text)
            var i = breaks.following(0)
            while (i != BreakIterator.DONE && i < text.length) {
                val first = paint.measureText(text.substring(0, i).trimEnd())
                width = min(width, max(first, paint.measureText(text.substring(i))))
                i = breaks.next()
            }
        }
        // Two more pixels, as glyphs can reach a little beyond the measured width.
        return ceil(width).toInt() + 2 + paddingLeft + paddingRight
    }

    private companion object {
        const val DISABLED_ALPHA = 0.38f
    }
}

/** Equal buttons beside each other, or below each other in a column. Scrolls if they need more. */
@SuppressLint("ViewConstructor")
internal open class HomeEditBar(private val launcher: Launcher, private val vertical: Boolean) :
    FrameLayout(launcher) {

    private val iconHeight = (ICON_HEIGHT_DP * resources.displayMetrics.density).toInt()

    private val cells =
        LinearLayout(launcher).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER
        }
    private val gap = resources.getDimensionPixelSize(R.dimen.home_edit_gap)
    private var areaWidth = 0
    private var areaHeight = 0
    private var labels: List<Int> = emptyList()

    var buttons: List<HomeEditRowButton> = emptyList()
        private set

    init {
        if (vertical) {
            val scroller = ScrollView(launcher)
            scroller.isFillViewport = true
            scroller.isVerticalScrollBarEnabled = false
            scroller.isVerticalFadingEdgeEnabled = true
            scroller.addView(cells, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(scroller, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            val scroller = HorizontalScrollView(launcher)
            scroller.isFillViewport = true
            scroller.isHorizontalScrollBarEnabled = false
            scroller.isHorizontalFadingEdgeEnabled = true
            scroller.addView(cells, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            addView(scroller, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    /** Leaves the buttons as they are, with the focus, if the same are there already. */
    fun show(items: List<RowButton>) {
        val newLabels = items.map { it.label }
        if (labels == newLabels) return
        labels = newLabels
        cells.removeAllViews()
        buttons =
            items.mapIndexed { i, item ->
                val button =
                    launcher.layoutInflater.inflate(R.layout.home_edit_row_button, cells, false)
                        as HomeEditRowButton
                button.icon.setImageResource(item.icon)
                button.icon.updateLayoutParams { height = iconHeight }
                button.label.setText(item.label)
                button.contentDescription = context.getString(item.description)
                button.setOnClickListener { item.onClick(button) }
                val params =
                    LinearLayout.LayoutParams(
                        WRAP_CONTENT,
                        if (vertical) WRAP_CONTENT else MATCH_PARENT,
                    )
                if (vertical && i > 0) params.topMargin = gap
                cells.addView(button, params)
                button
            }
        fit()
    }

    fun setEnabled(label: Int, enabled: Boolean) {
        buttonOf(label)?.isEnabled = enabled
    }

    protected fun buttonOf(label: Int) = buttons.getOrNull(labels.indexOf(label))

    fun resize(width: Int, height: Int) {
        areaWidth = width
        areaHeight = height
        fit()
    }

    private fun fit() {
        if (areaWidth == 0) return
        val label = buttons.firstOrNull()?.label ?: return
        val lines: Int
        val cellWidth: Int
        if (vertical) {
            lines = COLUMN_LABEL_LINES
            cellWidth = areaWidth
        } else {
            val margin = (label.layoutParams as MarginLayoutParams).topMargin
            val free = areaHeight - iconHeight - margin
            lines = if (free >= 2 * label.lineHeight) 2 else 1
            cellWidth = max(areaWidth / buttons.size, buttons.maxOf { it.widthFor(lines) })
        }
        for (button in buttons) {
            button.label.maxLines = lines
            button.updateLayoutParams { width = cellWidth }
        }
    }

    private companion object {
        const val COLUMN_LABEL_LINES = 3
        const val ICON_HEIGHT_DP = 56
    }
}

/**
 * The buttons of the small view: a row below the pages, or a column beside them where the dock is
 * at the side. While items are selected, [SelectionRow] stands there instead, or [PageStrip] while
 * a page is chosen for them or they are held. [PageStrip] also stands there while a page is moved.
 */
@SuppressLint("ViewConstructor", "RtlHardcoded")
class HomeEditRow(
    private val launcher: Launcher,
    val vertical: Boolean,
    private val isStable: () -> Boolean,
    /** Gets the screens of a page and those of the page whose place it takes. */
    onMovePage: (List<Int>, List<Int>) -> Unit,
    /** Gets the screens of the page that is no longer moved, to give it the focus. */
    private val onMoveClosed: (List<Int>) -> Unit,
) : FrameLayout(launcher) {

    private val controller = launcher.homeEditController
    private val density = resources.displayMetrics.density
    private val pagesBar = HomeEditBar(launcher, vertical)
    private val selectionRow =
        SelectionRow(launcher, vertical, ::choosePage) {
            isStable() && controller.mode == Mode.SELECTING && !isChoosingPage
        }
    private val pageStrip =
        PageStrip(launcher, vertical, { closeStrip() }, onMovePage) {
            isStable() &&
                when (controller.mode) {
                    Mode.PAGES -> isMovingPage
                    Mode.SELECTING -> isChoosingPage
                    Mode.NONE -> false
                }
        }

    private var isChoosingPage = false

    /** Whether a place is chosen for the page [PageStrip.moving]. */
    private var isMovingPage = false

    /** Whether the items are held and can be dropped on [pageStrip]. */
    private var isDropping = false

    private val isStripShown
        get() = isChoosingPage || isDropping || isMovingPage

    private val corners = FloatArray(4)
    private var pages: List<HomeEditPage> = emptyList()

    private var bounds: Bounds? = null
    private var pageAspect = 0f

    /** Where the row comes from, relative to its place. */
    private var distance = 0f

    /** The button whose menu is open. It keeps its pressed shape until the menu closes. */
    private var menuButton: HomeEditRowButton? = null
    private var menuShown = false
    private val menuTimeout = Runnable { if (!menuShown) releaseMenuButton() }

    /** The buttons that can be used in the present mode. */
    internal val buttons: List<View>
        get() =
            when (controller.mode) {
                Mode.PAGES -> if (isMovingPage) pageStrip.buttons else pagesBar.buttons
                Mode.SELECTING -> if (isChoosingPage) pageStrip.buttons else selectionRow.buttons
                Mode.NONE -> emptyList()
            }

    init {
        for (view in arrayOf(pagesBar, selectionRow, pageStrip)) {
            view.alpha = 0f
            view.visibility = INVISIBLE
            addView(view, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        }
        // Touches beside it are for the pages.
        pageStrip.updateLayoutParams {
            if (vertical) height = WRAP_CONTENT else width = WRAP_CONTENT
        }
    }

    override fun onDetachedFromWindow() {
        releaseMenuButton()
        super.onDetachedFromWindow()
    }

    fun place(layout: HomeEditLayout) {
        val newBounds = layout.row
        val tile = layout.tile
        val newAspect = if (tile.width > 0 && tile.height > 0) tile.width / tile.height else 1f
        if (bounds == newBounds && pageAspect == newAspect) return
        bounds = newBounds
        pageAspect = newAspect
        val fullWidth = newBounds.width.toInt()
        val barWidth = if (vertical) fullWidth else min(fullWidth, (MAX_WIDTH_DP * density).toInt())
        val height = newBounds.height.toInt()
        layoutParams =
            LayoutParams(fullWidth, height, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = newBounds.left.toInt()
                topMargin = newBounds.top.toInt()
            }
        val slide = SLIDE_DP * density
        distance = if (vertical && launcher.deviceProfile.isSeascape) -slide else slide
        for (bar in arrayOf(pagesBar, selectionRow)) {
            bar.updateLayoutParams { width = barWidth }
            bar.resize(barWidth, height)
        }
        // There can be many pages, so it may take the whole width.
        pageStrip.resize(fullWidth, height, newAspect)
    }

    /** Called for every frame with how far the row is shown. */
    fun follow(progress: Float) {
        transitionAlpha = progress.coerceIn(0f, 1f)
        val offset = (1 - progress) * distance
        if (vertical) translationX = offset else translationY = offset
        if (isStripShown) pageStrip.markPage()
        if (menuButton == null) return
        if (isMenuOpen()) menuShown = true else if (menuShown) releaseMenuButton()
    }

    private fun isMenuOpen() =
        AbstractFloatingView.getOpenView<AbstractFloatingView>(
            launcher,
            TYPE_OPTIONS_POPUP or TYPE_ACTION_POPUP,
        ) != null

    private fun releaseMenuButton() {
        removeCallbacks(menuTimeout)
        menuButton?.icon?.keepsPressedShape = false
        menuButton = null
        menuShown = false
    }

    fun bind() {
        val mode = controller.mode
        if (mode != Mode.SELECTING || !launcher.workspaceSelection.showMove) {
            isChoosingPage = false
            isDropping = false
        }
        if (mode != Mode.PAGES) stopMovingPage()
        if (mode == Mode.NONE) return
        pagesBar.show(pageButtons())
        bindSelection()
        showBar()
    }

    private fun showBar() {
        fade(pagesBar, controller.mode == Mode.PAGES && !isStripShown)
        fade(selectionRow, controller.mode == Mode.SELECTING && !isStripShown)
        fade(pageStrip, isStripShown)
    }

    /** Sets what [pageStrip] shows, whether it is open or not. */
    fun bindPages(newPages: List<HomeEditPage>) {
        pages = newPages
        // The page can be gone or locked by now, or be the only one.
        if (isMovingPage && pages.none { it.hasMove && it.screenIds == pageStrip.moving }) {
            closeStrip()
        }
        if (isStripShown) pageStrip.bind(pages)
    }

    private fun choosePage() {
        isChoosingPage = true
        openStrip(moving = null)
    }

    /** Shows [pageStrip] to choose the new place of a page. */
    fun startMovingPage(screenIds: List<Int>) {
        if (controller.mode != Mode.PAGES) return
        if (isMovingPage && pageStrip.moving == screenIds) return
        isMovingPage = true
        openStrip(screenIds)
    }

    /** The page can also be moved without the strip, which can be open for another one. */
    fun onPageMoved(screenId: Int) {
        if (isMovingPage && pageStrip.moving?.first() == screenId) pageStrip.onPageMoved()
    }

    /** Puts a page that was dropped on another place back. */
    fun onPageNotMoved() = pageStrip.onPageNotMoved()

    /** Puts a page that is held back. The strip stays open. */
    fun cancelPageDrag() = pageStrip.cancelDrag()

    private fun stopMovingPage() {
        isMovingPage = false
        pageStrip.stopDrag()
    }

    private fun openStrip(moving: List<Int>?) {
        pageStrip.setMoving(moving)
        pageStrip.showClose(true)
        pageStrip.bind(pages)
        showBar()
        // The tiles have no place before the next layout.
        post { if (isChoosingPage || isMovingPage) pageStrip.focusPage() }
    }

    /** Returns whether a page or a place for one was being chosen. */
    fun closeStrip(): Boolean {
        if (isMovingPage) {
            stopMovingPage()
            showBar()
            pageStrip.moving?.let(onMoveClosed)
            return true
        }
        if (!isChoosingPage) return false
        isChoosingPage = false
        showBar()
        post { if (selectionRow.isShown) selectionRow.focusChoosePage() }
        return true
    }

    /** The pages to drop the held items on. Null if the finger is on none. */
    internal val dropScreenIds: List<Int>?
        get() = if (isDropping) pageStrip.target?.screenIds else null

    /** Shows [pageStrip] while the selected items are held. */
    fun startDropping() {
        if (controller.mode != Mode.SELECTING || !launcher.workspaceSelection.showMove) return
        isDropping = true
        // It stays as it is if it was open already.
        if (isChoosingPage) return
        pageStrip.setMoving(null)
        pageStrip.showClose(false)
        pageStrip.bind(pages)
        showBar()
        // The tiles have no place before the next layout.
        post { if (isDropping) pageStrip.showPage() }
    }

    /** Returns whether a point of the drag layer is in [pageStrip], and marks the tile there. */
    fun aimDrop(x: Float, y: Float, canScroll: Boolean): Boolean {
        if (!isDropping || !isAttachedToWindow) return false
        corners[0] = x
        corners[1] = y
        launcher.dragLayer.mapCoordInSelfToDescendant(pageStrip, corners)
        val isInside =
            corners[0] >= 0 &&
                corners[1] >= 0 &&
                corners[0] < pageStrip.width &&
                corners[1] < pageStrip.height
        if (isInside) pageStrip.aim(corners[0], corners[1], canScroll) else pageStrip.stopAiming()
        return isInside
    }

    /** Reads the bounds of [pageStrip] in the drag layer. */
    fun readStripBounds(out: RectF) {
        corners[0] = 0f
        corners[1] = 0f
        corners[2] = pageStrip.width.toFloat()
        corners[3] = pageStrip.height.toFloat()
        launcher.dragLayer.getDescendantCoordRelativeToSelf(pageStrip, corners)
        out.set(corners[0], corners[1], corners[2], corners[3])
    }

    fun stopDropping() {
        pageStrip.stopAiming()
        if (!isDropping) return
        isDropping = false
        showBar()
    }

    /** Keeps the last buttons while the selection fades out. */
    fun bindSelection() {
        if (controller.mode != Mode.SELECTING) return
        selectionRow.bind()
        if (isStripShown) pageStrip.bind(pages)
    }

    fun focusSelection() = selectionRow.focusFirst()

    private fun pageButtons(): List<RowButton> {
        val options = WorkspaceLongPressOptions.getForRow(launcher)
        val buttons =
            options.row.map { item ->
                when (item.labelResId) {
                    R.string.styles_wallpaper_button_text ->
                        pageButton(item, R.string.home_edit_wallpaper) { openWallpapers(item, it) }
                    // The widget list lets its items be dragged only over the usual home screen.
                    R.string.widget_button_text ->
                        pageButton(item, item.labelResId) { controller.exitThen { start(item) } }
                    R.string.settings_button_text ->
                        pageButton(item, R.string.home_edit_settings) { start(item) }
                    else -> pageButton(item, item.labelResId) { start(item) }
                }
            }
        if (options.more.isEmpty()) return buttons
        return buttons +
            RowButton(R.string.home_edit_more, R.drawable.ic_more_horiz_24) {
                if (canClick()) openAbove(it) { x, y -> launcher.showOptions(x, y, moreOptions()) }
            }
    }

    private fun moreOptions() = WorkspaceLongPressOptions.getForRow(launcher).more

    private fun pageButton(item: PopupData, label: Int, onClick: (HomeEditRowButton) -> Unit) =
        RowButton(label, item.iconResId, item.labelResId) { if (canClick()) onClick(it) }

    private fun canClick() =
        isStable() &&
            controller.mode == Mode.PAGES &&
            !isMovingPage &&
            menuButton == null &&
            !isMenuOpen()

    private fun start(item: PopupData) {
        if (item.eventId != IGNORE) launcher.statsLogManager.logger().log(item.eventId)
        item.popupAction(launcher, ItemInfo(), launcher.dragLayer)
    }

    private fun openWallpapers(item: PopupData, button: HomeEditRowButton) {
        // The entry itself says why, if the administrator does not allow it.
        if (!Utilities.isWallpaperAllowed(launcher)) {
            start(item)
            return
        }
        openAbove(button) { x, y ->
            if (!launcher.showWallpaperOptions(x, y, item)) {
                releaseMenuButton()
                start(item)
            }
        }
    }

    private inline fun openAbove(button: HomeEditRowButton, open: (Float, Float) -> Unit) {
        val point = floatArrayOf(button.icon.width / 2f, 0f)
        launcher.dragLayer.getDescendantCoordRelativeToSelf(button.icon, point)
        button.icon.keepsPressedShape = true
        menuButton = button
        postDelayed(menuTimeout, MENU_TIMEOUT_MS)
        open(point[0], point[1])
    }

    private companion object {
        const val MAX_WIDTH_DP = 480
        const val SLIDE_DP = 40
        const val MENU_TIMEOUT_MS = 1000L
    }
}
