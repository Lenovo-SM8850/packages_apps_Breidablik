/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.Workspace
import com.android.launcher3.WorkspaceFreeMode.DEFAULT_ICON_ROTATION
import com.android.launcher3.WorkspaceFreeMode.DEFAULT_ICON_SCALE
import com.android.launcher3.WorkspaceFreeMode.UNSET
import com.android.launcher3.provider.LauncherDbUtils.SQLiteTransaction
import com.android.launcher3.util.GridOccupancy
import java.util.TreeMap

/** Repairs dock positions before LoaderCursor can reject out-of-bounds items. */
object HotseatOverflow {
    fun relocate(
        db: SQLiteDatabase,
        count: Int,
        columns: Int,
        rows: Int,
        pinned: Boolean,
        freeLayout: Boolean,
        lastKeptId: Int = -1,
    ) {
        SQLiteTransaction(db).use { transaction ->
            val occupied = BooleanArray(count)
            val overflow = mutableListOf<Int>()
            db.query(
                    TABLE_NAME,
                    arrayOf(_ID, SCREEN),
                    "$CONTAINER = $CONTAINER_HOTSEAT",
                    null,
                    null,
                    null,
                    "$SCREEN, $_ID",
                )
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        val slot = cursor.getInt(1)
                        if (slot in occupied.indices && !occupied[slot]) {
                            occupied[slot] = true
                        } else {
                            overflow.add(cursor.getInt(0))
                        }
                    }
                }
            if (overflow.isEmpty()) return

            val pages by lazy { workspace(db, columns, rows, pinned, freeLayout) }
            val cell = IntArray(2)
            for (id in overflow) {
                val values = ContentValues()
                val slot = occupied.indexOf(false)
                if (slot >= 0) {
                    occupied[slot] = true
                    values.put(SCREEN, slot)
                    values.put(CELLX, slot)
                    values.put(CELLY, 0)
                } else {
                    val page =
                        pages.entries.firstOrNull { it.value.findVacantCell(cell, 1, 1) }?.key
                            ?: (maxOf(pages.lastKey(), lastKeptId) + 1).also {
                                pages[it] = GridOccupancy(columns, rows)
                                cell.fill(0)
                            }
                    pages.getValue(page).markCells(cell[0], cell[1], 1, 1, true)
                    values.put(CONTAINER, CONTAINER_DESKTOP)
                    values.put(SCREEN, page)
                    values.put(CELLX, cell[0])
                    values.put(CELLY, cell[1])
                }
                values.put(FREEX, UNSET)
                values.put(FREEY, UNSET)
                check(db.update(TABLE_NAME, values, "$_ID = ?", arrayOf(id.toString())) == 1)
            }
            transaction.commit()
        }
    }

    private fun workspace(
        db: SQLiteDatabase,
        columns: Int,
        rows: Int,
        pinned: Boolean,
        freeLayout: Boolean,
    ): TreeMap<Int, GridOccupancy> {
        val pages = TreeMap<Int, GridOccupancy>()
        val first = GridOccupancy(columns, rows)
        pages[Workspace.FIRST_SCREEN_ID] = first
        if (pinned) first.markCells(0, 0, columns, 1, true)
        db.query(
                TABLE_NAME,
                arrayOf(
                    SCREEN,
                    CELLX,
                    CELLY,
                    SPANX,
                    SPANY,
                    FREEX,
                    FREEY,
                    FREE_SCALE,
                    FREE_ROTATION,
                ),
                "$CONTAINER = $CONTAINER_DESKTOP",
                null,
                null,
                null,
                null,
            )
            .use { cursor ->
                while (cursor.moveToNext()) {
                    val page = pages.getOrPut(cursor.getInt(0)) { GridOccupancy(columns, rows) }
                    // A freely positioned item can cover cells far from its stored grid
                    // coordinates.
                    if (
                        freeLayout &&
                            ((cursor.getInt(5) >= 0 && cursor.getInt(6) >= 0) ||
                                cursor.getFloat(7) != DEFAULT_ICON_SCALE ||
                                cursor.getFloat(8) != DEFAULT_ICON_ROTATION)
                    ) {
                        page.markCells(0, 0, columns, rows, true)
                    } else {
                        page.markCells(
                            cursor.getInt(1),
                            cursor.getInt(2),
                            cursor.getInt(3).coerceAtLeast(1),
                            cursor.getInt(4).coerceAtLeast(1),
                            true,
                        )
                    }
                }
            }
        return pages
    }
}
