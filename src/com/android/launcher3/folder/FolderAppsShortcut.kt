/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.app.ActivityThread
import android.view.View
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.PopupCategory
import com.android.launcher3.popup.PopupData
import com.android.launcher3.views.ActivityContext

/** The "Add apps" entry of the folder popup. */
object FolderAppsShortcut {

    private val popupData =
        PopupData(
            iconResId = R.drawable.ic_apps,
            labelResId = R.string.folder_add_apps,
            category = PopupCategory.SYSTEM_SHORTCUT_FIXED,
        ) { activityContext: ActivityContext, itemInfo: ItemInfo, _: View ->
            AbstractFloatingView.closeAllOpenViews(activityContext)
            if (activityContext is Launcher && itemInfo is FolderInfo) {
                FolderAppsSheet.show(activityContext, itemInfo)
            }
        }

    /** Returns the popup entry, or null when the apps of [itemInfo] cannot be changed. */
    fun getPopupData(itemInfo: ItemInfo): PopupData? =
        popupData.takeIf {
            // A folder of the app list is no part of the home layout, so the lock leaves it. The
            // apps of a linked home folder are those of such a folder.
            itemInfo is DrawerFolderInfo ||
                (itemInfo is FolderInfo &&
                    (itemInfo.container == CONTAINER_DESKTOP ||
                        itemInfo.container == CONTAINER_HOTSEAT) &&
                    (itemInfo.sourceId != null ||
                        Utilities.isWorkspaceEditAllowed(ActivityThread.currentApplication())))
        }
}
