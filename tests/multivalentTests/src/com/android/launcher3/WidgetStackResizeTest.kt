/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH
import android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.accessibility.LauncherAccessibilityDelegate
import com.android.launcher3.accessibility.WidgetResizePopupDataSource
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.StackSize
import com.android.launcher3.widget.WidgetStackView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(AndroidJUnit4::class)
class WidgetStackResizeTest {
    private val model = mock<LauncherModel>()
    private val launcher = mock<Launcher>()
    private val host = mock<LauncherAppWidgetHostView>()
    private val provider = mock<LauncherAppWidgetProviderInfo>()
    private val anchor = widget(1)
    private val plain = widget(2)

    private fun widget(row: Int) =
        LauncherAppWidgetInfo().apply {
            id = row
            container = CONTAINER_DESKTOP
            spanX = 2
            spanY = 2
            minSpanX = 1
            minSpanY = 1
        }

    init {
        val app = mock<LauncherApplication>()
        val component = mock<LauncherAppComponent>()
        val prefs = mock<LauncherPrefs>()
        whenever(launcher.applicationContext).thenReturn(app)
        whenever(app.appComponent).thenReturn(component)
        whenever(component.launcherPrefs).thenReturn(prefs)
        whenever(prefs.get(LauncherPrefs.WORKSPACE_LOCK)).thenReturn(false)
        whenever(launcher.asContext()).thenReturn(launcher)
        whenever(launcher.model).thenReturn(model)
        whenever(model.isWidgetStackAnchor(anchor)).thenReturn(true)
        provider.resizeMode = RESIZE_BOTH
        provider.minSpanX = 1
        provider.minSpanY = 1
        provider.maxSpanX = 4
        provider.maxSpanY = 4
        whenever(host.appWidgetInfo).thenReturn(provider)
    }

    @Test
    fun intersectionAndFrameBoundsForTwoAndFive() {
        val second =
            mock<LauncherAppWidgetProviderInfo>().apply {
                resizeMode = RESIZE_BOTH
                minSpanX = 2
                minSpanY = 1
                maxSpanX = 3
                maxSpanY = 5
            }
        whenever(host.tag).thenReturn(anchor)
        for (count in listOf(2, 5)) {
            val limits = StackSize(2, 2, List(count - 1) { provider } + second)
            val target = WidgetResizeTarget(host, limits, launcher) {}
            assertEquals(RESIZE_BOTH, limits.resizeMode)
            assertFalse(target.fixedSize)
            assertEquals(2, target.minSpanX)
            assertEquals(1, target.minSpanY)
            assertEquals(3, target.maxSpanX)
            assertEquals(4, target.maxSpanY)
            assertTrue(target.canResizeTo(0, 0, 3, 4))
            assertFalse(target.canResizeTo(0, 0, 1, 2))
            assertFalse(target.canResizeTo(0, 0, 4, 2))
        }
        second.resizeMode = RESIZE_VERTICAL
        second.spanX = 2
        val vertical = StackSize(2, 2, listOf(provider, second))
        assertEquals(RESIZE_VERTICAL, vertical.resizeMode)
        assertFalse(vertical.allows(3, 2))
        assertTrue(vertical.allows(2, 3))
        second.minSpanY = 5
        for (missing in listOf(second, null)) {
            val fixed = StackSize(2, 2, listOf(provider, missing))
            assertEquals(0, fixed.resizeMode)
            assertTrue(fixed.allows(2, 2))
            assertFalse(fixed.allows(2, 3))
        }
    }

    @Test
    fun stackPopupChecksVacancyAndRechecksLimitsBeforeApplying() {
        val stack = mock<WidgetStackView>()
        val cells = mock<ShortcutAndWidgetContainer>()
        val page = mock<CellLayout>()
        whenever(stack.tag).thenReturn(anchor)
        whenever(stack.parent).thenReturn(cells)
        whenever(cells.parent).thenReturn(page)
        val lp = CellLayoutLayoutParams(1, 1, 2, 2)
        whenever(stack.layoutParams).thenReturn(lp)
        provider.minSpanX = 2
        provider.maxSpanY = 2
        val limits = StackSize(2, 2, listOf(provider, provider))
        fun offered() =
            WidgetResizePopupDataSource.stackActions(stack, page, limits).map { it.labelResId }
        assertEquals(listOf(R.string.action_decrease_height), offered())
        whenever(page.isRegionVacant(3, 1, 1, 2)).thenReturn(true)
        assertEquals(
            listOf(R.string.action_increase_width, R.string.action_decrease_height),
            offered(),
        )
        val fixed = StackSize(2, 2, listOf(provider, null))
        whenever(stack.sizeLimits()).thenReturn(fixed)
        WidgetResizePopupDataSource.increaseWidthAction().popupAction(launcher, anchor, stack)
        verify(page, never()).markCellsAsUnoccupiedForView(any())
        assertEquals(2, lp.cellHSpan)
        assertEquals(2, anchor.spanX)
        whenever(stack.sizeLimits()).thenReturn(limits)
        whenever(page.createAreaForResize(any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(true)
        WidgetResizePopupDataSource.increaseWidthAction().popupAction(launcher, anchor, stack)
        assertEquals(3, lp.cellHSpan)
        assertEquals(2, anchor.spanX)
    }

    @Test
    fun frameAndDropKeepOnlyTheStackAtItsCurrentSize() {
        for (item in listOf(anchor, plain)) {
            whenever(host.tag).thenReturn(item)
            val target = WidgetResizeTarget(host, provider, launcher) {}
            assertEquals(item === anchor, target.fixedSize)
            assertTrue(target.canResizeTo(1, 0, 2, 2))
            assertEquals(item === plain, target.canResizeTo(0, 0, 1, 2))
            assertEquals(item === plain, target.canResizeTo(0, 0, 2, 3))
            assertEquals(item === plain, Workspace.canUseMinSpan(model, item))
        }
    }

    @Test
    fun accessibilityKeepsMoveButOnlyOffersResizeForPlainWidget() {
        val bar = mock<DropTargetBar>()
        whenever(bar.dropTargets).thenReturn(emptyArray())
        whenever(launcher.dropTargetBar).thenReturn(bar)
        val cells = mock<ShortcutAndWidgetContainer>()
        val page = mock<CellLayout>()
        whenever(host.parent).thenReturn(cells)
        whenever(cells.parent).thenReturn(page)
        val delegate =
            object : LauncherAccessibilityDelegate(launcher) {
                fun checkStack(stack: WidgetStackView, enabled: Boolean) {
                    val actions = mutableListOf<LauncherAction>()
                    getSupportedActions(stack, anchor, actions)
                    val ids = actions.map { it.accessibilityAction.id }
                    assertTrue(MOVE in ids)
                    assertEquals(enabled, RESIZE in ids)
                    if (!enabled) assertFalse(performAction(stack, anchor, RESIZE, false))
                }

                fun checkActions(item: LauncherAppWidgetInfo) {
                    val actions = mutableListOf<LauncherAction>()
                    getSupportedActions(host, item, actions)
                    val ids = actions.map { it.accessibilityAction.id }
                    assertTrue(MOVE in ids)
                    assertEquals(item === plain, RESIZE in ids)
                    if (item === anchor) assertFalse(performAction(host, item, RESIZE, false))
                }
            }
        delegate.checkActions(anchor)
        delegate.checkActions(plain)
        val stack = mock<WidgetStackView>()
        whenever(stack.parent).thenReturn(cells)
        whenever(stack.tag).thenReturn(anchor)
        whenever(stack.layoutParams).thenReturn(CellLayoutLayoutParams(1, 1, 2, 2))
        whenever(stack.sizeLimits()).thenReturn(StackSize(2, 2, listOf(provider, provider)))
        delegate.checkStack(stack, true)
        whenever(stack.sizeLimits()).thenReturn(StackSize(2, 2, listOf(provider, null)))
        delegate.checkStack(stack, false)
        WidgetResizePopupDataSource.decreaseWidthAction().popupAction(launcher, anchor, host)
        assertEquals(2, anchor.spanX)
    }
}
