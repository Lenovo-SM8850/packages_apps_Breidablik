/*
 * Copyright (C) 2022 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.nonquickstep

import android.content.res.Configuration
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.FakeInvariantDeviceProfileTest
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.deviceprofile.HotseatProfile
import com.android.launcher3.util.WindowBounds
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class HotseatWidthCalculationTest : FakeInvariantDeviceProfileTest() {

    /**
     * This is a case when after setting the hotseat, the space needs to be recalculated but it
     * doesn't need to change QSB width or remove icons
     */
    @Test
    fun distribute_border_space_when_space_is_enough_portrait() {
        initializeVarsForTablet(isGestureMode = false)
        windowBounds = WindowBounds(Rect(0, 0, 1800, 2560), Rect(0, 104, 0, 0))
        val dp = newDP()
        dp.updateIsTaskbarPresentInApps(true)

        assertThat(dp.hotseatProfile.barEndOffset).isEqualTo(0)
        assertThat(dp.hotseatProfile.numShownIcons).isEqualTo(6)
        assertThat(dp.hotseatProfile.borderSpace).isEqualTo(145)
        assertThat(dp.hotseatColumnSpan).isEqualTo(6)
        assertThat(dp.hotseatWidthPx).isEqualTo(1445)

        assertThat(dp.getHotseatLayoutPadding(context).left).isEqualTo(177)
        assertThat(dp.getHotseatLayoutPadding(context).right).isEqualTo(177)

        assertThat(dp.hotseatProfile.isQsbInline).isFalse()
        assertThat(dp.hotseatProfile.qsbWidth).isEqualTo(1435)
    }

    /**
     * This is a case when after setting the hotseat, and recalculating spaces it still needs to
     * remove icons for everything to fit
     */
    @Test
    fun decrease_num_of_icons_when_not_enough_space_portrait() {
        initializeVarsForTablet(isGestureMode = false)
        windowBounds = WindowBounds(Rect(0, 0, 1300, 2560), Rect(0, 104, 0, 0))
        val dp = newDP()
        dp.updateIsTaskbarPresentInApps(true)

        assertThat(dp.hotseatProfile.barEndOffset).isEqualTo(0)
        assertThat(dp.hotseatProfile.numShownIcons).isEqualTo(6)
        assertThat(dp.hotseatProfile.borderSpace).isEqualTo(72)
        assertThat(dp.hotseatColumnSpan).isEqualTo(6)
        assertThat(dp.hotseatWidthPx).isEqualTo(1080)

        assertThat(dp.getHotseatLayoutPadding(context).left).isEqualTo(110)
        assertThat(dp.getHotseatLayoutPadding(context).right).isEqualTo(110)

        assertThat(dp.hotseatProfile.isQsbInline).isFalse()
        assertThat(dp.hotseatProfile.qsbWidth).isEqualTo(1070)
    }

    /**
     * This is a case when after setting the hotseat, the space needs to be recalculated but it
     * doesn't need to change QSB width or remove icons
     */
    @Test
    fun distribute_border_space_when_space_is_enough_landscape() {
        initializeVarsForTwoPanel(isGestureMode = false, isLandscape = true)
        val dp = newDP()
        dp.updateIsTaskbarPresentInApps(true)

        assertThat(dp.hotseatProfile.barEndOffset).isEqualTo(0)
        assertThat(dp.hotseatProfile.numShownIcons).isEqualTo(6)
        assertThat(dp.hotseatProfile.borderSpace).isEqualTo(104)
        assertThat(dp.hotseatColumnSpan).isEqualTo(6)
        assertThat(dp.hotseatWidthPx).isEqualTo(1468)

        assertThat(dp.getHotseatLayoutPadding(context).left).isEqualTo(370)
        assertThat(dp.getHotseatLayoutPadding(context).right).isEqualTo(370)

        assertThat(dp.hotseatProfile.isQsbInline).isFalse()
        assertThat(dp.hotseatProfile.qsbWidth).isEqualTo(1455)
    }

    /**
     * This is a case when the hotseat spans a certain amount of columns and the nav buttons push
     * the hotseat to the side, but not enough to change the border space.
     */
    @Test
    fun nav_buttons_dont_interfere_with_required_hotseat_width() {
        initializeVarsForTablet(isGestureMode = false, isLandscape = true)
        inv?.apply { inlineQsb = BooleanArray(4) { false } }
        val dp = newDP()
        dp.updateIsTaskbarPresentInApps(true)

        assertThat(dp.hotseatProfile.barEndOffset).isEqualTo(0)
        assertThat(dp.hotseatProfile.numShownIcons).isEqualTo(6)
        assertThat(dp.hotseatProfile.borderSpace).isEqualTo(252)
        assertThat(dp.hotseatColumnSpan).isEqualTo(6)
        assertThat(dp.hotseatWidthPx).isEqualTo(1980)

        assertThat(dp.getHotseatLayoutPadding(context).left).isEqualTo(290)
        assertThat(dp.getHotseatLayoutPadding(context).right).isEqualTo(290)

        assertThat(dp.hotseatProfile.isQsbInline).isFalse()
        assertThat(dp.hotseatProfile.qsbWidth).isEqualTo(1970)
    }

    /** This is a case when after setting the hotseat, the QSB width needs to be changed to fit */
    @Test
    fun decrease_qsb_when_not_enough_space_landscape() {
        initializeVarsForTablet(isGestureMode = false, isLandscape = true)
        windowBounds = WindowBounds(Rect(0, 0, 2460, 1600), Rect(0, 104, 0, 0))
        val dp = newDP()
        dp.updateIsTaskbarPresentInApps(true)

        assertThat(dp.hotseatProfile.barEndOffset).isEqualTo(0)
        assertThat(dp.hotseatProfile.numShownIcons).isEqualTo(6)
        assertThat(dp.hotseatProfile.borderSpace).isEqualTo(93)
        assertThat(dp.hotseatColumnSpan).isEqualTo(4)
        assertThat(dp.hotseatWidthPx).isEqualTo(1185)

        assertThat(dp.getHotseatLayoutPadding(context).left).isEqualTo(921)
        assertThat(dp.getHotseatLayoutPadding(context).right).isEqualTo(921)

        assertThat(dp.hotseatProfile.isQsbInline).isTrue()
        assertThat(dp.hotseatProfile.qsbWidth).isEqualTo(607)
    }

    /**
     * This is a case when after setting the hotseat, changing QSB width, and recalculating spaces
     * it still needs to remove icons for everything to fit
     */
    @Test
    fun decrease_num_of_icons_when_not_enough_space_landscape() {
        initializeVarsForTablet(isGestureMode = false, isLandscape = true)
        windowBounds = WindowBounds(Rect(0, 0, 2260, 1600), Rect(0, 104, 0, 0))
        val dp = newDP()
        dp.updateIsTaskbarPresentInApps(true)

        assertThat(dp.hotseatProfile.barEndOffset).isEqualTo(0)
        assertThat(dp.hotseatProfile.numShownIcons).isEqualTo(6)
        assertThat(dp.hotseatProfile.borderSpace).isEqualTo(75)
        assertThat(dp.hotseatColumnSpan).isEqualTo(4)
        assertThat(dp.hotseatWidthPx).isEqualTo(1095)

        assertThat(dp.getHotseatLayoutPadding(context).left).isEqualTo(842)
        assertThat(dp.getHotseatLayoutPadding(context).right).isEqualTo(842)

        assertThat(dp.hotseatProfile.isQsbInline).isTrue()
        assertThat(dp.hotseatProfile.qsbWidth).isEqualTo(565)
    }

    @Test
    fun border_space_should_be_zero_when_numHotseatIcons_is_smallerOrEqual_1() {
        initializeVarsForTablet(isGestureMode = false)
        windowBounds = WindowBounds(Rect(0, 0, 1800, 2560), Rect(0, 104, 0, 0))

        val numShownHotseatIcons = listOf(-1, 0, 1)
        for (numHotseatIcons in numShownHotseatIcons) {
            inv?.numShownHotseatIcons = numHotseatIcons

            val dp = newDP()
            dp.updateIsTaskbarPresentInApps(true)

            assertThat(dp.hotseatProfile.numShownIcons).isEqualTo(numHotseatIcons)
            assertThat(dp.hotseatProfile.borderSpace).isEqualTo(0)

            assertThat(dp.getHotseatLayoutPadding(context).left).isEqualTo(177)
            assertThat(dp.getHotseatLayoutPadding(context).right).isEqualTo(177)
            assertThat(dp.hotseatProfile.qsbWidth).isEqualTo(1435)
        }
    }

    @Test
    fun all_apps_button_adds_one_slot_to_start_padding_ltr() {
        assertAllAppsButtonSlot(isRtl = false)
    }

    @Test
    fun all_apps_button_adds_one_slot_to_start_padding_rtl() {
        assertAllAppsButtonSlot(isRtl = true)
    }

    private fun assertAllAppsButtonSlot(isRtl: Boolean) {
        initializeVarsForTablet(isGestureMode = false)
        windowBounds = WindowBounds(Rect(0, 0, 1800, 2560), Rect(0, 104, 0, 0))
        val config = Configuration(context.resources.configuration)
        config.setLayoutDirection(Locale(if (isRtl) "he" else "en"))
        val directedContext = context.createConfigurationContext(config)

        LauncherPrefs.get(context).putSync(LauncherPrefs.DOCK_ALL_APPS_BUTTON.to(false))
        val off = newDP()
        off.updateIsTaskbarPresentInApps(true)
        LauncherPrefs.get(context).putSync(LauncherPrefs.DOCK_ALL_APPS_BUTTON.to(true))
        val on = newDP()
        on.updateIsTaskbarPresentInApps(true)

        assertThat(off.hotseatProfile.hasAllAppsButton).isFalse()
        assertThat(off.getHotseatAllAppsSlotPx(directedContext)).isEqualTo(0)
        assertThat(off.getHotseatLayoutPadding(directedContext))
            .isEqualTo(off.getHotseatIconsPadding(directedContext))
        assertThat(off.getHotseatLayoutPadding(directedContext).left).isEqualTo(177)
        assertThat(off.getHotseatLayoutPadding(directedContext).right).isEqualTo(177)

        assertThat(on.hotseatProfile.hasAllAppsButton).isTrue()
        assertThat(on.hotseatProfile.numShownIcons).isEqualTo(off.hotseatProfile.numShownIcons)
        assertThat(on.hotseatProfile.qsbWidth).isEqualTo(off.hotseatProfile.qsbWidth)
        assertThat(on.getHotseatIconsPadding(directedContext))
            .isEqualTo(off.getHotseatLayoutPadding(directedContext))
        val padding = on.getHotseatLayoutPadding(directedContext)
        val start = if (isRtl) padding.right else padding.left
        val end = if (isRtl) padding.left else padding.right
        val slot = on.getHotseatAllAppsSlotPx(directedContext)
        assertThat(slot).isGreaterThan(on.workspaceProfile.iconSizePx)
        assertThat(start - end).isEqualTo(slot)

        LauncherPrefs.get(context).putSync(LauncherPrefs.DOCK_ALL_APPS_BUTTON.to(false))
    }

    @Test
    fun dock_search_bar_stays_on_360dp_screen_with_6_columns_3_icons() {
        // 360dp at 420dpi.
        assertDockSearchBarOnScreen(widthPx = 945, columns = 6, icons = 3)
    }

    @Test
    fun dock_search_bar_stays_on_430dp_screen_with_7_columns_3_icons() {
        // 430dp at 420dpi.
        assertDockSearchBarOnScreen(widthPx = 1129, columns = 7, icons = 3)
    }

    private fun assertDockSearchBarOnScreen(widthPx: Int, columns: Int, icons: Int) {
        initializeVarsForPhone()
        inv.numColumns = columns
        inv.numSearchContainerColumns = columns
        inv.numShownHotseatIcons = icons
        inv.numDatabaseHotseatIcons = icons
        windowBounds = WindowBounds(Rect(0, 0, widthPx, 2100), Rect(0, 118, 0, 63))
        val dp = newDP()
        val padding = dp.getHotseatLayoutPadding(context)

        val width = dp.getDockQsbWidth(context, widthPx, padding.left + padding.right, 0)

        assertThat(width).isGreaterThan(0)
        assertThat(width).isAtMost(widthPx)
    }

    @Test
    fun negative_dock_padding_does_not_widen_search_bar() {
        initializeVarsForPhone()
        windowBounds = WindowBounds(Rect(0, 0, 1080, 2400), Rect(0, 118, 0, 63))
        val dp = newDP()
        val qsbWidth = dp.hotseatProfile.qsbWidth
        // A dock narrower than the bar of the profile.
        val dockWidth = qsbWidth / 2

        assertThat(dp.getDockQsbWidth(context, dockWidth, -100, 0)).isEqualTo(dockWidth)
    }

    @Test
    fun tablet_dock_search_bar_is_as_wide_as_the_grid() {
        initializeVarsForTablet(isGestureMode = false)
        windowBounds = WindowBounds(Rect(0, 0, 1800, 2560), Rect(0, 104, 0, 0))
        val dp = newDP()
        val padding = dp.getHotseatLayoutPadding(context)

        assertThat(dp.getDockQsbWidth(context, 1800, padding.left + padding.right, 0))
            .isEqualTo(1435)
    }

    @Test
    fun dock_count_shown_is_the_count_of_the_hotseat_profile() {
        initializeVarsForTablet(isGestureMode = false)
        windowBounds = WindowBounds(Rect(0, 0, 1800, 2560), Rect(0, 104, 0, 0))
        val dp = newDP()
        inv.supportedProfiles = listOf(dp)
        inv.numShownHotseatIcons = 8

        assertThat(inv.getShownHotseatIcons(context)).isEqualTo(dp.hotseatProfile.numShownIcons)
        assertThat(inv.getShownHotseatIcons(context)).isEqualTo(6)
    }

    @Test
    fun dock_counts_offered_fit_without_changing_the_profile() {
        initializeVarsForTablet(isGestureMode = false)
        windowBounds = WindowBounds(Rect(0, 0, 1800, 2560), Rect(0, 104, 0, 0))
        val dp = newDP()
        inv.supportedProfiles = listOf(dp)
        val before = dp.hotseatProfile

        val same = dp.getHotseatProfileFor(6)
        assertThat(same.numShownIcons).isEqualTo(before.numShownIcons)
        assertThat(same.iconsBorderSpace).isEqualTo(before.iconsBorderSpace)
        assertThat(inv.canShowHotseatIcons(context, 6)).isTrue()
        assertThat(inv.canShowHotseatIcons(context, 30)).isFalse()
        assertThat(dp.hotseatProfile).isSameInstanceAs(before)
    }

    @Test
    fun all_apps_button_fits_wide_dock() {
        val padding = Rect(100, 0, 100, 0)
        assertThat(fits(isVerticalBar = false, width = 1800, height = 2560, padding)).isTrue()
    }

    @Test
    fun all_apps_button_does_not_fit_narrow_dock() {
        // 5 slots of 144px need 720px.
        val padding = Rect(1, 0, 0, 0)
        assertThat(fits(isVerticalBar = false, width = 720, height = 2560, padding)).isFalse()
        assertThat(fits(isVerticalBar = false, width = 721, height = 2560, padding)).isTrue()
    }

    @Test
    fun all_apps_button_fit_of_side_dock_uses_height() {
        val padding = Rect(0, 74, 0, 0)
        assertThat(fits(isVerticalBar = true, width = 2400, height = 793, padding)).isFalse()
        assertThat(fits(isVerticalBar = true, width = 500, height = 794, padding)).isTrue()
    }

    private fun fits(isVerticalBar: Boolean, width: Int, height: Int, padding: Rect) =
        HotseatProfile.fitsHotseatSlots(
            isVerticalBarLayout = isVerticalBar,
            widthPx = width,
            heightPx = height,
            padding = padding,
            slots = 5,
            iconSizePx = 120,
            minTouchSizePx = 144,
        )

    @Test
    fun hotseat_slot_of_all_apps_button_and_icons() {
        // [A][HHHH]
        assertThat(slot(-1, hasButton = true, isRtl = false)).isEqualTo(0)
        assertThat(slot(0, hasButton = true, isRtl = false)).isEqualTo(1)
        assertThat(slot(3, hasButton = true, isRtl = false)).isEqualTo(4)
        // [HHHH][A]
        assertThat(slot(-1, hasButton = true, isRtl = true)).isEqualTo(4)
        assertThat(slot(0, hasButton = true, isRtl = true)).isEqualTo(0)
        assertThat(slot(3, hasButton = true, isRtl = true)).isEqualTo(3)
        // Without the button the cell is the slot.
        assertThat(slot(2, hasButton = false, isRtl = false)).isEqualTo(2)
        assertThat(slot(2, hasButton = false, isRtl = true)).isEqualTo(2)
    }

    private fun slot(cellX: Int, hasButton: Boolean, isRtl: Boolean) =
        HotseatProfile.getHotseatSlot(cellX, numShownIcons = 4, hasButton, isRtl)

    @Test
    fun increase_span_when_space_between_icons_is_less_than_minimum() {
        initializeVarsForTwoPanel(isGestureMode = false, isLandscape = false, rows = 5, cols = 5)
        val dp = newDP()
        dp.updateIsTaskbarPresentInApps(true)

        assertThat(dp.hotseatProfile.barEndOffset).isEqualTo(0)
        assertThat(dp.hotseatProfile.numShownIcons).isEqualTo(6)
        assertThat(dp.hotseatProfile.borderSpace).isEqualTo(112)
        assertThat(dp.hotseatColumnSpan).isEqualTo(8)
        assertThat(dp.hotseatWidthPx).isEqualTo(1383)

        assertThat(dp.getHotseatLayoutPadding(context).left).isEqualTo(228)
        assertThat(dp.getHotseatLayoutPadding(context).right).isEqualTo(228)

        assertThat(dp.hotseatProfile.isQsbInline).isFalse()
        assertThat(dp.hotseatProfile.qsbWidth).isEqualTo(1372)
    }
}
