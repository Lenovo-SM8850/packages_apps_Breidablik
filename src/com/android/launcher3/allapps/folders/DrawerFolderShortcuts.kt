/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.app.Activity
import android.app.ActivityThread
import android.util.Log
import android.view.View
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.folder.FolderAppsShortcut
import com.android.launcher3.folder.FolderColorShortcut
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.PopupCategory
import com.android.launcher3.popup.PopupData
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.Snackbar

/** The entries of the menu of a folder of the app list. */
object DrawerFolderShortcuts {

    private const val TAG = "DrawerFolderShortcuts"

    private val addToHome =
        PopupData(
            iconResId = R.drawable.ic_plus,
            labelResId = R.string.action_add_to_workspace,
            category = PopupCategory.SYSTEM_SHORTCUT_FIXED,
        ) { activityContext: ActivityContext, itemInfo: ItemInfo, _: View ->
            if (activityContext is Launcher && itemInfo is DrawerFolderInfo) {
                AbstractFloatingView.closeAllOpenViews(activityContext)
                DrawerFolderCopy.addToHome(activityContext, itemInfo)
            }
        }

    private val remove =
        PopupData(
            iconResId = R.drawable.ic_remove_no_shadow,
            labelResId = R.string.remove_system_shortcut_label,
            category = PopupCategory.SYSTEM_SHORTCUT_FIXED,
        ) { activityContext: ActivityContext, itemInfo: ItemInfo, _: View ->
            if (activityContext is Launcher && itemInfo is DrawerFolderInfo) {
                removeFolder(activityContext, itemInfo)
            }
        }

    private val resetName =
        PopupData(
            iconResId = R.drawable.ic_home_screen_files_context_menu_rename,
            labelResId = R.string.drawer_folder_reset_name,
            category = PopupCategory.SYSTEM_SHORTCUT_FIXED,
        ) { activityContext: ActivityContext, itemInfo: ItemInfo, _: View ->
            val folderId =
                if (itemInfo is DrawerFolderInfo) itemInfo.folderId
                else (itemInfo as? FolderInfo)?.sourceId
            if (folderId != null) {
                AbstractFloatingView.closeAllOpenViews(activityContext)
                DrawerFolderStore.INSTANCE.get(activityContext.asContext()).rename(
                    folderId,
                    null,
                    false,
                ) { success ->
                    if (!success) Log.w(TAG, "Failed to reset the name of a folder")
                }
            }
        }

    fun getPopupData(info: DrawerFolderInfo): List<PopupData> =
        listOfNotNull(
            // The only entry that edits the home layout, and so the only one the lock hides.
            addToHome.takeIf {
                Utilities.isWorkspaceEditAllowed(ActivityThread.currentApplication())
            },
            FolderAppsShortcut.getPopupData(info),
            FolderColorShortcut.getPopupData(info),
            resetName.takeIf {
                info.isAutomatic && info.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)
            },
            // An automatic folder would come back.
            remove.takeUnless { info.isAutomatic },
        )

    /**
     * The entry that gives the automatic source of [info] the name of its category back, or null if
     * there is no such source or it has no other name.
     */
    fun getResetNameData(info: ItemInfo): PopupData? =
        resetName.takeIf {
            info is FolderInfo &&
                info.sourceId?.let(DrawerFolder::isAutomaticId) == true &&
                info.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)
        }

    private fun removeFolder(launcher: Launcher, info: DrawerFolderInfo) {
        AbstractFloatingView.closeAllOpenViews(launcher)
        val store = DrawerFolderStore.INSTANCE.get(launcher)
        var removed: Removed? = null
        // The result arrives once the write is committed. A failed one puts the folder back.
        removed =
            store.remove(info.folderId) { success ->
                val undo = removed
                if (!success || undo == null) {
                    Log.w(TAG, "Failed to remove a folder of the app list")
                } else {
                    showRemoved(launcher, store, undo)
                }
            }
    }

    /**
     * Shows [message] for a folder that is gone, and offers to bring it back. Its home folders
     * stay, and become normal ones with the end of the offer.
     */
    internal fun showRemoved(
        context: ActivityContext,
        store: DrawerFolderStore,
        removed: Removed,
        message: CharSequence = context.asContext().getText(R.string.drawer_folder_removed),
    ) {
        if ((context as? Activity)?.isDestroyed == true) {
            store.forget(removed)
            return
        }
        Snackbar.show(
            context,
            message,
            R.string.undo,
            /* onDismissed= */ { store.forget(removed) },
            /* onActionClicked= */ {
                store.restore(removed) { restored ->
                    if (!restored) Log.w(TAG, "Failed to restore a removed folder")
                }
            },
        )
    }
}
