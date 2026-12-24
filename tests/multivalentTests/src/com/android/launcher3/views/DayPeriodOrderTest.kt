/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.views

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class DayPeriodOrderTest {

    @Test
    fun korean_periodMovesBeforeTime() {
        assertThat(DayPeriodOrder.fix("04:00 오후- 11:30 오후", Locale.KOREA))
            .isEqualTo("오후 4:00 - 오후 11:30")
    }

    @Test
    fun korean_correctTimeIsKept() {
        assertThat(DayPeriodOrder.fix("오후 4:00", Locale.KOREA)).isEqualTo("오후 4:00")
    }

    @Test
    fun korean_correctRangeIsKept() {
        assertThat(DayPeriodOrder.fix("오전 9:00 - 오후 4:00", Locale.KOREA))
            .isEqualTo("오전 9:00 - 오후 4:00")
    }

    @Test
    fun english_periodStaysAfterTime() {
        assertThat(DayPeriodOrder.fix("04:00 PM", Locale.US)).isEqualTo("04:00 PM")
    }
}
