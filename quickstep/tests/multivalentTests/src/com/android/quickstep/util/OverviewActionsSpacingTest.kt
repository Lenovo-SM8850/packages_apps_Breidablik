/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OverviewActionsSpacingTest {

    @Test
    fun withInfo_threeEqualGaps() {
        val spacing =
            OverviewActionsSpacing(space = 200, bottom = 50, buttonHeight = 60, infoHeight = 20)

        assertThat(spacing.infoMargin).isEqualTo(90)
        assertThat(spacing.buttonMargin).isEqualTo(150)
        assertThat(50 + 200 - spacing.buttonMargin - 60).isEqualTo(40)
    }

    @Test
    fun withoutInfo_twoEqualGaps() {
        val spacing =
            OverviewActionsSpacing(space = 200, bottom = 50, buttonHeight = 60, infoHeight = 0)

        assertThat(spacing.buttonMargin).isEqualTo(120)
    }

    @Test
    fun tooLittleSpace_staysAboveBottom() {
        val spacing =
            OverviewActionsSpacing(space = 40, bottom = 50, buttonHeight = 60, infoHeight = 20)

        assertThat(spacing.infoMargin).isEqualTo(50)
        assertThat(spacing.buttonMargin).isEqualTo(70)
    }
}
