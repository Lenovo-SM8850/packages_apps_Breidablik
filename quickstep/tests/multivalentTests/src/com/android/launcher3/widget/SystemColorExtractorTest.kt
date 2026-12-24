// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SystemColorExtractorTest {
    private val extractor =
        SystemColorExtractor(ApplicationProvider.getApplicationContext<Context>())

    @Test
    fun differentSeedsProduceDifferentTables() {
        val red =
            extractor.generateColorsOverride(WallpaperColors(Color.valueOf(Color.RED), null, null))
        val blue =
            extractor.generateColorsOverride(WallpaperColors(Color.valueOf(Color.BLUE), null, null))
        val accent = android.R.color.system_accent1_500
        assertThat(requireNotNull(red).indexOfKey(accent)).isAtLeast(0)
        assertThat(requireNotNull(blue).indexOfKey(accent)).isAtLeast(0)
        assertThat(red[accent]).isNotEqualTo(blue[accent])
    }

    @Test
    fun nullWallpaperProducesNoTable() {
        assertThat(extractor.generateColorsOverride(null)).isNull()
    }
}
