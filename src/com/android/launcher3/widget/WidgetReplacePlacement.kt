/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import android.appwidget.AppWidgetProviderInfo.RESIZE_HORIZONTAL
import android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL
import com.android.launcher3.WorkspaceLayoutManager.FIRST_SCREEN_ID

/** Cells of one page, as the database counts them: a page is one panel. */
data class Cells(val page: Int, val x: Int, val y: Int, val spanX: Int, val spanY: Int) {

    fun overlaps(other: Cells): Boolean =
        page == other.page &&
            x < other.x + other.spanX &&
            other.x < x + spanX &&
            y < other.y + other.spanY &&
            other.y < y + spanY
}

/** What else is on the desktop. [newPage] is the id for a page after all others. */
class DesktopCells(val items: List<Cells>, val pages: Set<Int>, val newPage: Int) {

    /** Adds the pages that only the screen knows. Two panels always have both pages of a pair. */
    fun withPages(shown: Set<Int>, isTwoPanels: Boolean): DesktopCells {
        val known = pages + shown
        val next = maxOf(newPage, (known.maxOrNull() ?: -1) + 1)
        return if (isTwoPanels) {
            DesktopCells(items, known.flatMap { listOf(it, it xor 1) }.toSet(), next + next % 2)
        } else {
            DesktopCells(items, known, next)
        }
    }
}

/** The sizes that a widget can have on one axis. */
data class SpanLimits(val default: Int, val min: Int, val max: Int, val isResizable: Boolean) {

    fun allows(span: Int): Boolean = span == default || (isResizable && span in min..max)

    companion object {
        fun horizontal(info: LauncherAppWidgetProviderInfo) =
            SpanLimits(
                info.spanX,
                info.minSpanX,
                info.maxSpanX,
                info.resizeMode and RESIZE_HORIZONTAL != 0,
            )

        fun vertical(info: LauncherAppWidgetProviderInfo) =
            SpanLimits(
                info.spanY,
                info.minSpanY,
                info.maxSpanY,
                info.resizeMode and RESIZE_VERTICAL != 0,
            )
    }
}

/** Finds the size and the place of a widget that replaces another one. */
class WidgetReplacePlacement(
    private val columns: Int,
    private val rows: Int,
    private val isFirstRowPinned: Boolean,
    private val isFreeLayout: Boolean,
) {

    /** The size of the old widget if the new one can have it, else the default size. */
    fun size(
        oldSpanX: Int,
        oldSpanY: Int,
        horizontal: SpanLimits,
        vertical: SpanLimits,
    ): Pair<Int, Int> =
        if (horizontal.allows(oldSpanX) && vertical.allows(oldSpanY)) {
            Pair(oldSpanX, oldSpanY)
        } else {
            Pair(horizontal.default.coerceIn(1, columns), vertical.default.coerceIn(1, rows))
        }

    /**
     * The nearest place that touches the cells of [old], else the first one on a later page, else a
     * new page. [desktop] does not have the old widget. No other item moves.
     */
    fun place(old: Cells, spanX: Int, spanY: Int, desktop: DesktopCells): Cells {
        val width = spanX.coerceIn(1, columns)
        val height = spanY.coerceIn(1, rows)
        if (isFreeLayout) {
            // Items may overlap here.
            return Cells(
                old.page,
                old.x.coerceIn(0, columns - width),
                old.y.coerceIn(0, rows - height),
                width,
                height,
            )
        }

        fun cells(page: Int, xs: IntRange, ys: IntRange) =
            ys.flatMap { y -> xs.map { x -> Cells(page, x, y, width, height) } }

        val taken =
            if (isFirstRowPinned) desktop.items + Cells(FIRST_SCREEN_ID, 0, 0, columns, 1)
            else desktop.items
        fun isFree(cells: Cells) =
            cells.x >= 0 &&
                cells.y >= 0 &&
                cells.x + width <= columns &&
                cells.y + height <= rows &&
                taken.none(cells::overlaps)

        fun distance(cells: Cells): Int {
            val dx = cells.x - old.x
            val dy = cells.y - old.y
            return dx * dx + dy * dy
        }

        val near =
            cells(
                    old.page,
                    old.x - width + 1..old.x + old.spanX - 1,
                    old.y - height + 1..old.y + old.spanY - 1,
                )
                .filter(::isFree)
                .minWithOrNull(compareBy<Cells>({ distance(it) }, { it.y }, { it.x }))
        if (near != null) return near

        return desktop.pages
            .filter { it > old.page }
            .sorted()
            .firstNotNullOfOrNull { page ->
                cells(page, 0..columns - width, 0..rows - height).firstOrNull(::isFree)
            } ?: Cells(desktop.newPage, 0, 0, width, height)
    }
}
