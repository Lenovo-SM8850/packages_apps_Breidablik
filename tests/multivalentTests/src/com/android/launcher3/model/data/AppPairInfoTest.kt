/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** Tests for the screen size rule of [AppPairInfo]. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class AppPairInfoTest {

    @Test
    fun fitsSmallestWidth_groupNeeds600Dp() {
        for (count in 3..AppPairInfo.MAX_ITEMS) {
            assertThat(AppPairInfo.fitsSmallestWidth(count, 360)).isFalse()
            assertThat(AppPairInfo.fitsSmallestWidth(count, 599)).isFalse()
            assertThat(AppPairInfo.fitsSmallestWidth(count, 600)).isTrue()
        }
    }

    @Test
    fun fitsSmallestWidth_pairStartsAtAnyWidth() {
        for (width in listOf(360, 599, 600)) {
            assertThat(AppPairInfo.fitsSmallestWidth(AppPairInfo.MIN_ITEMS, width)).isTrue()
        }
    }
}
