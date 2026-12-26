/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import com.android.launcher3.util.GridOccupancy

/** Finds the cells for items that are dropped on a page together. */
object GroupDropPlanner {

    /** An item with its place relative to the one that is held, in cells. */
    data class Item(
        val id: Int,
        val x: Int,
        val y: Int,
        val spanX: Int,
        val spanY: Int,
    )

    /** The top left cell for an item on one of the [panel]s. */
    data class Place(val panel: Int, val x: Int, val y: Int, val spanX: Int, val spanY: Int)

    /**
     * Keeps the items as they lie to each other, with the held one, the first, at [column] and
     * [row]. The whole group moves inwards if it would reach beyond the page. An item whose cells
     * are taken gets the nearest free ones, and is left out if there are none.
     *
     * @param panels the occupied cells of the panels of the page, from left to right. The places
     *   are marked in them.
     */
    fun plan(
        items: List<Item>,
        column: Int,
        row: Int,
        panels: List<GridOccupancy>,
        columns: Int,
        rows: Int,
    ): Map<Int, Place> {
        if (items.isEmpty() || panels.isEmpty()) return emptyMap()
        val width = columns * panels.size
        val left = inside(column, items.minOf { it.x }, items.maxOf { it.x + it.spanX }, width)
        val top = inside(row, items.minOf { it.y }, items.maxOf { it.y + it.spanY }, rows)
        val places = LinkedHashMap<Int, Place>()

        fun take(item: Item, x: Int, y: Int, spanX: Int, spanY: Int): Boolean {
            if (x < 0) return false
            val panel = x / columns
            val occupied = panels.getOrNull(panel) ?: return false
            val cell = x % columns
            if (!occupied.isRegionVacant(cell, y, spanX, spanY)) return false
            occupied.markCells(cell, y, spanX, spanY, true)
            places[item.id] = Place(panel, cell, y, spanX, spanY)
            return true
        }

        // Those that can keep their place come first, so that no other item takes it.
        val rest = items.filterNot { take(it, left + it.x, top + it.y, it.spanX, it.spanY) }
        val cells = (0 until rows).flatMap { y -> (0 until width).map { it to y } }
        for (item in rest) {
            val x = left + item.x
            val y = top + item.y
            val nearest =
                cells.sortedBy { (cellX, cellY) ->
                    (cellX - x) * (cellX - x) + (cellY - y) * (cellY - y)
                }
            nearest.any { (cellX, cellY) -> take(item, cellX, cellY, item.spanX, item.spanY) }
        }
        return places
    }

    /** Moves [start] so that the range from [min] to [max] around it is between 0 and [count]. */
    private fun inside(start: Int, min: Int, max: Int, count: Int) =
        if (max - min > count) start else start.coerceIn(-min, count - max)
}
