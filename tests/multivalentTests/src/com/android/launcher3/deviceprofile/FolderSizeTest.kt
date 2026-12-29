/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.deviceprofile

import android.graphics.Point
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.AbstractDeviceProfileTest
import com.android.launcher3.DeviceProfile
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.folder.FolderGridOrganizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class FolderSizeTest : AbstractDeviceProfileTest() {

    @Test
    fun defaultEqualsProfile() {
        initializeTablet()

        for (profile in idp().supportedProfiles) {
            val grid = profile.defaultFolderGrid
            assertThat(profile.folderProfile.numColumns).isEqualTo(grid.x)
            assertThat(profile.folderProfile.numRows).isEqualTo(grid.y)
            assertThat(pagesOfSixteen(profile)).isEqualTo(2)
        }
    }

    @Test
    fun fittingSize_isUsedWithTheSameCells() {
        initializeTablet()
        val before = idp().supportedProfiles.map { it.folderProfile }

        initializeTablet()
        choose(FolderSize.SIZE_4X4)

        assertThat(idp().offeredFolderSizes).contains(FolderSize.SIZE_4X4)
        idp().supportedProfiles.forEachIndexed { index, profile ->
            val folder = profile.folderProfile
            assertThat(folder.numColumns).isEqualTo(4)
            assertThat(folder.numRows).isEqualTo(4)
            assertThat(folder.cellWidthPx).isEqualTo(before[index].cellWidthPx)
            assertThat(folder.cellHeightPx).isEqualTo(before[index].cellHeightPx)
            assertThat(pagesOfSixteen(profile)).isEqualTo(1)
        }
    }

    @Test
    fun tooWideSize_usesTheLargestThatFitsAndStaysChosen() {
        initializeVarsForPhone(deviceSpecs["phone"]!!, gridName = "5_by_5")
        choose(FolderSize.SIZE_5X4)

        val portrait = idp().supportedProfiles.first { !it.deviceProperties.isLandscape }

        assertThat(portrait.fittingFolderSizes).doesNotContain(FolderSize.SIZE_5X4)
        assertThat(portrait.folderProfile.numColumns).isEqualTo(4)
        assertThat(idp().offeredFolderSizes).contains(FolderSize.SIZE_5X4)
        assertThat(context.appComponent.launcherPrefs.get(LauncherPrefs.FOLDER_SIZE))
            .isEqualTo(FolderSize.SIZE_5X4.value)
    }

    @Test
    fun sizeTooHighForLandscape_fallsBack() {
        val folder = folderProfile()
        // Four rows take 536 px.
        val portrait = fitting(folder, maxWidth = 600, maxHeight = 900)
        val landscape = fitting(folder, maxWidth = 900, maxHeight = 500)

        assertThat(portrait).contains(FolderSize.SIZE_4X4)
        assertThat(landscape).doesNotContain(FolderSize.SIZE_4X4)
        assertThat(FolderSize.largestFitting(FolderSize.SIZE_4X4, landscape))
            .isEqualTo(FolderSize.SIZE_4X3)
    }

    @Test
    fun smallCells_fitNothing() {
        assertThat(folderProfile().fits(FolderSize.SIZE_3X3, 9000, 9000, 101)).isFalse()
        assertThat(FolderSize.largestFitting(FolderSize.SIZE_4X4, emptyList())).isNull()
    }

    private fun fitting(folder: FolderProfile, maxWidth: Int, maxHeight: Int) =
        FolderSize.entries.filter { folder.fits(it, maxWidth, maxHeight, 48) }

    private fun folderProfile() =
        FolderProfile(
            labelTextSizePx = 16,
            childIconSizePx = 60,
            childTextSizePx = 14,
            maxChildTextLineCount = 1,
            childDrawablePaddingPx = 8,
            cellLayoutBorderSpacePx = Point(16, 16),
            contentPaddingLeftRight = 16,
            contentPaddingTop = 24,
            footerHeightPx = 64,
            cellWidthPx = 100,
            cellHeightPx = 100,
            labelTextScale = 1f,
            numRows = 3,
            numColumns = 3,
            folderIconSizePx = 60,
            folderIconOffsetYPx = 0,
        )

    private fun pagesOfSixteen(profile: DeviceProfile): Int {
        val perPage = FolderGridOrganizer.createFolderGridOrganizer(profile).maxItemsPerPage
        return (16 + perPage - 1) / perPage
    }

    private fun choose(size: FolderSize) {
        context.appComponent.launcherPrefs.putSync(LauncherPrefs.FOLDER_SIZE.to(size.value))
    }

    private fun initializeTablet() {
        initializeVarsForTablet(deviceSpec = deviceSpecs["tablet"]!!, gridName = "tablet_normal")
    }

    private fun idp() = context.appComponent.idp
}
