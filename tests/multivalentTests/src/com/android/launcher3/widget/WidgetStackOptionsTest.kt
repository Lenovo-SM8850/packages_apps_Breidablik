/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.View
import androidx.core.view.children
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.R
import com.google.common.truth.Truth.assertWithMessage
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith

/** The menu of a row on a narrow phone, with large fonts and long labels from right to left. */
@RunWith(AndroidJUnit4::class)
class WidgetStackOptionsTest : StackSheetHost() {
    override val width = 320
    override val height = 640
    override val insets = Rect(0, 28, 0, 24)

    @Suppress("DEPRECATION")
    private class LongLabels(resources: Resources) :
        Resources(resources.assets, resources.displayMetrics, resources.configuration) {
        override fun getText(id: Int): CharSequence = super.getText(id).let { "$it $it" }
    }

    override fun baseContext(): Context {
        val config = Configuration(app.resources.configuration)
        config.fontScale = 2f
        config.screenWidthDp = width
        config.screenHeightDp = height
        config.setLocale(Locale.forLanguageTag("ar"))
        val context = app.createConfigurationContext(config)
        val labels = LongLabels(context.resources)
        return object : ContextThemeWrapper(context, R.style.AppTheme) {
            override fun getResources(): Resources = labels
        }
    }

    @Test
    fun menuStaysOnTheScreen() {
        val rows = (1..5).map { row(it, setup = true) }
        stack(rows)
        for (direction in listOf(View.LAYOUT_DIRECTION_RTL, View.LAYOUT_DIRECTION_LTR)) {
            dragLayer.layoutDirection = direction
            val sheet = open(rows[0])
            for (place in rows.indices) {
                val button =
                    sheet.memberViews[place].requireViewById<View>(R.id.widget_stack_row_options)
                button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
                idle()
                button.performClick()
                idle()
                val menu = checkNotNull(optionsPopup())
                assertWithMessage("options").that(menu.childCount).isEqualTo(3)
                for (item in menu.children) {
                    val bounds = Rect()
                    dragLayer.getDescendantRectRelativeToSelf(item, bounds)
                    val screen = Rect(0, insets.top, width, height - insets.bottom)
                    assertWithMessage("$bounds of row $place, direction $direction")
                        .that(!bounds.isEmpty && screen.contains(bounds))
                        .isTrue()
                }
                menu.close(false)
            }
            sheet.close(false)
        }
    }
}
