/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class WidgetReplacePlacementTest {

    private val grid = placement()
    private val old = Cells(1, 1, 2, 2, 2)

    private fun placement(pinned: Boolean = false, free: Boolean = false) =
        WidgetReplacePlacement(4, 5, pinned, free)

    private fun desktop(vararg items: Cells, pages: Set<Int> = setOf(0, 1), newPage: Int = 2) =
        DesktopCells(items.toList(), pages, newPage)

    private fun resizable(default: Int, min: Int = 1, max: Int = 4) =
        SpanLimits(default, min, max, isResizable = true)

    private fun fixed(span: Int) = SpanLimits(span, 1, 4, isResizable = false)

    @Test
    fun resizableWidgetTakesTheOldSize() {
        assertThat(grid.size(3, 1, resizable(2), resizable(2))).isEqualTo(Pair(3, 1))
    }

    @Test
    fun fixedAxisWithTheSameSpanTakesTheOldSize() {
        assertThat(grid.size(3, 2, resizable(1), fixed(2))).isEqualTo(Pair(3, 2))
    }

    @Test
    fun oneFixedAxisGivesTheDefaultSize() {
        assertThat(grid.size(3, 1, resizable(2), fixed(2))).isEqualTo(Pair(2, 2))
    }

    @Test
    fun oldSizeOutsideTheLimitsGivesTheDefaultSize() {
        assertThat(grid.size(1, 2, resizable(3, min = 2), resizable(2))).isEqualTo(Pair(3, 2))
        assertThat(grid.size(4, 2, resizable(2, max = 3), resizable(2))).isEqualTo(Pair(2, 2))
    }

    @Test
    fun defaultSizeIsLimitedToTheGrid() {
        assertThat(grid.size(1, 1, fixed(6), fixed(9))).isEqualTo(Pair(4, 5))
    }

    @Test
    fun sameSizeTakesTheSameCells() {
        assertThat(grid.place(old, 2, 2, desktop())).isEqualTo(old)
    }

    @Test
    fun otherSizeKeepsTheTopLeftCell() {
        assertThat(grid.place(old, 3, 1, desktop())).isEqualTo(Cells(1, 1, 2, 3, 1))
    }

    @Test
    fun takesTheNearestPlaceThatOverlaps() {
        val blocker = Cells(1, 3, 2, 1, 1)
        assertThat(grid.place(old, 3, 2, desktop(blocker))).isEqualTo(Cells(1, 0, 2, 3, 2))
    }

    @Test
    fun placeAtTheEdgeStaysInTheGrid() {
        val corner = Cells(1, 3, 4, 1, 1)
        assertThat(grid.place(corner, 2, 2, desktop())).isEqualTo(Cells(1, 2, 3, 2, 2))
    }

    @Test
    fun fullPageUsesTheFirstLaterPageWithRoom() {
        val items =
            arrayOf(
                Cells(1, 0, 0, 4, 2),
                Cells(1, 0, 4, 4, 1),
                Cells(2, 0, 0, 4, 4),
                Cells(5, 0, 0, 1, 1),
            )
        val place = grid.place(old, 2, 3, desktop(*items, pages = setOf(0, 1, 5, 2), newPage = 6))
        assertThat(place).isEqualTo(Cells(5, 1, 0, 2, 3))
    }

    @Test
    fun noRoomGivesANewPageAndNeverAnEarlierOne() {
        val place = grid.place(old, 4, 5, desktop(Cells(1, 0, 0, 1, 1)))
        assertThat(place).isEqualTo(Cells(2, 0, 0, 4, 5))
    }

    @Test
    fun pinnedRowOfTheFirstPageIsTaken() {
        val first = Cells(0, 0, 1, 2, 1)
        assertThat(placement(pinned = true).place(first, 2, 5, desktop(pages = setOf(0))))
            .isEqualTo(Cells(2, 0, 0, 2, 5))
        assertThat(placement(pinned = true).place(first, 2, 4, desktop(pages = setOf(0))))
            .isEqualTo(Cells(0, 0, 1, 2, 4))
    }

    @Test
    fun freeLayoutKeepsThePlaceOverOtherItems() {
        val place = placement(free = true).place(old, 3, 2, desktop(Cells(1, 0, 0, 4, 5)))
        assertThat(place).isEqualTo(Cells(1, 1, 2, 3, 2))
    }

    @Test
    fun newPageIsAfterThePagesOnTheScreen() {
        assertThat(desktop().withPages(setOf(0, 4), isTwoPanels = false).newPage).isEqualTo(5)
    }

    @Test
    fun twoPanelsHaveBothPagesOfAPairAndStartWithAnEvenOne() {
        val pages = desktop(pages = setOf(0, 2)).withPages(setOf(0), isTwoPanels = true)
        assertThat(pages.pages).containsExactly(0, 1, 2, 3)
        assertThat(pages.newPage).isEqualTo(4)
    }
}
