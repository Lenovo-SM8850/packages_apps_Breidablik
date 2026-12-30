/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import com.android.launcher3.graphics.ShapeDelegate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Finds how icons have to shrink and move together to stay inside the shape of a folder. */
object ShapeFit {

    /** [scale] is around the center of the shape, and the icons then move by ([dx], [dy]). */
    data class Fit(val scale: Float, val dx: Float, val dy: Float)

    @JvmField val UNCHANGED = Fit(1f, 0f, 0f)

    /** Icons get no smaller than this, even if some of them then reach over the edge. */
    private const val MIN_SCALE = 0.5f
    private const val SCALE_STEPS = 8

    /** Relative to the size of the shape. */
    private const val TOLERANCE = 0.005f
    private const val FIRST_MOVE = 0.08f
    private const val LAST_MOVE = 0.005f

    /** Moving the icons off the center has to be worth it. */
    private const val MIN_GAIN = 0.01f

    private val DIRECTIONS =
        arrayOf(0 to 1, 0 to -1, 1 to 0, -1 to 0, 1 to 1, -1 to -1, 1 to -1, -1 to 1)

    private data class Key(
        val shape: ShapeDelegate,
        val width: Float,
        val height: Float,
        val shapeCorner: Float,
        val icons: Icons,
    )

    /**
     * Square icons with round corners.
     *
     * @param centers x and y of each icon from the center of the shape, in turn
     * @param radius half the size of an icon
     * @param corner the corner radius of an icon, which is the same as [radius] for a circle
     * @param margin space to keep between an icon and the edge
     */
    data class Icons(
        val centers: List<Float>,
        val radius: Float,
        val corner: Float,
        val margin: Float,
    )

    private val cache = LruCache<Key, Fit>(64)

    /** [shapeCorner] is only used for a [ShapeDelegate.RoundedSquare]. */
    @JvmStatic
    fun fit(
        shape: ShapeDelegate,
        width: Float,
        height: Float,
        shapeCorner: Float,
        icons: Icons,
    ): Fit {
        if (width <= 0 || height <= 0 || icons.centers.isEmpty()) return UNCHANGED
        val key = Key(shape, width, height, shapeCorner, icons)
        cache[key]?.let { return it }
        val bounds = RectF(-width / 2, -height / 2, width / 2, height / 2)
        val path = Path()
        if (shape is ShapeDelegate.RoundedSquare) {
            path.addRoundRect(bounds, shapeCorner, shapeCorner, Path.Direction.CW)
        } else {
            shape.addToPathInBounds(path, bounds)
        }
        // Three values for each point, of which the first is how far along the path it is.
        val points = path.approximate(min(width, height) * TOLERANCE / 2)
        val outline = FloatArray(points.size / 3 * 2) { points[it / 2 * 3 + 1 + it % 2] }
        return find(outline, min(width, height), icons).also { cache.put(key, it) }
    }

    /** @param outline x and y of each corner of a polygon around (0, 0), in turn */
    fun find(outline: FloatArray, size: Float, icons: Icons): Fit {
        if (outline.size < 6) return UNCHANGED
        fun fits(scale: Float, dx: Float, dy: Float) =
            fits(outline, icons, scale, dx, dy, size * TOLERANCE)

        fun largest(from: Float, dx: Float, dy: Float): Float {
            if (fits(1f, dx, dy)) return 1f
            var low = from
            var high = 1f
            repeat(SCALE_STEPS) {
                val middle = (low + high) / 2
                if (fits(middle, dx, dy)) low = middle else high = middle
            }
            return low
        }

        var best = Fit(largest(MIN_SCALE, 0f, 0f), 0f, 0f)
        var move = FIRST_MOVE
        while (move >= LAST_MOVE && best.scale < 1f) {
            val wanted = min(best.scale + MIN_GAIN, 1f)
            val better =
                DIRECTIONS.firstNotNullOfOrNull { (x, y) ->
                    val dx = best.dx + x * move * size
                    val dy = best.dy + y * move * size
                    if (fits(wanted, dx, dy)) Fit(largest(wanted, dx, dy), dx, dy) else null
                }
            if (better != null) best = better else move /= 2
        }
        return best
    }

    private fun fits(
        outline: FloatArray,
        icons: Icons,
        scale: Float,
        dx: Float,
        dy: Float,
        tolerance: Float,
    ): Boolean {
        val corner = icons.corner * scale
        // The centers of the round corners. For a circle they are all in the middle.
        val inner = (icons.radius - icons.corner) * scale
        val distance = corner + icons.margin * scale - tolerance
        for (i in icons.centers.indices step 2) {
            val x = icons.centers[i] * scale + dx
            val y = icons.centers[i + 1] * scale + dy
            if (inner <= 0f) {
                if (!isInside(outline, x, y, distance)) return false
            } else if (
                !isClear(outline, x, y, inner, distance) ||
                    !isInside(outline, x - inner, y - inner, distance) ||
                    !isInside(outline, x + inner, y - inner, distance) ||
                    !isInside(outline, x - inner, y + inner, distance) ||
                    !isInside(outline, x + inner, y + inner, distance)
            ) {
                return false
            }
        }
        return true
    }

    /** Whether no corner of the polygon, as in the notch of a heart, reaches into the icon. */
    private fun isClear(
        outline: FloatArray,
        x: Float,
        y: Float,
        inner: Float,
        distance: Float,
    ): Boolean {
        for (i in outline.indices step 2) {
            val dx = max(abs(outline[i] - x) - inner, 0f)
            val dy = max(abs(outline[i + 1] - y) - inner, 0f)
            if (sqrt(dx * dx + dy * dy) < distance) return false
        }
        return true
    }

    /** Whether the point is inside of the polygon and at least [distance] away from its edge. */
    private fun isInside(outline: FloatArray, x: Float, y: Float, distance: Float): Boolean {
        var inside = false
        var ax = outline[outline.size - 2]
        var ay = outline[outline.size - 1]
        for (i in outline.indices step 2) {
            val bx = outline[i]
            val by = outline[i + 1]
            val ex = bx - ax
            val ey = by - ay
            val length = ex * ex + ey * ey
            val t = if (length == 0f) 0f else ((x - ax) * ex + (y - ay) * ey) / length
            val px = ax + t.coerceIn(0f, 1f) * ex - x
            val py = ay + t.coerceIn(0f, 1f) * ey - y
            if (sqrt(px * px + py * py) < distance) return false
            if ((ay > y) != (by > y) && x < ax + (y - ay) * ex / ey) inside = !inside
            ax = bx
            ay = by
        }
        return inside
    }
}
