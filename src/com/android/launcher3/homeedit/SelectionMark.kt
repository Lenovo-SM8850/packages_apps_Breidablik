/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.animation.ValueAnimator.areAnimatorsEnabled
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.launcher3.R
import com.android.launcher3.Utilities

/** The check at the top end corner of an icon. It exists only while the home pages are small. */
class SelectionMark(private val view: View, selected: Boolean) {

    /** An icon that draws its own mark. */
    interface Host {
        var selectionMark: SelectionMark?
    }

    /** Set by the host before each [draw], in the coordinates of its canvas. */
    val iconBounds = Rect()

    var isSelected = selected
        set(value) {
            if (field == value) return
            field = value
            if (view.isLaidOut && areAnimatorsEnabled()) {
                val spring = animation ?: createAnimation().also { animation = it }
                spring.animateToFinalPosition(if (value) 1f else 0f)
            } else {
                finish()
            }
        }

    /** Follows the way to and from the small view. */
    var alpha = 1f
        set(value) {
            if (field == value) return
            field = value
            view.invalidate()
        }

    private val progress = FloatValueHolder(if (selected) 1f else 0f)
    private var animation: SpringAnimation? = null

    private val rtl = Utilities.isRtl(view.resources)
    private val density = view.resources.displayMetrics.density
    private val radius = RADIUS_DP * density
    private val inset = INSET_DP * density
    private val stroke = STROKE_DP * density

    private val ringFill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                ColorUtils.setAlphaComponent(
                    view.context.getColor(R.color.materialColorSurfaceContainerHigh),
                    RING_FILL_ALPHA,
                )
        }
    private val ring = strokePaint(R.color.materialColorOnSurfaceVariant)
    private val disc =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = view.context.getColor(R.color.materialColorPrimary)
        }
    private val check =
        strokePaint(R.color.materialColorOnPrimary).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private val checkPath =
        Path().apply {
            moveTo(-4f * density, 0.25f * density)
            lineTo(-1.25f * density, 3f * density)
            lineTo(4.25f * density, -2.75f * density)
        }

    private fun strokePaint(colorId: Int) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            color = view.context.getColor(colorId)
        }

    private fun createAnimation() =
        SpringAnimation(progress).apply {
            spring = SpringForce().setStiffness(STIFFNESS).setDampingRatio(DAMPING)
            minimumVisibleChange = MIN_VISIBLE_CHANGE_SCALE
            addUpdateListener { _, _, _ -> view.invalidate() }
        }

    private fun finish() {
        animation?.cancel()
        progress.value = if (isSelected) 1f else 0f
        view.invalidate()
    }

    fun draw(canvas: Canvas) {
        if (alpha <= 0f) return
        // Kept inside the view, because a cell may clip what lies outside of it.
        val x =
            (if (rtl) iconBounds.left + inset else iconBounds.right - inset)
                .coerceAtMost(view.width - radius)
                .coerceAtLeast(radius)
        val y = (iconBounds.top + inset).coerceAtLeast(radius)
        val scale = progress.value.coerceAtLeast(0f)

        if (alpha < 1f) {
            canvas.saveLayerAlpha(
                x - radius,
                y - radius,
                x + radius,
                y + radius,
                (alpha * 255).toInt(),
            )
        } else {
            canvas.save()
        }
        canvas.translate(x, y)
        if (scale < 1f) {
            canvas.drawCircle(0f, 0f, radius, ringFill)
            canvas.drawCircle(0f, 0f, radius - stroke / 2, ring)
        }
        if (scale > 0f) {
            canvas.scale(scale, scale)
            canvas.drawCircle(0f, 0f, radius, disc)
            canvas.drawPath(checkPath, check)
        }
        canvas.restore()
    }

    companion object {
        private const val RADIUS_DP = 10f
        private const val INSET_DP = 4f
        private const val STROKE_DP = 2f
        private const val RING_FILL_ALPHA = 179
        private const val STIFFNESS = 800f
        private const val DAMPING = 0.6f

        fun show(view: View, selected: Boolean, alpha: Float = 1f) {
            val host = view as? Host ?: return
            val mark =
                host.selectionMark ?: SelectionMark(view, selected).also { host.selectionMark = it }
            mark.isSelected = selected
            mark.alpha = alpha
        }

        fun clear(view: View) {
            val host = view as? Host ?: return
            host.selectionMark?.animation?.cancel()
            host.selectionMark = null
        }
    }
}
