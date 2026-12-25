/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model

import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.WorkspaceFreeMode.UNSET
import com.android.launcher3.model.GridFit.Grid
import com.android.launcher3.model.GridFit.Item
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class GridFitTest {
    private lateinit var db: SQLiteDatabase
    private val grid = Grid(4, 4, true)

    @Before
    fun setUp() {
        db = SQLiteDatabase.createInMemory(SQLiteDatabase.OpenParams.Builder().build())
        addTableToDb(db, 0L, false)
    }

    @After fun tearDown() = db.close()

    @Test
    fun validLayoutNeedsNoUpdates() {
        insert(Item(1, 0, 3, 1, 1, 1))
        db.execSQL(
            "CREATE TRIGGER reject BEFORE UPDATE ON $TABLE_NAME " +
                "BEGIN SELECT RAISE(ABORT, 'update'); END"
        )
        GridFit.fitIfNeeded(db, grid, false)
        GridFit.fit(db, 4, 4, true, false)
    }

    @Test
    fun fewerColumnsKeepsValidCellsAndChoosesNearestVacancy() {
        val outside = Item(1, 1, 5, 2, 1, 1)
        val fixed = Item(2, 1, 3, 2, 1, 1)
        assertEquals(listOf(outside.copy(x = 3, y = 1)), place(outside, fixed))
    }

    @Test
    fun iconStaysSquareWhenItNoLongerFits() {
        val icon = Item(1, 0, 0, 1, 4, 4, square = true)
        assertEquals(listOf(icon.copy(width = 3, height = 3)), place(icon))
    }

    @Test
    fun fewerRowsAndNegativeCells() {
        val below = Item(1, 0, 2, 5, 1, 1)
        val negative = Item(2, 1, -1, -2, 1, 1)
        assertEquals(listOf(below.copy(y = 3), negative.copy(x = 0, y = 0)), place(negative, below))
    }

    @Test
    fun oversizedWidgetUsesAvailableRows() {
        val widget = Item(1, 0, 0, 0, 6, 7)
        insert(widget, ITEM_TYPE_APPWIDGET)
        GridFit.fitIfNeeded(db, grid, false)
        assertRow(widget.copy(y = 1, width = 4, height = 3), free = UNSET)
    }

    @Test
    fun pinnedRowMovesWidgetBeforeIconAndFolderAndKeepsChildrenAndDock() {
        val icon = Item(1, 0, 0, 0, 1, 1)
        val folder = Item(2, 0, 1, 0, 1, 1)
        val widget = Item(3, 0, 2, 0, 2, 2)
        val child = Item(4, 0, 5, 0, 1, 1)
        val dock = Item(5, 6, 6, 0, 1, 1)
        insert(icon)
        insert(folder, ITEM_TYPE_FOLDER)
        insert(widget, ITEM_TYPE_APPWIDGET)
        insert(child, container = folder.id)
        insert(dock, container = CONTAINER_HOTSEAT)
        GridFit.fitIfNeeded(db, grid, false)
        assertRow(icon.copy(y = 1), free = UNSET)
        assertRow(folder.copy(y = 1), free = UNSET)
        assertRow(widget.copy(y = 1), free = UNSET)
        assertRow(child, folder.id)
        assertRow(dock, CONTAINER_HOTSEAT)
        assertEquals(5L, DatabaseUtils.queryNumEntries(db, TABLE_NAME))
    }

    @Test
    fun largerRegionGetsLastSpaceThenIconUsesLaterPage() {
        val icon = Item(1, 0, 0, 0, 1, 1)
        val widget = Item(2, 0, 2, 0, 2, 2)
        val left = Item(3, 0, 0, 1, 2, 3)
        val bottom = Item(4, 0, 2, 3, 2, 1)
        val later = Item(5, 4, 3, 3, 1, 1)
        assertEquals(
            listOf(widget.copy(y = 1), icon.copy(page = 4)),
            place(icon, widget, left, bottom, later),
        )
    }

    @Test
    fun fullPagesAppendAfterHighestPage() {
        val icon = Item(1, 0, 0, 0, 1, 1)
        val first = Item(2, 0, 0, 1, 4, 3)
        val last = Item(3, 7, 0, 0, 4, 4)
        assertEquals(listOf(icon.copy(page = 8)), place(icon, first, last))
    }

    @Test
    fun freeLayoutIgnoresPinnedRowAndOverlapAndKeepsTransforms() {
        val icon = Item(1, 0, 0, 0, 1, 1)
        val widget = Item(2, 0, -1, 0, 5, 5)
        insert(icon)
        insert(widget, ITEM_TYPE_APPWIDGET)
        GridFit.fitIfNeeded(db, grid, true)
        assertRow(icon)
        assertRow(widget.copy(x = 0, width = 4, height = 4))
    }

    @Test
    fun skippedUpdateRollsBackEarlierMoves() {
        val first = Item(1, 0, 0, 0, 1, 1)
        val second = Item(2, 0, 1, 0, 1, 1)
        insert(first)
        insert(second)
        db.execSQL(
            "CREATE TRIGGER skip_second BEFORE UPDATE ON $TABLE_NAME " +
                "WHEN OLD.$_ID = 2 BEGIN SELECT RAISE(IGNORE); END"
        )
        assertThrows(IllegalStateException::class.java) { GridFit.fit(db, 4, 4, true, false) }
        assertRow(first)
        assertRow(second)
    }

    @Test
    fun outerTransactionOwnsCommit() {
        val icon = Item(1, 0, 0, 0, 1, 1)
        insert(icon)
        db.beginTransaction()
        try {
            GridFit.fit(db, 4, 4, true, false)
            assertRow(icon.copy(y = 1), free = UNSET)
        } finally {
            db.endTransaction()
        }
        assertRow(icon)
    }

    private fun place(vararg items: Item) = GridFit.place(items.toList(), grid, false)

    private fun insert(
        item: Item,
        type: Int = ITEM_TYPE_APPLICATION,
        container: Int = CONTAINER_DESKTOP,
    ) {
        val values =
            ContentValues().apply {
                put(_ID, item.id)
                put(ITEM_TYPE, type)
                put(CONTAINER, container)
                put(SCREEN, item.page)
                put(CELLX, item.x)
                put(CELLY, item.y)
                put(SPANX, item.width)
                put(SPANY, item.height)
                put(FREEX, 42)
                put(FREEY, 42)
                put(FREE_SCALE, 1.5f)
                put(FREE_ROTATION, 30f)
            }
        db.insertOrThrow(TABLE_NAME, null, values)
    }

    private fun assertRow(item: Item, container: Int = CONTAINER_DESKTOP, free: Int = 42) {
        val columns =
            arrayOf(
                CONTAINER,
                SCREEN,
                CELLX,
                CELLY,
                SPANX,
                SPANY,
                FREEX,
                FREEY,
                FREE_SCALE,
                FREE_ROTATION,
            )
        db.query(TABLE_NAME, columns, "$_ID = ${item.id}", null, null, null, null).use {
            assertTrue(it.moveToFirst())
            assertEquals(
                listOf(container, item.page, item.x, item.y, item.width, item.height, free, free),
                (0..7).map(it::getInt),
            )
            assertEquals(1.5f, it.getFloat(8), 0f)
            assertEquals(30f, it.getFloat(9), 0f)
        }
    }
}
