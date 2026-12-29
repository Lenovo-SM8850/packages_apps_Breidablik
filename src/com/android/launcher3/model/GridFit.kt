/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.WorkspaceFreeMode.UNSET
import com.android.launcher3.WorkspaceLayoutManager.FIRST_SCREEN_ID
import com.android.launcher3.provider.LauncherDbUtils.SQLiteTransaction
import com.android.launcher3.util.GridOccupancy
import com.android.launcher3.util.SQLiteTable
import java.util.TreeMap

object GridFit {
    data class Grid(val columns: Int, val rows: Int, val pinnedFirstRow: Boolean)

    data class Minimum(val width: Int, val height: Int, val label: String)

    data class Plan(
        val changes: List<Item>,
        val moved: Int,
        val shrunk: Int,
        val blocked: Map<Int, Minimum>,
        val grown: Int = 0,
    )

    data class Item(
        val id: Int,
        val page: Int,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val square: Boolean = false,
    ) {
        fun firstRow(grid: Grid, freeLayout: Boolean) =
            if (!freeLayout && grid.pinnedFirstRow && page == FIRST_SCREEN_ID) 1 else 0

        fun fits(grid: Grid, freeLayout: Boolean): Boolean {
            val top = firstRow(grid, freeLayout)
            return width in 1..grid.columns &&
                height in 1..(grid.rows - top) &&
                x in 0..(grid.columns - width) &&
                y in top..(grid.rows - height)
        }
    }

    /**
     * Returns only the rows that need updating. New pages come after [lastKeptId], the last page
     * that stays when empty.
     */
    fun place(
        items: List<Item>,
        grid: Grid,
        freeLayout: Boolean,
        lastKeptId: Int = -1,
    ): List<Item> = plan(items, grid, freeLayout, lastKeptId, emptyMap()).changes

    fun plan(
        items: List<Item>,
        grid: Grid,
        freeLayout: Boolean,
        lastKeptId: Int,
        minimums: Map<Int, Minimum>,
    ): Plan = plan(items, grid, freeLayout, lastKeptId, minimums, emptySet())

    internal fun plan(
        items: List<Item>,
        grid: Grid,
        freeLayout: Boolean,
        lastKeptId: Int,
        minimums: Map<Int, Minimum>,
        stackAnchors: Set<Int>,
    ): Plan {
        val blocked = buildMap {
            for (item in items) {
                val minimum = minimums[item.id] ?: continue
                if (minimum.width > grid.columns || minimum.height > grid.rows) {
                    put(item.id, minimum)
                }
            }
        }
        if (blocked.isNotEmpty()) return Plan(emptyList(), 0, 0, blocked)

        val pages = TreeMap<Int, GridOccupancy>()
        val changes = mutableListOf<Item>()
        val pending = mutableListOf<Item>()
        val order = compareBy<Item>({ it.page }, { it.y }, { it.x }, { it.id })
        fun reserve(item: Item) {
            pages.getValue(item.page).markCells(item.x, item.y, item.width, item.height, true)
        }

        val priority = compareByDescending<Item> { it.width.toLong() * it.height }.then(order)
        for (item in items.sortedWith(priority)) {
            // A new page can always hold a full grid. Only reserve the row during the search.
            val minimum = minimums[item.id]
            val top =
                if (minimum != null || item.id in stackAnchors) 0
                else item.firstRow(grid, freeLayout)
            var width = item.width.coerceIn(minimum?.width ?: 1, grid.columns)
            var height = item.height.coerceIn(minimum?.height ?: 1, grid.rows - top)
            if (item.square) {
                width = minOf(width, height)
                height = width
            }
            if (freeLayout) {
                val fitted =
                    item.copy(
                        x = item.x.coerceIn(0, grid.columns - width),
                        y = item.y.coerceIn(0, grid.rows - height),
                        width = width,
                        height = height,
                    )
                if (fitted != item) changes.add(fitted)
                continue
            }
            val page = pages.getOrPut(item.page) { GridOccupancy(grid.columns, grid.rows) }
            if (
                item.fits(grid, false) &&
                    width == item.width &&
                    height == item.height &&
                    page.isRegionVacant(item.x, item.y, width, height)
            ) {
                reserve(item)
            } else {
                pending.add(item.copy(width = width, height = height))
            }
        }

        for (item in pending.sortedWith(priority)) {
            val fitted =
                pages.tailMap(item.page).entries.firstNotNullOfOrNull { (page, occupied) ->
                    val target = item.copy(page = page)
                    var best: Item? = null
                    var distance = Double.POSITIVE_INFINITY
                    for (y in target.firstRow(grid, false)..(grid.rows - item.height)) {
                        for (x in 0..(grid.columns - item.width)) {
                            if (!occupied.isRegionVacant(x, y, item.width, item.height)) continue
                            val dx = x.toDouble() - item.x
                            val dy = y.toDouble() - item.y
                            val candidate = dx * dx + dy * dy
                            if (candidate < distance) {
                                best = target.copy(x = x, y = y)
                                distance = candidate
                            }
                        }
                    }
                    best
                }
                    ?: run {
                        val page = Math.addExact(maxOf(pages.lastKey(), lastKeptId), 1)
                        pages[page] = GridOccupancy(grid.columns, grid.rows)
                        item.copy(page = page, x = 0, y = 0)
                    }
            reserve(fitted)
            changes.add(fitted)
        }
        val original = items.associateBy { it.id }
        return Plan(
            changes,
            changes.count {
                val old = original.getValue(it.id)
                it.page != old.page || it.x != old.x || it.y != old.y
            },
            changes.count {
                val old = original.getValue(it.id)
                it.width < old.width || it.height < old.height
            },
            emptyMap(),
            changes.count {
                val old = original.getValue(it.id)
                it.width > old.width || it.height > old.height
            },
        )
    }

    fun fit(
        db: SQLiteDatabase,
        columns: Int,
        rows: Int,
        pinnedFirstRow: Boolean,
        freeLayout: Boolean,
    ) {
        applyFit(db, Grid(columns, rows, pinnedFirstRow), freeLayout, false)
    }

    fun fitIfNeeded(db: SQLiteDatabase, grid: Grid, freeLayout: Boolean, lastKeptId: Int = -1) {
        applyFit(db, grid, freeLayout, true, lastKeptId)
    }

    private fun applyFit(
        db: SQLiteDatabase,
        grid: Grid,
        freeLayout: Boolean,
        onlyOutside: Boolean,
        lastKeptId: Int = -1,
    ) {
        if (db.inTransaction()) {
            fitInTransaction(db, grid, freeLayout, onlyOutside, lastKeptId)
        } else {
            SQLiteTransaction(db).use {
                fitInTransaction(db, grid, freeLayout, onlyOutside, lastKeptId)
                it.commit()
            }
        }
    }

    internal fun fitInTransaction(
        db: SQLiteDatabase,
        grid: Grid,
        freeLayout: Boolean,
        onlyOutside: Boolean,
        lastKeptId: Int = -1,
    ) {
        val desktop = "$CONTAINER = $CONTAINER_DESKTOP"
        val items = mutableListOf<Item>()
        db.query(
                TABLE_NAME,
                arrayOf(_ID, SCREEN, CELLX, CELLY, SPANX, SPANY, ITEM_TYPE),
                desktop,
                null,
                null,
                null,
                null,
            )
            .use { c ->
                while (c.moveToNext()) {
                    items.add(
                        Item(
                            c.getInt(0),
                            c.getInt(1),
                            c.getInt(2),
                            c.getInt(3),
                            c.getInt(4),
                            c.getInt(5),
                            HomeIconSpan.isIconType(c.getInt(6)),
                        )
                    )
                }
            }
        if (onlyOutside && items.all { it.fits(grid, freeLayout) }) return
        // A hidden store can first be fitted after the grid change. Move a full-height stack
        // off the pinned page instead of shrinking it to make room for the first row.
        val anchors =
            if (items.any { it.firstRow(grid, freeLayout) > 0 && it.height >= grid.rows }) {
                WidgetStackRows.read(SQLiteTable(db, TABLE_NAME)).members.keys
            } else emptySet()
        val fit = plan(items, grid, freeLayout, lastKeptId, emptyMap(), anchors)
        applyChanges(db, fit.changes, freeLayout)
    }

    internal fun applyChanges(
        db: SQLiteDatabase,
        changes: List<Item>,
        freeLayout: Boolean,
        onUpdate: (Int, ContentValues) -> Unit = { _, _ -> },
    ) {
        val desktop = "$CONTAINER = $CONTAINER_DESKTOP"
        for (item in changes) {
            val values =
                ContentValues().apply {
                    put(SCREEN, item.page)
                    put(CELLX, item.x)
                    put(CELLY, item.y)
                    put(SPANX, item.width)
                    put(SPANY, item.height)
                    if (!freeLayout) {
                        put(FREEX, UNSET)
                        put(FREEY, UNSET)
                    }
                }
            val args = arrayOf(item.id.toString())
            check(db.update(TABLE_NAME, values, "$desktop AND $_ID = ?", args) == 1)
            onUpdate(item.id, values)
        }
    }
}
