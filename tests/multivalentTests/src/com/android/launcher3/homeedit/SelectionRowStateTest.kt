/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.WorkspaceSelectionActions
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class SelectionRowStateTest {

    private fun assertEnabled(
        vararg items: ItemInfo,
        freeLayout: Boolean = false,
        move: Boolean,
        folder: Boolean,
        remove: Boolean,
    ) {
        val state =
            SelectionRowState(
                items.size,
                showMove = !freeLayout,
                canCreateFolder = WorkspaceSelectionActions.canGroup(items.toList()),
            )
        assertEquals("move", move, state.canMove)
        assertEquals("folder", folder, state.canCreateFolder)
        assertEquals("remove", remove, state.canRemove)
    }

    @Test fun nothingSelected() = assertEnabled(move = false, folder = false, remove = false)

    @Test
    fun oneApp() = assertEnabled(WorkspaceItemInfo(), move = true, folder = false, remove = true)

    @Test
    fun twoApps() =
        assertEnabled(
            WorkspaceItemInfo(),
            WorkspaceItemInfo(),
            move = true,
            folder = true,
            remove = true,
        )

    @Test
    fun appAndFolder() =
        assertEnabled(WorkspaceItemInfo(), FolderInfo(), move = true, folder = false, remove = true)

    @Test
    fun freeLayoutCannotMove() =
        assertEnabled(
            WorkspaceItemInfo(),
            WorkspaceItemInfo(),
            freeLayout = true,
            move = false,
            folder = true,
            remove = true,
        )
}
