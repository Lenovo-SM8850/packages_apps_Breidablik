/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.animation.ValueAnimator.areAnimatorsEnabled
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.ImageButton
import androidx.dynamicanimation.animation.DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.launcher3.R

/**
 * A round button that gets squarer while it is pressed or activated, and is filled when activated.
 */
class HomeEditButton(context: Context, attrs: AttributeSet?) : ImageButton(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val containerColor = context.getColor(R.color.materialColorSurfaceContainerHigh)
    private val filledColor = context.getColor(R.color.materialColorPrimary)
    private val contentColor = context.getColor(R.color.materialColorOnSurface)
    private val filledContentColor = context.getColor(R.color.materialColorOnPrimary)
    private val focusWidth = 3 * resources.displayMetrics.density

    /** Corner radius as a part of half the height. */
    private val corner = Spring(CORNER_STIFFNESS, CORNER_DAMPING, ROUND)

    /** Size of the filled shape as a part of the button. */
    private val fill = Spring(FILL_STIFFNESS, FILL_DAMPING, 0f)

    /** Set while the menu of the button is open. */
    var keepsPressedShape = false
        set(value) {
            field = value
            updateShape()
        }

    // The constructor of the super class already reports a drawable state.
    private var ready = false

    init {
        ready = true
        defaultFocusHighlightEnabled = false
        updateShape()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (ready) updateShape()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        corner.finish()
        fill.finish()
    }

    private fun updateShape() {
        corner.moveTo(
            if (isPressed || keepsPressedShape) PRESSED else if (isActivated) ACTIVATED else ROUND
        )
        fill.moveTo(if (isActivated) 1f else 0f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val radius = corner.value.coerceIn(0f, 1f) * height / 2f
        paint.style = Paint.Style.FILL
        paint.color = containerColor
        drawShape(canvas, 0f, radius)

        val part = fill.value.coerceIn(0f, 1f)
        if (part > 0f) {
            paint.color = filledColor
            drawShape(canvas, (1 - part) * height / 2f, radius * part)
        }

        paint.color = if (isActivated) filledContentColor else contentColor
        // Not isFocused and the like: the state can be that of the parent.
        val isFocused = android.R.attr.state_focused in drawableState
        if (isPressed || isFocused || android.R.attr.state_hovered in drawableState) {
            paint.alpha = if (isPressed || isFocused) PRESSED_ALPHA else HOVERED_ALPHA
            drawShape(canvas, 0f, radius)
        }
        if (isFocused) {
            paint.alpha = 255
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = focusWidth
            // Inside the container, to be seen on any wallpaper.
            drawShape(canvas, focusWidth, radius - focusWidth)
        }
        super.onDraw(canvas)
    }

    private fun drawShape(canvas: Canvas, inset: Float, radius: Float) {
        val r = radius.coerceAtLeast(0f)
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, r, r, paint)
    }

    private inner class Spring(stiffness: Float, damping: Float, private var target: Float) {
        private val holder = FloatValueHolder(target)
        private val animation =
            SpringAnimation(holder).apply {
                spring = SpringForce(target).setStiffness(stiffness).setDampingRatio(damping)
                minimumVisibleChange = MIN_VISIBLE_CHANGE_SCALE
                addUpdateListener { _, _, _ -> this@HomeEditButton.invalidate() }
            }

        val value
            get() = holder.value

        fun moveTo(newTarget: Float) {
            if (target == newTarget) return
            target = newTarget
            if (isLaidOut && areAnimatorsEnabled()) animation.animateToFinalPosition(target)
            else finish()
        }

        fun finish() {
            animation.cancel()
            holder.value = target
        }
    }

    private companion object {
        const val ROUND = 1f
        const val ACTIVATED = 0.67f
        const val PRESSED = 0.42f
        const val CORNER_STIFFNESS = 800f
        const val CORNER_DAMPING = 0.6f
        const val FILL_STIFFNESS = 380f
        const val FILL_DAMPING = 0.8f
        const val PRESSED_ALPHA = 26
        const val HOVERED_ALPHA = 20
        const val DISABLED_ALPHA = 0.38f
    }
}
