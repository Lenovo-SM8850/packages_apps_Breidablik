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

package com.android.launcher3.taskbar

import android.content.ComponentName
import android.content.Intent
import android.view.Display.DEFAULT_DISPLAY
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_HOVER_ENTER
import android.view.MotionEvent.ACTION_HOVER_EXIT
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.BubbleTextView
import com.android.launcher3.R
import com.android.launcher3.apppairs.AppPairIcon
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.taskbar.TaskbarControllerTestUtil.runOnTaskbarUiThreadSync
import com.android.launcher3.taskbar.TaskbarViewTestUtil.createHotseatAppPairsItem
import com.android.launcher3.taskbar.TaskbarViewTestUtil.createHotseatFolderItem
import com.android.launcher3.taskbar.TaskbarViewTestUtil.createHotseatWorkspaceItem
import com.android.launcher3.taskbar.rules.TaskbarUnitTestRule
import com.android.launcher3.taskbar.rules.TaskbarWindowSandboxContext
import com.android.systemui.shared.recents.model.Task
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskbarHoverToolTipControllerTest {

    @get:Rule(order = 0) val context = TaskbarWindowSandboxContext.create()
    @get:Rule(order = 1) val taskbarUnitTestRule = TaskbarUnitTestRule(context)

    private val autohideSuspendController by
        taskbarUnitTestRule.delegate { it.taskbarAutohideSuspendController }
    private val popupController by taskbarUnitTestRule.delegate { it.taskbarPopupController }

    private val taskbarContext: TaskbarActivityContext by taskbarUnitTestRule::activityContext

    private lateinit var taskbarView: TaskbarView
    private lateinit var iconView: BubbleTextView
    private lateinit var appPairIcon: AppPairIcon
    private lateinit var folderIcon: FolderIcon

    private val isHoverToolTipOpen: Boolean
        get() {
            // TaskbarHoverToolTip uses ArrowTipView which is type TYPE_ON_BOARD_POPUP.
            return AbstractFloatingView.hasOpenView(
                taskbarContext,
                AbstractFloatingView.TYPE_ON_BOARD_POPUP,
            )
        }

    @Before
    fun setup() {
        runOnTaskbarUiThreadSync {
            taskbarView = taskbarContext.dragLayer.findViewById(R.id.taskbar_view)
        }

        val hotseatItems =
            arrayOf(
                createHotseatWorkspaceItem(),
                createHotseatAppPairsItem(),
                createHotseatFolderItem(),
            )
        runOnTaskbarUiThreadSync {
            taskbarView.updateItems(hotseatItems, emptyList(), emptyList())
            iconView =
                taskbarView.iconViews.filterIsInstance<BubbleTextView>().first {
                    it.tag is WorkspaceItemInfo
                }
            appPairIcon = taskbarView.iconViews.filterIsInstance<AppPairIcon>().first()
            folderIcon = taskbarView.iconViews.filterIsInstance<FolderIcon>().first()
        }
    }

    @Test
    fun onHover_hoverEnterIcon_revealToolTip_hoverExitIcon_closeToolTip() {
        runOnTaskbarUiThreadSync { iconView.dispatchGenericMotionEvent(HOVER_ENTER) }
        assertThat(isHoverToolTipOpen).isTrue()
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isTrue()
        runOnTaskbarUiThreadSync { iconView.dispatchGenericMotionEvent(HOVER_EXIT) }
        assertThat(isHoverToolTipOpen).isFalse()
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isFalse()
    }

    @Test
    fun onHover_hoverEnterFolderIcon_revealToolTip_hoverExitFolderIcon_closeToolTip() {
        runOnTaskbarUiThreadSync { folderIcon.dispatchGenericMotionEvent(HOVER_ENTER) }
        assertThat(isHoverToolTipOpen).isTrue()
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isTrue()
        runOnTaskbarUiThreadSync { folderIcon.dispatchGenericMotionEvent(HOVER_EXIT) }
        assertThat(isHoverToolTipOpen).isFalse()
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isFalse()
    }

    @Test
    fun onHover_hoverEnterAppPair_revealToolTip_hoverExitAppPair_closeToolTip() {
        runOnTaskbarUiThreadSync { appPairIcon.dispatchGenericMotionEvent(HOVER_ENTER) }
        assertThat(isHoverToolTipOpen).isTrue()
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isTrue()
        runOnTaskbarUiThreadSync { appPairIcon.dispatchGenericMotionEvent(HOVER_EXIT) }
        assertThat(isHoverToolTipOpen).isFalse()
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isFalse()
    }

    @Test
    fun onHover_hoverEnterIconAlignedWithHotseat_noToolTip() {
        taskbarContext.setUIController(
            object : TaskbarUIController() {
                override fun isIconAlignedWithHotseat(): Boolean = true
            }
        )

        runOnTaskbarUiThreadSync { iconView.dispatchGenericMotionEvent(HOVER_ENTER) }
        assertThat(isHoverToolTipOpen).isFalse()
    }

    @Test
    fun onHover_hoverEnterFolderOpen_noToolTip() {
        runOnTaskbarUiThreadSync {
            folderIcon.folder.animateOpen()
            iconView.dispatchGenericMotionEvent(HOVER_ENTER)
        }
        assertThat(isHoverToolTipOpen).isFalse()
    }

    @Test
    fun onHover_hoverEnterPopupOpen_noToolTip() {
        runOnTaskbarUiThreadSync {
            popupController.show(iconView)
            iconView.dispatchGenericMotionEvent(HOVER_ENTER)
        }
        assertThat(isHoverToolTipOpen).isFalse()
    }

    @Test
    fun onHover_emptyTitle_noTooltip() {
        runOnTaskbarUiThreadSync {
            iconView.text = ""
            iconView.dispatchGenericMotionEvent(HOVER_ENTER)
        }
        assertThat(isHoverToolTipOpen).isFalse()
        // Autohide should still be suspended even if the tooltip is not shown
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isTrue()

        runOnTaskbarUiThreadSync {
            // Dispatch HOVER_EXIT to verify it doesn't crash and resets the suspend flag
            iconView.dispatchGenericMotionEvent(HOVER_EXIT)
        }
        assertThat(isHoverToolTipOpen).isFalse()
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isFalse()
    }

    @Test
    fun onHover_nullHoverView_doesNotRevealTooltip() {
        runOnTaskbarUiThreadSync {
            val container = FrameLayout(taskbarContext)
            taskbarContext.dragLayer.addView(container)

            // Instantiate the controller with a null hover view.
            val controller = TaskbarHoverToolTipController(taskbarContext, container, null)

            // Simulate hover enter event.
            controller.onHover(container, HOVER_ENTER)

            // Verify that the tooltip is not shown and no crash occurs.
            assertThat(isHoverToolTipOpen).isFalse()
        }
    }

    @Test
    fun onHover_hoverExitWithoutHoverEnter_doesNotCrash() {
        runOnTaskbarUiThreadSync {
            // Dispatch HOVER_EXIT without a prior HOVER_ENTER.
            iconView.dispatchGenericMotionEvent(HOVER_EXIT)
        }

        // Verify state remains unchanged and safe
        assertThat(isHoverToolTipOpen).isFalse()
        assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isFalse()
    }

    @Test
    fun onHover_withGenericViewGroup_revealsAndClosesTooltip() {
        runOnTaskbarUiThreadSync {
            // Create a generic ViewGroup to act as the container.
            val container = FrameLayout(taskbarContext)
            taskbarContext.dragLayer.addView(container)
            // Position the container to verify position calculations.
            container.y = 100f

            // Create a view to be hovered over.
            val hoverView = BubbleTextView(taskbarContext)
            hoverView.text = "Test App"
            container.addView(hoverView)

            // Instantiate the controller with the generic container and hover view.
            val controller = TaskbarHoverToolTipController(taskbarContext, container, hoverView)
            hoverView.setOnHoverListener(controller)

            // Simulate hover enter event.
            hoverView.dispatchGenericMotionEvent(HOVER_ENTER)

            // Verify that the tooltip is shown.
            assertThat(isHoverToolTipOpen).isTrue()
            // Also verify that autohide is suspended.
            assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isTrue()

            // Simulate hover exit event.
            hoverView.dispatchGenericMotionEvent(HOVER_EXIT)

            // Verify that the tooltip is closed.
            assertThat(isHoverToolTipOpen).isFalse()
            // Also verify that autohide suspension is removed.
            assertThat(autohideSuspendController.isTransientTaskbarStashingSuspended).isFalse()
        }
    }

    @Test
    fun opensChooser_onHover_needsTwoWindows() {
        assertThat(opensChooser(0, onHover = true)).isFalse()
        assertThat(opensChooser(1, onHover = true)).isFalse()
        assertThat(opensChooser(2, onHover = true)).isTrue()
        assertThat(opensChooser(0, onHover = false)).isFalse()
        assertThat(opensChooser(1, onHover = false)).isTrue()
    }

    @Test
    fun appWindows_otherUserAndOtherPackage_areLeftOut() {
        val tasks = listOf(task(1), task(2, userId = 10), task(3, packageName = "other"), task(1))

        val windows = appWindows(tasks, PACKAGE, 0, DEFAULT_DISPLAY)

        assertThat(windows.map { it.key.id }).containsExactly(1)
    }

    @Test
    fun appWindows_otherDisplay_isLeftOutOnlyWhenADisplayIsGiven() {
        val tasks = listOf(task(1), task(2, displayId = 3))

        assertThat(appWindows(tasks, PACKAGE, 0, DEFAULT_DISPLAY).map { it.key.id })
            .containsExactly(1)
        assertThat(appWindows(tasks, PACKAGE, 0, 3).map { it.key.id }).containsExactly(2)
        assertThat(appWindows(tasks, PACKAGE, 0, null).map { it.key.id }).containsExactly(1, 2)
    }

    @Test
    fun hoverChooser_opensOnlyAfterTheDelay() {
        val chooser = FakeChooser()

        chooser.timer.onIconEnter("a")
        chooser.advance(DELAY - 1)
        assertThat(chooser.open).isNull()
        chooser.advance(1)
        assertThat(chooser.open).isEqualTo("a")
    }

    @Test
    fun hoverChooser_iconLeftBeforeTheDelay_neverOpens() {
        val chooser = FakeChooser()

        chooser.timer.onIconEnter("a")
        chooser.timer.onIconExit("a", pointerStillOverIcon = false)
        chooser.advance(DELAY)

        assertThat(chooser.open).isNull()
    }

    @Test
    fun hoverChooser_movingIntoTheChooser_keepsItUntilBothAreLeft() {
        val chooser = FakeChooser()
        chooser.timer.onIconEnter("a")
        chooser.advance(DELAY)

        chooser.timer.onIconExit("a", pointerStillOverIcon = false)
        chooser.advance(DELAY - 1)
        chooser.timer.onChooserHover(true)
        chooser.advance(DELAY)
        assertThat(chooser.open).isEqualTo("a")

        chooser.timer.onChooserHover(false)
        chooser.advance(DELAY - 1)
        chooser.timer.onChooserHover(false)
        assertThat(chooser.open).isEqualTo("a")
        chooser.advance(1)
        assertThat(chooser.open).isNull()
    }

    @Test
    fun hoverChooser_anotherIcon_closesAtOnce() {
        val chooser = FakeChooser()
        chooser.timer.onIconEnter("a")
        chooser.advance(DELAY)

        chooser.timer.onIconExit("a", pointerStillOverIcon = false)
        chooser.timer.onIconEnter("b")
        assertThat(chooser.open).isNull()
        chooser.advance(DELAY)
        assertThat(chooser.open).isEqualTo("b")
    }

    @Test
    fun hoverChooser_dismissedByClick_staysClosedUntilTheIconIsLeft() {
        val chooser = FakeChooser()
        chooser.timer.onIconEnter("a")
        chooser.timer.onIconExit("a", pointerStillOverIcon = true)
        chooser.timer.dismiss()

        chooser.timer.onIconEnter("a")
        chooser.advance(DELAY)
        assertThat(chooser.open).isNull()

        chooser.timer.onIconExit("a", pointerStillOverIcon = false)
        chooser.timer.onIconEnter("a")
        chooser.advance(DELAY)
        assertThat(chooser.open).isEqualTo("a")
    }

    private fun task(
        id: Int,
        packageName: String = PACKAGE,
        userId: Int = 0,
        displayId: Int = DEFAULT_DISPLAY,
    ) =
        Task(
            Task.TaskKey(
                id,
                0,
                Intent().apply { `package` = packageName },
                ComponentName(packageName, "TestActivity"),
                userId,
                /* lastActiveTime= */ 0,
                /* lastFocusedTime= */ 0,
                displayId,
                /* baseActivity= */ null,
                /* numActivities= */ 1,
                /* isTopActivityNoDisplay= */ false,
                /* isActivityStackTransparent= */ false,
                /* topActivityType= */ 0,
                /* isTopActivityTransparent= */ false,
                /* taskDescriptionIcon= */ null,
                /* taskDescriptionLabel= */ null,
            )
        )

    private class FakeChooser {
        private var now = 0L
        private val queue = mutableMapOf<Runnable, Long>()
        var open: String? = null
        val timer =
            HoverChooserTimer<String>(
                DELAY,
                { runnable, delay -> queue[runnable] = now + delay },
                { runnable -> queue.remove(runnable) },
                { icon ->
                    open = icon
                    Runnable { open = null }
                },
            )

        fun advance(ms: Long) {
            now += ms
            queue.filterValues { it <= now }.keys.toList().forEach {
                queue.remove(it)
                it.run()
            }
        }
    }

    companion object {
        private const val DELAY = 500L
        private const val PACKAGE = "app"
        private val HOVER_EXIT = MotionEvent.obtain(0, 0, ACTION_HOVER_EXIT, 0f, 0f, 0)
        private val HOVER_ENTER = MotionEvent.obtain(0, 0, ACTION_HOVER_ENTER, 0f, 0f, 0)
    }
}
