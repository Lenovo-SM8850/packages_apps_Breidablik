/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.homeedit.HomeEditLayout.Bounds
import com.android.launcher3.homeedit.HomeEditLayout.Sizes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class HomeEditLayoutTest {
    @Test
    fun phoneTabletAndPairs() {
        for (rtl in listOf(false, true)) {
            for (font in listOf(1f, 2f)) {
                checkLayout(411, 891, rtl, font)
                checkLayout(891, 411, rtl, font, side = true)
                checkLayout(692, 1105, rtl, font)
                checkLayout(1105, 692, rtl, font)
                checkLayout(1105, 692, rtl, font, panels = 2)
                checkLayout(1105, 692, rtl, font, side = true, panels = 2)
            }
        }
    }

    private fun checkLayout(
        width: Int,
        height: Int,
        rtl: Boolean,
        font: Float,
        side: Boolean = false,
        panels: Int = 1,
    ) {
        val insets = Bounds(3f, 24f, 5f, 16f)
        val pageWidth = width - 24f
        val page = Bounds(12f, 40f, 12f + (pageWidth - (panels - 1) * 8) / panels, height - 84f)
        val layout =
            HomeEditLayout(
                width,
                height,
                insets,
                page,
                side,
                rtl,
                1f,
                font,
                panels,
                Sizes(96f, 48f, 8f, 16f, 24f),
                8f,
            )
        with(layout) {
            assertTrue(scale > 0f && scale <= 0.75f)
            assertTrue(tile.top >= insets.top + 56f - 0.001f)
            assertEquals(page.height * scale, tile.height, 0.001f)
            val centerY = height / 2f + (page.centerY - height / 2f) * scale + translationY
            assertEquals(centerY, tile.centerY, 0.001f)
            assertEquals(tile.bottom + 20, dotsY, 0.001f)
            assertTrue(dotsY + 12 <= (if (side) height - insets.bottom else row.top) + 0.001f)
            val left = if (side && rtl) row.right else insets.left
            val right = if (side && !rtl) row.left else width - insets.right
            assertEquals((left + right) / 2, width / 2f + translationX, 0.001f)
            assertEquals(width / 2f + translationX, tile.centerX, 0.001f)
            assertEquals(pageWidth * scale, tile.width, 0.001f)
            assertTrue(tile.left >= left && tile.right <= right)
            assertEquals(if (font == 2f) 120f else 96f, if (side) row.width else row.height, 0f)
        }
    }
}
