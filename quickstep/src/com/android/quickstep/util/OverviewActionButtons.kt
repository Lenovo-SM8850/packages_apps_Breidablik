/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

/**
 * The buttons that the user settings put below the tasks in recents.
 *
 * [clearAll] and [addDesk] do not need a task, and replace the same buttons of the task list.
 */
class OverviewActionButtons(
    useChips: Boolean,
    isLargeScreen: Boolean,
    @JvmField val screenshot: Boolean,
    @JvmField val clearAll: Boolean,
    @JvmField val split: Boolean,
    lens: Boolean,
    addDesk: Boolean,
    select: Boolean,
) {
    // Phones only have the room for two text buttons.
    private val fitsAll = useChips || isLargeScreen

    @JvmField
    val addDesk = addDesk && (fitsAll || count(screenshot, clearAll, split) < MAX_TEXT_BUTTONS)

    @JvmField
    val lens = lens && (fitsAll || count(screenshot, clearAll, this.addDesk) < MAX_TEXT_BUTTONS)

    @JvmField
    val select =
        select &&
            (fitsAll ||
                count(screenshot, clearAll, split, this.addDesk, this.lens) < MAX_TEXT_BUTTONS)

    /** Whether there is a button to show while the actions of a task are not available. */
    @JvmField val hasTasklessButton = clearAll || this.addDesk

    private fun count(vararg buttons: Boolean) = buttons.count { it }

    private companion object {
        const val MAX_TEXT_BUTTONS = 2
    }
}
