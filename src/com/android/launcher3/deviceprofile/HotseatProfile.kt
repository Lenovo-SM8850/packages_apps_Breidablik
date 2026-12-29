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

import android.graphics.Rect
import com.android.launcher3.DeviceProfile
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.Utilities.getIconVisibleSizePx
import com.android.launcher3.deviceprofile.HotseatProfileInitialValues.Factory.calculateHotseatBarSizePx
import com.android.launcher3.folder.ClippedFolderIconLayoutRule.ICON_OVERLAP_FACTOR
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class HotseatBorderAndSpace(var widthPx: Int, var columnSpan: Int, var borderSpace: Int)

data class HotseatWithBorderAndSpace(
    var widthPx: Int,
    var numShownIcons: Int,
    var columnSpan: Int,
    var qsbWidth: Int,
    var borderSpace: Int,
)

data class HotseatProfile(
    val areNavButtonsInline: Boolean,
    val navButtonsLayoutWidthPx: Int,
    val inlineNavButtonsEndSpacingPx: Int,
    val barEndOffset: Int,
    val springLoadedBarTopMarginPx: Int,
    val barEdgePaddingPx: Int,
    val barWorkspaceSpacePx: Int,
    val qsbHeight: Int,
    val qsbShadowHeight: Int,
    val qsbVisualHeight: Int,
    val minIconSpacePx: Int,
    val minQsbWidthPx: Int,
    val maxIconSpacePx: Int,
    val barBottomSpacePx: Int,
    val qsbSpace: Int,
    val cellHeightPx: Int,
    val barSizePx: Int,
    val widthPx: Int, // not used in vertical bar layout
    val numShownIcons: Int,
    val columnSpan: Int,
    val qsbWidth: Int, // only used when isQsbInline
    val borderSpace: Int,
    val isQsbInline: Boolean,
    /** [borderSpace] the icons would have without the all apps button. */
    val iconsBorderSpace: Int,
    /** Whether a slot before the first icon holds the all apps button. */
    val hasAllAppsButton: Boolean,
) {

    /** For grids that are not scalable, where leaving the button out changes nothing else. */
    fun withoutAllAppsButton(): HotseatProfile = copy(hasAllAppsButton = false)

    /**
     * The icons, their spacing and the search bar width that [count] chosen dock icons would get.
     * This profile stays as it is.
     */
    fun withChosenIcons(
        inv: InvariantDeviceProfile,
        deviceProfile: DeviceProfile,
        isScalableGrid: Boolean,
        count: Int,
    ): HotseatProfile {
        val icons =
            Factory.recalculateHotseatWidthAndBorderSpace(
                inv = inv,
                hotseatProfileInitialValues = initialValues(),
                workspaceProfile = deviceProfile.workspaceProfile,
                deviceProperties = deviceProfile.deviceProperties,
                panelCount = deviceProfile.panelCount,
                isScalableGrid = isScalableGrid,
                isVerticalBarLayout = deviceProfile.isVerticalBarLayout,
                numShownHotseatIconsParam = count,
                // A chosen count is also the size of the dock in the database.
                numDatabaseHotseatIcons = count,
            )
        return copy(
            widthPx = icons.widthPx,
            numShownIcons = icons.numShownIcons,
            columnSpan = icons.columnSpan,
            qsbWidth = icons.qsbWidth,
            borderSpace = icons.borderSpace,
            iconsBorderSpace = icons.borderSpace,
            hasAllAppsButton = false,
        )
    }

    private fun initialValues() =
        HotseatProfileInitialValues(
            areNavButtonsInline = areNavButtonsInline,
            navButtonsLayoutWidthPx = navButtonsLayoutWidthPx,
            inlineNavButtonsEndSpacingPx = inlineNavButtonsEndSpacingPx,
            barEndOffset = barEndOffset,
            springLoadedBarTopMarginPx = springLoadedBarTopMarginPx,
            barEdgePaddingPx = barEdgePaddingPx,
            barWorkspaceSpacePx = barWorkspaceSpacePx,
            qsbHeight = qsbHeight,
            qsbShadowHeight = qsbShadowHeight,
            qsbVisualHeight = qsbVisualHeight,
            minIconSpacePx = minIconSpacePx,
            minQsbWidthPx = minQsbWidthPx,
            maxIconSpacePx = maxIconSpacePx,
            barBottomSpacePx = barBottomSpacePx,
            qsbSpace = qsbSpace,
            barSizePx = barSizePx,
            isQsbInline = isQsbInline,
        )

    fun recalculateHotseatWidthAndBorderSpace(
        inv: InvariantDeviceProfile,
        deviceProfile: DeviceProfile,
        numShownHotseatIconsParam: Int,
    ): HotseatProfile {

        val hotseatWithBorderAndSpace =
            Factory.recalculateHotseatWidthAndBorderSpace(
                inv = inv,
                hotseatProfileInitialValues = initialValues(),
                workspaceProfile = deviceProfile.workspaceProfile,
                deviceProperties = deviceProfile.deviceProperties,
                panelCount = deviceProfile.panelCount,
                isScalableGrid = false,
                isVerticalBarLayout = deviceProfile.isVerticalBarLayout,
                numShownHotseatIconsParam = numShownHotseatIconsParam,
            )

        return copy(
            widthPx = hotseatWithBorderAndSpace.widthPx,
            numShownIcons = hotseatWithBorderAndSpace.numShownIcons,
            columnSpan = hotseatWithBorderAndSpace.columnSpan,
            qsbWidth = hotseatWithBorderAndSpace.qsbWidth,
            borderSpace = hotseatWithBorderAndSpace.borderSpace,
            iconsBorderSpace = hotseatWithBorderAndSpace.borderSpace,
        )
    }

    companion object Factory {

        /**
         * QSB width is always calculated because when in 3 button nav the width doesn't follow the
         * width of the hotseat.
         */
        private fun calculateQsbWidth(
            borderAndSpace: HotseatBorderAndSpace,
            workspaceProfile: WorkspaceProfile,
            inv: InvariantDeviceProfile,
            panelCount: Int,
            numShownHotseatIcons: Int,
            isQsbInline: Boolean,
        ): Int {
            val iconExtraSpacePx: Int =
                workspaceProfile.iconSizePx - getIconVisibleSizePx(workspaceProfile.iconSizePx)
            return if (isQsbInline) {
                (workspaceProfile.getIconToIconWidthForColumns(panelCount * inv.numColumns) -
                    workspaceProfile.iconSizePx * numShownHotseatIcons -
                    borderAndSpace.borderSpace * numShownHotseatIcons -
                    iconExtraSpacePx)
            } else {
                (workspaceProfile.getIconToIconWidthForColumns(borderAndSpace.columnSpan) -
                    iconExtraSpacePx)
            }
        }

        fun recalculateHotseatWidthAndBorderSpace(
            inv: InvariantDeviceProfile,
            hotseatProfileInitialValues: HotseatProfileInitialValues,
            workspaceProfile: WorkspaceProfile,
            deviceProperties: DeviceProperties,
            panelCount: Int,
            isScalableGrid: Boolean,
            isVerticalBarLayout: Boolean,
            numShownHotseatIconsParam: Int,
            numDatabaseHotseatIcons: Int = inv.numDatabaseHotseatIcons,
        ): HotseatWithBorderAndSpace {
            if (!isScalableGrid)
                return HotseatWithBorderAndSpace(
                    widthPx = 0,
                    numShownIcons = numShownHotseatIconsParam,
                    columnSpan = inv.numColumns,
                    qsbWidth = 0,
                    borderSpace = 0,
                )

            var numShownHotseatIcons = numShownHotseatIconsParam
            var borderAndSpace =
                updateHotseatWidthAndBorderSpace(
                    inv.numColumns,
                    workspaceProfile = workspaceProfile,
                    numShownHotseatIcons = numShownHotseatIcons,
                    maxIconSpacePx = hotseatProfileInitialValues.maxIconSpacePx,
                )
            val numWorkspaceColumns: Int = panelCount * inv.numColumns
            if (deviceProperties.isTwoPanels) {
                borderAndSpace =
                    updateHotseatWidthAndBorderSpace(
                        numDatabaseHotseatIcons,
                        workspaceProfile = workspaceProfile,
                        numShownHotseatIcons = numShownHotseatIcons,
                        maxIconSpacePx = hotseatProfileInitialValues.maxIconSpacePx,
                    )
                // If hotseat doesn't fit with current width, increase column span to fit by
                // multiple
                // of 2.
                while (
                    borderAndSpace.borderSpace < hotseatProfileInitialValues.minIconSpacePx &&
                        borderAndSpace.columnSpan < numWorkspaceColumns
                ) {
                    borderAndSpace =
                        updateHotseatWidthAndBorderSpace(
                            borderAndSpace.columnSpan + 2,
                            workspaceProfile = workspaceProfile,
                            numShownHotseatIcons = numShownHotseatIcons,
                            maxIconSpacePx = hotseatProfileInitialValues.maxIconSpacePx,
                        )
                }
            }
            if (hotseatProfileInitialValues.isQsbInline) {
                // If QSB is inline, reduce column span until it fits.
                val maxHotseatWidthAllowedPx: Int =
                    workspaceProfile.getIconToIconWidthForColumns(numWorkspaceColumns)
                var minHotseatWidthRequiredPx: Int =
                    hotseatProfileInitialValues.minQsbWidthPx +
                        borderAndSpace.borderSpace +
                        borderAndSpace.widthPx
                while (
                    minHotseatWidthRequiredPx > maxHotseatWidthAllowedPx &&
                        borderAndSpace.columnSpan > 1
                ) {
                    borderAndSpace =
                        updateHotseatWidthAndBorderSpace(
                            borderAndSpace.columnSpan - 1,
                            workspaceProfile = workspaceProfile,
                            numShownHotseatIcons = numShownHotseatIcons,
                            maxIconSpacePx = hotseatProfileInitialValues.maxIconSpacePx,
                        )
                    minHotseatWidthRequiredPx =
                        (hotseatProfileInitialValues.minQsbWidthPx +
                            borderAndSpace.borderSpace +
                            borderAndSpace.widthPx)
                }
            }
            var hotseatQsbWidth =
                calculateQsbWidth(
                    borderAndSpace = borderAndSpace,
                    workspaceProfile = workspaceProfile,
                    inv = inv,
                    panelCount = panelCount,
                    numShownHotseatIcons = numShownHotseatIcons,
                    isQsbInline = hotseatProfileInitialValues.isQsbInline,
                )

            // Spaces should be correct when the nav buttons are not inline
            if (!hotseatProfileInitialValues.areNavButtonsInline) {
                return HotseatWithBorderAndSpace(
                    widthPx = borderAndSpace.widthPx,
                    numShownIcons = numShownHotseatIcons,
                    columnSpan = borderAndSpace.columnSpan,
                    qsbWidth = hotseatQsbWidth,
                    borderSpace = borderAndSpace.borderSpace,
                )
            }

            // The side space with inline buttons should be what is defined in
            // InvariantDeviceProfile
            val sideSpacePx: Int = hotseatProfileInitialValues.inlineNavButtonsEndSpacingPx
            val maxHotseatWidthPx: Int =
                (deviceProperties.availableWidthPx -
                    sideSpacePx -
                    hotseatProfileInitialValues.barEndOffset)
            var maxHotseatIconsWidthPx: Int =
                maxHotseatWidthPx -
                    (if (hotseatProfileInitialValues.isQsbInline) hotseatQsbWidth else 0)
            borderAndSpace.borderSpace =
                calculateHotseatBorderSpace(
                    maxHotseatIconsWidthPx,
                    (if (hotseatProfileInitialValues.isQsbInline) 1
                    else 0) + /* border between nav buttons and first icon */ 1,
                    numShownHotseatIcons = numShownHotseatIcons,
                    workspaceProfile = workspaceProfile,
                    maxIconSpacePx = hotseatProfileInitialValues.maxIconSpacePx,
                )

            if (borderAndSpace.borderSpace >= hotseatProfileInitialValues.minIconSpacePx) {
                return HotseatWithBorderAndSpace(
                    widthPx = borderAndSpace.widthPx,
                    numShownIcons = numShownHotseatIcons,
                    columnSpan = borderAndSpace.columnSpan,
                    qsbWidth = hotseatQsbWidth,
                    borderSpace = borderAndSpace.borderSpace,
                )
            }

            // Border space can't be less than the minimum
            borderAndSpace.borderSpace = hotseatProfileInitialValues.minIconSpacePx

            // additionalQsbSpace
            val additionalQsbSpace =
                if (hotseatProfileInitialValues.isQsbInline)
                    (hotseatQsbWidth + borderAndSpace.borderSpace)
                else 0
            val requiredWidth =
                (workspaceProfile.iconSizePx * numShownHotseatIcons +
                    borderAndSpace.borderSpace *
                        (numShownHotseatIcons -
                            (if (hotseatProfileInitialValues.areNavButtonsInline) 0 else 1)) +
                    additionalQsbSpace)

            // If there is an inline qsb, change its size
            if (hotseatProfileInitialValues.isQsbInline) {
                hotseatQsbWidth -= requiredWidth - maxHotseatWidthPx
                if (hotseatQsbWidth >= hotseatProfileInitialValues.minQsbWidthPx) {
                    return HotseatWithBorderAndSpace(
                        widthPx = borderAndSpace.widthPx,
                        numShownIcons = numShownHotseatIcons,
                        columnSpan = borderAndSpace.columnSpan,
                        qsbWidth = hotseatQsbWidth,
                        borderSpace = borderAndSpace.borderSpace,
                    )
                }

                // QSB can't be less than the minimum
                hotseatQsbWidth = hotseatProfileInitialValues.minQsbWidthPx
            }

            maxHotseatIconsWidthPx =
                maxHotseatWidthPx -
                    (if (hotseatProfileInitialValues.isQsbInline) hotseatQsbWidth else 0)

            // If it still doesn't fit, start removing icons
            do {
                numShownHotseatIcons--
                borderAndSpace.borderSpace =
                    calculateHotseatBorderSpace(
                        maxHotseatIconsWidthPx,
                        (if (hotseatProfileInitialValues.isQsbInline) 1
                        else 0) + /* border between nav buttons and first icon */ 1,
                        numShownHotseatIcons = numShownHotseatIcons,
                        workspaceProfile = workspaceProfile,
                        maxIconSpacePx = hotseatProfileInitialValues.maxIconSpacePx,
                    )
            } while (
                borderAndSpace.borderSpace < hotseatProfileInitialValues.minIconSpacePx &&
                    numShownHotseatIcons > 1
            )

            return HotseatWithBorderAndSpace(
                widthPx = borderAndSpace.widthPx,
                numShownIcons = numShownHotseatIcons,
                columnSpan = borderAndSpace.columnSpan,
                qsbWidth = hotseatQsbWidth,
                borderSpace =
                    if (isVerticalBarLayout) {
                        workspaceProfile.cellLayoutBorderSpacePx.y
                    } else {
                        borderAndSpace.borderSpace
                    },
            )
        }

        private fun updateHotseatWidthAndBorderSpace(
            columns: Int,
            workspaceProfile: WorkspaceProfile,
            numShownHotseatIcons: Int,
            maxIconSpacePx: Int,
        ): HotseatBorderAndSpace {
            val hotseatWidthPx = workspaceProfile.getIconToIconWidthForColumns(columns)
            return HotseatBorderAndSpace(
                columnSpan = columns,
                widthPx = hotseatWidthPx,
                borderSpace =
                    calculateHotseatBorderSpace(
                        hotseatWidthPx,
                        /* numExtraBorder= */ 0,
                        numShownHotseatIcons,
                        workspaceProfile,
                        maxIconSpacePx,
                    ),
            )
        }

        /**
         * Whether each of [slots] cells along the dock axis (the height for a vertical bar) is at
         * least as large as an icon and a touch target.
         */
        fun fitsHotseatSlots(
            isVerticalBarLayout: Boolean,
            widthPx: Int,
            heightPx: Int,
            padding: Rect,
            slots: Int,
            iconSizePx: Int,
            minTouchSizePx: Int,
        ): Boolean {
            // A negative padding does not make the screen any longer.
            val axisPx =
                if (isVerticalBarLayout) {
                    heightPx - max(0, padding.top) - max(0, padding.bottom)
                } else {
                    widthPx - max(0, padding.left) - max(0, padding.right)
                }
            return axisPx >= slots * max(iconSizePx, minTouchSizePx)
        }

        /**
         * Returns the slot, counted from the left, of the icon cell [cellX]. The all apps button
         * has the cell -1 and stands before the icons, which is the right end in RTL.
         */
        fun getHotseatSlot(
            cellX: Int,
            numShownIcons: Int,
            hasAllAppsButton: Boolean,
            isRtl: Boolean,
        ): Int =
            when {
                !hasAllAppsButton -> cellX
                !isRtl -> cellX + 1
                cellX < 0 -> numShownIcons
                else -> cellX
            }

        /** This method calculates the space between the icons to achieve a certain width. */
        fun calculateHotseatBorderSpace(
            hotseatWidthPx: Int,
            numExtraBorder: Int,
            numShownHotseatIcons: Int,
            workspaceProfile: WorkspaceProfile,
            maxIconSpacePx: Int,
        ): Int {
            val numBorders: Int = (numShownHotseatIcons - 1 + numExtraBorder)
            if (numBorders <= 0) return 0
            val hotseatIconsTotalPx = workspaceProfile.iconSizePx * numShownHotseatIcons
            val hotseatBorderSpacePx = (hotseatWidthPx - hotseatIconsTotalPx) / numBorders
            return min(hotseatBorderSpacePx, maxIconSpacePx)
        }

        fun createHotseatProfile(
            hotseatProfileInitialValues: HotseatProfileInitialValues,
            workspaceProfile: WorkspaceProfile,
            isVerticalBarLayout: Boolean,
            inv: InvariantDeviceProfile,
            displayOptionSpec: InvariantDeviceProfile.DisplayOptionSpec,
            deviceProperties: DeviceProperties,
            panelCount: Int,
            mIsScalableGrid: Boolean,
            showAllAppsButton: Boolean,
        ): HotseatProfile {

            fun computeForSlots(slots: Int) =
                recalculateHotseatWidthAndBorderSpace(
                    inv = inv,
                    hotseatProfileInitialValues = hotseatProfileInitialValues,
                    workspaceProfile = workspaceProfile,
                    deviceProperties = deviceProperties,
                    panelCount = panelCount,
                    isScalableGrid = mIsScalableGrid,
                    isVerticalBarLayout = isVerticalBarLayout,
                    numShownHotseatIconsParam = slots,
                )

            val icons = computeForSlots(displayOptionSpec.numShownHotseatIcons)
            // The button never costs an icon: without room for one more slot it is left out.
            val withButton =
                if (showAllAppsButton && icons.numShownIcons > 0) {
                    computeForSlots(displayOptionSpec.numShownHotseatIcons + 1).takeIf {
                        it.numShownIcons == icons.numShownIcons + 1 && it.borderSpace >= 0
                    }
                } else {
                    null
                }

            return HotseatProfile(
                areNavButtonsInline = hotseatProfileInitialValues.areNavButtonsInline,
                navButtonsLayoutWidthPx = hotseatProfileInitialValues.navButtonsLayoutWidthPx,
                inlineNavButtonsEndSpacingPx =
                    hotseatProfileInitialValues.inlineNavButtonsEndSpacingPx,
                barEndOffset = hotseatProfileInitialValues.barEndOffset,
                springLoadedBarTopMarginPx = hotseatProfileInitialValues.springLoadedBarTopMarginPx,
                barEdgePaddingPx = hotseatProfileInitialValues.barEdgePaddingPx,
                barWorkspaceSpacePx = hotseatProfileInitialValues.barWorkspaceSpacePx,
                qsbHeight = hotseatProfileInitialValues.qsbHeight,
                qsbShadowHeight = hotseatProfileInitialValues.qsbShadowHeight,
                qsbVisualHeight = hotseatProfileInitialValues.qsbVisualHeight,
                minIconSpacePx = hotseatProfileInitialValues.minIconSpacePx,
                minQsbWidthPx = hotseatProfileInitialValues.minQsbWidthPx,
                maxIconSpacePx = hotseatProfileInitialValues.maxIconSpacePx,
                barBottomSpacePx = hotseatProfileInitialValues.barBottomSpacePx,
                qsbSpace = hotseatProfileInitialValues.qsbSpace,
                cellHeightPx = ceil(workspaceProfile.iconSizePx * ICON_OVERLAP_FACTOR).toInt(),
                barSizePx =
                    calculateHotseatBarSizePx(
                        hotseatIconSizePx = workspaceProfile.iconSizePx,
                        barEdgePaddingPx = hotseatProfileInitialValues.barEdgePaddingPx,
                        isVerticalBarLayout = isVerticalBarLayout,
                        barWorkspaceSpacePx = hotseatProfileInitialValues.barWorkspaceSpacePx,
                        qsbHeight = hotseatProfileInitialValues.qsbHeight,
                        qsbVisualHeight = hotseatProfileInitialValues.qsbVisualHeight,
                        barBottomSpacePx = hotseatProfileInitialValues.barBottomSpacePx,
                        qsbSpace = hotseatProfileInitialValues.qsbSpace,
                        isQsbInline = hotseatProfileInitialValues.isQsbInline,
                    ),
                widthPx = icons.widthPx,
                numShownIcons = icons.numShownIcons,
                columnSpan = icons.columnSpan,
                // Only an inline search bar shares the row with the button.
                qsbWidth =
                    if (withButton != null && hotseatProfileInitialValues.isQsbInline) {
                        withButton.qsbWidth
                    } else {
                        icons.qsbWidth
                    },
                borderSpace = (withButton ?: icons).borderSpace,
                isQsbInline = hotseatProfileInitialValues.isQsbInline,
                iconsBorderSpace = icons.borderSpace,
                hasAllAppsButton = withButton != null,
            )
        }
    }
}
