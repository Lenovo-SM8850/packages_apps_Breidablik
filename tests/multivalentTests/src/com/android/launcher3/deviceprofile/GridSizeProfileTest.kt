/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.deviceprofile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.AbstractDeviceProfileTest
import com.android.launcher3.LauncherPrefs
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** A chosen grid size changes the home screen only. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class GridSizeProfileTest : AbstractDeviceProfileTest() {

    @Test
    fun tablet_appListAndFoldersKeepBaseGrid() {
        for ((columns, rows) in listOf(4 to 4, 7 to 6, 8 to 6)) {
            for (isLandscape in listOf(false, true)) {
                for (isGestureMode in listOf(false, true)) {
                    assertKeepsBaseGrid(columns, rows) {
                        initializeVarsForTablet(
                            deviceSpec = deviceSpecs["tablet"]!!,
                            isLandscape = isLandscape,
                            isGestureMode = isGestureMode,
                            gridName = "tablet_normal",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun phone_appListAndFoldersKeepBaseGrid() {
        for (isVerticalBar in listOf(false, true)) {
            assertKeepsBaseGrid(6, 7) {
                initializeVarsForPhone(
                    deviceSpec = deviceSpecs["phone"]!!,
                    isVerticalBar = isVerticalBar,
                    gridName = "5_by_5",
                )
            }
        }
    }

    @Test
    fun twoPanel_appListAndFoldersKeepBaseGrid() {
        for (isLandscape in listOf(false, true)) {
            assertKeepsBaseGrid(6, 5) {
                initializeVarsForTwoPanel(
                    deviceSpecUnfolded = deviceSpecs["twopanel-tablet"]!!,
                    deviceSpecFolded = deviceSpecs["twopanel-phone"]!!,
                    isLandscape = isLandscape,
                    gridName = "4_by_4",
                )
            }
        }
    }

    private fun assertKeepsBaseGrid(columns: Int, rows: Int, initialize: () -> Unit) {
        initialize()
        val idp = context.appComponent.idp
        val base = appListAndFolderLines()

        context.appComponent.launcherPrefs.putSync(
            LauncherPrefs.GRID_COLUMNS.to(columns),
            LauncherPrefs.GRID_ROWS.to(rows),
        )
        idp.reset()

        assertThat(idp.hasCustomGridSize).isTrue()
        assertThat(idp.numColumns).isEqualTo(columns)
        assertThat(idp.numRows).isEqualTo(rows)
        assertThat(base).isNotEmpty()
        assertThat(appListAndFolderLines()).containsExactlyElementsIn(base).inOrder()
    }

    private fun appListAndFolderLines(): List<String> {
        val profile = context.appComponent.idp.getDeviceProfile(context)
        return dump(context, profile, "GridSizeProfileTest.txt").lines().filter { line ->
            KEPT_PREFIXES.any { line.trim().startsWith(it) }
        }
    }

    private companion object {
        val KEPT_PREFIXES =
            listOf(
                "allApps",
                "numShownAllApps",
                "numFolder",
                "folder",
                "mResponsiveAllApps",
                "mResponsiveFolder",
            )
    }
}
