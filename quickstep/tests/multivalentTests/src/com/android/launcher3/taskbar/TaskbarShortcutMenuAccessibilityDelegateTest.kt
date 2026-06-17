/*
 * Copyright (C) 2026 The Android Open Source Project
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

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.BubbleTextView
import com.android.launcher3.LauncherSettings
import com.android.launcher3.accessibility.BaseAccessibilityDelegate
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.taskbar.TaskbarControllerTestUtil.runOnTaskbarUiThreadSync
import com.android.launcher3.taskbar.rules.TaskbarUnitTestRule
import com.android.launcher3.taskbar.rules.TaskbarWindowSandboxContext
import com.android.launcher3.util.TestUtil.getOnTaskbarUiThread
import com.google.common.truth.Truth.assertThat
import java.util.function.Consumer
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskbarShortcutMenuAccessibilityDelegateTest {

    @get:Rule(order = 0) val context = TaskbarWindowSandboxContext.create()
    @get:Rule(order = 1) val taskbarUnitTestRule = TaskbarUnitTestRule(context)

    private val taskbarContext by taskbarUnitTestRule::activityContext
    private val supportedActions =
        mutableListOf<BaseAccessibilityDelegate<TaskbarActivityContext>.LauncherAction>()

    private lateinit var delegate: TaskbarShortcutMenuAccessibilityDelegate
    @Before
    fun setUp() {
        delegate = taskbarContext.accessibilityDelegate as TaskbarShortcutMenuAccessibilityDelegate
    }

    @Test
    fun getSupportedActions_deepShortcut_populatesAddToWorkspace() {
        taskbarContext.setUIController(
            object : TaskbarUIController() {
                override fun canAddWorkspaceShortcut(): Boolean = true
            }
        )
        val deepShortcutItem =
            WorkspaceItemInfo().apply {
                itemType = LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
            }
        val view = BubbleTextView(taskbarContext).apply { tag = deepShortcutItem }

        runOnTaskbarUiThreadSync {
            delegate.getSupportedActions(view, deepShortcutItem, supportedActions)
        }

        val actionIds = supportedActions.map { it.accessibilityAction.id }
        assertThat(actionIds).contains(TaskbarShortcutMenuAccessibilityDelegate.ADD_TO_WORKSPACE)
    }

    @Test
    fun performAction_addToWorkspace_performsAction() {
        var addToWorkspaceCalled = false
        taskbarContext.setUIController(
            object : TaskbarUIController() {
                override fun canAddWorkspaceShortcut(): Boolean = true

                override fun addToWorkspace(
                    item: ItemInfo,
                    accessibility: Boolean,
                    callback: Consumer<Boolean>?,
                ) {
                    addToWorkspaceCalled = true
                }
            }
        )
        val deepShortcutItem =
            WorkspaceItemInfo().apply {
                itemType = LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
            }
        val view = BubbleTextView(taskbarContext).apply { tag = deepShortcutItem }

        val performed = getOnTaskbarUiThread {
            delegate.performAction(
                view,
                deepShortcutItem,
                TaskbarShortcutMenuAccessibilityDelegate.ADD_TO_WORKSPACE,
            )
        }
        assertThat(performed).isTrue()
        assertThat(addToWorkspaceCalled).isTrue()
    }
}

private fun TaskbarShortcutMenuAccessibilityDelegate.performAction(
    host: View?,
    item: ItemInfo?,
    action: Int,
): Boolean = performAction(host, item, action, /* fromKeyboard= */ false)
