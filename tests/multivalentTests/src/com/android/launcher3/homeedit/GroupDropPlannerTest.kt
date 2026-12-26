/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.homeedit.GroupDropPlanner.Item
import com.android.launcher3.homeedit.GroupDropPlanner.Place
import com.android.launcher3.util.GridOccupancy
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class GroupDropPlannerTest {

    private val page = GridOccupancy(4, 4)

    private fun plan(column: Int, row: Int, vararg items: Item) =
        GroupDropPlanner.plan(items.toList(), column, row, listOf(page), 4, 4)

    @Test
    fun keepsLayout() {
        assertThat(plan(1, 1, Item(1, 0, 0, 1, 1), Item(2, 1, 1, 1, 1)))
            .containsExactly(1, Place(0, 1, 1, 1, 1), 2, Place(0, 2, 2, 1, 1))
    }

    @Test
    fun movesGroupInsidePage() {
        assertThat(plan(3, 0, Item(1, 0, 0, 1, 1), Item(2, 1, 0, 1, 1), Item(3, 0, -1, 1, 1)))
            .containsExactly(
                1,
                Place(0, 2, 1, 1, 1),
                2,
                Place(0, 3, 1, 1, 1),
                3,
                Place(0, 2, 0, 1, 1),
            )
    }

    @Test
    fun takesNearestCellWithoutMovingOthers() {
        page.markCells(1, 0, 1, 1, true)
        assertThat(plan(0, 0, Item(1, 0, 0, 1, 1), Item(2, 1, 0, 1, 1), Item(3, 2, 0, 1, 1)))
            .containsExactly(
                1,
                Place(0, 0, 0, 1, 1),
                2,
                Place(0, 1, 1, 1, 1),
                3,
                Place(0, 2, 0, 1, 1),
            )
    }

    @Test
    fun leavesOutItemWithoutRoom() {
        page.markCells(0, 0, 4, 4, true)
        page.markCells(3, 3, 1, 1, false)
        assertThat(plan(0, 0, Item(1, 0, 0, 1, 1), Item(2, 1, 0, 1, 1)))
            .containsExactly(1, Place(0, 3, 3, 1, 1))
    }

    @Test
    fun leavesOutLargeIconWithoutRoom() {
        page.markCells(0, 0, 4, 4, true)
        page.markCells(3, 3, 1, 1, false)
        assertThat(plan(0, 0, Item(1, 0, 0, 2, 2))).isEmpty()
    }

    @Test
    fun doesNotLieAcrossPanels() {
        val panels = listOf(GridOccupancy(4, 4), GridOccupancy(4, 4))
        assertThat(
                GroupDropPlanner.plan(
                    listOf(Item(1, 0, 0, 1, 1), Item(2, 1, 0, 2, 2)),
                    2,
                    0,
                    panels,
                    4,
                    4,
                )
            )
            .containsExactly(1, Place(0, 2, 0, 1, 1), 2, Place(1, 0, 0, 2, 2))
    }
}
