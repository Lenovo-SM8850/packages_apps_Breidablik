/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Context
import android.util.Size
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.R
import com.android.launcher3.allapps.AppDrawerStyle
import com.android.launcher3.allapps.OneUiPagedAllAppsView

/** Picks the columns of the app drawer, and the rows if it has pages. */
class DrawerGridDialog : GridSizeDialog() {

    override val title = R.string.drawer_grid_title
    override val message: Int? = null

    override fun getSize(idp: InvariantDeviceProfile) = getDrawerGridSize(requireContext(), idp)

    override fun canPickRows(context: Context) = hasDrawerPages(context)

    override fun hasPickedSize(idp: InvariantDeviceProfile) =
        idp.numDrawerColumns != 0 || canPickRows(requireContext()) && idp.numDrawerRows != 0

    override fun saveSize(idp: InvariantDeviceProfile, size: Size?): Boolean {
        // A count whose slider was not moved stays as it is, also if that is the default.
        val columns =
            when {
                size == null -> 0
                !hasChangedColumns -> idp.numDrawerColumns
                size.width == idp.numAllAppsColumns &&
                    size.width == idp.numDatabaseAllAppsColumns -> 0
                else -> size.width
            }
        val rows =
            when {
                // Kept for when the drawer has pages again.
                !canPickRows(idp.displayInfo.context) -> idp.numDrawerRows
                size == null -> 0
                !hasChangedRows -> idp.numDrawerRows
                size.height == idp.baseNumRows -> 0
                else -> size.height
            }
        idp.setDrawerGridSize(columns, rows)
        return true
    }

    companion object {
        private const val MAX_PREVIEW_ROWS = 10

        fun hasDrawerPages(context: Context) =
            AppDrawerStyle.isVerticalPaged(AppDrawerStyle.get(context))

        /** The size in use. Without pages the rows are those that the screen shows at once. */
        fun getDrawerGridSize(context: Context, idp: InvariantDeviceProfile): Size {
            val profile = idp.getDeviceProfile(context)
            val rows =
                when {
                    !hasDrawerPages(context) ->
                        profile.maxAllAppsRowCount.coerceIn(1, MAX_PREVIEW_ROWS)
                    idp.numDrawerRows != 0 -> idp.numDrawerRows
                    else -> idp.baseNumRows
                }
            return Size(profile.allAppsProfile.numShownAllAppsColumns, rows)
        }

        /** What the settings show for the size in use. */
        @JvmStatic
        fun getSummary(context: Context, idp: InvariantDeviceProfile): String {
            val size = getDrawerGridSize(context, idp)
            return if (hasDrawerPages(context)) {
                val value = context.getString(R.string.grid_size_value, size.width, size.height)
                val shown =
                    OneUiPagedAllAppsView.getShownRows(
                        idp.getDeviceProfile(context),
                        context.resources,
                    )
                if (shown in 1 until size.height) {
                    context.resources.getQuantityString(
                        R.plurals.drawer_grid_rows_shown,
                        shown,
                        value,
                        shown,
                    )
                } else {
                    value
                }
            } else {
                context.resources.getQuantityString(
                    R.plurals.drawer_grid_columns,
                    size.width,
                    size.width,
                )
            }
        }
    }
}
