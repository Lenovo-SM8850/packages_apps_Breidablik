/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.DrawableWrapper
import kotlin.math.roundToInt

/** The background of the dock, which can reach above the view without changing its size. */
class HotseatBackground(context: Context) :
    DrawableWrapper(context.getDrawable(R.drawable.bkg_appseat)!!.mutate()) {

    private var topExtension = 0
    private var opacity = 255

    /** How much of its opacity the background has now, from 0 to 1. */
    var visibility = 1f
        set(value) {
            if (field == value) return
            field = value
            updateAlpha()
        }

    fun setTopExtension(extension: Int) {
        if (topExtension == extension) return
        topExtension = extension
        onBoundsChange(bounds)
        invalidateSelf()
    }

    fun setOpacity(percent: Int) {
        opacity = (percent.coerceIn(0, 100) * 255 / 100f).roundToInt()
        updateAlpha()
    }

    private fun updateAlpha() {
        alpha = (opacity * visibility).roundToInt()
    }

    override fun onBoundsChange(bounds: Rect) {
        drawable?.setBounds(bounds.left, bounds.top - topExtension, bounds.right, bounds.bottom)
    }
}
