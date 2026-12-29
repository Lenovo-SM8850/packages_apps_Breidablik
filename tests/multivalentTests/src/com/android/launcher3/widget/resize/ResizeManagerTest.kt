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

package com.android.launcher3.widget.resize

import android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH
import android.content.Context
import android.content.res.Resources
import android.graphics.Point
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.CellLayout
import com.android.launcher3.DeviceProfile
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherApplication
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.celllayout.CellPosMapper
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.deviceprofile.WorkspaceProfile
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.logging.InstanceId
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.StackSize
import com.android.launcher3.widget.WidgetStackResize
import com.android.launcher3.widget.WidgetStackView
import com.android.launcher3.widget.custom.CustomWidgetManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when` as whenever
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.MockitoAnnotations

@SmallTest
@RunWith(AndroidJUnit4::class)
class ResizeManagerTest {

    @Mock lateinit var mockWidgetView: LauncherAppWidgetHostView
    @Mock lateinit var mockCellLayout: CellLayout
    @Mock lateinit var mockDragLayer: DragLayer
    @Mock lateinit var mockDeviceProfile: DeviceProfile
    @Mock lateinit var mockStatsLogManager: StatsLogManager
    @Mock lateinit var mockStatsLogger: StatsLogManager.StatsLogger
    @Mock lateinit var mockContext: Context
    @Mock lateinit var mockApp: LauncherApplication
    @Mock lateinit var mockAppComponent: LauncherAppComponent
    @Mock lateinit var prefs: LauncherPrefs
    @Mock lateinit var mockIdp: InvariantDeviceProfile
    @Mock lateinit var mockCustomWidgetManager: CustomWidgetManager
    @Mock lateinit var mockResources: Resources

    private lateinit var widgetInfo: LauncherAppWidgetInfo
    private lateinit var cellLayoutLayoutParams: CellLayoutLayoutParams

    @Before
    fun setUp() {
        MockitoAnnotations.initMocks(this)

        // Setup context and app component
        whenever(mockCellLayout.context).thenReturn(mockContext)
        whenever(mockContext.applicationContext).thenReturn(mockApp)
        whenever(mockApp.appComponent).thenReturn(mockAppComponent)
        whenever(mockAppComponent.launcherPrefs).thenReturn(prefs)
        whenever(prefs.get(LauncherPrefs.WORKSPACE_LOCK)).thenReturn(false)
        whenever(mockAppComponent.idp).thenReturn(mockIdp)
        whenever(mockAppComponent.customWidgetManager).thenReturn(mockCustomWidgetManager)

        // Setup Resources
        whenever(mockCellLayout.resources).thenReturn(mockResources)
        whenever(mockResources.getDimension(anyInt())).thenReturn(10f)

        mockIdp.numRows = 5
        mockIdp.numColumns = 5

        // Setup StatsLogManager
        whenever(mockStatsLogManager.logger()).thenReturn(mockStatsLogger)
        whenever(mockStatsLogger.withInstanceId(any(InstanceId::class.java)))
            .thenReturn(mockStatsLogger)
        whenever(mockStatsLogger.withItemInfo(any(ItemInfo::class.java)))
            .thenReturn(mockStatsLogger)

        // Setup WidgetInfo
        widgetInfo = LauncherAppWidgetInfo()
        widgetInfo.cellX = 1
        widgetInfo.cellY = 1
        widgetInfo.spanX = 2
        widgetInfo.spanY = 2
        whenever(mockWidgetView.tag).thenReturn(widgetInfo)

        // Setup ProviderInfo
        val mockProviderInfo = mock(LauncherAppWidgetProviderInfo::class.java)
        mockProviderInfo.minSpanX = 1
        mockProviderInfo.minSpanY = 1
        mockProviderInfo.spanX = 2
        mockProviderInfo.spanY = 2
        whenever(mockWidgetView.appWidgetInfo).thenReturn(mockProviderInfo)

        // Setup LayoutParams
        cellLayoutLayoutParams = CellLayoutLayoutParams(1, 1, 2, 2)
        whenever(mockWidgetView.layoutParams).thenReturn(cellLayoutLayoutParams)
    }

    @Test
    fun stackHasNoHandlesOrKeyboardResizeWhilePlainWidgetCanShrink() {
        val state = mock(LauncherAppState::class.java)
        val model = mock(LauncherModel::class.java)
        whenever(mockAppComponent.launcherAppState).thenReturn(state)
        whenever(state.model).thenReturn(model)
        widgetInfo.id = 1
        val plain = LauncherAppWidgetInfo().apply {
            id = 2
            spanX = 2
            spanY = 2
        }
        whenever(model.isWidgetStackAnchor(widgetInfo)).thenReturn(true)
        val provider = mockWidgetView.appWidgetInfo as LauncherAppWidgetProviderInfo
        provider.resizeMode = RESIZE_BOTH
        provider.maxSpanX = 4
        provider.maxSpanY = 4
        for (item in listOf(widgetInfo, plain)) {
            whenever(mockWidgetView.tag).thenReturn(item)
            val manager = ResizeManager(
                mockWidgetView, mockCellLayout, CellPosMapper.DEFAULT, mockDragLayer,
                mockDeviceProfile, mockStatsLogManager, 0,
            )
            val limits = manager.resizeConstraints
            assertEquals(item === plain, limits.horizontalResizeModeEnabled)
            assertEquals(item === plain, limits.verticalResizeModeEnabled)
            assertEquals(item === plain, manager.canShrink(true))
            assertEquals(item === plain, manager.canShrink(false))
            assertEquals(if (item === plain) 4 else 2, limits.maxHSpan)
            assertEquals(if (item === plain) 4 else 2, limits.maxVSpan)
        }
    }

    @Test
    fun stackKeyboardAndScaledFrameUseOnlyCommonAxes() {
        val state = mock(LauncherAppState::class.java)
        val model = mock(LauncherModel::class.java)
        whenever(mockAppComponent.launcherAppState).thenReturn(state)
        whenever(state.model).thenReturn(model)
        val stack = mock(WidgetStackView::class.java)
        val session = mock(WidgetStackResize::class.java)
        val provider = mockWidgetView.appWidgetInfo as LauncherAppWidgetProviderInfo
        provider.resizeMode = android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL
        provider.maxSpanX = 4
        provider.maxSpanY = 2
        val limits = StackSize(2, 2, listOf(provider, provider))
        whenever(stack.tag).thenReturn(widgetInfo)
        whenever(stack.layoutParams).thenReturn(cellLayoutLayoutParams)
        whenever(stack.scaleToFit).thenReturn(0.8f)
        whenever(stack.sizeLimits()).thenReturn(limits)
        whenever(stack.beginResize(model, limits)).thenReturn(session)
        whenever(session.limits).thenReturn(limits)
        org.mockito.Mockito.doAnswer {
            it.getArgument<android.graphics.Rect>(1).set(12, 20, 212, 120)
        }.`when`(mockDragLayer).getViewRectRelativeToSelf(
            org.mockito.kotlin.eq(stack), org.mockito.kotlin.any(),
        )
        val manager = ResizeManager(
            stack, mockCellLayout, CellPosMapper.DEFAULT, mockDragLayer,
            mockDeviceProfile, mockStatsLogManager, 0,
        )
        assertFalse(manager.resizeConstraints.horizontalResizeModeEnabled)
        assertTrue(manager.resizeConstraints.verticalResizeModeEnabled)
        assertFalse(manager.canShrink(true))
        assertTrue(manager.canShrink(false))
        assertFalse(manager.canExpandInDirection(ResizeManager.DIRECTION_X_RIGHT, 0))
        assertEquals(android.graphics.Rect(12, 20, 172, 100), manager.getCurrentWidgetBounds())
    }

    @Test
    fun lockingAnOpenFrameDisablesKeyboardResize() {
        val manager = ResizeManager(
            mockWidgetView, mockCellLayout, CellPosMapper.DEFAULT, mockDragLayer,
            mockDeviceProfile, mockStatsLogManager, 0,
        )
        assertTrue(manager.canShrink(true))
        whenever(prefs.get(LauncherPrefs.WORKSPACE_LOCK)).thenReturn(true)
        assertFalse(manager.canShrink(true))
        assertFalse(manager.canExpandInDirection(ResizeManager.DIRECTION_X_RIGHT, 0))
    }

    @Test
    fun canShrink_withCellLayoutLayoutParams_returnsTrue() {
        val manager =
            ResizeManager(
                mockWidgetView,
                mockCellLayout,
                CellPosMapper.DEFAULT,
                mockDragLayer,
                mockDeviceProfile,
                mockStatsLogManager,
                /* touchPadding= */ 0,
            )
        // Default minSpan is 1, current is 2, so it can shrink
        assertTrue(manager.canShrink(inHorizontalDirection = true))
    }

    @Test
    fun canShrink_withNonCellLayoutLayoutParams_returnsFalse() {
        val manager =
            ResizeManager(
                mockWidgetView,
                mockCellLayout,
                CellPosMapper.DEFAULT,
                mockDragLayer,
                mockDeviceProfile,
                mockStatsLogManager,
                /* touchPadding= */ 0,
            )

        // Change layout params to non-CellLayout after initialization
        whenever(mockWidgetView.layoutParams).thenReturn(mock(ViewGroup.LayoutParams::class.java))

        // Should return false instead of crashing
        assertFalse(manager.canShrink(inHorizontalDirection = true))
    }

    @Test
    fun canExpandInDirection_withNonCellLayoutLayoutParams_returnsFalse() {
        val manager =
            ResizeManager(
                mockWidgetView,
                mockCellLayout,
                CellPosMapper.DEFAULT,
                mockDragLayer,
                mockDeviceProfile,
                mockStatsLogManager,
                /* touchPadding= */ 0,
            )

        // Change layout params to non-CellLayout after initialization
        whenever(mockWidgetView.layoutParams).thenReturn(mock(ViewGroup.LayoutParams::class.java))

        // Should return false instead of crashing
        assertFalse(
            manager.canExpandInDirection(
                ResizeManager.DIRECTION_X_RIGHT,
                ResizeManager.DIRECTION_NONE,
            )
        )
    }

    @Test
    fun endingAnOpenSessionOnlyCommitsWhileUnlocked() {
        val profile = mock(WorkspaceProfile::class.java)
        whenever(mockDeviceProfile.workspaceProfile).thenReturn(profile)
        whenever(profile.cellLayoutBorderSpacePx).thenReturn(Point())
        whenever(mockCellLayout.cellWidth).thenReturn(100)
        whenever(mockCellLayout.cellHeight).thenReturn(100)
        whenever(mockCellLayout.countX).thenReturn(5)
        whenever(mockCellLayout.countY).thenReturn(5)
        val manager = ResizeManager(
            mockWidgetView, mockCellLayout, CellPosMapper.DEFAULT, mockDragLayer,
            mockDeviceProfile, mockStatsLogManager, 0,
        )
        fun end(locked: Boolean) {
            whenever(prefs.get(LauncherPrefs.WORKSPACE_LOCK)).thenReturn(locked)
            manager.endResizeSession(Edge.Right, null, Offset(100f, 0f))
            verify(mockCellLayout, times(if (locked) 0 else 1))
                .createAreaForResize(anyInt(), anyInt(), anyInt(), anyInt(),
                    org.mockito.kotlin.eq(mockWidgetView), org.mockito.kotlin.any(),
                    org.mockito.kotlin.eq(true))
        }
        end(true)
        end(false)
    }
}
