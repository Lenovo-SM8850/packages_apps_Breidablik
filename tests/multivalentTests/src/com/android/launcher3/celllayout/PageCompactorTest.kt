/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.celllayout

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.celllayout.PageCompactor.Cell
import com.android.launcher3.celllayout.PageCompactor.Move
import com.android.launcher3.util.GridOccupancy
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class PageCompactorTest {

    private val blocked = GridOccupancy(COLUMNS, ROWS)

    private fun compact(vararg items: Cell, rtl: Boolean = false) =
        PageCompactor.compact(items.toList(), blocked, COLUMNS, ROWS, rtl)

    @Test
    fun itemsMoveForwardInReadingOrder() {
        assertThat(compact(Cell(3, 2), Cell(2, 0)))
            .containsExactly(Move(1, 0, 0), Move(0, 1, 0))
            .inOrder()
    }

    @Test
    fun itemsFillAroundWidget() {
        blocked.markCells(1, 0, 2, 2, true)

        assertThat(compact(Cell(0, 0), Cell(0, 1), Cell(2, 2)))
            .containsExactly(Move(1, 3, 0), Move(2, 0, 1))
            .inOrder()
    }

    @Test
    fun itemsFillAroundLargeFolder() {
        blocked.markCells(0, 0, 2, 2, true)

        assertThat(compact(Cell(3, 2), Cell(1, 2)))
            .containsExactly(Move(1, 2, 0), Move(0, 3, 0))
            .inOrder()
    }

    @Test
    fun itemsStayBelowAtAGlance() {
        blocked.markCells(0, 0, COLUMNS, 1, true)

        assertThat(compact(Cell(2, 2))).containsExactly(Move(0, 0, 1))
    }

    @Test
    fun fullPageDoesNotMove() {
        val items = (0 until COLUMNS * ROWS).map { Cell(it % COLUMNS, it / COLUMNS) }

        assertThat(compact(*items.toTypedArray())).isEmpty()
    }

    @Test
    fun emptyPageDoesNotMove() {
        assertThat(compact()).isEmpty()
    }

    @Test
    fun compactPageDoesNotMove() {
        blocked.markCells(1, 0, 1, 1, true)

        assertThat(compact(Cell(0, 0), Cell(2, 0))).isEmpty()
    }

    @Test
    fun rtlStartsAtTheRight() {
        blocked.markCells(3, 0, 1, 1, true)

        assertThat(compact(Cell(3, 1), Cell(0, 0), rtl = true))
            .containsExactly(Move(1, 2, 0), Move(0, 1, 0))
            .inOrder()
    }

    @Test
    fun undoRestoresTheExactCells() {
        // A reserved first row and an obstacle in the middle of the next one.
        blocked.markCells(0, 0, COLUMNS, 1, true)
        blocked.markCells(1, 1, 2, 1, true)
        val items = listOf(Cell(3, 2), Cell(0, 1), Cell(2, 2))

        for (rtl in listOf(false, true)) {
            val moves = compact(*items.toTypedArray(), rtl = rtl)!!
            val cells = PageCompactor.apply(items, moves).toMutableList()
            assertThat(cells).isNotEqualTo(items)

            for (move in PageCompactor.undo(items, moves)) {
                assertThat(cells).doesNotContain(Cell(move.x, move.y))
                cells[move.index] = Cell(move.x, move.y)
            }
            assertThat(cells).containsExactlyElementsIn(items).inOrder()
        }
    }

    @Test
    fun inconsistentPageIsRejected() {
        blocked.markCells(1, 1, 1, 1, true)

        assertThat(compact(Cell(1, 1))).isNull()
        assertThat(compact(Cell(2, 2), Cell(2, 2))).isNull()
        assertThat(compact(Cell(COLUMNS, 0))).isNull()
    }

    private companion object {
        const val COLUMNS = 4
        const val ROWS = 3
    }
}
