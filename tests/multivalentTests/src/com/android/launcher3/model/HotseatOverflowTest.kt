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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class HotseatOverflowTest {
    private lateinit var db: SQLiteDatabase

    @Before
    fun setUp() {
        db = SQLiteDatabase.createInMemory(SQLiteDatabase.OpenParams.Builder().build())
        addTableToDb(db, 0L, false)
    }

    @After fun tearDown() = db.close()

    @Test
    fun usesFreeSlotBeforeWorkspace() {
        insert(1, 0)
        insert(2, 2)
        insert(3, 5)
        relocate()
        assertPosition(3, CONTAINER_HOTSEAT, 1, 1, 0)
    }

    @Test
    fun reservesPinnedRowAndWidgetSpan() {
        fillDock()
        insert(4, 0, CONTAINER_DESKTOP, y = 1, width = 2, type = ITEM_TYPE_APPWIDGET)
        insert(5, 4)
        insert(6, 5)
        relocate()
        assertPosition(5, CONTAINER_DESKTOP, 0, 2, 1)
        assertPosition(6, CONTAINER_DESKTOP, 0, 0, 2)
    }

    @Test
    fun fullPagesCreateOneNewPage() {
        fillDock()
        for (page in listOf(0, 4)) {
            for (y in 0..2) {
                insert(
                    10 + page + y,
                    page,
                    CONTAINER_DESKTOP,
                    y = y,
                    width = 3,
                    type = ITEM_TYPE_APPWIDGET,
                )
            }
        }
        insert(4, 3)
        insert(5, 4)
        relocate(pinned = false)
        assertPosition(4, CONTAINER_DESKTOP, 5, 0, 0)
        assertPosition(5, CONTAINER_DESKTOP, 5, 1, 0)
    }

    @Test
    fun folderAndPairKeepChildrenAcrossReloadAndIncrease() {
        fillDock()
        insert(4, 3, type = ITEM_TYPE_FOLDER)
        insert(5, 4, type = ITEM_TYPE_APP_GROUP)
        insert(6, 0, 4)
        insert(7, 1, 4)
        insert(8, 0, 5)
        insert(9, 1, 5)
        relocate()
        relocate()
        relocate(count = 6)
        assertPosition(4, CONTAINER_DESKTOP, 0, 0, 1)
        assertPosition(5, CONTAINER_DESKTOP, 0, 1, 1)
        assertPosition(6, 4, 0, 0, 0)
        assertPosition(7, 4, 1, 0, 0)
        assertPosition(8, 5, 0, 0, 0)
        assertPosition(9, 5, 1, 0, 0)
    }

    @Test
    fun freeLayoutAvoidsFloatingItemsAndClearsOldCoordinates() {
        fillDock()
        insert(4, 0, CONTAINER_DESKTOP, free = 3000)
        insert(5, 4, free = 5000)
        relocate(freeLayout = true)
        assertPosition(4, CONTAINER_DESKTOP, 0, 0, 0, 3000)
        assertPosition(5, CONTAINER_DESKTOP, 1, 0, 0)
    }

    @Test
    fun noOverflowDoesNotWrite() {
        fillDock()
        val changes = DatabaseUtils.longForQuery(db, "SELECT total_changes()", null)
        relocate()
        assertEquals(changes, DatabaseUtils.longForQuery(db, "SELECT total_changes()", null))
    }

    private fun relocate(count: Int = 3, pinned: Boolean = true, freeLayout: Boolean = false) {
        val before = DatabaseUtils.queryNumEntries(db, TABLE_NAME)
        HotseatOverflow.relocate(db, count, 3, 3, pinned, freeLayout)
        assertEquals(before, DatabaseUtils.queryNumEntries(db, TABLE_NAME))
    }

    private fun fillDock() {
        for (slot in 0..2) insert(slot + 1, slot)
    }

    private fun insert(
        id: Int,
        screen: Int,
        container: Int = CONTAINER_HOTSEAT,
        y: Int = 0,
        width: Int = 1,
        type: Int = ITEM_TYPE_APPLICATION,
        free: Int = UNSET,
    ) {
        val values =
            ContentValues().apply {
                put(_ID, id)
                put(CONTAINER, container)
                put(ITEM_TYPE, type)
                put(SCREEN, screen)
                put(CELLX, if (container == CONTAINER_HOTSEAT) screen else 0)
                put(CELLY, y)
                put(SPANX, width)
                put(SPANY, 1)
                put(FREEX, free)
                put(FREEY, free)
            }
        db.insertOrThrow(TABLE_NAME, null, values)
    }

    private fun assertPosition(
        id: Int,
        container: Int,
        screen: Int,
        x: Int,
        y: Int,
        free: Int = UNSET,
    ) {
        val columns = arrayOf(CONTAINER, SCREEN, CELLX, CELLY, FREEX, FREEY)
        db.query(TABLE_NAME, columns, "$_ID = $id", null, null, null, null).use {
            assertTrue(it.moveToFirst())
            assertEquals(
                listOf(container, screen, x, y, free, free),
                columns.indices.map(it::getInt),
            )
        }
    }
}
