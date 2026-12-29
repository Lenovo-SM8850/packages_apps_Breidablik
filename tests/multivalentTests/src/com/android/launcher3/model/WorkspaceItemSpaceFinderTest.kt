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
package com.android.launcher3.model

import android.graphics.Point
import android.graphics.Rect
import android.util.Size
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.DeviceProfile
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.HOME_PAGES
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.WorkspaceLayoutManager.FIRST_SCREEN_ID
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemCoordinates
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.ModelTestExtensions.bgDataModel
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

/** Tests for [WorkspaceItemSpaceFinder] */
@SmallTest
@RunWith(AndroidJUnit4::class)
class WorkspaceItemSpaceFinderTest : AbstractWorkspaceModelTest() {

    @Before
    override fun setup() {
        super.setup()
    }

    private fun findSpace(
        spanX: Int,
        spanY: Int,
        excludedScreens: IntSet = IntSet.wrap(FIRST_SCREEN_ID),
        startingFrom: WorkspaceItemCoordinates = WorkspaceItemCoordinates(FIRST_SCREEN_ID, 0, 0),
    ): WorkspaceItemCoordinates =
        WorkspaceItemSpaceFinder(
                mTargetContext,
                mTargetContext.bgDataModel,
                mAppState.invariantDeviceProfile,
                model,
            )
            .findSpaceForItem(mAddedWorkspaceItems, spanX, spanY, excludedScreens, startingFrom)

    private fun assertRegionVacant(newItemSpace: WorkspaceItemCoordinates, spanX: Int, spanY: Int) {
        assertThat(
                mScreenOccupancy[newItemSpace.screenId].isRegionVacant(
                    newItemSpace.cellX,
                    newItemSpace.cellY,
                    spanX,
                    spanY,
                )
            )
            .isTrue()
    }

    @Test
    fun justEnoughSpaceOnFirstScreen_whenFindSpaceForItem_thenReturnFirstScreenId() {
        setupWorkspacesWithSpaces(
            // 3x2 space on screen 0, but it should be skipped
            screen0 = listOf(Rect(2, 0, 5, 2)),
            screen1 = listOf(Rect(2, 2, 3, 3)), // 1x1 space
            //  2 spaces of sizes 3x2 and 2x3
            screen2 = listOf(Rect(2, 0, 5, 2), Rect(0, 2, 2, 5)),
        )

        val spaceFound = findSpace(1, 1)

        assertThat(spaceFound.screenId).isEqualTo(1)
        assertThat(mExistingScreens.contains(spaceFound.screenId)).isTrue()
        assertRegionVacant(spaceFound, 1, 1)
    }

    @Test
    fun workspaceItemsAddedButNotYetCommittedToDbShouldBeTakenIntoAccountInFindSpaceForItem() {
        setupWorkspacesWithSpaces(
            // 3x2 space on screen 0, but it should be skipped
            screen0 = listOf(Rect(2, 0, 5, 2)),
            screen1 = listOf(Rect(2, 2, 4, 4)), // 2x2 space
        )
        val itemInfo = ItemInfo()
        itemInfo.cellX = 2
        itemInfo.cellY = 2
        itemInfo.screenId = 1
        itemInfo.container = CONTAINER_DESKTOP
        mAddedWorkspaceItems.add(itemInfo)

        val itemInfo2 = ItemInfo()
        itemInfo2.cellX = 3
        itemInfo2.cellY = 2
        itemInfo2.screenId = 1
        itemInfo2.container = CONTAINER_DESKTOP
        mAddedWorkspaceItems.add(itemInfo2)

        val spaceFound = findSpace(1, 1)

        assertThat(spaceFound.screenId).isEqualTo(1)
        assertThat(mExistingScreens.contains(spaceFound.screenId)).isTrue()
        assertThat(spaceFound.cellX).isEqualTo(2)
        assertThat(spaceFound.cellY).isEqualTo(3)
        assertRegionVacant(spaceFound, 1, 1)

        mAddedWorkspaceItems.clear()
    }

    @Test
    fun notEnoughSpaceOnFirstScreen_whenFindSpaceForItem_thenReturnSecondScreenId() {
        setupWorkspacesWithSpaces(
            // 3x2 space on screen 0, but it should be skipped
            screen0 = listOf(Rect(2, 0, 5, 2)),
            screen1 = listOf(Rect(2, 2, 3, 3)), // 1x1 space
            //  2 spaces of sizes 3x2 and 2x3
            screen2 = listOf(Rect(2, 0, 5, 2), Rect(0, 2, 2, 5)),
        )

        // Find a larger space
        val spaceFound = findSpace(2, 3)

        assertThat(spaceFound.screenId).isEqualTo(2)
        assertThat(mExistingScreens.contains(spaceFound.screenId)).isTrue()
        assertRegionVacant(spaceFound, 2, 3)
    }

    @Test
    fun notEnoughSpaceOnExistingScreens_returnNewScreenId() {
        setupWorkspacesWithSpaces(
            // 3x2 space on screen 0, but it should be skipped
            screen0 = listOf(Rect(2, 0, 5, 2)),
            //  2 spaces of sizes 3x2 and 2x3
            screen1 = listOf(Rect(2, 0, 5, 2), Rect(0, 2, 2, 5)),
            //  2 spaces of sizes 1x2 and 2x2
            screen2 = listOf(Rect(1, 0, 2, 2), Rect(3, 2, 5, 4)),
        )

        val spaceFound = findSpace(3, 3)

        assertThat(spaceFound.screenId).isEqualTo(3)
        assertThat(mExistingScreens.contains(spaceFound.screenId)).isFalse()
    }

    @Test
    fun firstScreenIsEmptyButSecondIsNotEmpty_returnSecondScreenId() {
        setupWorkspacesWithSpaces(
            // 3x2 space on screen 0, but it should be skipped
            screen0 = listOf(Rect(2, 0, 5, 2)),
            // empty screens are skipped
            screen2 = listOf(Rect(2, 0, 5, 2)), // 3x2 space
        )

        val spaceFound = findSpace(2, 1)

        assertThat(spaceFound.screenId).isEqualTo(2)
        assertThat(mExistingScreens.contains(spaceFound.screenId)).isTrue()
        assertRegionVacant(spaceFound, 2, 1)
    }

    @Test
    fun twoEmptyMiddleScreens_returnThirdScreen() {
        setupWorkspacesWithSpaces(
            // 3x2 space on screen 0, but it should be skipped
            screen0 = listOf(Rect(2, 0, 5, 2)),
            // empty screens are skipped
            screen3 = listOf(Rect(1, 1, 4, 4)), // 3x3 space
        )

        val spaceFound = findSpace(2, 3)

        assertThat(spaceFound.screenId).isEqualTo(3)
        assertThat(mExistingScreens.contains(spaceFound.screenId)).isTrue()
        assertRegionVacant(spaceFound, 2, 3)
    }

    @Test
    fun allExistingPagesAreFull_returnNewScreenId() {
        setupWorkspacesWithSpaces(
            // 3x2 space on screen 0, but it should be skipped
            screen0 = listOf(Rect(2, 0, 5, 2)),
            screen1 = fullScreenSpaces,
            screen2 = fullScreenSpaces,
        )

        val spaceFound = findSpace(2, 3)

        assertThat(spaceFound.screenId).isEqualTo(3)
        assertThat(mExistingScreens.contains(spaceFound.screenId)).isFalse()
    }

    @Test
    fun firstTwoPagesAreFull_and_ThirdPageIsEmpty_returnThirdPage() {
        setupWorkspacesWithSpaces(
            // 3x2 space on screen 0, but it should be skipped
            screen0 = listOf(Rect(2, 0, 5, 2)),
            screen1 = fullScreenSpaces, // full screens are skipped
            screen2 = fullScreenSpaces, // full screens are skipped
            screen3 = emptyScreenSpaces,
        )

        val spaceFound = findSpace(3, 1)

        assertThat(spaceFound.screenId).isEqualTo(3)
        assertThat(mExistingScreens.contains(spaceFound.screenId)).isTrue()
        assertRegionVacant(spaceFound, 3, 1)
    }

    @Test
    fun keptEmptyPage_isUsedBeforeANewOne() {
        setupWorkspacesWithSpaces(screen0 = listOf(Rect(2, 0, 5, 2)), screen1 = fullScreenSpaces)
        HomePages(mTargetContext).keep(IntSet.wrap(3))

        val spaceFound = findSpace(2, 3)

        assertThat(spaceFound).isEqualTo(WorkspaceItemCoordinates(3, 0, 0))
    }

    @Test
    fun newPage_isAfterKeptPages() {
        setupWorkspacesWithSpaces(screen0 = listOf(Rect(2, 0, 5, 2)), screen1 = fullScreenSpaces)
        HomePages(mTargetContext).keep(IntSet.wrap(4))

        val spaceFound = findSpace(2, 3, excludedScreens = IntSet.wrap(FIRST_SCREEN_ID, 4))

        assertThat(spaceFound.screenId).isEqualTo(5)
    }

    @Test
    fun testFindSpaceStartingFromWhenCoordsAreOutOfBounds() {
        // Case: Starting from cellX is above bounds.
        testFindSpaceStartingFrom(
            screen0 = listOf(emptySpaceAt(1, 1)),
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(1, Int.MAX_VALUE, 1),
            expected = WorkspaceItemCoordinates(0, 1, 1),
        )

        // Case: Starting from cellX is below bounds.
        testFindSpaceStartingFrom(
            screen0 = listOf(emptySpaceAt(1, 1)),
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(1, Int.MIN_VALUE, 1),
            expected = WorkspaceItemCoordinates(0, 1, 1),
        )

        // Case: Starting from cellY is above bounds.
        testFindSpaceStartingFrom(
            screen0 = listOf(emptySpaceAt(1, 1)),
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(1, 1, Int.MAX_VALUE),
            expected = WorkspaceItemCoordinates(0, 1, 1),
        )

        // Case: Starting from cellY is below bounds.
        testFindSpaceStartingFrom(
            screen0 = listOf(emptySpaceAt(1, 1)),
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(1, 1, Int.MIN_VALUE),
            expected = WorkspaceItemCoordinates(0, 1, 1),
        )

        // Case: Starting from screen is above bounds.
        testFindSpaceStartingFrom(
            screen0 = listOf(emptySpaceAt(1, 1)),
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(Int.MAX_VALUE, 1, 1),
            expected = WorkspaceItemCoordinates(0, 1, 1),
        )

        // Case: Starting from screen is below bounds.
        testFindSpaceStartingFrom(
            screen0 = listOf(emptySpaceAt(1, 1)),
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(Int.MIN_VALUE, 1, 1),
            expected = WorkspaceItemCoordinates(0, 1, 1),
        )
    }

    @Test
    fun testFindSpaceStartingFromWhenSpaceIsAvailable() {
        // Case: Starting from coords are after empty space.
        testFindSpaceStartingFrom(
            screen0 = emptyScreenSpaces,
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(1, 2, 2),
            expected = WorkspaceItemCoordinates(2, 0, 0),
        )

        // Case: Starting from coords are before empty space.
        testFindSpaceStartingFrom(
            screen0 = emptyScreenSpaces,
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(1, 0, 0),
            expected = WorkspaceItemCoordinates(1, 1, 1),
        )

        // Case: Starting from coords are equal to empty space.
        testFindSpaceStartingFrom(
            screen0 = emptyScreenSpaces,
            screen1 = listOf(emptySpaceAt(1, 1)),
            startingFrom = WorkspaceItemCoordinates(1, 1, 1),
            expected = WorkspaceItemCoordinates(1, 1, 1),
        )
    }

    @Test
    fun testFindSpaceStartingFromWhenSpaceIsUnavailable() {
        // Case: Starting from screen is full.
        testFindSpaceStartingFrom(
            screen0 = emptyScreenSpaces,
            screen1 = fullScreenSpaces,
            startingFrom = WorkspaceItemCoordinates(1, 0, 0),
            expected = WorkspaceItemCoordinates(2, 0, 0),
        )
    }

    private fun testFindSpaceStartingFrom(
        screen0: List<Rect>,
        screen1: List<Rect>,
        startingFrom: WorkspaceItemCoordinates,
        expected: WorkspaceItemCoordinates,
    ) {
        setup()
        setupWorkspacesWithSpaces(screen0 = screen0, screen1 = screen1)

        assertThat(
                findSpace(
                    spanX = 1,
                    spanY = 1,
                    excludedScreens = IntSet(),
                    startingFrom = startingFrom,
                )
            )
            .isEqualTo(expected)

        if (expected.screenId <= 1) {
            assertTrue(mExistingScreens.contains(expected.screenId))
            assertRegionVacant(expected, spanX = 1, spanY = 1)
        } else {
            assertFalse(mExistingScreens.contains(expected.screenId))
        }
    }

    @Test
    fun noStart_beginsAtTheFirstPageShown() {
        assumeOnePanel()
        setupWorkspacesWithSpaces(screen0 = oneCell, screen1 = oneCell, screen2 = oneCell)
        assertThat(finder().firstScreenId).isEqualTo(FIRST_SCREEN_ID)
        storeOrder(2, 1, 0)

        assertThat(finder().firstScreenId).isEqualTo(2)
        assertThat(findWithoutStart(IntSet()).screenId).isEqualTo(2)
        assertThat(findWithoutStart(IntSet.wrap(2)).screenId).isEqualTo(1)
    }

    @Test
    fun noStart_goesOnInTheOrderShown() {
        setupWorkspacesWithSpaces(screen0 = oneCell, screen2 = fullScreenSpaces, screen3 = oneCell)
        storeOrder(2, 3, 0)

        assertThat(findWithoutStart(IntSet()).screenId).isEqualTo(3)
        assertThat(findWithoutStart(IntSet.wrap(3)).screenId).isEqualTo(FIRST_SCREEN_ID)
    }

    @Test
    fun explicitStart_goesOnFromItsPlace() {
        assumeOnePanel()
        setupWorkspacesWithSpaces(screen0 = oneCell, screen1 = fullScreenSpaces, screen2 = oneCell)
        storeOrder(2, 1, 0)

        val spaceFound = findSpace(1, 1, IntSet(), startingFrom = WorkspaceItemCoordinates(1, 0, 0))

        assertThat(spaceFound.screenId).isEqualTo(FIRST_SCREEN_ID)
    }

    @Test
    fun twoNewPagesInOneBatch_getTwoIds() {
        assumeOnePanel()
        setupWorkspacesWithSpaces(screen0 = oneCell)
        val finder = finder()
        fun addPage(): Int {
            val spaceFound =
                finder.findSpaceForItem(
                    mAddedWorkspaceItems,
                    mIdp.numColumns,
                    mIdp.numRows,
                    IntSet.wrap(FIRST_SCREEN_ID),
                )
            mAddedWorkspaceItems.add(
                ItemInfo().apply {
                    container = CONTAINER_DESKTOP
                    screenId = spaceFound.screenId
                    spanX = mIdp.numColumns
                    spanY = mIdp.numRows
                }
            )
            return spaceFound.screenId
        }

        assertThat(listOf(addPage(), addPage())).containsExactly(1, 2).inOrder()
    }

    @Test
    fun newPage_isAfterTheReservedIds() {
        assumeOnePanel()
        setupWorkspacesWithSpaces(screen0 = oneCell)
        storeOrder(8, 0)

        assertThat(findWithoutStart(IntSet.wrap(FIRST_SCREEN_ID)).screenId).isEqualTo(9)
    }

    @Test
    fun newScreenId_startsANewPairAtAnEvenId() {
        assertThat(WorkspaceItemSpaceFinder.newScreenId(3, 8, true)).isEqualTo(10)
        assertThat(WorkspaceItemSpaceFinder.newScreenId(3, 8, false)).isEqualTo(9)
        // The empty half of a page that is there.
        assertThat(WorkspaceItemSpaceFinder.newScreenId(8, 8, true)).isEqualTo(9)
        assertThrows(ArithmeticException::class.java) {
            WorkspaceItemSpaceFinder.newScreenId(Int.MAX_VALUE, -1, false)
        }
    }

    @Test
    fun newPageOfAFoldedDevice_startsANewPair() {
        storeOrder(8, 0)
        val properties = mIdp.supportedProfiles.first().deviceProperties
        val idp = mock<InvariantDeviceProfile>()
        val finder =
            WorkspaceItemSpaceFinder(mTargetContext, mTargetContext.bgDataModel, idp, model)
        // A mock has no list of profiles.
        assertThat(finder.newScreenIdAfter(3)).isEqualTo(9)

        idp.supportedProfiles =
            listOf(false, true).map { twoPanels ->
                mock<DeviceProfile> {
                    on { deviceProperties } doReturn properties.copy(isTwoPanels = twoPanels)
                }
            }

        assertThat(finder.newScreenIdAfter(3)).isEqualTo(10)
    }

    private val oneCell
        get() = listOf(emptySpaceAt(2, 2))

    private fun finder() =
        WorkspaceItemSpaceFinder(
            mTargetContext,
            mTargetContext.bgDataModel,
            mAppState.invariantDeviceProfile,
            model,
        )

    private fun findWithoutStart(excludedScreens: IntSet) =
        finder().findSpaceForItem(mAddedWorkspaceItems, 1, 1, excludedScreens)

    private fun storeOrder(vararg ids: Int) {
        val db = model.modelDbController.openStoreName
        LauncherPrefs.get(mTargetContext)
            .putSync(HOME_PAGES.to("""{"$db":{"order":${ids.toList()}}}"""))
    }

    private fun assumeOnePanel() =
        assumeFalse(WorkspaceItemSpaceFinder.isTwoPanels(mTargetContext, mIdp))

    private fun emptySpaceAt(cellX: Int, cellY: Int) = emptySpaceAt(Point(cellX, cellY))

    private fun emptySpaceAt(cell: Point, span: Size = Size(1, 1)) =
        Rect(cell.x, cell.y, cell.x + span.width, cell.y + span.height)
}
