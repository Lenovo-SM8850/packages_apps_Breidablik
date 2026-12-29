/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.WorkspaceSelectionManager.ItemSelectionType
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.model.testing.FakeModelWriter
import com.android.launcher3.model.testing.WriterAction
import com.android.launcher3.util.GridOccupancy
import com.android.launcher3.util.LauncherBindableItemsContainer
import com.android.launcher3.util.LauncherBindableItemsContainer.ItemOperator
import com.android.launcher3.views.ActivityContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
class WorkspaceSelectionManagerImplTest {

    private lateinit var selectionManager: WorkspaceSelectionManagerImpl
    private lateinit var view1: View
    private lateinit var view2: View
    private lateinit var view3: View
    private lateinit var allViews: List<View>
    private val context: Context = mock(Context::class.java)

    private val mockActivityContext = mock(ActivityContext::class.java)
    private val mockItemsContainer = mock(LauncherBindableItemsContainer::class.java)

    // Helper function to create mock views
    private fun createMockBubbleTextView(): BubbleTextView {
        val mockView = mock(BubbleTextView::class.java)
        whenever(mockView.context).thenReturn(context)
        var selected = false
        whenever(mockView.isSelected).thenAnswer { selected }
        whenever(mockView.setSelected(anyBoolean())).thenAnswer { invocation ->
            selected = invocation.arguments[0] as Boolean
            null
        }
        whenever(mockView.tag).thenReturn(ItemInfo())
        whenever(mockView.getLocationInWindow(any())).thenAnswer {}
        whenever(mockView.width).thenReturn(100)
        whenever(mockView.height).thenReturn(100)
        return mockView
    }

    private fun createMockFolderIcon(): FolderIcon {
        val mockView = mock(FolderIcon::class.java)
        whenever(mockView.context).thenReturn(context)
        var selected = false
        whenever(mockView.isSelected).thenAnswer { selected }
        whenever(mockView.setSelected(anyBoolean())).thenAnswer { invocation ->
            selected = invocation.arguments[0] as Boolean
            null
        }
        whenever(mockView.tag).thenReturn(ItemInfo())
        whenever(mockView.getLocationInWindow(any())).thenAnswer {}
        whenever(mockView.width).thenReturn(100)
        whenever(mockView.height).thenReturn(100)
        return mockView
    }

    @Before
    fun setUp() {
        whenever(mockActivityContext.content).thenReturn(mockItemsContainer)
        selectionManager = WorkspaceSelectionManagerImpl(mockActivityContext)

        view1 = createMockBubbleTextView()
        view2 = createMockFolderIcon()
        view3 = createMockBubbleTextView()
        allViews = listOf(view1, view2, view3)

        // Stub the mapOverVisibleItems call
        doAnswer { invocation ->
                val op = invocation.getArgument<ItemOperator>(0)
                for (view in allViews) {
                    op.evaluate(view.tag as ItemInfo, view)
                }
                null
            }
            .whenever(mockItemsContainer)
            .mapOverVisibleItems(any())
    }

    @Test
    fun testSelectSingleNode_selectsOneDeselectsOthers() {
        // Initial state: view2 is selected
        view2.isSelected = true
        selectionManager.updateItemSelection(view1, ItemSelectionType.SELECT_SINGLE)

        assertTrue(view1.isSelected)
        assertFalse(view2.isSelected)
        assertFalse(view3.isSelected)
    }

    @Test
    fun testToggleSingle_togglesSelectionState() {
        // Initial state: view1 not selected
        assertFalse(view1.isSelected)
        selectionManager.updateItemSelection(view1, ItemSelectionType.TOGGLE_SINGLE)
        assertTrue(view1.isSelected)

        // Toggle again
        selectionManager.updateItemSelection(view1, ItemSelectionType.TOGGLE_SINGLE)
        assertFalse(view1.isSelected)
    }

    @Test
    fun testNewSelection_replacesExistingSelection() {
        // Initial state: view1 and view2 are selected
        view1.isSelected = true
        view2.isSelected = true
        selectionManager.updateItemSelection(view3, ItemSelectionType.SELECT_SINGLE)

        assertFalse(view1.isSelected)
        assertFalse(view2.isSelected)
        assertTrue(view3.isSelected)
    }

    @Test
    fun testToggleMultiple_appendsToSelection() {
        // Initial state: view1 is selected
        view1.isSelected = true
        selectionManager.updateItemSelection(view2, ItemSelectionType.TOGGLE_SINGLE)
        selectionManager.updateItemSelection(view3, ItemSelectionType.TOGGLE_SINGLE)

        assertTrue(view1.isSelected)
        assertTrue(view2.isSelected)
        assertTrue(view3.isSelected)
    }

    @Test
    fun testBoxSelection_selectsItemsInBounds() {
        // Set view locations
        doAnswer {
                val location = it.arguments[0] as IntArray
                location[0] = 0
                location[1] = 0
                null
            }
            .whenever(view1)
            .getLocationInWindow(any())
        doAnswer {
                val location = it.arguments[0] as IntArray
                location[0] = 200
                location[1] = 200
                null
            }
            .whenever(view2)
            .getLocationInWindow(any())

        selectionManager.startBoxSelection(isAppending = false)
        selectionManager.updateBoxSelection(Rect(0, 0, 150, 150))
        selectionManager.endBoxSelection()

        assertTrue(view1.isSelected)
        assertFalse(view2.isSelected)
    }

    @Test
    fun testBoxSelection_withShiftPressed_appendsToSelection() {
        // Initial state: view1 is selected
        view1.isSelected = true

        // Set view locations
        doAnswer {
                val location = it.arguments[0] as IntArray
                location[0] = 0
                location[1] = 0
                null
            }
            .whenever(view1)
            .getLocationInWindow(any())
        doAnswer {
                val location = it.arguments[0] as IntArray
                location[0] = 200
                location[1] = 200
                null
            }
            .whenever(view2)
            .getLocationInWindow(any())

        selectionManager.startBoxSelection(isAppending = true)
        selectionManager.updateBoxSelection(Rect(200, 200, 250, 250))
        selectionManager.endBoxSelection()

        assertTrue(view1.isSelected)
        assertTrue(view2.isSelected)
    }

    @Test
    fun testBoxSelection_dragEnds_selectionStateIsInactive() {
        // Set view locations
        doAnswer {
                val location = it.arguments[0] as IntArray
                location[0] = 0
                location[1] = 0
                null
            }
            .whenever(view1)
            .getLocationInWindow(any())

        selectionManager.startBoxSelection(isAppending = false)
        selectionManager.updateBoxSelection(Rect(0, 0, 150, 150))
        selectionManager.endBoxSelection()

        // After drag end, another onBoxSelection should not change anything
        selectionManager.updateBoxSelection(Rect(0, 0, 150, 150))

        assertTrue(view1.isSelected)
    }

    @Test
    fun moveReservesFreeCellsInRtlOrderAndLeavesOverflowAtSource() {
        val occupied = GridOccupancy(3, 2)
        occupied.markCells(1, 0, 1, 2, true)
        occupied.markCells(0, 1, 1, 1, true)
        val items =
            (1..5).map { id ->
                ItemInfo().apply {
                    this.id = id
                    screenId = 7
                    spanX = if (id == 2) 2 else 1
                    spanY = 1
                }
            }

        val moves = WorkspaceSelectionActions.planMoves(items, occupied, 3, 2, true)

        assertEquals(mapOf(1 to Point(2, 0), 3 to Point(0, 0), 4 to Point(2, 1)), moves)
        assertEquals(listOf(2, 5), items.filterNot { it.id in moves }.map { it.id })
        assertTrue(items.all { it.screenId == 7 })
    }

    @Test
    fun moveLeavesSelectedItemOnTargetAndUsesLastCellForIncomingItem() {
        val occupied = GridOccupancy(2, 1)
        occupied.markCells(0, 0, 1, 1, true)
        val local = ItemInfo().apply { id = 1 }
        val incoming = ItemInfo().apply { id = 2 }
        val moves =
            WorkspaceSelectionActions.planMoves(
                listOf(local, incoming),
                occupied,
                2,
                1,
                false,
                setOf(local.id),
            )
        assertEquals(mapOf(incoming.id to Point(1, 0)), moves)
    }

    private fun panel(columns: Int, rows: Int, rtl: Boolean = false, vararg taken: Point) =
        WorkspaceSelectionActions.Panel(
            GridOccupancy(columns, rows).apply {
                taken.forEach { markCells(it.x, it.y, 1, 1, true) }
            },
            columns,
            rows,
            rtl,
        )

    private fun items(vararg spans: Int) =
        spans.mapIndexed { i, span ->
            ItemInfo().apply {
                id = i + 1
                screenId = 7
                spanX = span
                spanY = span
            }
        }

    @Test
    fun planForFreePageTakesTheFirstCellsAndChangesNothing() {
        val panel = panel(3, 2)
        val items = items(1, 2)
        val plan = WorkspaceSelectionActions.planPage(items, emptySet(), listOf(panel))

        assertEquals(mapOf(1 to (0 to Point(0, 0)), 2 to (0 to Point(1, 0))), plan.places)
        assertFalse(plan.isFull)
        assertTrue(panel.occupied.isRegionVacant(0, 0, 3, 2))
        assertTrue(items.all { it.screenId == 7 })
        assertEquals(listOf(1, 2), items.map { it.spanX })
    }

    @Test
    fun planForPartlyFullPageLeavesOutWhatHasNoRoom() {
        val panel = panel(2, 2, taken = arrayOf(Point(0, 0)))
        val plan = WorkspaceSelectionActions.planPage(items(2, 1), emptySet(), listOf(panel))

        assertEquals(mapOf(2 to (0 to Point(1, 0))), plan.places)
        assertFalse(plan.isFull)
    }

    @Test
    fun planForPageWithoutRoomForAnyItemIsFull() {
        val taken = panel(1, 1, taken = arrayOf(Point(0, 0)))
        assertTrue(
            WorkspaceSelectionActions.planPage(items(1, 1), emptySet(), listOf(taken)).isFull
        )
        // Free cells do not help a large icon, which is never made smaller.
        val gaps = panel(2, 2, taken = arrayOf(Point(1, 1)))
        val plan = WorkspaceSelectionActions.planPage(items(2), emptySet(), listOf(gaps))
        assertTrue(plan.isFull)
        assertTrue(plan.places.isEmpty())
    }

    @Test
    fun planForPairFillsTheFirstPanelAndGoesOnInTheSecond() {
        val panels = listOf(panel(2, 1, taken = arrayOf(Point(0, 0))), panel(2, 1))
        val plan = WorkspaceSelectionActions.planPage(items(1, 1, 1, 1), emptySet(), panels)

        assertEquals(
            mapOf(1 to (0 to Point(1, 0)), 2 to (1 to Point(0, 0)), 3 to (1 to Point(1, 0))),
            plan.places,
        )
        assertFalse(plan.isFull)
    }

    @Test
    fun planForRtlPageStartsAtTheRight() {
        val panel = panel(3, 1, rtl = true, Point(2, 0))
        val plan = WorkspaceSelectionActions.planPage(items(1, 1), emptySet(), listOf(panel))

        assertEquals(mapOf(1 to (0 to Point(1, 0)), 2 to (0 to Point(0, 0))), plan.places)
    }

    @Test
    fun planKeepsItemsThatAreThereAlready() {
        val panel = panel(2, 1, taken = arrayOf(Point(0, 0)))
        val plan = WorkspaceSelectionActions.planPage(items(1, 1), setOf(1), listOf(panel))
        assertEquals(setOf(1), plan.staying)
        assertEquals(mapOf(2 to (0 to Point(1, 0))), plan.places)

        val full = panel(1, 1, taken = arrayOf(Point(0, 0)))
        // Nothing is left to be moved, unlike with a second item that has no room.
        assertFalse(WorkspaceSelectionActions.planPage(items(1), setOf(1), listOf(full)).isFull)
        assertTrue(WorkspaceSelectionActions.planPage(items(1, 1), setOf(1), listOf(full)).isFull)
    }

    @Test
    fun folderAcceptsAppsAndShortcutsButRejectsMixedCollections() {
        val app = WorkspaceItemInfo()
        val shortcut =
            WorkspaceItemInfo().apply {
                itemType = LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
            }
        assertTrue(WorkspaceSelectionActions.canGroup(listOf(app, shortcut)))
        assertFalse(WorkspaceSelectionActions.canGroup(listOf(app)))
        assertFalse(WorkspaceSelectionActions.canGroup(listOf(app, shortcut, FolderInfo())))
        assertFalse(WorkspaceSelectionActions.canGroup(listOf(app, AppPairInfo())))
    }

    @Test
    fun removalIncludesNestedPairMembersAndDockItemInOneBatch() {
        val first = WorkspaceItemInfo().apply { id = 1 }
        val second = WorkspaceItemInfo().apply { id = 2 }
        val pair = AppPairInfo(listOf(first, second)).apply { id = 3 }
        val folder =
            FolderInfo().apply {
                id = 4
                add(pair)
            }
        val dock =
            WorkspaceItemInfo().apply {
                id = 5
                container = LauncherSettings.Favorites.CONTAINER_HOTSEAT
            }

        val writer = FakeModelWriter()
        whenever(mockActivityContext.modelWriter).thenReturn(writer)
        var reloads = 0
        val undo = UndoDeleteController(mockActivityContext) { reloads++ }

        WorkspaceSelectionActions.prepareRemoval(undo, listOf(folder, dock))
        assertTrue(writer.actions.isEmpty())
        undo.abort()
        undo.commit()
        assertEquals(1, reloads)
        assertTrue(writer.actions.isEmpty())

        WorkspaceSelectionActions.prepareRemoval(undo, listOf(folder, dock))
        undo.commit()
        assertEquals(
            listOf(first, second, pair, folder, dock).map { WriterAction.DeleteItem(it) },
            writer.actions,
        )

        // A linked folder is deleted by its container, with what the model added meanwhile.
        writer.actions.clear()
        folder.sourceId = "auto:game"
        WorkspaceSelectionActions.prepareRemoval(undo, listOf(folder, dock))
        undo.commit()
        assertEquals(listOf(dock, folder).map { WriterAction.DeleteItem(it) }, writer.actions)
    }
}
