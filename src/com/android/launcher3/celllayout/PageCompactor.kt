/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.celllayout

import com.android.launcher3.util.GridOccupancy

/** Calculates how the 1x1 items of one page move into its earliest free cells. */
object PageCompactor {

    data class Cell(val x: Int, val y: Int)

    /** New cell of the item at [index] of the list given to [compact]. */
    data class Move(val index: Int, val x: Int, val y: Int)

    /**
     * Returns only the items which have to move, in reading order. Applied in that order, every
     * item moves into a cell which is free at that moment.
     *
     * @param items cells of the movable 1x1 items
     * @param blockedCells cells of everything which stays where it is
     * @param rtl whether reading order starts at the highest column
     * @return null if the page is inconsistent: an item is outside the grid, on a blocked cell or
     *   on another item.
     */
    @JvmStatic
    fun compact(
        items: List<Cell>,
        blockedCells: GridOccupancy,
        columns: Int,
        rows: Int,
        rtl: Boolean,
    ): List<Move>? {
        val valid =
            items.all { it.x in 0 until columns && it.y in 0 until rows } &&
                items.none { blockedCells.cells[it.x][it.y] } &&
                items.toSet().size == items.size
        if (!valid) return null

        fun column(x: Int) = if (rtl) columns - 1 - x else x
        val freeCells =
            (0 until rows * columns)
                .map { Cell(column(it % columns), it / columns) }
                .filterNot { blockedCells.cells[it.x][it.y] }
        return items.indices
            .sortedBy { items[it].y * columns + column(items[it].x) }
            .zip(freeCells)
            .filter { (index, cell) -> items[index] != cell }
            .map { (index, cell) -> Move(index, cell.x, cell.y) }
    }

    /** The cells of [items] once [moves] are made. */
    @JvmStatic
    fun apply(items: List<Cell>, moves: List<Move>): List<Cell> =
        items.toMutableList().also { cells ->
            moves.forEach { cells[it.index] = Cell(it.x, it.y) }
        }

    /** Takes [moves] back, in an order in which every item finds its former cell free. */
    @JvmStatic
    fun undo(items: List<Cell>, moves: List<Move>): List<Move> =
        moves.asReversed().map { Move(it.index, items[it.index].x, items[it.index].y) }
}
