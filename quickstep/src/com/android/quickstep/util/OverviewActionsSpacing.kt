/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

/**
 * Places the action buttons and the memory info below the tasks, with the same gap above, between
 * and below them. All values are in pixels.
 *
 * @param space the height between the tasks and what is at the bottom of the screen
 * @param bottom the height of what is at the bottom of the screen
 * @param infoHeight the height of the memory info, 0 if it is not shown
 */
class OverviewActionsSpacing(space: Int, bottom: Int, buttonHeight: Int, infoHeight: Int) {
    private val gapCount = if (infoHeight > 0) 3 else 2
    private val gap = ((space - buttonHeight - infoHeight) / gapCount).coerceAtLeast(0)

    /** The distance of the memory info from the bottom of the screen. */
    @JvmField val infoMargin = bottom + gap

    /** The distance of the buttons from the bottom of the screen. */
    @JvmField val buttonMargin = if (infoHeight > 0) infoMargin + infoHeight + gap else infoMargin
}
