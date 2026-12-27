/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.deviceprofile

import android.util.DisplayMetrics
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.Utilities.calculateTextHeight
import com.android.launcher3.testing.shared.ResourceUtils.pxFromDp
import kotlin.math.max
import kotlin.math.min

/** Columns and rows that can be picked for the home screen and the app drawer. */
data class GridSizeRange(val columns: IntRange, val rows: IntRange) {
    companion object {
        const val CELL_SIDE_PADDING_DP = 8f
        const val LABEL_PADDING_DP = 4f
        private const val MAX_COUNT = 10
        private const val MIN_ICON_DP = 36f
        private const val MIN_ICON_SCALE = 0.8f
        private const val MIN_TOUCH_DP = 48f

        /** The range to offer. The size in use is always part of it. */
        @JvmStatic
        fun get(idp: InvariantDeviceProfile): GridSizeRange {
            val fitting = getFitting(idp)
            return GridSizeRange(
                min(fitting.columns.first, idp.numColumns)..max(
                        fitting.columns.last,
                        idp.numColumns,
                    ),
                min(fitting.rows.first, idp.numRows)..max(fitting.rows.last, idp.numRows),
            )
        }

        /** The size down to which a cell may shrink an icon. */
        fun getLeastIconSize(icon: Int, metrics: DisplayMetrics): Int =
            min(icon, max(pxFromDp(MIN_ICON_DP, metrics), (icon * MIN_ICON_SCALE).toInt()))

        /** Sizes with large enough cells on every display and in every orientation. */
        @JvmStatic
        fun getFitting(idp: InvariantDeviceProfile): GridSizeRange {
            // The default widgets stop being usable below these counts.
            val lowest = if (idp.deviceType == InvariantDeviceProfile.TYPE_PHONE) 3 else 4
            var columns = MAX_COUNT
            var rows = MAX_COUNT
            for (present in idp.supportedProfiles) {
                if (present.deviceProperties.deviceConfiguration.isExternalDisplay) continue
                // The space a chosen size gets, which must not depend on the size in use.
                val profile =
                    present
                        .toBuilder()
                        .setGrid(WorkspaceGrid(idp.baseNumColumns, idp.baseNumRows, true))
                        .build()
                val metrics = profile.metrics
                val icon = profile.customGridIconSizePx
                val least = getLeastIconSize(icon, metrics)
                val isLabelHidden =
                    profile.deviceProperties.deviceConfiguration.isWorkspaceItemsLabelHidden ||
                        profile.isVerticalBarLayout
                val labelHeight =
                    if (isLabelHidden) 0
                    else
                        calculateTextHeight(profile.customGridLabelSizePx.toFloat()) +
                            pxFromDp(LABEL_PADDING_DP, metrics)
                val touch = pxFromDp(MIN_TOUCH_DP, metrics)
                val minWidth = max(touch, least + pxFromDp(CELL_SIDE_PADDING_DP, metrics))
                val minHeight = max(touch, least + labelHeight)
                while (columns > lowest && profile.getGridCellSize(columns, lowest).x < minWidth) {
                    columns--
                }
                while (rows > lowest && profile.getGridCellSize(lowest, rows).y < minHeight) {
                    rows--
                }
            }
            return GridSizeRange(lowest..columns, lowest..rows)
        }
    }
}
