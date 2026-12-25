/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.folder

import android.app.ActivityThread
import android.content.Context
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo

/** The colors that a folder can have. */
object FolderColors {

    /** Indexed by [FolderInfo.getColorIndex]. The first entry stands for the theme color. */
    private val COLORS =
        intArrayOf(
            0,
            R.color.folder_color_red,
            R.color.folder_color_orange,
            R.color.folder_color_yellow,
            R.color.folder_color_green,
            R.color.folder_color_teal,
            R.color.folder_color_blue,
            R.color.folder_color_purple,
            R.color.folder_color_pink,
        )

    /** Whether the user can change the name and the look of [info]. */
    @JvmStatic
    fun canEdit(info: FolderInfo): Boolean =
        // A folder of the app list is no part of the home layout, so the lock leaves it. The name
        // and color of a linked home folder are those of such a folder.
        info is DrawerFolderInfo ||
            ((info.container == CONTAINER_DESKTOP || info.container == CONTAINER_HOTSEAT) &&
                (info.sourceId != null ||
                    Utilities.isWorkspaceEditAllowed(ActivityThread.currentApplication())))

    /**
     * Returns the background for a [FolderInfo.getColorIndex] value: [themeColor] for the default,
     * otherwise the chosen color with the opacity of [themeColor].
     */
    @JvmStatic
    @ColorInt
    fun getBackgroundColor(context: Context, colorIndex: Int, @ColorInt themeColor: Int): Int =
        if (colorIndex == FolderInfo.COLOR_DEFAULT) themeColor
        else
            ColorUtils.setAlphaComponent(
                context.getColor(COLORS[colorIndex]),
                Color.alpha(themeColor),
            )
}
