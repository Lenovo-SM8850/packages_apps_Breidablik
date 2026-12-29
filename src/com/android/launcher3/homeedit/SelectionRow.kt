/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.annotation.SuppressLint
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.WorkspaceSelectionActions

/** What can be done with the selected items. */
data class SelectionRowState(
    val count: Int,
    /** False in the free layout, where a page has no cells to move to. */
    val showMove: Boolean,
    val canCreateFolder: Boolean,
) {
    val canMove
        get() = showMove && count > 0

    val canRemove
        get() = count > 0

    companion object {
        fun of(actions: WorkspaceSelectionActions) =
            SelectionRowState(actions.count, actions.showMove, actions.canCreateFolder)
    }
}

/** The buttons for the selected items, whose check boxes show what is selected. */
@SuppressLint("ViewConstructor")
internal class SelectionRow(
    launcher: Launcher,
    vertical: Boolean,
    private val onChoosePage: () -> Unit,
    private val isReady: () -> Boolean,
) : HomeEditBar(launcher, vertical) {

    private val actions = launcher.workspaceSelection

    private val move = button(R.string.move_here, R.drawable.home_edit_move) { actions.moveHere() }
    private val moveToPage =
        button(R.string.move_to_page, R.drawable.home_edit_move_page) { onChoosePage() }
    private val folder =
        button(R.string.create_folder, R.drawable.ic_create_new_folder) { actions.createFolder() }
    private val remove =
        button(R.string.dialog_remove, R.drawable.home_edit_delete) { actions.remove() }
    private val done = button(R.string.home_edit_done, R.drawable.ic_tick) { actions.close() }

    private fun button(label: Int, icon: Int, onClick: () -> Unit) =
        RowButton(label, icon) { if (isReady()) onClick() }

    fun bind() {
        val state = SelectionRowState.of(actions)
        show(
            if (state.showMove) listOf(move, moveToPage, folder, remove, done)
            else listOf(folder, remove, done)
        )
        setEnabled(R.string.move_here, state.canMove)
        setEnabled(R.string.move_to_page, state.canMove)
        setEnabled(R.string.create_folder, state.canCreateFolder)
        setEnabled(R.string.dialog_remove, state.canRemove)
    }

    fun focusFirst() {
        post { buttons.firstOrNull()?.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null) }
    }

    fun focusChoosePage() {
        val button = buttonOf(R.string.move_to_page) ?: return
        if (!isInTouchMode) button.requestFocus()
        button.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
    }
}
