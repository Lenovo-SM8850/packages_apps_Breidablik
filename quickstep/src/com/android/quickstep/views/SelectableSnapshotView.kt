/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.android.launcher3.R
import com.android.launcher3.Utilities.mapRange
import com.android.quickstep.util.SelectableContent
import com.android.quickstep.util.TaskCornerRadius
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Shows the snapshot of a task, and lets the user select the words or an image on it. */
class SelectableSnapshotView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    /** Called after the user changed [selection]. */
    var onSelectionChanged: (() -> Unit)? = null

    var bitmap: Bitmap? = null
        private set

    /** The selected words in reading order, or one image. */
    var selection: List<SelectableContent> = emptyList()
        private set

    /** Moves the snapshot from its place in recents, at 0, to its place in this view, at 1. */
    var openProgress = 0f
        set(value) {
            field = value
            invalidate()
        }

    private var contents: List<SelectableContent> = emptyList()
    private var words: List<SelectableContent> = emptyList()
    private var firstWord = NO_WORD
    private var isSelecting = false
    private var selectionBeforeTouch: List<SelectableContent> = emptyList()

    /** Null to fade the snapshot in at its final place. */
    private var startBounds: RectF? = null
    private val endBounds = RectF()
    private val drawBounds = RectF()

    private val density = resources.displayMetrics.density
    private val touchSlop = TOUCH_SLOP_DP * density
    private val cornerRadius = TaskCornerRadius.get(context)
    private val clipPath = Path()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val accentColor = context.getColor(R.color.materialColorPrimary)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = accentColor
        }

    private val accessibilityHelper = ContentAccessibilityHelper()

    init {
        isFocusable = true
        ViewCompat.setAccessibilityDelegate(this, accessibilityHelper)
    }

    /**
     * Sets the snapshot to show.
     *
     * @param startBounds the place of the snapshot in recents, relative to this view.
     */
    fun setSnapshot(bitmap: Bitmap, startBounds: RectF?) {
        this.bitmap = bitmap
        this.startBounds = startBounds
        updateEndBounds()
        invalidate()
    }

    fun setContents(contents: List<SelectableContent>) {
        this.contents = contents
        words = contents.filterNot { it.isImage }
        accessibilityHelper.invalidateRoot()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateEndBounds()
        accessibilityHelper.invalidateRoot()
    }

    private fun updateEndBounds() {
        val bitmap = bitmap ?: return
        val availableWidth = (width - paddingLeft - paddingRight).toFloat()
        val availableHeight = (height - paddingTop - paddingBottom).toFloat()
        val scale = min(availableWidth / bitmap.width, availableHeight / bitmap.height)
        val left = paddingLeft + (availableWidth - bitmap.width * scale) / 2
        val top = paddingTop + (availableHeight - bitmap.height * scale) / 2
        endBounds.set(left, top, left + bitmap.width * scale, top + bitmap.height * scale)
    }

    override fun onDraw(canvas: Canvas) {
        val bitmap = bitmap ?: return
        if (endBounds.isEmpty) return
        val start = startBounds
        if (start == null) {
            drawBounds.set(endBounds)
            bitmapPaint.alpha = (openProgress * 255).toInt()
        } else {
            drawBounds.set(
                mapRange(openProgress, start.left, endBounds.left),
                mapRange(openProgress, start.top, endBounds.top),
                mapRange(openProgress, start.right, endBounds.right),
                mapRange(openProgress, start.bottom, endBounds.bottom),
            )
        }
        canvas.save()
        clipPath.rewind()
        clipPath.addRoundRect(drawBounds, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        canvas.drawBitmap(bitmap, null, drawBounds, bitmapPaint)
        if (openProgress == 1f) {
            drawContents(canvas, drawBounds.width() / bitmap.width)
        }
        canvas.restore()
    }

    private fun drawContents(canvas: Canvas, scale: Float) {
        canvas.translate(drawBounds.left, drawBounds.top)
        canvas.scale(scale, scale)
        val radius = HIGHLIGHT_RADIUS_DP * density / scale
        for (content in contents) {
            val isSelected = content in selection
            if (content.isImage) {
                strokePaint.strokeWidth = (if (isSelected) 3 else 1) * density / scale
                canvas.drawRoundRect(content.bounds, radius, radius, strokePaint)
                if (!isSelected) continue
            }
            fillPaint.color =
                ColorUtils.setAlphaComponent(
                    accentColor,
                    if (isSelected) SELECTED_ALPHA else HIGHLIGHT_ALPHA,
                )
            canvas.drawRect(content.bounds, fillPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bitmap = bitmap ?: return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            isSelecting = openProgress == 1f && contents.isNotEmpty()
            selectionBeforeTouch = selection
        }
        if (!isSelecting) return true
        val scale = endBounds.width() / bitmap.width
        val x = (event.x - endBounds.left) / scale
        val y = (event.y - endBounds.top) / scale
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                firstWord = nearestWord(x, y, touchSlop / scale)
                if (firstWord != NO_WORD) select(listOf(words[firstWord]))
            }
            MotionEvent.ACTION_MOVE ->
                if (firstWord != NO_WORD) {
                    val word = nearestWord(x, y, Float.MAX_VALUE)
                    select(words.subList(min(firstWord, word), max(firstWord, word) + 1))
                }
            // Only the first finger selects.
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == 0) isSelecting = false
            MotionEvent.ACTION_UP -> {
                isSelecting = false
                if (firstWord == NO_WORD) {
                    // Images can contain each other.
                    val image =
                        contents
                            .filter { it.isImage && it.bounds.contains(x, y) }
                            .minByOrNull { it.bounds.width() * it.bounds.height() }
                    select(listOfNotNull(image))
                }
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                isSelecting = false
                select(selectionBeforeTouch)
            }
        }
        return true
    }

    /** Returns the index of the word closest to a point of the snapshot. */
    private fun nearestWord(x: Float, y: Float, maxDistance: Float): Int {
        val index = words.indices.minByOrNull { words[it].bounds.distanceTo(x, y) }
        return if (index != null && words[index].bounds.distanceTo(x, y) <= maxDistance) index
        else NO_WORD
    }

    private fun RectF.distanceTo(x: Float, y: Float) =
        hypot(max(0f, max(left - x, x - right)), max(0f, max(top - y, y - bottom)))

    private fun select(newSelection: List<SelectableContent>) {
        if (selection == newSelection) return
        selection = newSelection.toList()
        invalidate()
        onSelectionChanged?.invoke()
    }

    override fun dispatchHoverEvent(event: MotionEvent) =
        accessibilityHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent) =
        accessibilityHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previousRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previousRect)
        accessibilityHelper.onFocusChanged(gainFocus, direction, previousRect)
    }

    /** Offers every word and image to accessibility services and to the keyboard. */
    private inner class ContentAccessibilityHelper : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val index =
                contents.indices
                    .filter { boundsInView(contents[it]).contains(x.toInt(), y.toInt()) }
                    .minByOrNull { contents[it].bounds.width() * contents[it].bounds.height() }
            return index ?: INVALID_ID
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            ids.addAll(contents.indices)
        }

        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val content = contents.getOrNull(id)
            // The helper asks for nodes that are already gone, and needs a description for them.
            node.contentDescription =
                content?.text?.trim()
                    ?: resources.getString(R.string.recents_select_image_description)
            node.setBoundsInParent(content?.let(::boundsInView) ?: Rect(0, 0, 1, 1))
            node.isSelected = content != null && content in selection
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            val content = contents.getOrNull(id)
            if (action != AccessibilityNodeInfo.ACTION_CLICK || content == null) return false
            select(listOf(content))
            invalidateRoot()
            return true
        }

        private fun boundsInView(content: SelectableContent): Rect {
            val scale = endBounds.width() / (bitmap?.width ?: return Rect(0, 0, 1, 1))
            return Rect().also {
                RectF(
                        endBounds.left + content.bounds.left * scale,
                        endBounds.top + content.bounds.top * scale,
                        endBounds.left + content.bounds.right * scale,
                        endBounds.top + content.bounds.bottom * scale,
                    )
                    .roundOut(it)
            }
        }
    }

    private companion object {
        const val NO_WORD = -1
        const val TOUCH_SLOP_DP = 8
        const val HIGHLIGHT_RADIUS_DP = 4
        const val HIGHLIGHT_ALPHA = 0x26
        const val SELECTED_ALPHA = 0x73
    }
}
