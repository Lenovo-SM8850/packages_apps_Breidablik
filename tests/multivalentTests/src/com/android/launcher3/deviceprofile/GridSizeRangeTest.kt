/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.deviceprofile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.AbstractDeviceProfileTest
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherPrefs
import com.android.systemui.shared.Flags
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class GridSizeRangeTest : AbstractDeviceProfileTest() {

    @Test
    fun tablet() {
        initializeTablet()
        assertValid(idp(), lowest = 4)
    }

    @Test
    fun tablet_threeButtonNavigation() {
        initializeTablet(isGestureMode = false)
        assertValid(idp(), lowest = 4)
    }

    @Test
    fun phone() {
        initializeVarsForPhone(deviceSpecs["phone"]!!, gridName = "5_by_5")
        assertValid(idp(), lowest = 3)
    }

    @Test
    fun twoPanels() {
        initializeVarsForTwoPanel(
            deviceSpecUnfolded = deviceSpecs["twopanel-tablet"]!!,
            deviceSpecFolded = deviceSpecs["twopanel-phone"]!!,
            gridName = "4_by_4",
        )
        assertValid(idp(), lowest = 4)
    }

    @Test
    fun hiddenLabels_neverAllowFewerRows() {
        setFlagsRule.enableFlags(Flags.FLAG_WORKSPACE_ITEMS_LABEL_HIDDEN)
        initializeTablet()
        val labelled = GridSizeRange.get(idp())

        initializeTablet()
        context.appComponent.launcherPrefs.putSync(
            LauncherPrefs.WORKSPACE_ITEMS_LABEL_HIDDEN.to(true)
        )
        val hidden = GridSizeRange.get(idp())

        assertThat(hidden.rows.last).isAtLeast(labelled.rows.last)
        assertThat(hidden.columns).isEqualTo(labelled.columns)
    }

    @Test
    fun largerIcons_neverAllowMoreCells() {
        initializeTablet()
        context.appComponent.launcherPrefs.putSync(LauncherPrefs.ICON_SIZE.to(50))
        val small = GridSizeRange.getFitting(idp())

        initializeTablet()
        context.appComponent.launcherPrefs.putSync(LauncherPrefs.ICON_SIZE.to(150))
        val large = GridSizeRange.getFitting(idp())

        assertThat(large.columns.last).isAtMost(small.columns.last)
        assertThat(large.rows.last).isAtMost(small.rows.last)
    }

    @Test
    fun rangeKeepsSizeInUse() {
        initializeTablet()
        context.appComponent.launcherPrefs.putSync(
            LauncherPrefs.GRID_COLUMNS.to(10),
            LauncherPrefs.GRID_ROWS.to(10),
        )

        val range = GridSizeRange.get(idp())

        assertThat(10 in range.columns).isTrue()
        assertThat(10 in range.rows).isTrue()
    }

    private fun initializeTablet(isGestureMode: Boolean = true) {
        initializeVarsForTablet(
            deviceSpec = deviceSpecs["tablet"]!!,
            isGestureMode = isGestureMode,
            gridName = "tablet_normal",
        )
    }

    private fun idp() = context.appComponent.idp

    private fun assertValid(idp: InvariantDeviceProfile, lowest: Int) {
        val fitting = GridSizeRange.getFitting(idp)
        assertThat(fitting.columns.first).isEqualTo(lowest)
        assertThat(fitting.rows.first).isEqualTo(lowest)
        assertThat(fitting.columns.last).isIn(lowest..10)
        assertThat(fitting.rows.last).isIn(lowest..10)

        val range = GridSizeRange.get(idp)
        assertThat(idp.numColumns in range.columns).isTrue()
        assertThat(idp.numRows in range.rows).isTrue()
    }
}
