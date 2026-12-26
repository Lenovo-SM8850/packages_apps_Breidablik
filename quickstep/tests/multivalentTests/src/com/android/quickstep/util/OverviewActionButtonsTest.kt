/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OverviewActionButtonsTest {

    @Test
    fun chips_showEverything() {
        val buttons = create(useChips = true, split = true, lens = true, addDesk = true)

        assertThat(buttons.addDesk).isTrue()
        assertThat(buttons.lens).isTrue()
    }

    @Test
    fun textButtons_largeScreen_showEverything() {
        val buttons = create(isLargeScreen = true, split = true, lens = true, addDesk = true)

        assertThat(buttons.addDesk).isTrue()
        assertThat(buttons.lens).isTrue()
    }

    @Test
    fun textButtons_phone_twoOthers_noAddDesk() {
        assertThat(create(addDesk = true).addDesk).isFalse()
        assertThat(create(clearAll = false, split = true, addDesk = true).addDesk).isFalse()
    }

    @Test
    fun textButtons_phone_oneOther_addDeskGoesBeforeLens() {
        val buttons = create(clearAll = false, lens = true, addDesk = true)

        assertThat(buttons.addDesk).isTrue()
        assertThat(buttons.lens).isFalse()
    }

    @Test
    fun textButtons_phone_withoutAddDesk_lensIgnoresSplit() {
        assertThat(create(lens = true).lens).isFalse()
        assertThat(create(clearAll = false, split = true, lens = true).lens).isTrue()
    }

    @Test
    fun textButtons_phone_selectGoesLast() {
        assertThat(create(select = true).select).isFalse()
        assertThat(create(clearAll = false, select = true).select).isTrue()
        assertThat(create(clearAll = false, lens = true, select = true).select).isFalse()
        assertThat(create(useChips = true, lens = true, select = true).select).isTrue()
    }

    @Test
    fun hasTasklessButton_onlyForButtonsThatAreShown() {
        assertThat(create().hasTasklessButton).isTrue()
        assertThat(create(clearAll = false).hasTasklessButton).isFalse()
        assertThat(create(clearAll = false, addDesk = true).hasTasklessButton).isTrue()
        assertThat(create(clearAll = false, split = true, addDesk = true).hasTasklessButton)
            .isFalse()
    }

    private fun create(
        useChips: Boolean = false,
        isLargeScreen: Boolean = false,
        screenshot: Boolean = true,
        clearAll: Boolean = true,
        split: Boolean = false,
        lens: Boolean = false,
        addDesk: Boolean = false,
        select: Boolean = false,
    ) =
        OverviewActionButtons(
            useChips,
            isLargeScreen,
            screenshot,
            clearAll,
            split,
            lens,
            addDesk,
            select,
        )
}
