/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep

import android.app.ActivityManager.RecentTaskInfo
import android.app.ActivityTaskManager
import android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import android.platform.test.annotations.DisableFlags
import android.platform.test.annotations.EnableFlags
import android.platform.test.flag.junit.SetFlagsRule
import android.view.Display.DEFAULT_DISPLAY
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.android.internal.policy.DesktopModeCompatPolicy
import com.android.internal.policy.WindowingExemptionsInfo
import com.android.launcher3.AbstractFloatingViewHelper
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.model.data.TaskViewItemInfo
import com.android.launcher3.popup.FloatingWindowAppShortcut
import com.android.quickstep.views.RecentsViewContainer
import com.android.quickstep.views.TaskContainer
import com.android.quickstep.views.TaskView
import com.android.systemui.shared.recents.model.Task
import com.android.systemui.shared.recents.model.Task.TaskKey
import com.android.window.flags.Flags
import com.android.wm.shell.shared.desktopmode.FakeDesktopState
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever

/** Tests for when [FloatingWindowShortcut] and [FloatingWindowAppShortcut] are offered. */
@RunWith(AndroidJUnit4::class)
class FloatingWindowShortcutTest {

    @get:Rule val setFlagsRule = SetFlagsRule(SetFlagsRule.DefaultInitValueType.DEVICE_DEFAULT)

    private val container: RecentsViewContainer = mock()
    private val taskContainer: TaskContainer = mock()
    private val abstractFloatingViewHelper: AbstractFloatingViewHelper = mock()
    private val desktopModeCompatPolicy: DesktopModeCompatPolicy = mock()
    private val desktopState = FakeDesktopState()
    private val factory =
        FloatingWindowShortcut.Factory(
            abstractFloatingViewHelper,
            desktopModeCompatPolicy,
            desktopState,
        )
    private val context: Context = spy(InstrumentationRegistry.getInstrumentation().targetContext)
    private val component = ComponentName("com.example", "com.example.Main")
    private val activityTaskManager: ActivityTaskManager = mock()

    @Before
    fun setUp() {
        desktopState.canEnterDesktopMode = true
        doReturn(DEFAULT_DISPLAY).whenever(context).displayId
        doReturn(activityTaskManager)
            .whenever(context)
            .getSystemService(Context.ACTIVITY_TASK_SERVICE)
        setRecentTask(supportsMultiWindow = true)
        whenever(container.asContext()).thenReturn(context)
        val task = createTask()
        val taskView: TaskView = mock()
        val itemInfo: TaskViewItemInfo = mock()
        whenever(taskContainer.task).thenReturn(task)
        whenever(taskContainer.taskView).thenReturn(taskView)
        whenever(taskContainer.itemInfo).thenReturn(itemInfo)
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun taskOption_offeredWhereShellCanFloat() {
        assertThat(factory.getShortcuts(container, taskContainer)).hasSize(1)
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun taskOption_hiddenWithoutDesktopSupport() {
        desktopState.canEnterDesktopMode = false

        assertThat(factory.getShortcuts(container, taskContainer)).isNull()
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun taskOption_hiddenOnOtherDisplay() {
        doReturn(DEFAULT_DISPLAY + 1).whenever(context).displayId

        assertThat(factory.getShortcuts(container, taskContainer)).isNull()
    }

    @Test
    @DisableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun taskOption_hiddenWithoutFloatingLayer() {
        assertThat(factory.getShortcuts(container, taskContainer)).isNull()
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun taskOption_hiddenWhenSizeLimitsRuleOutMultiWindow() {
        setRecentTask(supportsMultiWindow = false)

        assertThat(factory.getShortcuts(container, taskContainer)).isNull()
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun iconOption_offeredWhereShellCanFloat() {
        assertThat(canOpenFloating(createApp())).isTrue()
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun iconOption_hiddenWithoutDesktopSupport() {
        desktopState.canEnterDesktopMode = false

        assertThat(canOpenFloating(createApp())).isFalse()
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun iconOption_hiddenOnOtherDisplay() {
        assertThat(canOpenFloating(createApp(), DEFAULT_DISPLAY + 1)).isFalse()
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun iconOption_hiddenForNonResizeableApp() {
        val app = createApp()
        app.runtimeStatusFlags = app.runtimeStatusFlags or ItemInfoWithIcon.FLAG_NOT_RESIZEABLE

        assertThat(canOpenFloating(app)).isFalse()
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun iconOption_hiddenForExemptApp() {
        whenever(
                desktopModeCompatPolicy.shouldDisableDesktopEntryPoints(
                    any<WindowingExemptionsInfo>()
                )
            )
            .thenReturn(true)

        assertThat(canOpenFloating(createApp())).isFalse()
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_INTERACTIVE_PICTURE_IN_PICTURE)
    fun bothOptions_offeredOnPhoneWithoutDesktopOnItsDisplay() {
        desktopState.overrideDesktopModeSupportPerDisplay[DEFAULT_DISPLAY] = false

        assertThat(factory.getShortcuts(container, taskContainer)).hasSize(1)
        assertThat(canOpenFloating(createApp())).isTrue()
    }

    private fun setRecentTask(supportsMultiWindow: Boolean) {
        val info = RecentTaskInfo()
        info.taskId = 1
        info.supportsMultiWindow = supportsMultiWindow
        whenever(activityTaskManager.getRecentTasks(any(), any(), any())).thenReturn(listOf(info))
    }

    private fun canOpenFloating(app: AppInfo, displayId: Int = DEFAULT_DISPLAY) =
        FloatingWindowAppShortcut.canOpenFloating(
            app,
            displayId,
            context.userId,
            desktopState,
            desktopModeCompatPolicy,
        )

    private fun createApp() = AppInfo(component, "Example", Process.myUserHandle(), Intent())

    private fun createTask() =
        Task(
                TaskKey(
                    /* id */ 1,
                    /* windowingMode */ 0,
                    Intent(),
                    component,
                    context.userId,
                    /* lastActiveTime */ 2000,
                    /* lastFocusedTime= */ 2000,
                    DEFAULT_DISPLAY,
                    component,
                    /* numActivities */ 1,
                    /* isTopActivityNoDisplay */ false,
                    /* isActivityStackTransparent */ false,
                    /* topActivityType */ ACTIVITY_TYPE_STANDARD,
                    /* isTopActivityTransparent */ false,
                    /* taskDescriptionIcon= */ null,
                    /* taskDescriptionLabel= */ null,
                )
            )
            .apply { isDockable = true }
}
