/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import androidx.core.animation.doOnEnd
import androidx.core.graphics.ColorUtils
import com.android.app.animation.Interpolators
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.Utilities.mapRange
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.WorkspaceSelectionActions.Drop
import com.android.launcher3.anim.AnimatedFloat
import com.android.launcher3.dragndrop.DraggableView
import com.android.launcher3.icons.BitmapRenderer
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.BaseDragLayer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the selected items while they are moved. They gather under the finger, and spread out again
 * to their new places, or to the old ones if there is no room.
 */
@SuppressLint("ViewConstructor")
internal class SelectionDragView(
    private val launcher: Launcher,
    items: List<View>,
    private val pageTarget: PageDropTarget?,
    private val onRemoved: () -> Unit,
) : View(launcher) {

    private val workspace = launcher.workspace
    private val actions = launcher.workspaceSelection
    private val dragLayer = launcher.dragLayer
    private val density = resources.displayMetrics.density
    private val rtl = Utilities.isRtl(resources)
    private val isFree = WorkspaceFreeMode.isEnabled(launcher)

    private val frame = Runnable { onFrame() }

    var isHeld = true
        private set

    private var releasing = false
    private var gathered = 0f
    private var animator: ValueAnimator? = null

    private var fingerX = 0f
    private var fingerY = 0f

    /** Whether the finger is on the strip of pages. */
    private var isOnStrip = false
    private val stripBounds = RectF()
    private val isStripAtSide = launcher.deviceProfile.isVerticalBarLayout

    /** How far the items stand off the strip, so that the page under the finger can be seen. */
    private val lift = AnimatedFloat()

    /** The center of the first icon while the items are gathered. */
    private var stackX = 0f
    private var stackY = 0f

    /** Which way the finger waits to turn the page, -1 or 1, and since when. */
    private var turnTo = 0
    private var turnSince = 0L

    private var target: Target? = null

    /** The finger on the page of [target]. */
    private var targetX = 0f
    private var targetY = 0f
    private var drop: Drop? = null

    private val corners = FloatArray(4)
    private val pageBounds = RectF()
    private val cellBounds = Rect()
    private val outline = RectF()
    private val outlineFill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                ColorUtils.setAlphaComponent(
                    launcher.getColor(R.color.materialColorPrimary),
                    OUTLINE_FILL_ALPHA,
                )
        }
    private val outlineStroke =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = OUTLINE_WIDTH_DP * density
            color = launcher.getColor(R.color.materialColorPrimary)
        }

    /** Where the held item would be put. */
    private data class Target(val page: CellLayout, val column: Int, val row: Int)

    /** An item as it looked when it was picked up. */
    private inner class Image(val item: View) {
        /** The icon without its label, in the view. */
        val icon = Rect()
        val bitmap: Bitmap
        val startX: Float
        val startY: Float
        val startScale: Float

        // Where it is drawn: the center of the icon.
        var x = 0f
        var y = 0f
        var scale = 1f

        init {
            (item as? DraggableView)?.getWorkspaceVisualDragBounds(icon)
            if (icon.isEmpty) icon.set(0, 0, item.width, item.height)
            val mark = (item as? SelectionMark.Host)?.selectionMark
            val markAlpha = mark?.alpha ?: 0f
            mark?.alpha = 0f
            bitmap =
                BitmapRenderer.createHardwareBitmap(
                    item.width.coerceAtLeast(1),
                    item.height.coerceAtLeast(1),
                ) {
                    item.draw(it)
                }
            mark?.alpha = markAlpha
            corners[0] = icon.exactCenterX()
            corners[1] = icon.exactCenterY()
            startScale = dragLayer.getDescendantCoordRelativeToSelf(item, corners)
            startX = corners[0]
            startY = corners[1]
        }

        /** Places it between the finger and where the item is in the workspace now. */
        fun follow(slot: Int) {
            val offset = minOf(slot, STACK_SIZE - 1) * STACK_OFFSET_DP * density
            val stackScale = images[0].startScale * STACK_SCALE
            val slotX = stackX + if (rtl) -offset else offset
            val slotY = stackY - offset
            var homeX = startX
            var homeY = startY
            var homeScale = startScale
            if (item.isAttachedToWindow && item.width > 0) {
                val icon = if (releasing) currentIcon() else icon
                corners[0] = icon.exactCenterX()
                corners[1] = icon.exactCenterY()
                homeScale = dragLayer.getDescendantCoordRelativeToSelf(item, corners)
                // A large icon can have become smaller.
                homeScale *= icon.width() / this.icon.width().toFloat()
                homeX = corners[0]
                homeY = corners[1]
            }
            x = mapRange(gathered, homeX, slotX)
            y = mapRange(gathered, homeY, slotY)
            val size = icon.width().coerceAtLeast(1)
            scale = mapRange(gathered, homeScale, stackScale * images[0].icon.width() / size)
        }

        private fun currentIcon(): Rect {
            (item as? DraggableView)?.getWorkspaceVisualDragBounds(cellBounds)
            return if (cellBounds.isEmpty) icon else cellBounds
        }

        fun draw(canvas: Canvas, slot: Int) {
            val alpha = if (slot < STACK_SIZE) 1f else 1 - gathered
            canvas.save()
            canvas.translate(x, y)
            canvas.scale(scale, scale)
            canvas.translate(-icon.exactCenterX(), -icon.exactCenterY())
            // The labels would lie over the other icons.
            drawPart(canvas, 0, icon.bottom, alpha)
            drawPart(canvas, icon.bottom, bitmap.height, 1 - gathered)
            canvas.restore()
        }

        private fun drawPart(canvas: Canvas, top: Int, bottom: Int, alpha: Float) {
            if (alpha <= 0f || top >= bottom) return
            canvas.save()
            canvas.clipRect(0, top, bitmap.width, bottom)
            bitmapPaint.alpha = (alpha * 255).toInt()
            canvas.drawBitmap(bitmap, 0f, 0f, bitmapPaint)
            canvas.restore()
        }
    }

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val images = items.map { Image(it) }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show() {
        dragLayer.addView(
            this,
            BaseDragLayer.LayoutParams(
                    BaseDragLayer.LayoutParams.MATCH_PARENT,
                    BaseDragLayer.LayoutParams.MATCH_PARENT,
                )
                .apply { ignoreInsets = true },
        )
        images.forEach { it.item.visibility = INVISIBLE }
        pageTarget?.open()
        gatherTo(1f, GATHER_MS)
        postOnAnimation(frame)
    }

    fun moveTo(x: Float, y: Float) {
        if (!isHeld) return
        fingerX = x
        fingerY = y
    }

    /** Puts the items down. Waits for the page if it still moves. */
    fun release() {
        isHeld = false
    }

    /** Brings the items back at once. */
    fun cancel() {
        isHeld = false
        animator?.cancel()
        remove()
    }

    private fun remove() {
        pageTarget?.close()
        if (parent == null) return
        images.forEach { it.item.visibility = VISIBLE }
        dragLayer.removeView(this)
        onRemoved()
    }

    private fun gatherTo(value: Float, length: Long, onEnd: () -> Unit = {}) {
        animator?.cancel()
        animator =
            ValueAnimator.ofFloat(gathered, value).apply {
                duration = length
                interpolator = Interpolators.EMPHASIZED_DECELERATE
                addUpdateListener { gathered = it.animatedValue as Float }
                doOnEnd { if (gathered == value) onEnd() }
                start()
            }
    }

    /** Follows the finger and the pages, and counts the time to turn them. */
    private fun onFrame() {
        if (parent == null) return
        if (!releasing && !update()) {
            // The views were replaced, or the selection was left.
            cancel()
            return
        }
        invalidate()
        postOnAnimation(frame)
    }

    override fun onDraw(canvas: Canvas) {
        if (!releasing) drawOutlines(canvas)
        placeStack()
        for (i in images.indices.reversed()) {
            images[i].follow(i)
            images[i].draw(canvas, i)
        }
    }

    /** Returns false if the items cannot be moved any more. */
    private fun update(): Boolean {
        if (!actions.canContinueDrag() || images.any { !it.item.isAttachedToWindow }) return false
        // After the finger was lifted the pages must not move away from under it.
        val onStrip = pageTarget?.aim(fingerX, fingerY, canScroll = isHeld) == true
        if (onStrip) {
            pageTarget?.readBounds(stripBounds)
            turnTo = 0
        }
        if (onStrip != isOnStrip) {
            isOnStrip = onStrip
            val animator = lift.animateToValue(if (onStrip) 1f else 0f).setDuration(LIFT_MS)
            animator.interpolator = Interpolators.EMPHASIZED_DECELERATE
            animator.start()
        }
        val isMoving = workspace.isPageInTransition
        if (isMoving || onStrip) {
            target = null
            drop = null
        } else {
            aim()
        }
        if (isMoving) return true
        if (!isHeld) finish() else if (!onStrip) turnPage()
        return true
    }

    /** Puts the items under the finger, or beside the strip: above a row, inwards of a column. */
    private fun placeStack() {
        stackX = fingerX
        stackY = fingerY
        if (lift.value == 0f) return
        val held = images[0]
        val scale = held.startScale * STACK_SCALE
        val gap = LIFT_GAP_DP * density
        if (isStripAtSide) {
            val stack = (STACK_SIZE - 1) * STACK_OFFSET_DP * density
            val distance = held.icon.width() * scale / 2 + stack + gap
            val x =
                if (stripBounds.centerX() > width / 2f) min(fingerX, stripBounds.left - distance)
                else max(fingerX, stripBounds.right + distance)
            stackX = mapRange(lift.value, fingerX, x)
        } else {
            val y = min(fingerY, stripBounds.top - held.icon.height() * scale / 2 - gap)
            stackY = mapRange(lift.value, fingerY, y)
        }
    }

    private fun finish() {
        if (isOnStrip) {
            releasing = true
            pageTarget?.screenIds?.let(actions::moveToPage)
            gatherTo(0f, SPREAD_MS, ::remove)
            return
        }
        val result = if (isFree) target?.let { freeDrop(it.page) } else drop
        releasing = true
        result?.let { actions.dropSelection(images.map { image -> image.item }, it) }
        gatherTo(0f, SPREAD_MS, ::remove)
    }

    private fun readBounds(page: CellLayout, out: RectF) {
        corners[0] = 0f
        corners[1] = 0f
        corners[2] = page.width.toFloat()
        corners[3] = page.height.toFloat()
        dragLayer.getDescendantCoordRelativeToSelf(page, corners)
        out.set(corners[0], corners[1], corners[2], corners[3])
    }

    private fun aim() {
        val pages = actions.currentPanels()
        var newTarget: Target? = null
        for (page in pages) {
            readBounds(page, pageBounds)
            pageBounds.inset(0f, -PAGE_SLACK_DP * density)
            if (!pageBounds.contains(fingerX, fingerY)) continue
            corners[0] = fingerX
            corners[1] = fingerY
            dragLayer.mapCoordInSelfToDescendant(page, corners)
            targetX = corners[0]
            targetY = corners[1]
            newTarget = cellAt(page, targetX, targetY)
        }
        if (newTarget == target) return
        target = newTarget
        drop =
            if (newTarget == null || isFree) null
            else
                actions.planDrop(
                    images.map { it.item },
                    newTarget.page,
                    newTarget.column,
                    newTarget.row,
                )
    }

    /**
     * Any point is a place in the free layout. Keeps the distances the items have on their pages.
     */
    private fun freeDrop(page: CellLayout): Drop.Free {
        val held = images[0]
        // Those of the views, with the icon of the first one under the finger.
        val left = targetX.roundToInt() - held.item.left - held.icon.centerX()
        val top = targetY.roundToInt() - held.item.top - held.icon.centerY()
        val places = images.map { Point(left + it.item.left, top + it.item.top) }
        // Moves the whole group inwards rather than pushing the items together at the edge.
        val area = page.shortcutsAndWidgets
        fun shift(min: Int, max: Int, start: Int, end: Int) =
            if (max - min > end - start) 0 else min.coerceIn(start, end - (max - min)) - min
        val dx =
            shift(
                places.minOf { it.x },
                images.indices.maxOf { places[it].x + images[it].item.width },
                area.left,
                area.right,
            )
        val dy =
            shift(
                places.minOf { it.y },
                images.indices.maxOf { places[it].y + images[it].item.height },
                area.top,
                area.bottom,
            )
        places.forEach { it.offset(dx, dy) }
        spreadOut(places, area.left, area.top, area.right, area.bottom)
        return Drop.Free(page, places)
    }

    /** Items of different pages may have the same place. Moves the later one next to the other. */
    private fun spreadOut(places: List<Point>, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in places.indices) {
            val item = images[i].item
            val stepX = (item.width / 2).coerceAtLeast(1)
            val stepY = (item.height / 2).coerceAtLeast(1)
            fun isHidden(x: Int, y: Int) =
                (0 until i).any { abs(places[it].x - x) < stepX && abs(places[it].y - y) < stepY }
            val start = Point(places[i])
            if (!isHidden(start.x, start.y)) continue
            val columns = left..(right - item.width).coerceAtLeast(left) step stepX
            val rows = top..(bottom - item.height).coerceAtLeast(top) step stepY
            rows
                .flatMap { y -> columns.map { x -> Point(x, y) } }
                .filterNot { isHidden(it.x, it.y) }
                .minByOrNull { hypot((it.x - start.x).toFloat(), (it.y - start.y).toFloat()) }
                ?.let { places[i].set(it.x, it.y) }
        }
    }

    private fun cellAt(page: CellLayout, x: Float, y: Float): Target {
        val item = images[0].item.tag as ItemInfo
        val first = IntArray(2)
        val next = IntArray(2)
        page.regionToCenterPoint(0, 0, item.spanX, item.spanY, first)
        page.regionToCenterPoint(1, 1, item.spanX, item.spanY, next)
        // The finger holds the icon, which is above the center of its cell.
        val shift = images[0].item.height / 2f - images[0].icon.exactCenterY()
        fun cell(value: Float, start: Int, end: Int, count: Int) =
            ((value - start) / (end - start).coerceAtLeast(1))
                .roundToInt()
                .coerceIn(0, count.coerceAtLeast(0))
        return Target(
            page,
            cell(x, first[0], next[0], page.countX - item.spanX),
            cell(y + shift, first[1], next[1], page.countY - item.spanY),
        )
    }

    private fun turnPage() {
        val pages = actions.currentPanels()
        if (pages.isEmpty()) return
        readBounds(pages[0], pageBounds)
        var left = pageBounds.left
        var right = pageBounds.right
        for (page in pages) {
            readBounds(page, pageBounds)
            left = minOf(left, pageBounds.left)
            right = maxOf(right, pageBounds.right)
        }
        val edge = EDGE_DP * density
        val side =
            when {
                fingerX < maxOf(left, edge) -> -1
                fingerX > minOf(right, width - edge) -> 1
                else -> 0
            }
        val now = SystemClock.uptimeMillis()
        if (side != turnTo) {
            turnTo = side
            turnSince = now
        } else if (side != 0 && now - turnSince >= TURN_DELAY_MS) {
            turnSince = now
            if ((side < 0) != rtl) workspace.scrollLeft() else workspace.scrollRight()
        }
    }

    private fun drawOutlines(canvas: Canvas) {
        val cells = drop as? Drop.Cells ?: return
        val scale = images[0].startScale
        for (image in images) {
            val (page, place) = cells.placeOf(image.item) ?: continue
            page.cellToRect(place.x, place.y, place.spanX, place.spanY, cellBounds)
            // The icon has the same place in the new cells, unless their number changed.
            val shrunk = cellBounds.width() < image.item.width * 3 / 4
            val part = if (shrunk) cellBounds.width() / image.item.width.toFloat() else 1f
            val size = image.icon.width() * part
            corners[0] = cellBounds.exactCenterX()
            corners[1] =
                if (shrunk) cellBounds.exactCenterY()
                else cellBounds.top + image.icon.exactCenterY()
            dragLayer.getDescendantCoordRelativeToSelf(page, corners)
            val half = size * scale / 2 + OUTLINE_GAP_DP * density
            outline.set(corners[0] - half, corners[1] - half, corners[0] + half, corners[1] + half)
            val radius = half * OUTLINE_RADIUS
            canvas.drawRoundRect(outline, radius, radius, outlineFill)
            canvas.drawRoundRect(outline, radius, radius, outlineStroke)
        }
    }

    private companion object {
        const val STACK_SIZE = 3
        const val STACK_OFFSET_DP = 6f
        const val STACK_SCALE = 0.95f
        const val GATHER_MS = 300L
        const val SPREAD_MS = 400L
        const val LIFT_MS = 200L
        const val LIFT_GAP_DP = 8f
        const val TURN_DELAY_MS = 500L
        const val EDGE_DP = 24f
        const val PAGE_SLACK_DP = 32f
        const val OUTLINE_GAP_DP = 4f
        const val OUTLINE_WIDTH_DP = 1.5f
        const val OUTLINE_RADIUS = 0.6f
        const val OUTLINE_FILL_ALPHA = 41
    }
}
