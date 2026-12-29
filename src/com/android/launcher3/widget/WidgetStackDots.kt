// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewConfiguration
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.Utilities.mapRange
import com.android.launcher3.anim.AnimatorListeners.forSuccessCallback
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The position in a stack during a swipe. Sizes and movement are those of the dots below the home
 * pages, but on a background of their own, because a widget can have any color. A row that is too
 * long for the widget shows the dots around the current one.
 */
internal class WidgetStackDots(private val stack: View) : Drawable() {
    private val dot = stack.resources.getDimensionPixelSize(R.dimen.page_indicator_dot_size)
    private val gap = stack.resources.getDimensionPixelSize(R.dimen.page_indicator_gap_width)
    private val isRtl = Utilities.isRtl(stack.resources)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fadeOut = Runnable { fadeTo(0) }
    private var animator: ValueAnimator? = null
    private var count = 0
    private var alpha = 0

    var isShown = false
        private set

    // The index of the shown widget, with a fraction on the way to the next one.
    private var position = 0f

    // From the place in the first widget of a movement to the one in the second.
    private var progress = 0f
    private val first = PointF()
    private val second = PointF()
    private var visibleCount = 0
    private var scale = 1f

    fun show(count: Int) {
        this.count = count
        stack.removeCallbacks(fadeOut)
        if (!isShown) stack.overlay.add(this)
        isShown = true
        fadeTo(255)
    }

    fun moveTo(position: Float, progress: Float) {
        this.position = position
        this.progress = progress
        invalidateSelf()
    }

    /**
     * Fits the row into the lower end of both clips, which have round corners of [radius]. Its size
     * is the same all the way, so that only its place follows the movement. While the dots fade
     * after it, they can only get smaller.
     */
    fun place(from: Rect, to: Rect, radius: Float, isMoving: Boolean) {
        setBounds(0, 0, stack.width, stack.height)
        val space = min(spaceIn(from, radius), spaceIn(to, radius))
        val fitting = ((space / MIN_SCALE - gap) / (dot + gap)).toInt()
        val largestCount = if (isMoving) count else visibleCount
        val largestScale = if (isMoving) 1f else scale
        visibleCount = min(largestCount, max(fitting, MIN_COUNT))
        val height = min(from.height(), to.height()).toFloat()
        scale = minOf(largestScale, space / widthOf(visibleCount), height / this.height)
        first.set(from.exactCenterX(), from.bottom - marginIn(from))
        second.set(to.exactCenterX(), to.bottom - marginIn(to))
        invalidateSelf()
    }

    private val height
        get() = (dot + 2 * gap).toFloat()

    private fun widthOf(dots: Int) = (dots * (dot + gap) + gap).toFloat()

    private fun marginIn(clip: Rect) = ((clip.height() - height) / 2).coerceIn(0f, dot.toFloat())

    /** The width between the corners just above the margin, where they take the most. */
    private fun spaceIn(clip: Rect, radius: Float): Float {
        val corner = min(radius, min(clip.width(), clip.height()) / 2f)
        val margin = min(marginIn(clip), corner)
        val inset = corner - sqrt(margin * (2 * corner - margin))
        return max(1f, clip.width() - 2 * max(inset, dot / 2f))
    }

    /** Takes the dots away without fading. */
    fun drop() {
        stack.removeCallbacks(fadeOut)
        animator?.cancel()
        alpha = 0
        isShown = false
        stack.overlay.remove(this)
    }

    fun hide() {
        stack.removeCallbacks(fadeOut)
        stack.postDelayed(fadeOut, ViewConfiguration.getScrollDefaultDelay().toLong())
    }

    private fun fadeTo(target: Int) {
        animator?.cancel()
        animator =
            ValueAnimator.ofInt(alpha, target).apply {
                duration = if (target > 0) FADE_IN_DURATION else FADE_OUT_DURATION
                addUpdateListener { setAlpha(it.animatedValue as Int) }
                if (target == 0) {
                    addListener(
                        forSuccessCallback {
                            isShown = false
                            stack.overlay.remove(this@WidgetStackDots)
                        }
                    )
                }
                start()
            }
    }

    override fun draw(canvas: Canvas) {
        // Also the case before the first place. The small difference is for rounding.
        if (visibleCount == 0 || dot == 0 || scale < MIN_SCALE - 0.001f) return
        val step = dot + gap
        val width = widthOf(visibleCount)
        canvas.save()
        canvas.translate(
            mapRange(progress, first.x, second.x),
            mapRange(progress, first.y, second.y),
        )
        canvas.scale(scale, scale)
        canvas.translate(-width / 2, -height)
        setColor(Color.BLACK, BACKGROUND_ALPHA)
        canvas.drawRoundRect(0f, 0f, width, height, height / 2, height / 2, paint)

        canvas.translate(gap.toFloat(), gap.toFloat())
        val radius = dot / 2f
        val place = if (isRtl) count - 1 - position else position
        val last = visibleCount - 1
        val start = (place - last / 2f).coerceIn(0f, (count - visibleCount).toFloat())
        for (i in 0 until count) {
            // At the ends of a longer row, a dot comes and goes with the movement.
            val outside = max(start - i, i - start - last).coerceAtLeast(0f)
            if (outside >= 1) continue
            val center = (i - start).coerceIn(0f, last.toFloat()) * step + radius
            val shift = if (i < start) -outside * gap else outside * gap
            setColor(Color.WHITE, (DOT_ALPHA * (1 - outside)).toInt())
            canvas.drawCircle(center + shift, radius, radius * (1 - outside), paint)
        }

        // The marker stretches to the next dot and then lets go of the last one.
        val index = place.toInt()
        val fraction = place - index
        val left = (index - start + max(0f, 2 * fraction - 1)) * step
        val right = (index - start + min(1f, 2 * fraction)) * step + dot
        setColor(Color.WHITE, 255)
        canvas.drawRoundRect(left, 0f, right, dot.toFloat(), radius, radius, paint)
        canvas.restore()
    }

    private fun setColor(color: Int, colorAlpha: Int) {
        paint.color = color
        paint.alpha = colorAlpha * alpha / 255
    }

    override fun setAlpha(alpha: Int) {
        this.alpha = alpha
        invalidateSelf()
    }

    override fun getAlpha() = alpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val FADE_IN_DURATION = 83L
        const val FADE_OUT_DURATION = 167L
        const val DOT_ALPHA = 128
        const val BACKGROUND_ALPHA = 166
        /** Smaller dots are hard to see. A clip without room for [MIN_COUNT] of them has none. */
        const val MIN_SCALE = 0.75f
        const val MIN_COUNT = 2
    }
}
