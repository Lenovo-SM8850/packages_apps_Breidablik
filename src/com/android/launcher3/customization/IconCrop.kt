/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.customization

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.min

/**
 * The square of a photo that becomes the icon. The photo always covers all of it.
 *
 * [width] and [height] are those of the photo before it is turned. The center is in pixels of the
 * turned photo. Positions and distances in the functions are fractions of the square.
 */
data class IconCrop(
    val width: Int,
    val height: Int,
    /** How often the photo is turned by 90 degrees to the right. */
    val turns: Int,
    val zoom: Float,
    val centerX: Float,
    val centerY: Float,
) {
    private val turnedWidth: Int
        get() = if (turns % 2 == 0) width else height

    private val turnedHeight: Int
        get() = if (turns % 2 == 0) height else width

    /** The side of the largest square in the photo. */
    private val coverSide: Float
        get() = min(width, height).toFloat()

    private val side: Float
        get() = coverSide / zoom

    /** Ends where the photo has no more detail for the icon, but not too early to be useful. */
    val maxZoom: Float
        get() = max(MIN_ZOOM_RANGE, coverSide / IconPhotoStore.PHOTO_SIZE)

    /** Moves the point of the photo at [focusX], [focusY] by [moveX], [moveY] and nothing else. */
    fun zoomBy(
        factor: Float,
        focusX: Float = 0.5f,
        focusY: Float = 0.5f,
        moveX: Float = 0f,
        moveY: Float = 0f,
    ): IconCrop {
        val newZoom = (zoom * factor).coerceIn(1f, maxZoom)
        val newSide = coverSide / newZoom
        val change = side - newSide
        return copy(
                zoom = newZoom,
                centerX = centerX + (focusX - 0.5f) * change - moveX * newSide,
                centerY = centerY + (focusY - 0.5f) * change - moveY * newSide,
            )
            .bounded()
    }

    /** Moves the photo below the square. */
    fun moveBy(x: Float, y: Float): IconCrop =
        copy(centerX = centerX - x * side, centerY = centerY - y * side).bounded()

    fun turnRight(): IconCrop =
        copy(turns = (turns + 1) % 4, centerX = turnedHeight - centerY, centerY = centerX).bounded()

    private fun bounded(): IconCrop {
        val half = side / 2
        return copy(
            // Not coerceIn, because rounding can put the limits in the wrong order.
            centerX = centerX.coerceAtLeast(half).coerceAtMost(turnedWidth - half),
            centerY = centerY.coerceAtLeast(half).coerceAtMost(turnedHeight - half),
        )
    }

    /** Puts the photo so that the square is at the origin and has sides of [size]. */
    fun toMatrix(size: Float): Matrix =
        Matrix().apply {
            setRotate(90f * turns)
            // The rotation around the corner of the photo moves it out of the positive range.
            when (turns) {
                1 -> postTranslate(height.toFloat(), 0f)
                2 -> postTranslate(width.toFloat(), height.toFloat())
                3 -> postTranslate(0f, width.toFloat())
            }
            postTranslate(side / 2 - centerX, side / 2 - centerY)
            postScale(size / side, size / side)
        }

    /** Returns the square as an opaque bitmap with sides of [size]. */
    fun render(photo: Bitmap, size: Int): Bitmap {
        // Filtering only looks at the nearest pixels, so a large photo is halved step by step.
        var step = size
        while (side > 2 * step) step *= 2
        var result = Bitmap.createBitmap(step, step, Bitmap.Config.ARGB_8888)
        Canvas(result).run {
            drawColor(Color.WHITE)
            drawBitmap(photo, toMatrix(step.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        while (step > size) {
            step /= 2
            result = Bitmap.createScaledBitmap(result, step, step, /* filter= */ true)
        }
        return result
    }

    fun toArray(): FloatArray = floatArrayOf(turns.toFloat(), zoom, centerX, centerY)

    companion object {
        private const val MIN_ZOOM_RANGE = 4f

        /** The middle of the photo. */
        fun of(photo: Bitmap): IconCrop =
            IconCrop(photo.width, photo.height, 0, 1f, photo.width / 2f, photo.height / 2f)

        /** Reads the values of [toArray]. */
        fun of(photo: Bitmap, values: FloatArray): IconCrop =
            IconCrop(
                    photo.width,
                    photo.height,
                    values[0].toInt(),
                    values[1],
                    values[2],
                    values[3],
                )
                .zoomBy(1f)
    }
}
