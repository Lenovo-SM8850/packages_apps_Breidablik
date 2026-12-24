/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.states

import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_NOSENSOR
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.InvariantDeviceProfile.TYPE_DESKTOP
import com.android.launcher3.InvariantDeviceProfile.TYPE_MULTI_DISPLAY
import com.android.launcher3.InvariantDeviceProfile.TYPE_PHONE
import com.android.launcher3.InvariantDeviceProfile.TYPE_TABLET
import com.android.launcher3.LauncherPrefs.Companion.HOME_ROTATION_LANDSCAPE
import com.android.launcher3.LauncherPrefs.Companion.HOME_ROTATION_PORTRAIT
import com.android.launcher3.LauncherPrefs.Companion.HOME_ROTATION_SYSTEM
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class RotationHelperTest {

    @Test
    fun fixedOrientation_followsSettingOnTabletsOnly() {
        val expected =
            mapOf(
                HOME_ROTATION_SYSTEM to SCREEN_ORIENTATION_UNSPECIFIED,
                HOME_ROTATION_PORTRAIT to SCREEN_ORIENTATION_NOSENSOR,
                HOME_ROTATION_LANDSCAPE to SCREEN_ORIENTATION_USER_LANDSCAPE,
                "unknown" to SCREEN_ORIENTATION_UNSPECIFIED,
            )
        for ((rotation, orientation) in expected) {
            assertWithMessage(rotation)
                .that(RotationHelper.getFixedOrientation(TYPE_TABLET, false, false, rotation))
                .isEqualTo(orientation)
            for (deviceType in listOf(TYPE_PHONE, TYPE_MULTI_DISPLAY, TYPE_DESKTOP)) {
                assertWithMessage("$rotation on $deviceType")
                    .that(RotationHelper.getFixedOrientation(deviceType, false, false, rotation))
                    .isEqualTo(SCREEN_ORIENTATION_UNSPECIFIED)
            }
        }
    }

    @Test
    fun fixedOrientation_portraitOnDisplayThatIsNaturallyLandscape() {
        assertWithMessage("naturally landscape")
            .that(
                RotationHelper.getFixedOrientation(TYPE_TABLET, false, true, HOME_ROTATION_PORTRAIT)
            )
            .isEqualTo(SCREEN_ORIENTATION_USER_PORTRAIT)
    }

    @Test
    fun fixedOrientation_landscapeGridWins() {
        assertWithMessage("landscape grid")
            .that(
                RotationHelper.getFixedOrientation(TYPE_PHONE, true, false, HOME_ROTATION_PORTRAIT)
            )
            .isEqualTo(SCREEN_ORIENTATION_USER_LANDSCAPE)
    }
}
