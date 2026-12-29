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
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.updateLayoutParams
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import kotlin.math.max
import kotlin.math.min

/**
 * The pages that the selected items can be moved to, beside each other, or below each other in a
 * column. Stands in the place of [SelectionRow] and scrolls if the pages need more.
 */
@SuppressLint("ViewConstructor")
internal class PageStrip(
    private val launcher: Launcher,
    private val vertical: Boolean,
    onClose: () -> Unit,
    private val isReady: () -> Boolean,
) : LinearLayout(launcher) {

    private val workspace = launcher.workspace
    private val actions = launcher.workspaceSelection
    private val gap = resources.getDimensionPixelSize(R.dimen.home_edit_gap)
    private val maxPreviewHeight =
        resources.getDimensionPixelSize(R.dimen.home_edit_page_preview_height)

    private val close =
        (launcher.layoutInflater.inflate(R.layout.home_edit_row_button, this, false)
                as HomeEditRowButton)
            .apply {
                icon.setImageResource(R.drawable.ic_gm_close_24)
                label.setText(android.R.string.cancel)
                label.maxLines = 1
                contentDescription = label.text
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

    private var previewWidth = 0
    private var previewHeight = 0

    var tiles: List<PageStripTile> = emptyList()
        private set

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
            addView(close, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(scroller, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
    }

    /** [aspect] is the width of a page, or of both beside each other, as a part of its height. */
    fun resize(width: Int, height: Int, aspect: Float) {
        val side = gap / 2
        if (vertical) {
            previewWidth = min((width - 2 * side).toFloat(), maxPreviewHeight * aspect).toInt()
            previewHeight = (previewWidth / aspect).toInt()
        } else {
            val labelMargin = (close.label.layoutParams as LayoutParams).topMargin
            val labelHeight = close.label.lineHeight + labelMargin
            previewHeight = min(maxPreviewHeight, height - labelHeight)
            previewWidth = (previewHeight * aspect).toInt()
            // A long word must not take the room of the pages.
            val minWidth = height * 2 / 3
            val closeWidth = close.widthFor(1).coerceIn(minWidth, max(width / 3, minWidth))
            close.updateLayoutParams { this.width = closeWidth }
        }
        tiles.forEach(::resize)
    }

    private fun resize(tile: PageStripTile) {
        tile.preview.updateLayoutParams {
            width = previewWidth
            height = previewHeight
        }
    }

    /** Keeps the tiles of the pages that are still there, with the focus. */
    fun bind(pages: List<HomeEditPage>) {
        val hadFocus = cells.hasFocus()
        val old = tiles.associateBy { it.screenIds }
        val shown = pages.map { old[it.screenIds] ?: createTile(it.screenIds) }
        tiles.filterNot(shown::contains).forEach(cells::removeView)
        tiles = shown
        shown.forEachIndexed { i, tile ->
            if (cells.getChildAt(i) !== tile) {
                cells.removeView(tile)
                cells.addView(tile, i)
            }
            if (vertical) {
                tile.updateLayoutParams<LayoutParams> { topMargin = if (i > 0) gap else 0 }
            }
            tile.bind(pages[i], actions.planFor(pages[i].screenIds)?.isFull == true, itemsOn(tile))
        }
        markPage()
        if (hadFocus && !cells.hasFocus()) post { if (isShown) focusPage() }
    }

    private fun createTile(screenIds: List<Int>): PageStripTile {
        val tile =
            launcher.layoutInflater.inflate(R.layout.home_edit_page_tile, cells, false)
                as PageStripTile
        tile.screenIds = screenIds
        tile.updateLayoutParams {
            if (vertical) width = LayoutParams.MATCH_PARENT else height = LayoutParams.MATCH_PARENT
        }
        tile.setOnClickListener { if (isReady()) actions.moveToPage(screenIds) }
        resize(tile)
        return tile
    }

    /** Marks the page in sight. Called for every frame. */
    fun markPage() {
        val index = workspace.nextPage / workspace.panelCount
        for (i in tiles.indices) {
            if (tiles[i].isSelected != (i == index)) tiles[i].isSelected = i == index
        }
    }

    /** Scrolls to the page in sight and moves the focus there. */
    fun focusPage() {
        val tile = tiles.find { it.isSelected } ?: tiles.firstOrNull() ?: return
        scroller.scrollTo(
            if (vertical) 0 else tile.left - (scroller.width - tile.width) / 2,
            if (vertical) tile.top - (scroller.height - tile.height) / 2 else 0,
        )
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
}

/** One page of a [PageStrip], with its number below. */
internal class PageStripTile(context: Context, attrs: AttributeSet?) :
    LinearLayout(context, attrs) {

    /** The page, or both in two panels. */
    var screenIds: List<Int> = emptyList()

    lateinit var preview: PagePreview
        private set

    private lateinit var number: TextView

    override fun onFinishInflate() {
        super.onFinishInflate()
        preview = requireViewById(R.id.home_edit_page_preview)
        number = requireViewById(R.id.home_edit_page_number)
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    fun bind(page: HomeEditPage, isFull: Boolean, items: List<PagePreview.Item>) {
        number.text =
            if (page.isPlus) null
            else NumberFormat.getIntegerInstance().format(page.number.toLong())
        contentDescription =
            if (page.isPlus) context.getString(R.string.page_move_new)
            else context.getString(R.string.page_move_to, page.number)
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
        if (isPressed || isFocused || android.R.attr.state_hovered in drawableState) {
            paint.alpha = if (isPressed || isFocused) PRESSED_ALPHA else HOVERED_ALPHA
            drawCard(canvas, 0f)
        }
        if (isFocused) {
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
