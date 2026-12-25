/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model

import android.graphics.Point
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_FOLDER
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.GridOccupancy
import com.android.launcher3.util.SandboxApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

@SmallTest
@RunWith(AndroidJUnit4::class)
class HomeIconSpanTest {
    @get:Rule val context = SandboxApplication().withModelDependency()

    private val writer = mock<IModelWriter>()
    private val bounds = Rect(0, 0, 5, 5)
    private val occupied = GridOccupancy(5, 5)

    @After
    fun tearDown() {
        LauncherPrefs.get(context).removeSync(LauncherPrefs.WORKSPACE_LOCK)
    }

    @Test
    fun largestIsSquareWithinLimitsAndGrid() {
        assertEquals(2, HomeIconSpan.largest(2, 2, 5, 5))
        assertEquals(2, HomeIconSpan.largest(3, 2, 5, 5))
        assertEquals(4, HomeIconSpan.largest(6, 6, 9, 9))
        assertEquals(3, HomeIconSpan.largest(4, 4, 5, 3))
        assertEquals(1, HomeIconSpan.largest(0, -2, 5, 5))
        assertEquals(1, HomeIconSpan.largest(2, 2, 0, 5))
    }

    @Test
    fun keepsTheCellWhenItFits() {
        assertEquals(Point(1, 1), place(1, 1, 1, 3))
    }

    @Test
    fun shiftsOnlyAsFarAsNeeded() {
        occupied.markCells(2, 0, 1, 5, true)
        assertEquals(Point(0, 1), place(1, 1, 1, 2))
        assertEquals(Point(3, 3), HomeIconSpan.place(4, 4, 1, 2, GridOccupancy(5, 5), bounds))
    }

    @Test
    fun refusesOccupiedCellsAndCellsOutsideTheBounds() {
        occupied.markCells(0, 0, 5, 5, true)
        assertNull(place(1, 1, 1, 2))
        assertNull(HomeIconSpan.place(0, 0, 1, 3, GridOccupancy(5, 5), Rect(0, 0, 2, 5)))
        assertNull(HomeIconSpan.place(0, 0, 1, 5, GridOccupancy(5, 5), bounds))
        assertNull(HomeIconSpan.place(0, 0, 1, 0, GridOccupancy(5, 5), bounds))
    }

    @Test
    fun shrinkingKeepsTheCell() {
        assertEquals(Point(1, 1), place(1, 1, 3, 2))
        // Another item came to the cells that the icon had left.
        occupied.markCells(2, 2, 1, 1, true)
        assertNull(place(1, 1, 3, 2))
    }

    @Test
    fun placeLeavesTheOccupancyOfThePageAlone() {
        occupied.markCells(3, 3, 1, 1, true)
        place(1, 1, 1, 2)
        assertTrue(occupied.cells[3][3])
        assertFalse(occupied.cells[1][1])
    }

    @Test
    fun resizeWritesCellAndSpanOnce() {
        LauncherPrefs.get(context).putSync(LauncherPrefs.WORKSPACE_LOCK.to(false))
        val item = icon()
        assertEquals(Point(1, 1), resize(item, 2))
        verify(writer).modifyItemInDatabase(item, CONTAINER_DESKTOP, 3, 1, 1, 2, 2)
    }

    @Test
    fun resizeRefusesLockedLayoutAndOtherItems() {
        LauncherPrefs.get(context).putSync(LauncherPrefs.WORKSPACE_LOCK.to(true))
        assertNull(resize(icon(), 2))
        LauncherPrefs.get(context).putSync(LauncherPrefs.WORKSPACE_LOCK.to(false))
        assertNull(resize(icon().apply { container = CONTAINER_HOTSEAT }, 2))
        assertNull(resize(icon().apply { container = 7 }, 2))
        val folder = FolderInfo().apply { container = CONTAINER_DESKTOP }
        assertEquals(ITEM_TYPE_FOLDER, folder.itemType)
        assertNull(resize(folder, 2))
        verify(writer, never())
            .modifyItemInDatabase(any(), any(), any(), any(), any(), any(), any())
    }

    private fun icon() =
        WorkspaceItemInfo().apply {
            itemType = ITEM_TYPE_APPLICATION
            container = CONTAINER_DESKTOP
            cellX = 1
            cellY = 1
        }

    private fun resize(item: ItemInfo, size: Int) =
        HomeIconSpan.resize(context, writer, item, size, 3, 1, 1, occupied, bounds)

    private fun place(x: Int, y: Int, span: Int, size: Int) =
        HomeIconSpan.place(x, y, span, size, occupied, bounds)
}
