/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.BubbleTextView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherState
import com.android.launcher3.LauncherUiState
import com.android.launcher3.Workspace
import com.android.launcher3.WorkspaceSelectionActions
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.homeedit.HomeEditController.Mode
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pageindicators.PageIndicatorDots
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.SandboxApplication
import com.android.launcher3.util.TestActivityContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
class SelectionMarkTest {
    @get:Rule(order = 0) val app = SandboxApplication()
    @get:Rule(order = 1) val context = TestActivityContext(app)

    private val launcher = mock<Launcher>()
    private val selection = WorkspaceSelectionActions(launcher)
    private val edit = HomeEditController(launcher) { mock<View>() }

    @Before
    fun startSelecting() {
        val workspace = mock<Workspace<PageIndicatorDots>>()
        val dots = mock<PageIndicatorDots>()
        val states = mock<StateManager<LauncherState, Launcher>>()
        val uiState = LauncherUiState()
        whenever(workspace.pageIndicator).thenReturn(dots)
        doReturn(app).whenever(launcher).applicationContext
        doReturn(workspace).whenever(launcher).workspace
        doReturn(mock<DragLayer>()).whenever(launcher).dragLayer
        whenever(launcher.launcherUiState).thenReturn(uiState)
        whenever(launcher.stateManager).thenReturn(states)
        whenever(launcher.workspaceSelection).thenReturn(selection)
        whenever(launcher.homeEditController).thenReturn(edit)
        edit.restore(Mode.SELECTING.name, true)
        selection.restore(intArrayOf(SELECTED_ID))
        selection.onStateChanged(true)
        assertTrue(selection.isSelecting)
    }

    private fun item(itemId: Int) =
        WorkspaceItemInfo().apply {
            id = itemId
            container = CONTAINER_DESKTOP
        }

    @Test
    fun recycledIconLosesItsMark() {
        val icon = BubbleTextView(context)
        val delegate = icon.accessibilityDelegate
        assertNull(icon.selectionMark)

        icon.tag = item(SELECTED_ID)
        selection.bind(icon)
        assertTrue(icon.selectionMark!!.isSelected)
        assertTrue(icon.isSelected)
        assertTrue(icon.createAccessibilityNodeInfo().isChecked)

        icon.reset()
        assertNull(icon.selectionMark)
        assertFalse(icon.isSelected)
        assertSame(delegate, icon.accessibilityDelegate)

        icon.tag = item(OTHER_ID)
        selection.bind(icon)
        assertNotNull(icon.selectionMark)
        assertFalse(icon.selectionMark!!.isSelected)
        assertFalse(icon.isSelected)
    }

    @Test
    fun leavingTheModeUnchecksTheItem() {
        val icon = BubbleTextView(context)
        icon.tag = item(SELECTED_ID)
        selection.bind(icon)

        edit.stopSelecting()
        selection.bind(icon)
        assertFalse(icon.selectionMark!!.isSelected)
        assertFalse(icon.isSelected)

        selection.onStateChanged(false)
        selection.bind(icon)
        assertNull(icon.selectionMark)
        assertFalse(icon.createAccessibilityNodeInfo().isCheckable)
    }

    private companion object {
        const val SELECTED_ID = 7
        const val OTHER_ID = 8
    }
}
