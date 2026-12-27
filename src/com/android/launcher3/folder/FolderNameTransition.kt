/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import androidx.core.view.isVisible
import com.android.launcher3.BubbleTextView

/**
 * Draws the names of apps while a large folder that shows them opens or closes. Each name goes
 * from its place below the icon in the folder on the home screen to the one in the open folder, so
 * that it does not have to disappear and come back. The views do not draw their names meanwhile.
 *
 * @param page the page of the open folder
 * @param cells the container of its views
 * @param invalidate draws the page again, as this has no bounds
 */
class FolderNameTransition(
    private val page: View,
    private val cells: View,
    private val scroll: FolderIconScroll,
    private val invalidate: Runnable,
) : Drawable() {

    private class Item(val view: BubbleTextView, val iconScale: Float)

    private val items = ArrayList<Item>()
    private val paint = TextPaint()

    /** 0 while the folder is closed, 1 when it is open. */
    var progress = 0f
        set(value) {
            field = value
            invalidate.run()
        }

    val isEmpty: Boolean
        get() = items.isEmpty()

    /** Adds [view], whose icon is smaller by [iconScale] on the home screen. */
    fun add(view: BubbleTextView, iconScale: Float) {
        items.add(Item(view, iconScale))
    }

    /** Hides the names of the views, or gives them back. */
    fun setNamesInViews(shown: Boolean) {
        for (item in items) item.view.getFloatingViewTextAlpha().setValue(if (shown) 1f else 0f)
    }

    override fun draw(canvas: Canvas) {
        val count = canvas.save()
        canvas.translate((page.left + cells.left).toFloat(), (page.top + cells.top).toFloat())
        for (item in items) drawName(canvas, item)
        canvas.restoreToCount(count)
    }

    private fun drawName(canvas: Canvas, item: Item) {
        val view = item.view
        if (!view.isAttachedToWindow || !view.isVisible || view.alpha == 0f) return
        paint.set(view.paint)
        val metrics = paint.fontMetrics
        // In the coordinates of the view, which is scaled as its icon is.
        val textSize = lerp(scroll.nameTextSize / item.iconScale, view.textSize)
        val baseline =
            lerp(
                scroll.nameBaseline / item.iconScale,
                view.compoundDrawablePadding - metrics.ascent,
            )
        val fullWidth = (view.width - view.paddingLeft - view.paddingRight).toFloat()
        val width = lerp(scroll.nameWidth / item.iconScale, fullWidth)

        paint.color = scroll.nameColor
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = textSize
        val name = TextUtils.ellipsize(view.text, paint, width, TextUtils.TruncateAt.END)

        val count = canvas.save()
        canvas.translate(view.left.toFloat(), view.top.toFloat())
        canvas.concat(view.matrix)
        canvas.drawText(
            name,
            0,
            name.length,
            view.width / 2f,
            view.paddingTop + view.iconSize + baseline,
            paint,
        )
        canvas.restoreToCount(count)
    }

    private fun lerp(closed: Float, open: Float) = closed + (open - closed) * progress

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
