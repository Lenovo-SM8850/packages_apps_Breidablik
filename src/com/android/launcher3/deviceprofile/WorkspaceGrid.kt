/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.deviceprofile

import com.android.launcher3.InvariantDeviceProfile

/**
 * Columns and rows a DeviceProfile is calculated with. [isCustom] means that the rules of a chosen
 * grid size apply to it.
 */
data class WorkspaceGrid(val numColumns: Int, val numRows: Int, val isCustom: Boolean) {
    companion object {
        @JvmStatic
        fun of(inv: InvariantDeviceProfile, isExternalDisplay: Boolean) =
            when {
                !inv.hasCustomGridSize -> WorkspaceGrid(inv.numColumns, inv.numRows, false)
                // External displays keep their own layout.
                isExternalDisplay -> WorkspaceGrid(inv.baseNumColumns, inv.baseNumRows, false)
                else -> WorkspaceGrid(inv.numColumns, inv.numRows, true)
            }
    }
}
