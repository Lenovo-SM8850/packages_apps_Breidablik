/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.content.Context
import android.content.Intent
import android.os.UserHandle
import android.view.View
import com.android.internal.policy.DesktopModeCompatPolicy
import com.android.internal.policy.WindowingExemptionsInfo
import com.android.launcher3.AbstractFloatingViewHelper
import com.android.launcher3.R
import com.android.launcher3.popup.SystemShortcut
import com.android.quickstep.views.RecentsView
import com.android.quickstep.views.RecentsViewContainer
import com.android.quickstep.views.TaskContainer
import com.android.window.flags.Flags
import com.android.wm.shell.shared.desktopmode.DesktopState
import javax.inject.Inject

/** A menu item, "Floating window", that opens the current app in a floating window over Home. */
class FloatingWindowShortcut
private constructor(
    container: RecentsViewContainer,
    private val taskContainer: TaskContainer,
    abstractFloatingViewHelper: AbstractFloatingViewHelper,
) :
    SystemShortcut<RecentsViewContainer>(
        R.drawable.ic_floating_window,
        R.string.recent_task_option_floating_window,
        container,
        taskContainer.itemInfo,
        taskContainer.taskView,
        abstractFloatingViewHelper,
    ) {

    override fun onClick(view: View) {
        dismissTaskMenuView()
        val recentsView = mTarget.getOverviewPanel<RecentsView<*, *>>()
        recentsView.switchToScreenshot {
            recentsView.finishRecentsAnimation(/* toHome= */ true, /* shouldPip= */ false) {
                // Shell keeps floating windows hidden while Overview is showing.
                mTarget.startHome(/* animated= */ true) { launchFloatingWindow() }
            }
        }
    }

    private fun launchFloatingWindow() {
        val taskKey = taskContainer.task.key
        // Shell accepts the task only from its own user, which differs for a cloned app.
        mTarget
            .asContext()
            .sendBroadcastAsUser(
                Intent(ACTION_LAUNCH_FLOATING_WINDOW)
                    .setPackage(SYSTEMUI_PACKAGE)
                    .putExtra(EXTRA_TASK_ID, taskKey.id),
                UserHandle.of(taskKey.userId),
            )
    }

    class Factory
    @Inject
    constructor(
        private val abstractFloatingViewHelper: AbstractFloatingViewHelper,
        private val desktopModeCompatPolicy: DesktopModeCompatPolicy,
        private val desktopState: DesktopState,
    ) : TaskShortcutFactory {
        override fun getShortcuts(
            container: RecentsViewContainer,
            taskContainer: TaskContainer,
        ): List<FloatingWindowShortcut>? {
            val context = container.asContext()
            val taskKey = taskContainer.task.key
            return when {
                !isFloatingSupported(context.displayId, desktopState) -> null
                desktopModeCompatPolicy.shouldDisableDesktopEntryPoints(
                    WindowingExemptionsInfo.Builder()
                        .setBaseActivity(taskKey.baseActivity)
                        .setIsTopActivityNoDisplay(taskKey.isTopActivityNoDisplay)
                        .setIsActivityStackTransparent(taskKey.isActivityStackTransparent)
                        .setNumActivities(taskKey.numActivities)
                        .setUserId(context.userId)
                        .setTopActivityType(taskKey.topActivityType)
                        .build()
                ) -> null
                !taskContainer.task.isDockable -> null
                // isDockable ignores the size limits which Shell applies to a floating window.
                !supportsMultiWindow(context, taskKey.id) -> null
                else ->
                    listOf(
                        FloatingWindowShortcut(container, taskContainer, abstractFloatingViewHelper)
                    )
            }
        }

        private fun supportsMultiWindow(context: Context, taskId: Int): Boolean =
            checkNotNull(context.getSystemService(ActivityTaskManager::class.java))
                .getRecentTasks(
                    Int.MAX_VALUE,
                    ActivityManager.RECENT_IGNORE_UNAVAILABLE,
                    context.userId,
                )
                .any { it.taskId == taskId && it.supportsMultiWindow }
    }

    companion object {
        const val ACTION_LAUNCH_FLOATING_WINDOW =
            "com.android.wm.shell.action.LAUNCH_FLOATING_WINDOW"
        private const val EXTRA_TASK_ID = "task_id"
        const val SYSTEMUI_PACKAGE = "com.android.systemui"

        /** Shell drops a floating window request where it cannot float a window. */
        fun isFloatingSupported(displayId: Int, desktopState: DesktopState): Boolean =
            desktopState.isFloatingWindowSupportedOnDisplay(displayId) &&
                Flags.enableInteractivePictureInPicture()
    }
}
