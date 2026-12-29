/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH
import android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL
import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.model.GridChangePlanner.ProviderMinimum
import com.android.launcher3.model.GridFit.Minimum
import com.android.launcher3.util.SQLiteTable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetStackSizeTest {
    private lateinit var db: SQLiteDatabase
    private val grid = GridFit.Grid(4, 4, false)
    private val anchor = GridFit.Item(1, 0, 0, 0, 5, 2)
    private val providers =
        mutableMapOf(
            "Anchor" to ProviderMinimum(Minimum(1, 2, "Clock"), RESIZE_BOTH),
            "Member" to ProviderMinimum(Minimum(3, 1, "Weather"), RESIZE_BOTH),
        )
    private val calls = mutableListOf<String>()
    private val planner =
        GridChangePlanner(grid, 5) { name, _, _ ->
            calls.add(name.className)
            providers[name.className]
        }

    @Before
    fun setUp() {
        db = SQLiteDatabase.create(null)
        addTableToDb(db, 0, false)
        insert(1, "Anchor", CONTAINER_DESKTOP)
    }

    @After fun tearDown() = db.close()

    private fun insert(id: Int, name: String, parent: Int = 1) {
        val desktop = parent == CONTAINER_DESKTOP
        val row =
            ContentValues().apply {
                put(_ID, id)
                put(ITEM_TYPE, ITEM_TYPE_APPWIDGET)
                put(CONTAINER, parent)
                put(APPWIDGET_PROVIDER, "test/$name")
                put(PROFILE_ID, 0)
                put(
                    OPTIONS,
                    if (desktop) 0 else id shl WidgetStackRows.POSITION_MASK.countTrailingZeroBits(),
                )
                put(SCREEN, if (desktop) 0 else 9)
                put(CELLX, if (desktop) 0 else 7)
                put(CELLY, 0)
                put(SPANX, if (desktop) anchor.width else 1)
                put(SPANY, if (desktop) anchor.height else 8)
            }
        db.insertOrThrow(TABLE_NAME, null, row)
    }

    private fun source(): GridChangePlanner.Source {
        val rows = mutableMapOf<Int, ContentValues>()
        db.rawQuery("SELECT * FROM $TABLE_NAME ORDER BY $_ID DESC", null).use { c ->
            while (c.moveToNext()) {
                val row = ContentValues()
                DatabaseUtils.cursorRowToContentValues(c, row)
                rows[row.getAsInteger(_ID)] = row
            }
        }
        return GridChangePlanner.Source(rows, SQLiteTable(db, TABLE_NAME))
    }

    @Test
    fun bothStoresCombineAxesAndOnlyWriteTheAnchor() {
        insert(2, "Member")
        val before = source()
        for (free in listOf(true, false)) {
            val plan = planner.store(before, free, -1)
            assertEquals(listOf(anchor), plan.items)
            assertEquals(mapOf(1 to Minimum(3, 2, "Clock")), plan.minimums)
            assertEquals(listOf(anchor.copy(width = 4)), plan.fit.changes)
            GridFit.applyChanges(db, plan.fit.changes, free)
            val after = source()
            assertEquals(4, after.rows.getValue(1).getAsInteger(SPANX))
            assertEquals(before.rows.getValue(2), after.rows.getValue(2))
        }
        assertEquals(listOf("Anchor", "Member"), calls)
    }

    @Test
    fun fixedAxisUsesPresentAnchorSpanEvenWithStaleMemberCells() {
        providers["Member"] = ProviderMinimum(Minimum(1, 3, "Weather"), RESIZE_VERTICAL)
        insert(2, "Member")
        val plan = planner.store(source(), false, -1)
        assertEquals(mapOf(1 to Minimum(5, 3, "Weather")), plan.fit.blocked)
        assertTrue(plan.fit.changes.isEmpty())
    }

    @Test
    fun fixedAnchorAlsoKeepsItsPresentWidth() {
        providers["Anchor"] = ProviderMinimum(Minimum(1, 2, "Clock"), RESIZE_VERTICAL)
        insert(2, "Member")
        assertEquals(Minimum(5, 2, "Clock"), planner.store(source(), true, -1).fit.blocked[1])
    }

    @Test
    fun unknownProviderDoesNotHideOtherLimitsOrBlockLoading() {
        insert(2, "Unavailable")
        insert(3, "Member")
        providers["Member"] = ProviderMinimum(Minimum(2, 6, "Weather"), RESIZE_BOTH)
        val snapshot = source()
        assertEquals("Weather", planner.store(snapshot, true, -1).fit.blocked[1]?.label)
        val loaded = planner.store(snapshot, true, -1, loading = true)
        assertTrue(loaded.fit.blocked.isEmpty())
        assertEquals(Minimum(1, 2, "Clock"), loaded.minimums[1])
        assertEquals(listOf("Anchor", "Unavailable", "Member"), calls)
    }

    @Test
    fun automaticRepairDoesNotResizeForChangedProviderMinimums() {
        insert(2, "Member")
        db.execSQL("UPDATE $TABLE_NAME SET $SPANX = 2 WHERE $_ID = 1")
        val snapshot = source()
        val repair = planner.store(snapshot, false, -1, useMinimums = false, loading = true)
        assertTrue(repair.fit.blocked.isEmpty())
        assertTrue(repair.fit.changes.isEmpty())
        assertTrue(calls.isEmpty())
        assertEquals(3, planner.store(snapshot, false, -1).fit.changes.single().width)
    }

    @Test
    fun automaticFitMovesFullHeightStackOffPinnedPage() {
        insert(2, "Member")
        db.execSQL("UPDATE $TABLE_NAME SET $SPANX = 2, $SPANY = 4 WHERE $_ID = 1")
        val pinned = grid.copy(pinnedFirstRow = true)
        val before = source()
        val auto = GridChangePlanner(pinned, 5) { _, _, _ -> error("unexpected provider lookup") }
        val fit = auto.store(before, false, -1, useMinimums = false, loading = true).fit
        assertEquals(listOf(anchor.copy(page = 1, width = 2, height = 4)), fit.changes)
        GridFit.fitIfNeeded(db, pinned, false)
        val after = source()
        assertEquals(1, after.rows.getValue(1).getAsInteger(SCREEN))
        assertEquals(4, after.rows.getValue(1).getAsInteger(SPANY))
        assertEquals(before.rows.getValue(2), after.rows.getValue(2))
    }

    @Test
    fun noStackKeepsPlainWidgetPlanAndLookupCount() {
        providers["Anchor"] = ProviderMinimum(Minimum(1, 2, "Clock"), RESIZE_VERTICAL)
        val items = listOf(anchor)
        val limits = mapOf(1 to Minimum(1, 2, "Clock"))
        for (free in listOf(true, false)) {
            val expected =
                GridChangePlanner.Store(
                    items,
                    limits,
                    GridFit.plan(items, grid, free, -1, limits),
                    0,
                )
            assertEquals(expected, planner.store(source(), free, -1))
        }
        assertEquals(listOf("Anchor"), calls)
    }
}
