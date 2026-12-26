/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OverviewActionButtonsTest {

    @Test
    fun enoughRoom_showsEverything() {
        val buttons = create(maxCount = 6)

        assertThat(buttons.screenshot).isTrue()
        assertThat(buttons.clearAll).isTrue()
        assertThat(buttons.split).isTrue()
        assertThat(buttons.addDesk).isTrue()
        assertThat(buttons.lens).isTrue()
        assertThat(buttons.select).isTrue()
    }

    @Test
    fun notEnoughRoom_keepsTheFirstButtons() {
        val buttons = create(maxCount = 4)

        assertThat(buttons.addDesk).isTrue()
        assertThat(buttons.lens).isFalse()
        assertThat(buttons.select).isFalse()
    }

    @Test
    fun disabledButtons_takeNoRoom() {
        val buttons = create(maxCount = 2, screenshot = false, split = false, addDesk = false)

        assertThat(buttons.clearAll).isTrue()
        assertThat(buttons.lens).isTrue()
        assertThat(buttons.select).isFalse()
    }

    @Test
    fun hasTasklessButton_onlyForButtonsThatAreShown() {
        assertThat(create(maxCount = 2).hasTasklessButton).isTrue()
        assertThat(create(maxCount = 2, clearAll = false).hasTasklessButton).isFalse()
        assertThat(create(maxCount = 3, clearAll = false).hasTasklessButton).isTrue()
    }

    @Test
    fun maxCount_chips() {
        val chips = List(6) { 60 }

        assertThat(OverviewActionButtons.getMaxCount(320, chips)).isEqualTo(4)
        assertThat(OverviewActionButtons.getMaxCount(360, chips)).isEqualTo(5)
        assertThat(OverviewActionButtons.getMaxCount(600, chips)).isEqualTo(6)
    }

    @Test
    fun maxCount_countsTheWidestButtons() {
        assertThat(OverviewActionButtons.getMaxCount(360, listOf(88, 88, 150, 160))).isEqualTo(2)
        assertThat(OverviewActionButtons.getMaxCount(320, listOf(88, 330))).isEqualTo(1)
    }

    private fun create(
        maxCount: Int,
        screenshot: Boolean = true,
        clearAll: Boolean = true,
        split: Boolean = true,
        addDesk: Boolean = true,
        lens: Boolean = true,
        select: Boolean = true,
    ) = OverviewActionButtons(maxCount, screenshot, clearAll, split, addDesk, lens, select)
}
