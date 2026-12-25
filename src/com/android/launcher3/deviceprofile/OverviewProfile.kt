/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.launcher3.deviceprofile

import android.content.res.Resources
import com.android.launcher3.Flags
import com.android.launcher3.R

data class OverviewProfile(
    val taskMarginPx: Int,
    val taskIconSizePx: Int,
    val taskIconDrawableSizePx: Int,
    val taskIconDrawableSizeGridPx: Int,
    val actionsHeight: Int,
    val actionsTopMarginPx: Int,
    val pageSpacing: Int,
    val rowSpacing: Int,
    val gridSideMargin: Int,
    val largeStyle: String,
    val showTasksAsGrid: Boolean,
) {

    /** Size of the small grid cards, relative to the size at which two rows fill a large card. */
    val gridTaskScale: Float
        get() = if (largeStyle == "small_grid") 0.75f else 1f

    companion object Factory {
        private val GRID_STYLES = setOf("default", "small_grid")
        private val ROW_STYLES = setOf("row", "stock", "staple", "ios", "oxygen")

        fun resolveLargeStyle(isLargeScreen: Boolean, storedLargeStyle: String): String =
            if (
                isLargeScreen && (storedLargeStyle in GRID_STYLES || storedLargeStyle in ROW_STYLES)
            ) {
                storedLargeStyle
            } else {
                "default"
            }

        fun createOverviewProfile(
            res: Resources,
            isLargeScreen: Boolean,
            storedLargeStyle: String,
        ): OverviewProfile {
            val largeStyle = resolveLargeStyle(isLargeScreen, storedLargeStyle)
            val taskIconSizePx =
                res.getDimensionPixelSize(R.dimen.task_thumbnail_icon_menu_drawable_touch_size)
            val taskMarginPx = res.getDimensionPixelSize(R.dimen.overview_task_margin)
            return OverviewProfile(
                largeStyle = largeStyle,
                showTasksAsGrid = isLargeScreen && largeStyle in GRID_STYLES,
                taskMarginPx = taskMarginPx,
                taskIconSizePx = taskIconSizePx,
                taskIconDrawableSizePx =
                    res.getDimensionPixelSize(R.dimen.task_thumbnail_icon_drawable_size),
                taskIconDrawableSizeGridPx =
                    res.getDimensionPixelSize(R.dimen.task_thumbnail_icon_drawable_size_grid),
                // Don't add margin with floating search bar to minimize risk of overlapping.
                actionsTopMarginPx =
                    if (Flags.floatingSearchBar()) 0
                    else res.getDimensionPixelSize(R.dimen.overview_actions_top_margin),
                pageSpacing = res.getDimensionPixelSize(R.dimen.overview_page_spacing),
                actionsHeight = res.getDimensionPixelSize(R.dimen.overview_actions_height),
                rowSpacing = res.getDimensionPixelSize(R.dimen.overview_grid_row_spacing),
                gridSideMargin = res.getDimensionPixelSize(R.dimen.overview_grid_side_margin),
            )
        }
    }
}
