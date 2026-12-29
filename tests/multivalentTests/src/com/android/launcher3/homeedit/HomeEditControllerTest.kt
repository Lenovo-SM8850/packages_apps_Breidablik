/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.animation.Animator.AnimatorListener
import android.animation.AnimatorSet
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.BubbleTextView
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherState
import com.android.launcher3.LauncherState.EDIT_MODE
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.LauncherUiState
import com.android.launcher3.Workspace
import com.android.launcher3.WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_ID
import com.android.launcher3.WorkspaceSelectionActions
import com.android.launcher3.WorkspaceSelectionManager.ItemSelectionType
import com.android.launcher3.WorkspaceSelectionManagerImpl
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.homeedit.HomeEditController.Mode
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pageindicators.PageIndicatorDots
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.SandboxApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
class HomeEditControllerTest {
    @get:Rule val app = SandboxApplication()

    private val launcher = mock<Launcher>()
    private val selection = WorkspaceSelectionActions(launcher)
    private val states = mock<StateManager<LauncherState, Launcher>>()
    private val workspace = mock<Workspace<PageIndicatorDots>>()
    private val edit = HomeEditController(launcher) { mock<View>() }

    private var previousLock: Boolean? = null

    @After
    fun restoreLock() {
        val prefs = LauncherPrefs.get(app)
        val lock = previousLock
        if (lock == null) prefs.removeSync(LauncherPrefs.WORKSPACE_LOCK)
        else prefs.putSync(LauncherPrefs.WORKSPACE_LOCK.to(lock))
    }

    @Before
    fun setUp() {
        val prefs = LauncherPrefs.get(app)
        if (prefs.has(LauncherPrefs.WORKSPACE_LOCK)) {
            previousLock = prefs.get(LauncherPrefs.WORKSPACE_LOCK)
        }
        prefs.putSync(LauncherPrefs.WORKSPACE_LOCK.to(false))
        val profile = InvariantDeviceProfile.INSTANCE.get(app).getDeviceProfile(app)
        doReturn(app).whenever(launcher).applicationContext
        doReturn(profile).whenever(launcher).deviceProfile
        doReturn(app.resources).whenever(launcher).resources
        doReturn(mock<DragLayer>()).whenever(launcher).dragLayer
        whenever(launcher.workspaceSelection).thenReturn(selection)
        whenever(workspace.panelCount).thenReturn(1)
        val dots = mock<PageIndicatorDots>()
        val uiState = LauncherUiState()
        whenever(launcher.launcherUiState).thenReturn(uiState)
        doReturn(workspace).whenever(launcher).workspace
        whenever(workspace.pageIndicator).thenReturn(dots)
        whenever(launcher.stateManager).thenReturn(states)
        whenever(launcher.homeEditController).thenReturn(edit)
        whenever(states.currentStableState).thenReturn(EDIT_MODE)
    }

    @Test
    fun lockedRestoreAllowsPagesAndBackTargetsNormal() {
        LauncherPrefs.get(app).putSync(LauncherPrefs.WORKSPACE_LOCK.to(true))
        edit.restore(Mode.SELECTING.name, false)
        whenever(states.isInStableState(EDIT_MODE)).thenReturn(true)
        selection.onStateChanged(true)
        edit.onPagesChanged()
        edit.startSelecting()
        assertTrue(selection.isActive)
        assertFalse(selection.isSelecting)
        verify(workspace, never()).insertExtraEmptyScreens()
        assertEquals(Mode.PAGES, edit.mode)
        assertEquals(
            LauncherState.WORKSPACE_PAGE_INDICATOR,
            EDIT_MODE.getVisibleElements(launcher.launcherUiState),
        )
        EDIT_MODE.onBackStarted(launcher)
        EDIT_MODE.onBackProgressed(launcher, 0.4f)
        EDIT_MODE.onBackCancelled(launcher)
        verify(states).onBackStarted(NORMAL)
        verify(states).onBackProgressed(NORMAL, 0.4f)
        verify(states).onBackCancelled(NORMAL)
        assertEquals(Mode.PAGES, edit.mode)
        EDIT_MODE.onBackInvoked(launcher)
        verify(states).goToState(NORMAL)
        assertEquals(Mode.PAGES, edit.stableMode)
        whenever(states.currentStableState).thenReturn(NORMAL)
        edit.onStateSetEnd()
        assertEquals(Mode.NONE, edit.mode)
        verify(workspace).setHomeEditOverlayBlocked(false)
        verify(workspace).removeExtraEmptyScreen(true)
    }

    @Test
    fun cancelledOpeningClearsTheController() {
        edit.prepare()
        assertTrue(edit.isActive)
        verify(workspace).setHomeEditOverlayBlocked(true)
        whenever(states.currentStableState).thenReturn(NORMAL)
        edit.onStateSetEnd()
        assertFalse(edit.isActive)
        assertFalse(HomeEditController.isEditing(launcher.launcherUiState))
        verify(workspace).setHomeEditOverlayBlocked(false)
        verify(workspace).removeExtraEmptyScreen(true)
    }

    @Test
    fun pagesIgnoreSelectionManagerToggles() {
        edit.prepare()
        selection.onStateChanged(true)
        val icon = mock<BubbleTextView>()
        WorkspaceSelectionManagerImpl(launcher)
            .updateItemSelection(icon, ItemSelectionType.TOGGLE_SINGLE)
        verify(icon, never()).isSelected = true
        assertEquals(0, selection.count)
        assertFalse(selection.isSelecting)
    }

    @Test
    fun widgetListOpensAfterTheHomeScreenIsBack() {
        edit.prepare()
        var opened = false
        edit.exitThen { opened = true }
        assertFalse(opened)
        val listener = argumentCaptor<AnimatorListener>()
        verify(states).goToState(eq(NORMAL), listener.capture())
        listener.firstValue.onAnimationEnd(AnimatorSet())
        assertTrue(opened)
    }

    @Test
    fun plusCountsPairsAndStopsAtTwenty() {
        edit.prepare()
        whenever(workspace.panelCount).thenReturn(2)
        whenever(workspace.pageCount).thenReturn(40)
        edit.onPagesChanged()
        verify(workspace, never()).insertExtraEmptyScreens()
        whenever(workspace.pageCount).thenReturn(38)
        edit.onPagesChanged()
        verify(workspace).insertExtraEmptyScreens()
    }

    @Test
    fun restoreExtraPairAndLeaveOnLastRealPair() {
        edit.restore(Mode.PAGES.name, true, true)
        whenever(workspace.panelCount).thenReturn(2)
        whenever(workspace.pageCount).thenReturn(6)
        whenever(workspace.childCount).thenReturn(6)
        whenever(workspace.hasExtraEmptyScreens()).thenReturn(true)
        whenever(workspace.getScreenIdForPageIndex(4)).thenReturn(EXTRA_EMPTY_SCREEN_ID)
        edit.finishRebind()
        verify(workspace).setCurrentPage(4)
        whenever(workspace.currentPage).thenReturn(4)
        whenever(workspace.nextPage).thenReturn(4)
        whenever(states.currentStableState).thenReturn(NORMAL)
        edit.onStateSetEnd()
        verify(workspace).setCurrentPage(2)
        verify(workspace).removeExtraEmptyScreen(true)
    }

    @Test
    fun selectionSurvivesCancelledCloseAndDropsMissingIdsOnBind() {
        edit.prepare()
        selection.onStateChanged(true)
        whenever(states.isInStableState(EDIT_MODE)).thenReturn(true)
        selection.start()
        assertTrue(selection.isSelecting)
        selection.restore(intArrayOf(11, 12))
        val icon = mock<BubbleTextView>()
        val item =
            WorkspaceItemInfo().apply {
                id = 11
                container = CONTAINER_DESKTOP
            }
        whenever(icon.tag).thenReturn(item)
        whenever(workspace.getViewByItemId(11)).thenReturn(icon)
        whenever(launcher.isWorkspaceLoading).thenReturn(true)
        selection.refresh()
        assertEquals(2, selection.count)
        whenever(states.isInStableState(EDIT_MODE)).thenReturn(false)
        whenever(states.targetState).thenReturn(NORMAL)
        assertEquals(Mode.SELECTING, edit.stableMode)
        whenever(states.targetState).thenReturn(EDIT_MODE)
        edit.onStateSetEnd()
        assertEquals(2, selection.count)
        whenever(launcher.isWorkspaceLoading).thenReturn(false)
        selection.refresh()
        assertEquals(listOf(11), selection.selectedIds.toList())
        selection.close()
        assertTrue(selection.isActive)
        assertFalse(selection.isSelecting)
        assertEquals(0, selection.count)
        assertEquals(Mode.PAGES, edit.mode)
        verify(states, never()).goToState(NORMAL)
    }

    @Test
    fun disappearingLastPairClampsToNearestPair() {
        edit.prepare()
        whenever(workspace.currentPage).thenReturn(4)
        whenever(workspace.getScreenIdForPageIndex(4)).thenReturn(10)
        edit.beforeRebind()
        whenever(workspace.getPageIndexForScreenId(10)).thenReturn(-1)
        whenever(workspace.childCount).thenReturn(4)
        whenever(workspace.getLeftmostVisiblePageForIndex(3)).thenReturn(2)
        edit.finishRebind()
        verify(workspace).setCurrentPage(2, 2)
    }

    @Test
    fun cancelledClosePreservesSelectingEvenWithoutIds() {
        edit.restore(Mode.SELECTING.name, true)
        whenever(states.targetState).thenReturn(NORMAL)
        assertEquals(Mode.SELECTING, edit.stableMode)
        EDIT_MODE.onBackStarted(launcher)
        EDIT_MODE.onBackProgressed(launcher, 0.5f)
        EDIT_MODE.onBackCancelled(launcher)
        verify(states, never()).onBackStarted(NORMAL)
        verify(states, never()).onBackProgressed(NORMAL, 0.5f)
        verify(states, never()).onBackCancelled(NORMAL)
        whenever(states.targetState).thenReturn(EDIT_MODE)
        edit.onStateSetEnd()
        assertEquals(Mode.SELECTING, edit.mode)
        EDIT_MODE.onBackInvoked(launcher)
        assertEquals(Mode.PAGES, edit.mode)
        verify(states, never()).goToState(NORMAL)
    }

    @Test
    fun backClosesThePageStripBeforeItEndsTheSelection() {
        edit.restore(Mode.SELECTING.name, true)
        var isOpen = true
        edit.listener =
            object : HomeEditController.Listener {
                override fun onModeChanged(mode: Mode) {}

                override fun onBackInvoked() = isOpen.also { isOpen = false }
            }
        EDIT_MODE.onBackInvoked(launcher)
        assertEquals(Mode.SELECTING, edit.mode)
        EDIT_MODE.onBackInvoked(launcher)
        assertEquals(Mode.PAGES, edit.mode)
    }
}
