/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

/** The size of the buttons above a page, and the gap between them. */
data class HeaderButtons(val width: Int, val gap: Int) {
    companion object {
        /** The usual [size], or less for [count] buttons that need more than [available]. */
        fun fit(
            available: Int,
            count: Int,
            size: HeaderButtons,
            least: HeaderButtons,
        ): HeaderButtons {
            if (count < 2) return size
            val gap = ((available - count * size.width) / (count - 1)).coerceIn(least.gap, size.gap)
            val width = ((available - (count - 1) * gap) / count).coerceIn(least.width, size.width)
            return HeaderButtons(width, gap)
        }
    }
}

/** All coordinates are window pixels. The page bounds cover one unscaled panel at rest. */
class HomeEditLayout(
    width: Int,
    height: Int,
    insets: Bounds,
    page: Bounds,
    sideDock: Boolean,
    dockOnLeft: Boolean,
    density: Float,
    fontScale: Float,
    panels: Int,
    sizes: Sizes,
    panelGap: Float = 0f,
) {
    data class Sizes(
        val row: Float,
        val header: Float,
        val gap: Float,
        val margin: Float,
        val dots: Float,
    )

    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width
            get() = right - left

        val height
            get() = bottom - top

        val centerX
            get() = (left + right) / 2

        val centerY
            get() = (top + bottom) / 2
    }

    private val window =
        Bounds(insets.left, insets.top, width - insets.right, height - insets.bottom)
    private val rowSize = sizes.row + 24 * density * (fontScale - 1).coerceAtLeast(0f)
    private val edge =
        when {
            !sideDock -> window.copy(top = window.bottom - rowSize)
            dockOnLeft -> window.copy(right = window.left + rowSize)
            else -> window.copy(left = window.right - rowSize)
        }
    private val area =
        when {
            !sideDock -> window.copy(bottom = edge.top)
            dockOnLeft -> window.copy(left = edge.right)
            else -> window.copy(right = edge.left)
        }
    private val pageWidth = page.width * panels + panelGap * (panels - 1)
    private val freeHeight = area.height - sizes.header - sizes.dots - 2 * sizes.gap
    val scale =
        minOf(0.75f, freeHeight / page.height, (area.width - 2 * sizes.margin) / pageWidth)
            .coerceAtLeast(0f)
    private val w = pageWidth * scale
    private val h = page.height * scale
    private val top = area.top + sizes.header + sizes.gap + (freeHeight - h) / 2
    val dotsY = top + h + sizes.gap + sizes.dots / 2

    /** The place of the buttons: beside the pages, or in the middle of the space below the dots. */
    val row =
        if (sideDock) edge
        else {
            val center = (dotsY + sizes.dots / 2 + window.bottom) / 2
            edge.copy(top = center - rowSize / 2, bottom = center + rowSize / 2)
        }
    val translationY = top + h / 2 - (height / 2f + (page.centerY - height / 2f) * scale)
    private val pageCenter = page.left + pageWidth / 2
    val translationX = area.centerX - (width / 2f + (pageCenter - width / 2f) * scale)

    /** The bounds of the page that is scrolled to. */
    val tile = Bounds(area.centerX - w / 2, top, area.centerX + w / 2, top + h)
}
