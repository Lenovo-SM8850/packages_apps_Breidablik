/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.icu.text.NumberFormat
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/** The [PageStrip] while items are held, to drop them on a page. Points are in the drag layer. */
internal interface PageDropTarget {
    /** The page, or both in two panels, that is marked. */
    val screenIds: List<Int>?

    /** Shows the strip, if the items can be moved to a page. */
    fun open()

    /**
     * Marks the page at a point and returns whether the strip is there. [canScroll] near its ends.
     * Called for every frame.
     */
    fun aim(x: Float, y: Float, canScroll: Boolean): Boolean

    fun readBounds(out: RectF)

    /** Brings back what was there before [open]. */
    fun close()
}

/**
 * The index of the child of [cells] at a point of [scroller], which shows a part of them, or -1. A
 * margin above a child belongs to it.
 */
internal fun childAt(scroller: View, cells: ViewGroup, x: Float, y: Float): Int {
    if (x < 0 || y < 0 || x >= scroller.width || y >= scroller.height) return -1
    val cellX = x + scroller.scrollX - cells.left
    val cellY = y + scroller.scrollY - cells.top
    for (i in 0 until cells.childCount) {
        val child = cells.getChildAt(i)
        val top = child.top - (child.layoutParams as ViewGroup.MarginLayoutParams).topMargin
        if (cellX >= child.left && cellX < child.right && cellY >= top && cellY < child.bottom) {
            return i
        }
    }
    return -1
}

/** From -1 at the start to 1 at the end of [size], and 0 farther than [edge] from both. */
internal fun scrollSpeed(position: Float, size: Int, edge: Float): Float {
    val zone = min(edge, size / 3f)
    return when {
        zone <= 0 -> 0f
        position < zone -> -min(1 - position / zone, 1f)
        position > size - zone -> min(1 - (size - position) / zone, 1f)
        else -> 0f
    }
}

/**
 * The pages that the selected items can be moved to, or the places that a page can be moved to,
 * beside each other, or below each other in a column. Stands in the place of the buttons and
 * scrolls if the pages need more. A page can also be held and dragged to its new place.
 */
@SuppressLint("ViewConstructor")
internal class PageStrip(
    private val launcher: Launcher,
    private val vertical: Boolean,
    onClose: () -> Unit,
    /** Gets the screens of [moving] and those of the page whose place it takes. */
    private val onMovePage: (List<Int>, List<Int>) -> Unit,
    private val isReady: () -> Boolean,
) : LinearLayout(launcher) {

    private val workspace = launcher.workspace
    private val actions = launcher.workspaceSelection
    private val density = resources.displayMetrics.density
    private val gap = resources.getDimensionPixelSize(R.dimen.home_edit_gap)
    private val maxPreviewHeight =
        resources.getDimensionPixelSize(R.dimen.home_edit_page_preview_height)

    private val close =
        (launcher.layoutInflater.inflate(R.layout.home_edit_row_button, this, false)
                as HomeEditRowButton)
            .apply {
                label.maxLines = 1
                setOnClickListener { if (isReady()) onClose() }
            }
    private val cells =
        LinearLayout(launcher).apply {
            orientation = if (vertical) VERTICAL else HORIZONTAL
            isBaselineAligned = false
        }
    private val scroller: FrameLayout =
        if (vertical) {
            ScrollView(launcher).apply {
                isVerticalScrollBarEnabled = false
                isVerticalFadingEdgeEnabled = true
            }
        } else {
            HorizontalScrollView(launcher).apply {
                isHorizontalScrollBarEnabled = false
                isHorizontalFadingEdgeEnabled = true
            }
        }

    private var areaWidth = 0
    private var areaHeight = 0
    private var previewWidth = 0
    private var previewHeight = 0

    /** The screens of the page that is moved. Null if the tiles are for the selected items. */
    var moving: List<Int>? = null
        private set

    private var pages: List<HomeEditPage> = emptyList()

    var tiles: List<PageStripTile> = emptyList()
        private set

    /** The tile under the finger that holds the items. */
    var target: PageStripTile? = null
        private set(value) {
            if (field === value) return
            field?.isActivated = false
            field = value
            value?.isActivated = true
        }

    /** Which way the strip scrolls under the finger, -1 or 1, and up to when it did or waits. */
    private var scrollSide = 0
    private var scrollTime = 0L

    private val drag =
        PageDrag(
            scroller,
            cells,
            vertical,
            scrollNear = {
                scrollNear(it)
                scrollSide != 0
            },
            onDrop = { choose(tiles[it].screenIds) },
        )

    /** Whether a long press can lift a tile: one finger, and the tiles are where it found them. */
    private var canLift = false

    /** Where the finger is along [scroller]. */
    private var fingerPosition = 0f

    /** From when a tile is lifted until the last finger is up, also if the drag ends before. */
    private var isDragGesture = false

    /** What can be focused, in order. */
    val buttons: List<View>
        get() = listOf<View>(close) + tiles

    init {
        orientation = if (vertical) VERTICAL else HORIZONTAL
        isBaselineAligned = false
        gravity = if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.BOTTOM
        if (vertical) {
            scroller.addView(cells, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(close, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(
                scroller,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = gap
                },
            )
        } else {
            scroller.addView(cells, LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
            addView(
                close,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = gap / 2
                },
            )
            addView(scroller, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        setDone(false)
    }

    /** Sets what the tiles are for, before [bind]. */
    fun setMoving(screenIds: List<Int>?) {
        drag.reset()
        scrollSide = 0
        moving = screenIds
        setDone(false)
    }

    /** Nothing is left to cancel once a page was moved. */
    private fun setDone(done: Boolean) {
        close.icon.setImageResource(if (done) R.drawable.ic_tick else R.drawable.ic_gm_close_24)
        close.label.setText(if (done) R.string.home_edit_done else android.R.string.cancel)
        close.contentDescription = close.label.text
        fitClose()
    }

    fun onPageMoved() {
        setDone(true)
        // The tile has its new place after the next layout.
        if (hasTileFocus()) post { if (isShown) focusPage() }
    }

    fun showClose(show: Boolean) {
        close.visibility = if (show) VISIBLE else GONE
    }

    /** [aspect] is the width of a page, or of both beside each other, as a part of its height. */
    fun resize(width: Int, height: Int, aspect: Float) {
        drag.reset()
        canLift = false
        val side = gap / 2
        areaWidth = width
        areaHeight = height
        if (vertical) {
            previewWidth = min((width - 2 * side).toFloat(), maxPreviewHeight * aspect).toInt()
            previewHeight = (previewWidth / aspect).toInt()
        } else {
            val labelMargin = (close.label.layoutParams as LayoutParams).topMargin
            val labelHeight = close.label.lineHeight + labelMargin
            previewHeight = min(maxPreviewHeight, height - labelHeight)
            previewWidth = (previewHeight * aspect).toInt()
            fitClose()
        }
        tiles.forEach(::resize)
    }

    private fun fitClose() {
        if (vertical || areaWidth == 0) return
        // A long word must not take the room of the pages.
        val minWidth = areaHeight * 2 / 3
        val closeWidth = close.widthFor(1).coerceIn(minWidth, max(areaWidth / 3, minWidth))
        close.updateLayoutParams { width = closeWidth }
    }

    private fun resize(tile: PageStripTile) {
        tile.preview.updateLayoutParams {
            width = previewWidth
            height = previewHeight
        }
    }

    /** Keeps the tiles of the pages that are still there, with the focus. */
    fun bind(newPages: List<HomeEditPage>) {
        val hadFocus = hasTileFocus()
        // No page can be moved behind the one that adds pages.
        pages = if (moving == null) newPages else newPages.filterNot { it.isPlus }
        val old = tiles.associateBy { it.screenIds }
        val shown = pages.map { old[it.screenIds] ?: createTile(it.screenIds) }
        if (shown != tiles) canLift = false
        drag.onReorder(shown)
        tiles.filterNot(shown::contains).forEach(cells::removeView)
        tiles = shown
        if (target !in shown) target = null
        shown.forEachIndexed { i, tile ->
            if (cells.getChildAt(i) !== tile) {
                cells.removeView(tile)
                cells.addView(tile, i)
            }
            if (vertical) {
                tile.updateLayoutParams<LayoutParams> { topMargin = if (i > 0) gap else 0 }
            }
            val ids = pages[i].screenIds
            val isFull = moving == null && actions.planFor(ids)?.isFull == true
            tile.bind(pages[i], isFull, itemsOn(tile), isMoving = ids == moving)
            // The items that are selected have no use for it.
            tile.isLongClickable = moving != null
        }
        markPage()
        if (hadFocus && !hasTileFocus()) post { if (isShown) focusPage() }
    }

    /** Of the keyboard or of a screen reader. */
    private fun hasTileFocus() = cells.hasFocus() || tiles.any { it.isAccessibilityFocused }

    private fun createTile(screenIds: List<Int>): PageStripTile {
        val tile =
            launcher.layoutInflater.inflate(R.layout.home_edit_page_tile, cells, false)
                as PageStripTile
        tile.screenIds = screenIds
        tile.updateLayoutParams {
            if (vertical) width = LayoutParams.MATCH_PARENT else height = LayoutParams.MATCH_PARENT
        }
        // The room between the tiles belongs to them, so that a held item is always over one.
        if (!vertical) tile.updatePadding(left = gap, right = gap)
        tile.setOnClickListener { if (isReady() && !drag.isBusy) choose(screenIds) }
        tile.setOnLongClickListener { lift(tile) }
        resize(tile)
        return tile
    }

    private fun choose(screenIds: List<Int>) {
        val page = moving
        if (page == null) actions.moveToPage(screenIds)
        else if (page != screenIds) onMovePage(page, screenIds)
    }

    /** Makes a page the one that is moved, and lets it follow the finger. */
    private fun lift(tile: PageStripTile): Boolean {
        // A long press of a key or of a screen reader has no finger that could move the tile.
        if (moving == null || !canLift || drag.isBusy || !isReady()) return false
        isDragGesture = true
        parent.requestDisallowInterceptTouchEvent(true)
        moving = tile.screenIds
        bind(pages)
        scrollSide = 0
        drag.lift(tile, fingerPosition)
        return true
    }

    /** Lets the tiles slide back after a drop. A tile that is held now has no part in it. */
    fun onPageNotMoved() {
        if (!drag.isHeld) drag.cancel()
    }

    /** Lets the tiles slide back if one is held. After a drop the pages can still follow. */
    fun cancelDrag() {
        canLift = false
        if (drag.isHeld) drag.cancel()
    }

    /** The same at once. */
    fun stopDrag() {
        if (drag.isHeld) drag.reset()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            isDragGesture = false
            canLift = true
            stopDrag()
        }
        fingerPosition = if (vertical) ev.y - scroller.top else ev.x - scroller.left
        if (isDragGesture && drag.isHeld) dragBy(ev)
        val isHandled = super.dispatchTouchEvent(ev)
        val isOver = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        if (!isHandled || isOver || action == MotionEvent.ACTION_POINTER_DOWN) canLift = false
        return isHandled
    }

    private fun dragBy(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> drag.moveTo(fingerPosition)
            MotionEvent.ACTION_UP ->
                // Such as a palm.
                if ((ev.flags and MotionEvent.FLAG_CANCELED) != 0) {
                    drag.cancel()
                } else {
                    drag.moveTo(fingerPosition)
                    drag.drop()
                }
            else -> drag.cancel()
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent) =
        isDragGesture || super.onInterceptTouchEvent(ev)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent) = isDragGesture || super.onTouchEvent(ev)

    override fun onDetachedFromWindow() {
        drag.reset()
        isDragGesture = false
        super.onDetachedFromWindow()
    }

    /** Marks the page that is moved, or the page in sight. Called for every frame. */
    fun markPage() {
        val index = workspace.nextPage / workspace.panelCount
        for (i in tiles.indices) {
            val isMarked = if (moving == null) i == index else tiles[i].isMoving
            if (tiles[i].isSelected != isMarked) tiles[i].isSelected = isMarked
        }
    }

    /** Marks the tile at a point of this view, and scrolls near the ends. */
    fun aim(x: Float, y: Float, canScroll: Boolean) {
        val scrollerX = x - scroller.left
        val scrollerY = y - scroller.top
        if (canScroll) scrollNear(if (vertical) scrollerY else scrollerX)
        target = tiles.getOrNull(childAt(scroller, cells, scrollerX, scrollerY))
    }

    fun stopAiming() {
        target = null
        scrollSide = 0
    }

    private fun scrollNear(position: Float) {
        val size = if (vertical) scroller.height else scroller.width
        val speed = scrollSpeed(position, size, SCROLL_EDGE_DP * density)
        val side = speed.sign.toInt()
        val now = SystemClock.uptimeMillis()
        if (side != scrollSide) {
            scrollSide = side
            // Leaves time to drop the items on the first or last tile in sight.
            scrollTime = now + SCROLL_DELAY_MS
        }
        if (side == 0 || now <= scrollTime) return
        val step = (speed * SCROLL_DP_PER_MS * density * (now - scrollTime)).roundToInt()
        if (step == 0) return
        scrollTime = now
        scroller.scrollBy(if (vertical) 0 else step, if (vertical) step else 0)
    }

    /** Scrolls to the marked page, and returns its tile. */
    fun showPage(): PageStripTile? {
        val tile = tiles.find { it.isSelected } ?: tiles.firstOrNull() ?: return null
        scroller.scrollTo(
            if (vertical) 0 else tile.left - (scroller.width - tile.width) / 2,
            if (vertical) tile.top - (scroller.height - tile.height) / 2 else 0,
        )
        return tile
    }

    /** Scrolls to the marked page and moves the focus there. */
    fun focusPage() {
        val tile = showPage() ?: return
        if (!isInTouchMode) tile.requestFocus()
        tile.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
    }

    private fun itemsOn(tile: PageStripTile): List<PagePreview.Item> {
        val panels = tile.screenIds.mapNotNull(workspace::getScreenWithId).sortedBy { it.left }
        return panels.flatMapIndexed { i, panel ->
            val container = panel.shortcutsAndWidgets
            val isMirrored = container.invertLayoutHorizontally()
            (0 until container.childCount).mapNotNull { child ->
                val lp = container.getChildAt(child).layoutParams as? CellLayoutLayoutParams
                lp?.let {
                    val x = if (isMirrored) panel.countX - lp.cellX - lp.cellHSpan else lp.cellX
                    val columns = panels.size * panel.countX.toFloat()
                    val left = (i * panel.countX + x) / columns
                    val top = lp.cellY / panel.countY.toFloat()
                    PagePreview.Item(
                        RectF(
                            left,
                            top,
                            left + lp.cellHSpan / columns,
                            top + lp.cellVSpan / panel.countY.toFloat(),
                        ),
                        isIcon = lp.cellHSpan == 1 && lp.cellVSpan == 1,
                    )
                }
            }
        }
    }

    private companion object {
        const val SCROLL_EDGE_DP = 40
        const val SCROLL_DELAY_MS = 300L
        const val SCROLL_DP_PER_MS = 0.6f
    }
}

/** One page of a [PageStrip], with its number below. */
internal class PageStripTile(context: Context, attrs: AttributeSet?) :
    LinearLayout(context, attrs) {

    /** The page, or both in two panels. */
    var screenIds: List<Int> = emptyList()

    /** Whether this is the page that is moved. */
    var isMoving = false
        private set

    lateinit var preview: PagePreview
        private set

    private lateinit var number: TextView

    override fun onFinishInflate() {
        super.onFinishInflate()
        preview = requireViewById(R.id.home_edit_page_preview)
        number = requireViewById(R.id.home_edit_page_number)
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    // A long press does nothing without a finger that moves the tile.
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isLongClickable = false
        info.removeAction(AccessibilityAction.ACTION_LONG_CLICK)
    }

    fun bind(
        page: HomeEditPage,
        isFull: Boolean,
        items: List<PagePreview.Item>,
        isMoving: Boolean = false,
    ) {
        this.isMoving = isMoving
        number.text =
            if (page.isPlus) null
            else NumberFormat.getIntegerInstance().format(page.number.toLong())
        contentDescription =
            when {
                page.isPlus -> context.getString(R.string.page_move_new)
                isMoving -> context.getString(R.string.page_moving, page.number)
                else -> context.getString(R.string.page_move_to, page.number)
            }
        stateDescription = if (isFull) context.getString(R.string.page_full) else null
        preview.show(items, page.isPlus, isFull)
    }
}

/** A small page with a shape for each item. */
internal class PagePreview(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    /** [bounds] are parts of the size of the page. */
    data class Item(val bounds: RectF, val isIcon: Boolean)

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val plus = context.getDrawable(R.drawable.home_edit_plus)!!.mutate()
    private val full = context.getDrawable(R.drawable.ic_block_no_shadow)!!.mutate()

    private var items: List<Item> = emptyList()
    private var isPlus = false
    private var isFull = false

    fun show(newItems: List<Item>, newPlus: Boolean, newFull: Boolean) {
        if (items == newItems && isPlus == newPlus && isFull == newFull) return
        items = newItems
        isPlus = newPlus
        isFull = newFull
        invalidate()
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val card: Int
        val content: Int
        when {
            isSelected -> {
                card = context.getColor(R.color.materialColorPrimary)
                content = context.getColor(R.color.materialColorOnPrimary)
            }
            isPlus -> {
                card = context.getColor(R.color.materialColorPrimaryContainer)
                content = context.getColor(R.color.materialColorOnPrimaryContainer)
            }
            else -> {
                card = context.getColor(R.color.materialColorSurfaceContainerHigh)
                content = context.getColor(R.color.materialColorOnSurfaceVariant)
            }
        }
        paint.style = Paint.Style.FILL
        paint.color = card
        drawCard(canvas, 0f)

        paint.color = content
        if (isFull) paint.alpha = FULL_ALPHA
        items.forEach { drawItem(canvas, it) }
        if (isPlus) {
            drawIcon(canvas, plus, content)
        } else if (isFull) {
            paint.color = card
            canvas.drawCircle(width / 2f, height / 2f, FULL_RADIUS_DP * density, paint)
            drawIcon(canvas, full, content)
        }

        paint.color = content
        val isPressed = android.R.attr.state_pressed in drawableState
        val isFocused = android.R.attr.state_focused in drawableState
        // The held items would go here, or it is held itself. The finger hides all but the edge.
        val isTarget = isActivated
        if (isTarget && !isSelected) paint.color = context.getColor(R.color.materialColorPrimary)
        if (isTarget || isPressed || isFocused || android.R.attr.state_hovered in drawableState) {
            paint.alpha = if (isTarget || isPressed || isFocused) PRESSED_ALPHA else HOVERED_ALPHA
            drawCard(canvas, 0f)
        }
        if (isTarget || isFocused) {
            paint.alpha = 255
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = FOCUS_WIDTH_DP * density
            drawCard(canvas, paint.strokeWidth)
        }
    }

    private fun drawCard(canvas: Canvas, inset: Float) {
        val radius = (RADIUS_DP * density - inset).coerceAtLeast(0f)
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, paint)
    }

    private fun drawItem(canvas: Canvas, item: Item) {
        val padding = PADDING_DP * density
        val areaWidth = width - 2 * padding
        val areaHeight = height - 2 * padding
        rect.set(
            padding + item.bounds.left * areaWidth,
            padding + item.bounds.top * areaHeight,
            padding + item.bounds.right * areaWidth,
            padding + item.bounds.bottom * areaHeight,
        )
        if (item.isIcon) {
            val half = min(rect.width(), rect.height()) * ICON_PART / 2
            val centerX = rect.centerX()
            val centerY = rect.centerY()
            rect.set(centerX - half, centerY - half, centerX + half, centerY + half)
        } else {
            rect.inset(density, density)
        }
        val radius = min(min(rect.width(), rect.height()) / 2, ITEM_RADIUS_DP * density)
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    private fun drawIcon(canvas: Canvas, icon: Drawable, color: Int) {
        val half = (ICON_DP * density / 2).toInt()
        val centerX = width / 2
        val centerY = height / 2
        icon.setBounds(centerX - half, centerY - half, centerX + half, centerY + half)
        icon.setTint(color)
        icon.draw(canvas)
    }

    private companion object {
        const val RADIUS_DP = 12f
        const val PADDING_DP = 5f
        const val ITEM_RADIUS_DP = 4f
        const val ICON_PART = 0.75f
        const val ICON_DP = 20
        const val FULL_RADIUS_DP = 14f
        const val FULL_ALPHA = 97
        const val FOCUS_WIDTH_DP = 3
        const val PRESSED_ALPHA = 26
        const val HOVERED_ALPHA = 20
    }
}
