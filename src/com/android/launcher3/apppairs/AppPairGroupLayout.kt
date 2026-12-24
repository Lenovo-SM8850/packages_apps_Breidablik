/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.apppairs

import android.graphics.RectF
import com.android.launcher3.model.data.AppPairInfo

/** Places the background panels of an icon that holds three or four apps. */
object AppPairGroupLayout {

    /**
     * @property radii the corner radii in the order of
     *   [android.graphics.Canvas.drawDoubleRoundRect]
     * @property pivotX the X position that stays in place while the panel is scaled
     * @property pivotY the Y position that stays in place while the panel is scaled
     */
    class Panel(val rect: RectF, val radii: FloatArray, val pivotX: Float, val pivotY: Float)

    private enum class Side {
        START,
        END,
        BOTH,
    }

    /**
     * Returns one panel for each app, in the order of [AppPairInfo.getAppContents]: both apps of
     * the first half come before those of the second half.
     *
     * @param inset the distance from the icon bounds to the panels
     * @param gap the distance between two panels
     */
    @JvmStatic
    fun getPanels(
        count: Int,
        shape: Int,
        isLeftRightSplit: Boolean,
        iconSize: Int,
        inset: Float,
        gap: Float,
        bigRadius: Float,
        smallRadius: Float,
    ): List<Panel> {
        // Three side by side panels would leave room for icons of only about half the size used in
        // pairs, so columns are always shown as two panels above one.
        val isColumns = count == 3 && shape == AppPairInfo.THREE_COLUMNS
        val splitFirstHalf = count > 3 || shape != AppPairInfo.SECOND_HALF_SPLIT
        val splitSecondHalf = count > 3 || !splitFirstHalf

        val cells = halfCells(Side.START, splitFirstHalf) + halfCells(Side.END, splitSecondHalf)
        return cells.map { (main, cross) ->
            val isHorizontal = isLeftRightSplit && !isColumns
            val x = if (isHorizontal) main else cross
            val y = if (isHorizontal) cross else main

            val middle = iconSize / 2f
            val startEdge = middle - gap / 2f
            val endEdge = middle + gap / 2f
            fun low(side: Side) = if (side == Side.END) endEdge else inset
            fun high(side: Side) = if (side == Side.START) startEdge else iconSize - inset
            fun pivot(side: Side) =
                when (side) {
                    Side.START -> startEdge
                    Side.END -> endEdge
                    Side.BOTH -> middle
                }
            // Only the corners of the whole icon are large.
            fun radius(xCorner: Side, yCorner: Side) =
                if ((x == xCorner || x == Side.BOTH) && (y == yCorner || y == Side.BOTH)) bigRadius
                else smallRadius

            val topLeft = radius(Side.START, Side.START)
            val topRight = radius(Side.END, Side.START)
            val bottomRight = radius(Side.END, Side.END)
            val bottomLeft = radius(Side.START, Side.END)
            Panel(
                RectF(low(x), low(y), high(x), high(y)),
                floatArrayOf(
                    topLeft,
                    topLeft,
                    topRight,
                    topRight,
                    bottomRight,
                    bottomRight,
                    bottomLeft,
                    bottomLeft,
                ),
                pivot(x),
                pivot(y),
            )
        }
    }

    /** Returns the position of each panel in one half: along the split, then across it. */
    private fun halfCells(half: Side, isSplit: Boolean): List<Pair<Side, Side>> =
        if (isSplit) listOf(half to Side.START, half to Side.END) else listOf(half to Side.BOTH)
}
