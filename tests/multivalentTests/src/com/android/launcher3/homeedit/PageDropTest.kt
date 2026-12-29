/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.content.pm.ApplicationInfo
import android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.LAYOUT_DIRECTION_LTR
import android.view.View.LAYOUT_DIRECTION_RTL
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.BubbleTextView
import com.android.launcher3.CellLayout
import com.android.launcher3.DeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherState
import com.android.launcher3.LauncherState.EDIT_MODE
import com.android.launcher3.LauncherUiState
import com.android.launcher3.UndoDeleteController
import com.android.launcher3.Workspace
import com.android.launcher3.WorkspaceSelectionActions
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.homeedit.HomeEditController.Mode
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pageindicators.PageIndicatorDots
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.GridOccupancy
import com.android.launcher3.util.SandboxApplication
import com.android.launcher3.util.TestUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Dropping the selected items on a page of the strip. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class PageDropTest {
    @get:Rule val app = SandboxApplication()

    private lateinit var cells: LinearLayout

    /** Five tiles of 100 px, of which 250 px are in sight. */
    private fun strip(vertical: Boolean = false, rtl: Boolean = false, gap: Int = 0): FrameLayout {
        if (rtl) app.applicationInfo.flags = app.applicationInfo.flags or FLAG_SUPPORTS_RTL
        cells = LinearLayout(app)
        cells.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (i in 0 until TILES) {
            val params =
                if (vertical) LinearLayout.LayoutParams(CROSS, TILE)
                else LinearLayout.LayoutParams(TILE, CROSS)
            if (vertical && i > 0) params.topMargin = gap
            cells.addView(View(app), params)
        }
        val scroller = if (vertical) ScrollView(app) else HorizontalScrollView(app)
        scroller.addView(cells)
        scroller.layoutDirection = if (rtl) LAYOUT_DIRECTION_RTL else LAYOUT_DIRECTION_LTR
        val width = if (vertical) CROSS else SHOWN
        val height = if (vertical) SHOWN else CROSS
        scroller.measure(makeMeasureSpec(width, EXACTLY), makeMeasureSpec(height, EXACTLY))
        scroller.layout(0, 0, width, height)
        return scroller
    }

    private fun FrameLayout.tileAt(x: Int, y: Int) = childAt(this, cells, x.toFloat(), y.toFloat())

    @Test
    fun tileOfRow() {
        val row = strip()
        assertEquals(0, row.tileAt(0, 50))
        assertEquals(0, row.tileAt(99, 50))
        assertEquals(1, row.tileAt(100, 50))
        assertEquals(2, row.tileAt(249, 0))
        // Those out of sight are not there.
        assertEquals(-1, row.tileAt(250, 50))
        assertEquals(-1, row.tileAt(-1, 50))
        assertEquals(-1, row.tileAt(50, -1))
        assertEquals(-1, row.tileAt(50, CROSS))
    }

    @Test
    fun tileOfScrolledRow() {
        val row = strip()
        row.scrollTo(130, 0)
        assertEquals(1, row.tileAt(0, 50))
        assertEquals(2, row.tileAt(70, 50))
        row.scrollTo(TILES * TILE - SHOWN, 0)
        assertEquals(2, row.tileAt(0, 50))
        assertEquals(4, row.tileAt(249, 50))
    }

    @Test
    fun tileOfRtlRow() {
        val row = strip(rtl = true)
        row.scrollTo(TILES * TILE - SHOWN, 0)
        assertEquals(0, row.tileAt(249, 50))
        assertEquals(1, row.tileAt(149, 50))
        assertEquals(2, row.tileAt(0, 50))
        row.scrollTo(0, 0)
        assertEquals(4, row.tileAt(0, 50))
        assertEquals(2, row.tileAt(249, 50))
    }

    @Test
    fun tileOfColumn() {
        val column = strip(vertical = true, gap = 20)
        assertEquals(0, column.tileAt(50, 99))
        // The gap belongs to the tile below.
        assertEquals(1, column.tileAt(50, 100))
        assertEquals(1, column.tileAt(50, 219))
        assertEquals(2, column.tileAt(50, 220))
        assertEquals(-1, column.tileAt(50, 250))
        assertEquals(-1, column.tileAt(CROSS, 50))
        column.scrollTo(0, 330)
        assertEquals(2, column.tileAt(50, 9))
        assertEquals(3, column.tileAt(50, 10))
        assertEquals(4, column.tileAt(50, 249))
    }

    @Test
    fun scrollsOnlyNearTheEnds() {
        assertEquals(-1f, scrollSpeed(0f, 300, 40f), 0f)
        assertEquals(-0.5f, scrollSpeed(20f, 300, 40f), 0.001f)
        assertEquals(0f, scrollSpeed(40f, 300, 40f), 0f)
        assertEquals(0f, scrollSpeed(260f, 300, 40f), 0f)
        assertEquals(0.5f, scrollSpeed(280f, 300, 40f), 0.001f)
        assertEquals(1f, scrollSpeed(300f, 300, 40f), 0f)
        // Beside the scroller, such as on the cancel button.
        assertEquals(-1f, scrollSpeed(-90f, 300, 40f), 0f)
        assertEquals(0f, scrollSpeed(45f, 90, 40f), 0f)
        assertEquals(0f, scrollSpeed(0f, 0, 40f), 0f)
    }

    private val launcher = mock<Launcher>()
    private val workspace = mock<Workspace<PageIndicatorDots>>()
    private val undo = mock<UndoDeleteController>()
    private val icon = mock<BubbleTextView>()
    private var fullShown = 0
    private val selection = WorkspaceSelectionActions(launcher) { fullShown++ }

    private fun selectIcon() {
        LauncherPrefs.get(app).putSync(LauncherPrefs.WORKSPACE_LOCK.to(false))
        val states = mock<StateManager<LauncherState, Launcher>>()
        val model = mock<LauncherModel>()
        val dots = mock<PageIndicatorDots>()
        val uiState = LauncherUiState()
        val edit = HomeEditController(launcher) { mock<View>() }
        doReturn(app).whenever(launcher).applicationContext
        doReturn(ApplicationInfo()).whenever(launcher).applicationInfo
        doReturn(app.resources).whenever(launcher).resources
        doReturn(app.mainLooper).whenever(launcher).mainLooper
        doReturn(mock<DeviceProfile>()).whenever(launcher).deviceProfile
        doReturn(mock<DragLayer>()).whenever(launcher).dragLayer
        doReturn(mock<LauncherDragController>()).whenever(launcher).dragController
        doReturn(workspace).whenever(launcher).workspace
        whenever(launcher.launcherUiState).thenReturn(uiState)
        whenever(launcher.stateManager).thenReturn(states)
        whenever(launcher.model).thenReturn(model)
        whenever(launcher.undoDeleteController).thenReturn(undo)
        whenever(launcher.workspaceSelection).thenReturn(selection)
        whenever(launcher.homeEditController).thenReturn(edit)
        whenever(states.isInStableState(EDIT_MODE)).thenReturn(true)
        whenever(model.isModelLoaded()).thenReturn(true)
        whenever(workspace.pageIndicator).thenReturn(dots)
        val item =
            WorkspaceItemInfo().apply {
                id = ITEM_ID
                container = CONTAINER_DESKTOP
            }
        whenever(icon.tag).thenReturn(item)
        whenever(workspace.getViewByItemId(ITEM_ID)).thenReturn(icon)
        edit.restore(Mode.SELECTING.name, true)
        selection.restore(intArrayOf(ITEM_ID))
        selection.onStateChanged(true)
        assertTrue(selection.isSelecting)
    }

    @Test
    fun fullPageTakesNothing() {
        selectIcon()
        val page = mock<CellLayout>()
        val occupied = GridOccupancy(1, 1).apply { markCells(0, 0, 1, 1, true) }
        whenever(page.occupied).thenReturn(occupied)
        whenever(page.countX).thenReturn(1)
        whenever(page.countY).thenReturn(1)
        whenever(workspace.getScreenWithId(PAGE_ID)).thenReturn(page)

        selection.moveToPage(listOf(PAGE_ID))

        assertEquals(1, fullShown)
        assertEquals(1, selection.count)
        assertTrue(selection.isSelecting)
        verify(undo, never()).commit()
        verify(workspace, never()).stripEmptyScreens()
    }

    @Test
    fun cancelledDragClosesTheStripAndMovesNothing() {
        selectIcon()
        val target = mock<PageDropTarget>()
        whenever(target.screenIds).thenReturn(listOf(PAGE_ID))
        val drag = selection.drag
        drag.pageTarget = target
        TestUtil.runOnExecutorSync(MAIN_EXECUTOR) {
            touch(drag, MotionEvent.ACTION_DOWN)
            assertTrue(drag.start(listOf(icon)))
            verify(target).open()
            verify(target, never()).close()
            touch(drag, MotionEvent.ACTION_CANCEL)
        }
        verify(target).close()
        assertEquals(1, selection.count)
        assertEquals(0, fullShown)
        verify(undo, never()).commit()
        verify(workspace, never()).stripEmptyScreens()
    }

    private fun touch(drag: SelectionDrag, action: Int) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, 10f, 10f, 0)
        drag.onControllerInterceptTouchEvent(event)
        event.recycle()
    }

    private companion object {
        const val TILES = 5
        const val TILE = 100
        const val SHOWN = 250
        const val CROSS = 80
        const val ITEM_ID = 7
        const val PAGE_ID = 5
    }
}
