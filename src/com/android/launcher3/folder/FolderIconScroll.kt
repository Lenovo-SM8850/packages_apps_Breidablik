/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.graphics.ShapeDelegate
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.touch.OverScroll
import com.android.launcher3.util.Themes
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Scrolls the apps of a home screen folder that is larger than one cell, without opening it. Keeps
 * the position and draws what belongs to it. [PreviewItemManager] has the icons, and
 * [com.android.launcher3.touch.FolderScrollController] decides which drags come here.
 */
class FolderIconScroll(private val icon: FolderIcon) {

    private val density = icon.resources.displayMetrics.density
    private val scroller = OverScroller(icon.context)
    private val minFlingVelocity: Int
    private val wheelFactor: Float

    /** How far the apps are moved up. Outside of 0..[range] while they are pulled over an end. */
    var position = 0
        private set

    /** The largest [position] at rest, 0 if all apps fit. */
    var range = 0
        private set

    /** The place of all apps before scrolling, or null while the folder does not scroll. */
    var grid: FolderPreviewLayout.Grid? = null
        private set

    private val viewport = RectF()

    /** The space above the first row and below the last one together. */
    private var insets = 0f
    private var itemCount = 0
    private var dragStart = 0
    private var isDragging = false

    // Names
    private val namePaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var nameHeight = 0f

    /** The most space that a name can take. */
    var nameWidth = 0f
        private set

    /** Distance from the bottom of an icon to the baseline of its name. */
    var nameBaseline = 0f
        private set

    val nameTextSize: Float
        get() = namePaint.textSize

    val nameColor: Int
        get() = namePaint.color

    // Drawing
    private val clipPath = Path()
    private val clipBounds = RectF()
    private val drawnBounds = RectF()
    private var clipShape: ShapeDelegate? = null
    private var clipRadius = -1f

    /** Fades from 0 to 1. The canvas is scaled, as a new matrix would make a new shader. */
    private val fadePaint =
        Paint().apply {
            shader =
                LinearGradient(
                    0f,
                    0f,
                    0f,
                    1f,
                    Color.BLACK,
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP,
                )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        }
    private var fadeAnimator: ValueAnimator? = null
    private val focusBounds = RectF()
    private val focusPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = FOCUS_STROKE_DP * density
        }

    // Touch and accessibility
    private val clipRect = Rect()
    private val clipRegion = Region()
    private var isClipRegionValid = false
    private val shownRegion = Region()
    private val shownBounds = RectF()

    init {
        val configuration = ViewConfiguration.get(icon.context)
        minFlingVelocity = configuration.scaledMinimumFlingVelocity
        wheelFactor = configuration.scaledVerticalScrollFactor
    }

    /** Whether the folder has all its apps in place, also when they fit without scrolling. */
    val isOn: Boolean
        get() =
            icon.usesWorkspacePreviewLayout() && icon.mInfo.hasOption(FolderInfo.FLAG_SCROLL_APPS)

    val showsNames: Boolean
        get() = isOn && icon.mInfo.hasOption(FolderInfo.FLAG_SHOW_APP_NAMES)

    /** Whether the apps still move after the finger was lifted. */
    val isMoving: Boolean
        get() = !scroller.isFinished

    /** Whether there is more to see below for a positive [direction], or above for a negative. */
    fun canScroll(direction: Int): Boolean =
        isOn && if (direction > 0) position < range else position > 0

    /** Returns [grid] with a row for each of the [count] apps, and space for their names. */
    fun extend(grid: FolderPreviewLayout.Grid, count: Int): FolderPreviewLayout.Grid {
        val color = Themes.getAttrColor(icon.context, R.attr.folderTextColor)
        namePaint.color = color
        focusPaint.color = color
        updateNameSize(grid.itemSize)
        return grid.copy(
            rows = max(1, (count + grid.columns - 1) / grid.columns),
            // A folder of one row has no gap between rows of its own.
            rowGap = (if (grid.rows > 1) grid.rowGap else grid.columnGap) + nameHeight,
        )
    }

    /** Takes over the [visible] grid of the folder, whose background is at [bounds]. */
    fun setContent(visible: FolderPreviewLayout.Grid, bounds: RectF, count: Int) {
        val extended = extend(visible, count)
        // Not the same at both ends in a shape that has more room at one of them.
        val visibleHeight = visible.rows * visible.stepY - visible.rowGap
        insets = bounds.height() - visibleHeight
        val height =
            extended.rows * extended.itemSize +
                (extended.rows - 1) * extended.rowGap +
                nameHeight +
                insets
        // Rounding must not make apps that fit scroll by a pixel.
        val newRange = (height - bounds.height()).roundToInt().let { if (it > 1) it else 0 }
        if (newRange != range || extended != grid) {
            scroller.abortAnimation()
            range = newRange
            position = position.coerceIn(0, range)
        }
        grid = extended
        viewport.set(bounds)
        itemCount = count
        val gap = NAME_MARGIN_DP * density
        nameWidth =
            if (extended.columns > 1) extended.itemSize + extended.columnGap - gap
            else bounds.width() - 2 * gap
    }

    /** Forgets everything once the folder no longer scrolls. */
    fun clear() {
        if (grid == null && position == 0) return
        scroller.abortAnimation()
        grid = null
        range = 0
        position = 0
        itemCount = 0
    }

    // Movement

    /** Stops the moving apps, but not over an end. Returns whether they were moving. */
    fun stop(): Boolean {
        if (!isMoving) return false
        scroller.abortAnimation()
        settle()
        return true
    }

    fun startDrag() {
        scroller.abortAnimation()
        dragStart = position.coerceIn(0, range)
        isDragging = true
    }

    /** Moves the apps up by [distance] from where they were in [startDrag]. */
    fun dragTo(distance: Float) {
        val target = dragStart + distance
        val inside = target.coerceIn(0f, range.toFloat())
        val height = max(1, viewport.height().roundToInt())
        moveTo(inside.roundToInt() + OverScroll.dampedScroll(target - inside, height))
    }

    /** Lets go of the apps, which move up with [velocity] in pixels per second. */
    fun endDrag(velocity: Float) {
        isDragging = false
        if (position in 0..range && abs(velocity) >= minFlingVelocity) {
            val overshoot = (viewport.height() * OverScroll.OVERSCROLL_DAMP_FACTOR).roundToInt()
            scroller.fling(0, position, 0, velocity.roundToInt(), 0, 0, 0, range, 0, overshoot)
            icon.postInvalidateOnAnimation()
        } else {
            settle()
        }
    }

    private fun settle() {
        if (!scroller.springBack(0, position, 0, 0, 0, range)) onSettled()
        icon.postInvalidateOnAnimation()
    }

    /** Follows the running movement. For [FolderIcon.computeScroll]. */
    fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        moveTo(scroller.currY)
        if (scroller.isFinished) onSettled()
        icon.postInvalidateOnAnimation()
    }

    /** Moves by one view of apps, forward for a positive [direction]. */
    fun scrollPage(direction: Int): Boolean {
        val step = grid?.stepY ?: return false
        if (!canScroll(direction)) return false
        val rows = max(1, (viewport.height() / step).toInt())
        smoothScrollTo(position + (direction * rows * step).roundToInt(), PAGE_DURATION)
        return true
    }

    fun scrollToTop() {
        if (position != 0 && !isDragging) smoothScrollTo(0, PAGE_DURATION)
    }

    /** Scrolls the app at [index] into view as far as needed. */
    fun reveal(index: Int) {
        val current = if (isMoving) scroller.finalY else position
        val target = getRevealPosition(index, current)
        if (target != current) smoothScrollTo(target, REVEAL_DURATION)
    }

    /** Has the app at [index] in view without a movement, so that it can be launched from there. */
    fun revealNow(index: Int) {
        val target = getRevealPosition(index, position)
        if (target == position && !isMoving) return
        scroller.abortAnimation()
        moveTo(target)
        onSettled()
    }

    /** The position closest to [from] that has all of the app at [index] in view. */
    private fun getRevealPosition(index: Int, from: Int): Int {
        val grid = grid ?: return from
        val top = index / grid.columns * grid.stepY
        // Leaves the same space to the end as there is at rest.
        val bottom = top + grid.itemSize + nameHeight + insets - viewport.height()
        return from
            .coerceAtLeast(bottom.roundToInt())
            .coerceAtMost(top.roundToInt())
            .coerceIn(0, range)
    }

    /** Goes back to [earlier] if the apps moved since then. Returns whether they did. */
    fun restorePosition(earlier: Int): Boolean {
        if (position == earlier && !isMoving) return false
        scroller.abortAnimation()
        moveTo(earlier.coerceIn(0, range))
        return true
    }

    /** Jumps to the app at [first] unless one from there to [last] can be seen. */
    fun jumpToAny(first: Int, last: Int) {
        val grid = grid ?: return
        if (last >= firstVisibleIndex && first <= lastVisibleIndex) return
        scroller.abortAnimation()
        moveTo((first / grid.columns * grid.stepY).roundToInt().coerceIn(0, range))
        onSettled()
    }

    /** Handles a turn of the mouse wheel. At the ends it does not go on to the home screen. */
    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (
            range == 0 ||
                !isOn ||
                event.actionMasked != MotionEvent.ACTION_SCROLL ||
                !event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) ||
                event.metaState and KeyEvent.META_SHIFT_ON != 0 ||
                !icon.isPointInBackground(event.x, event.y) ||
                !icon.canUseItemsInPlace()
        ) {
            return false
        }
        val turn = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (turn == 0f) return false
        val start = if (isMoving) scroller.finalY else position
        smoothScrollTo((start - turn * wheelFactor).roundToInt(), WHEEL_DURATION)
        return true
    }

    private fun smoothScrollTo(target: Int, duration: Int) {
        scroller.abortAnimation()
        scroller.startScroll(0, position, 0, target.coerceIn(0, range) - position, duration)
        icon.postInvalidateOnAnimation()
    }

    private fun moveTo(newPosition: Int) {
        if (newPosition == position) return
        position = newPosition
        icon.previewItemManager.onScrollChanged()
    }

    private fun onSettled() = icon.onItemScrollSettled()

    // Visible apps

    /** The first app that can be seen at least in part. */
    val firstVisibleIndex: Int
        get() = grid?.let { FolderPreviewLayout.firstVisibleIndex(it, viewport, position) } ?: 0

    /** The last app that can be seen at least in part. */
    val lastVisibleIndex: Int
        get() =
            grid?.let { FolderPreviewLayout.lastVisibleIndex(itemCount, it, viewport, position) }
                ?: 0

    /** The first app of the row that is closest to the top. */
    val topIndex: Int
        get() {
            val grid = grid ?: return 0
            val index = (position / grid.stepY).roundToInt() * grid.columns
            return index.coerceIn(0, max(0, itemCount - 1))
        }

    /** Whether [x] and [y] are on the icon at [bounds] or on its name. */
    fun isOnItem(bounds: RectF, x: Float, y: Float): Boolean {
        if (bounds.contains(x, y)) return true
        return nameHeight > 0 &&
            y >= bounds.top &&
            y < bounds.bottom + nameHeight &&
            abs(x - bounds.centerX()) <= nameWidth / 2
    }

    /** Whether the shape of the folder does not cut off what is at [x] and [y]. */
    fun isShownAt(x: Float, y: Float): Boolean =
        currentClipRegion().contains(x.toInt(), y.toInt())

    /** Gets the part of the app at [index] that can be seen, and returns if there is any. */
    fun getShownBounds(index: Int, outBounds: Rect): Boolean {
        val grid = grid ?: return false
        if (index !in 0 until itemCount) return false
        FolderPreviewLayout.getGridItemBounds(
            index,
            grid,
            Utilities.isRtl(icon.resources),
            shownBounds,
        )
        shownBounds.offset(0f, -position.toFloat())
        shownBounds.bottom += nameHeight
        if (!shownBounds.intersect(viewport)) return false
        shownBounds.round(outBounds)
        shownRegion.op(outBounds, currentClipRegion(), Region.Op.INTERSECT)
        shownRegion.getBounds(outBounds)
        return !outBounds.isEmpty
    }

    /** The area that [clip] leaves. */
    private fun currentClipRegion(): Region {
        updateClipPath(icon.folderBackground)
        if (!isClipRegionValid) {
            clipBounds.roundOut(clipRect)
            shownRegion.set(clipRect)
            clipRegion.setPath(clipPath, shownRegion)
            isClipRegionValid = true
        }
        return clipRegion
    }

    // Names

    private fun updateNameSize(iconSize: Float) {
        nameHeight = 0f
        if (!showsNames) return
        val profile = icon.mActivity.deviceProfile.folderProfile
        namePaint.typeface = icon.folderName.typeface
        // The size is 0 if the names of apps are hidden on the home screen.
        val fullSize =
            if (profile.childTextSizePx > 0) profile.childTextSizePx.toFloat()
            else profile.labelTextSizePx / profile.labelTextScale
        // The names are as large next to these smaller icons as next to the ones elsewhere.
        val iconScale = iconSize / max(1, profile.childIconSizePx)
        namePaint.textSize = fullSize * iconScale.coerceIn(MIN_NAME_SCALE, 1f)
        val metrics = namePaint.fontMetrics
        val margin = NAME_MARGIN_DP * density
        nameHeight = ceil(metrics.bottom - metrics.top) + margin
        nameBaseline = margin - metrics.top
    }

    /** Height of the names below the icons, 0 without names. */
    val nameSpace: Float
        get() = if (showsNames) nameHeight else 0f

    /** The name of [item] as it fits below its icon, or null if there are no names. */
    fun getName(item: ItemInfo): CharSequence? =
        if (grid == null || !showsNames) null
        else TextUtils.ellipsize(item.title ?: "", namePaint, nameWidth, TextUtils.TruncateAt.END)

    fun drawName(canvas: Canvas, name: CharSequence, centerX: Float, iconBottom: Float) {
        canvas.drawText(name, 0, name.length, centerX, iconBottom + nameBaseline, namePaint)
    }

    // Drawing

    /** Keeps the apps inside the shape of [background], which can be scaled. */
    fun clip(canvas: Canvas, background: PreviewBackground) {
        updateClipPath(background)
        canvas.clipPath(clipPath)
    }

    private fun updateClipPath(background: PreviewBackground) {
        background.getScaledBounds(drawnBounds)
        val shape = background.shape
        val radius = background.drawnCornerRadius
        if (drawnBounds != clipBounds || shape !== clipShape || radius != clipRadius) {
            clipBounds.set(drawnBounds)
            clipShape = shape
            clipRadius = radius
            background.getDrawnShapePath(clipPath)
            isClipRegionValid = false
        }
    }

    /** Starts the layer for [drawFades], which ends it. Returns whether it is needed. */
    fun beginFades(canvas: Canvas): Boolean {
        if (range == 0) return false
        canvas.saveLayer(viewport, null)
        return true
    }

    /** Fades out the apps at each end that has more of them. */
    fun drawFades(canvas: Canvas) {
        val length = (grid?.itemSize ?: 0f) * FADE_LENGTH
        val top = position.toFloat().coerceIn(0f, length)
        if (top > 0) drawFade(canvas, viewport.top, top)
        val bottom = (range - position).toFloat().coerceIn(0f, length)
        if (bottom > 0) drawFade(canvas, viewport.bottom, -bottom)
        canvas.restore()
    }

    /** Leaves the ends sharp, as in the open folder that is about to close to here. */
    fun hideFades() {
        fadeAnimator?.cancel()
        fadePaint.alpha = 0
    }

    /** Ends [hideFades]. */
    fun showFades(animate: Boolean) {
        fadeAnimator?.cancel()
        if (!animate || range == 0) {
            fadePaint.alpha = 255
            return
        }
        fadeAnimator =
            ValueAnimator.ofInt(fadePaint.alpha, 255).apply {
                duration = SHOW_FADES_DURATION
                addUpdateListener {
                    fadePaint.alpha = it.animatedValue as Int
                    icon.invalidate()
                }
                start()
            }
    }

    /** Fades from [edge] on, down for a positive [length] and up for a negative. */
    private fun drawFade(canvas: Canvas, edge: Float, length: Float) {
        canvas.save()
        canvas.translate(viewport.left, edge)
        canvas.scale(1f, length)
        canvas.drawRect(0f, 0f, viewport.width(), 1f, fadePaint)
        canvas.restore()
    }

    /** Draws the frame of the app at [index], which has the keyboard focus. */
    fun drawFocus(canvas: Canvas, index: Int) {
        val grid = grid ?: return
        if (index !in 0 until itemCount) return
        FolderPreviewLayout.getGridItemBounds(
            index,
            grid,
            Utilities.isRtl(icon.resources),
            focusBounds,
        )
        focusBounds.offset(0f, -position.toFloat())
        focusBounds.inset(-FOCUS_MARGIN_DP * density, -FOCUS_MARGIN_DP * density)
        val radius = focusBounds.width() * FOCUS_RADIUS
        canvas.drawRoundRect(focusBounds, radius, radius, focusPaint)
    }

    private companion object {
        /** Part of an icon that the fade covers. */
        const val FADE_LENGTH = 0.4f
        const val NAME_MARGIN_DP = 2f
        const val MIN_NAME_SCALE = 0.75f
        const val FOCUS_MARGIN_DP = 2f
        const val FOCUS_STROKE_DP = 2f
        const val FOCUS_RADIUS = 0.25f
        const val PAGE_DURATION = 300
        const val REVEAL_DURATION = 200
        const val WHEEL_DURATION = 150
        const val SHOW_FADES_DURATION = 150L
    }
}
