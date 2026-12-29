/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_ID
import com.android.launcher3.WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_SECOND_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class HomeEditPageTest {

    private fun pages(
        vararg screenIds: Int,
        panels: Int = 1,
        mainIndex: Int = 0,
        locked: Boolean = false,
        selecting: Boolean = false,
        canMove: (Int) -> Boolean = { true },
        canRemove: (Int) -> Boolean = { true },
    ) =
        HomeEditPage.list(
            screenIds.toList(),
            panels,
            mainIndex,
            locked,
            selecting,
            canMove,
            canRemove,
        )

    @Test
    fun firstPageHasOnlyTheHouse() {
        val pages = pages(0, EXTRA_EMPTY_SCREEN_ID)
        assertEquals(2, pages.size)
        assertTrue(pages[0].hasButtons)
        assertTrue(pages[0].isMain)
        assertFalse(pages[0].canRemove)
        assertTrue(pages[1].isPlus)
        assertFalse(pages[1].hasButtons)
        assertFalse(pages[1].canRemove)
    }

    @Test
    fun severalPagesFollowTheOrderOfTheScreens() {
        val pages = pages(0, 7, 4, EXTRA_EMPTY_SCREEN_ID, mainIndex = 2) { it != 1 }
        assertEquals(listOf(1, 2, 3, 4), pages.map { it.number })
        assertEquals(listOf(false, false, true, false), pages.map { it.isMain })
        assertEquals(listOf(false, false, true, false), pages.map { it.canRemove })
        assertEquals(listOf(true, true, true, false), pages.map { it.hasButtons })
    }

    @Test
    fun pairOfPanelsIsOnePage() {
        val asked = ArrayList<Int>()
        val pages =
            pages(
                0,
                1,
                2,
                3,
                EXTRA_EMPTY_SCREEN_ID,
                EXTRA_EMPTY_SCREEN_SECOND_ID,
                panels = 2,
                mainIndex = 2,
            ) {
                asked.add(it)
            }
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), pages.take(2).map { it.screenIds })
        assertEquals(listOf(1, 2, 3), pages.map { it.number })
        assertEquals(listOf(false, true, false), pages.map { it.isMain })
        assertEquals(listOf(false, true, false), pages.map { it.canRemove })
        assertEquals(listOf(false, false, true), pages.map { it.isPlus })
        assertEquals(listOf(2), asked)
    }

    @Test
    fun lockedPagesShowTheNoteInsteadOfButtons() {
        val pages = pages(0, 1, locked = true)
        assertTrue(pages.all { it.isLocked && !it.hasButtons && !it.canRemove })
    }

    @Test
    fun selectingLeavesOnlyThePlus() {
        val pages = pages(0, 1, EXTRA_EMPTY_SCREEN_ID, selecting = true)
        assertTrue(pages.none { it.hasButtons || it.canRemove || it.isLocked })
        assertEquals(listOf(false, false, true), pages.map { it.isPlus })
    }

    @Test
    fun onlyRealPagesCanBeMoved() {
        val pages = pages(0, 7, 4, EXTRA_EMPTY_SCREEN_ID)
        assertEquals(listOf(true, true, true, false), pages.map { it.hasMove })
        assertEquals(listOf(true, true, true, false), pages.map { it.canMove })
        assertEquals(listOf(false, true, true, false), pages.map { it.canMoveBack })
        assertEquals(listOf(true, true, false, false), pages.map { it.canMoveForward })
    }

    @Test
    fun onlyPageHasNoOtherPlace() {
        assertTrue(pages(0, EXTRA_EMPTY_SCREEN_ID).none { it.hasMove || it.canMove })
        val pair = pages(0, 1, EXTRA_EMPTY_SCREEN_ID, EXTRA_EMPTY_SCREEN_SECOND_ID, panels = 2)
        assertTrue(pair.none { it.hasMove || it.canMove })
    }

    @Test
    fun lockedAndSelectingPagesHaveNoMove() {
        assertTrue(pages(0, 1, locked = true).none { it.hasMove || it.canMove })
        assertTrue(pages(0, 1, selecting = true).none { it.hasMove || it.canMove })
    }

    @Test
    fun waitingPagesKeepTheMoveButton() {
        val pages = pages(0, 1, 2, canMove = { false })
        assertTrue(pages.all { it.hasMove })
        assertTrue(pages.none { it.canMove || it.canMoveBack || it.canMoveForward })
    }

    @Test
    fun pairIsMovedAsOnePage() {
        val asked = ArrayList<Int>()
        val pages = pages(0, 1, 2, 3, panels = 2, canMove = { asked.add(it) })
        assertEquals(listOf(0, 2), asked)
        assertEquals(listOf(false, true), pages.map { it.canMoveBack })
        assertEquals(listOf(true, false), pages.map { it.canMoveForward })
    }
}
