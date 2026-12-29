// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3

import android.app.ActivityThread
import android.content.Intent
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.accessibility.LauncherAccessibilityDelegate
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.hybridhotseat.HotseatPredictionController
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.taskbar.TaskbarActivityContext
import com.android.launcher3.taskbar.TaskbarViewDragDropController
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.launcher3.views.PredictedAppIcon
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(AndroidJUnit4::class)
class QuickstepWorkspaceLockTest {
    private val app = ActivityThread.currentApplication()
    private val prefs = LauncherPrefs.get(app)
    private val original = prefs.get(LauncherPrefs.WORKSPACE_LOCK)

    private fun lock(value: Boolean) = prefs.putSync(LauncherPrefs.WORKSPACE_LOCK.to(value))

    @After fun restore() = lock(original)

    @Test
    fun savedDockPinCannotPinAfterLock() {
        val launcher = mock<QuickstepLauncher>()
        val pins = mock<HotseatPredictionController>()
        val bar = mock<DropTargetBar>()
        val layer = mock<DragLayer>()
        whenever(launcher.applicationContext).thenReturn(app)
        whenever(launcher.hotseatPredictionController).thenReturn(pins)
        whenever(launcher.dragLayer).thenReturn(layer)
        whenever(launcher.dropTargetBar).thenReturn(bar)
        whenever(bar.dropTargets).thenReturn(emptyArray())
        val delegate = QuickstepAccessibilityDelegate(launcher)
        whenever(launcher.accessibilityDelegate).thenReturn(delegate)
        val icon = mock<PredictedAppIcon>()
        val item = WorkspaceItemInfo().apply { container = Favorites.CONTAINER_HOTSEAT_PREDICTION }
        whenever(icon.tag).thenReturn(item)
        fun pin() =
            LauncherAccessibilityDelegate.getSupportedActions(launcher, icon).find {
                it.accessibilityAction.id == R.id.action_pin_prediction
            }
        lock(false)
        val saved = checkNotNull(pin())
        assertThat(saved.invokeFromKeyboard(icon)).isTrue()
        lock(true)
        assertThat(pin()).isNull()
        assertThat(saved.invokeFromKeyboard(icon)).isFalse()
        verify(pins).pinPrediction(item)
    }

    @Test
    fun taskbarDragProtectsTheDockButKeepsDesktopPins() {
        val context = mock<TaskbarActivityContext>()
        whenever(context.applicationContext).thenReturn(app)
        whenever(context.resources).thenReturn(app.resources)
        whenever(context.mainLooper).thenReturn(Looper.getMainLooper())
        val drag = TaskbarViewDragDropController(context, mock())
        fun checkTargets(enabled: Boolean) {
            assertThat(drag.taskbarPinningDropTarget.isDropEnabled).isEqualTo(enabled)
            assertThat(drag.unpinDropTarget.isDropEnabled).isEqualTo(enabled)
        }
        lock(false)
        checkTargets(true)
        lock(true)
        checkTargets(false)
        whenever(context.isTaskbarShowingDesktopTasks).thenReturn(true)
        checkTargets(true)
    }

    @Test
    fun directPinWritesAndPinsOnlyWhileUnlocked() {
        val launcher = mock<QuickstepLauncher>()
        val hotseat = mock<Hotseat>()
        val pins = mock<HotseatPredictionController>()
        whenever(launcher.applicationContext).thenReturn(app)
        for ((name, value) in listOf("mLauncher" to launcher, "mHotseat" to hotseat)) {
            HotseatPredictionController::class.java.getDeclaredField(name).run {
                isAccessible = true
                set(pins, value)
            }
        }
        val item =
            WorkspaceItemInfo().apply {
                container = Favorites.CONTAINER_HOTSEAT_PREDICTION
                intent = Intent()
            }
        val writer = mock<IModelWriter>()
        val icon = mock<PredictedAppIcon>()
        val stats = mock<StatsLogManager>()
        val logger = mock<StatsLogManager.StatsLogger>()
        whenever(launcher.modelWriter).thenReturn(writer)
        whenever(launcher.statsLogManager).thenReturn(stats)
        whenever(stats.logger()).thenReturn(logger)
        whenever(logger.withItemInfo(any())).thenReturn(logger)
        whenever(hotseat.getChildAt(0, 0)).thenReturn(icon)
        doCallRealMethod().whenever(pins).pinPrediction(item)
        lock(true)
        pins.pinPrediction(item)
        verify(writer, never()).addItemToDatabase(any(), any(), any(), any(), any())
        verify(icon, never()).pin(any())
        lock(false)
        pins.pinPrediction(item)
        verify(writer)
            .addItemToDatabase(any(), eq(Favorites.CONTAINER_HOTSEAT), any(), any(), any())
        verify(icon).pin(any())
    }
}
