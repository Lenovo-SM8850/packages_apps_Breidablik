/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import com.android.launcher3.R

/**
 * The buttons that the user settings put below the tasks in recents.
 *
 * If there are more than [maxCount], for example after a change of the display size, the first ones
 * are kept. [clearAll] and [addDesk] do not need a task, and replace the same buttons of the task
 * list.
 */
class OverviewActionButtons(
    maxCount: Int,
    screenshot: Boolean,
    clearAll: Boolean,
    split: Boolean,
    addDesk: Boolean,
    lens: Boolean,
    select: Boolean,
) {
    private var room = maxCount

    @JvmField val screenshot = takeRoom(screenshot)
    @JvmField val clearAll = takeRoom(clearAll)
    @JvmField val split = takeRoom(split)
    @JvmField val addDesk = takeRoom(addDesk)
    @JvmField val lens = takeRoom(lens)
    @JvmField val select = takeRoom(select)

    /** Whether there is a button to show while the actions of a task are not available. */
    @JvmField val hasTasklessButton = this.clearAll || this.addDesk

    private fun takeRoom(isEnabled: Boolean) = isEnabled && room-- > 0

    companion object {
        // These match the layout and the style of the buttons.
        private const val MARGINS_DP = 12
        private const val CHIP_WIDTH_DP = 60
        private const val TEXT_SIZE_SP = 14f
        private const val TEXT_WEIGHT = 600
        private const val TEXT_BUTTON_MIN_WIDTH_DP = 88
        private const val ICON_AND_PADDING_DP = 24 + 8 + 2 * 16

        private val LABELS =
            intArrayOf(
                R.string.recents_screenshot_title,
                R.string.recents_clear_all_title,
                R.string.action_split,
                R.string.add_desk_button_content_description,
                R.string.action_lens,
                R.string.recents_select_title,
            )

        /** Returns how many buttons fit on this display in any orientation, whichever they are. */
        @JvmStatic
        fun getMaxCount(context: Context, useChips: Boolean): Int {
            // The window of the settings can be smaller than the display.
            val resources = context.applicationContext.resources
            val displayWidth = resources.configuration.smallestScreenWidthDp
            if (useChips) return getMaxCount(displayWidth, LABELS.map { CHIP_WIDTH_DP })

            val metrics = resources.displayMetrics
            val paint =
                Paint().apply {
                    typeface = Typeface.create(Typeface.DEFAULT, TEXT_WEIGHT, false)
                    textSize =
                        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE_SP, metrics)
                }
            val widths =
                LABELS.map {
                    val text = paint.measureText(resources.getString(it)) / metrics.density
                    (text.toInt() + 1 + ICON_AND_PADDING_DP).coerceAtLeast(TEXT_BUTTON_MIN_WIDTH_DP)
                }
            return getMaxCount(displayWidth, widths)
        }

        /** Returns how many of the widest buttons fit, but at least one. */
        fun getMaxCount(displayWidth: Int, buttonWidths: List<Int>): Int {
            var room = displayWidth
            return buttonWidths
                .sortedDescending()
                .takeWhile {
                    room -= it + MARGINS_DP
                    room >= 0
                }
                .size
                .coerceAtLeast(1)
        }
    }
}
