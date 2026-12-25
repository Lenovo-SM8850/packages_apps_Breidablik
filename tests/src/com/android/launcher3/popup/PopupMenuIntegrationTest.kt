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

package com.android.launcher3.popup

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState.EDIT_MODE
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.R
import com.android.launcher3.touch.WorkspaceTouchListener
import com.android.launcher3.util.BaseLauncherActivityTest
import com.android.launcher3.views.AccessibilityActionsView
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class PopupMenuIntegrationTest : BaseLauncherActivityTest<Launcher>() {

    val device: UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test
    fun testDevicePressMenu() {
        loadLauncher()
        device.pressMenu()
        waitForLauncherCondition("Launcher didn't open the small view") { it.isInState(EDIT_MODE) }
        device.pressHome()
        waitForLauncherCondition("Launcher didn't close the small view") { it.isInState(NORMAL) }
    }

    @Test
    fun longPressOnEmptySpaceOpensSmallView() {
        loadLauncher()
        launcherActivity.executeOnLauncher {
            val listener = WorkspaceTouchListener(it, it.workspace)
            val event = down(it, InputDevice.SOURCE_TOUCHSCREEN, 0)
            listener.onTouch(it.workspace, event)
            listener.onLongPress(event)
            assertTrue(it.homeEditController.isActive)
            assertNull(it.optionsPopup)
        }
    }

    @Test
    fun rightClickOnEmptySpaceOpensSmallView() {
        loadLauncher()
        launcherActivity.executeOnLauncher {
            val event = down(it, InputDevice.SOURCE_MOUSE, MotionEvent.BUTTON_SECONDARY)
            WorkspaceTouchListener(it, it.workspace).onTouch(it.workspace, event)
            assertTrue(it.homeEditController.isActive)
            assertNull(it.optionsPopup)
        }
    }

    @Test
    fun accessibilityActionOpensSmallView() {
        loadLauncher()
        launcherActivity.executeOnLauncher {
            val view = AccessibilityActionsView(it)
            val label = it.getString(R.string.edit_home_screen)
            val action =
                view.createAccessibilityNodeInfo().actionList.single { a -> a.label == label }
            assertTrue(view.performAccessibilityAction(action.id, null))
            assertTrue(it.homeEditController.isActive)
        }
    }

    private fun loadLauncher() {
        launcherActivity.initializeActivity()
        waitForLauncherCondition("Launcher didn't load") {
            it.model.isModelLoaded() && !it.isWorkspaceLoading && it.isInState(NORMAL)
        }
    }

    private fun down(launcher: Launcher, source: Int, buttons: Int): MotionEvent {
        val now = SystemClock.uptimeMillis()
        val pointer = MotionEvent.PointerProperties().apply { id = 0 }
        val coords =
            MotionEvent.PointerCoords().apply {
                x = launcher.dragLayer.width / 2f
                y = launcher.dragLayer.height / 2f
                pressure = 1f
                size = 1f
            }
        return MotionEvent.obtain(
            now,
            now,
            MotionEvent.ACTION_DOWN,
            1,
            arrayOf(pointer),
            arrayOf(coords),
            0,
            buttons,
            1f,
            1f,
            0,
            0,
            source,
            0,
        )
    }
}
