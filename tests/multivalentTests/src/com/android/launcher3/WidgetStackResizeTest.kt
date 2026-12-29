/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.accessibility.LauncherAccessibilityDelegate
import com.android.launcher3.accessibility.WidgetResizePopupDataSource
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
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
        val app = mock<LauncherApplication>()
        val component = mock<LauncherAppComponent>()
        val prefs = mock<LauncherPrefs>()
        whenever(launcher.applicationContext).thenReturn(app)
        whenever(app.appComponent).thenReturn(component)
        whenever(component.launcherPrefs).thenReturn(prefs)
        whenever(prefs.get(LauncherPrefs.WORKSPACE_LOCK)).thenReturn(false)
        val bar = mock<DropTargetBar>()
        whenever(bar.dropTargets).thenReturn(emptyArray())
        whenever(launcher.dropTargetBar).thenReturn(bar)
        val cells = mock<ShortcutAndWidgetContainer>()
        val page = mock<CellLayout>()
        whenever(host.parent).thenReturn(cells)
        whenever(cells.parent).thenReturn(page)
        val delegate =
            object : LauncherAccessibilityDelegate(launcher) {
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
        WidgetResizePopupDataSource.decreaseWidthAction().popupAction(launcher, anchor, host)
        assertEquals(2, anchor.spanX)
    }
}
