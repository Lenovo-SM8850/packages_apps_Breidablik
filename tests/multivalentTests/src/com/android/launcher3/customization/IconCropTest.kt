/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.customization

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class IconCropTest {

    private val crop = IconCrop(1000, 2000, 0, 2f, 500f, 1000f)

    /** The horizontal position in the photo of a point of the square. */
    private fun IconCrop.photoX(x: Float) = centerX + (x - 0.5f) * width / zoom

    @Test
    fun pinchKeepsThePhotoUnderTheFingers() {
        val result = crop.zoomBy(1.5f, focusX = 0.4f, moveX = 0.1f)
        assertThat(result.zoom).isWithin(0.001f).of(3f)
        assertThat(result.photoX(0.5f)).isWithin(0.1f).of(crop.photoX(0.4f))
    }

    @Test
    fun photoAlwaysCoversTheSquare() {
        val result = crop.zoomBy(0.1f, moveX = 5f, moveY = -5f)
        assertThat(result).isEqualTo(IconCrop(1000, 2000, 0, 1f, 500f, 1500f))
    }
}
