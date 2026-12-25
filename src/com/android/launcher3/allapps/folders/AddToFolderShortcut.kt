/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.Context
import android.util.Log
import android.view.View
import androidx.annotation.VisibleForTesting
import androidx.core.view.ancestors
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_FOLDER
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS_PREDICTION
import com.android.launcher3.R
import com.android.launcher3.allapps.AppDrawerStyle
import com.android.launcher3.folder.Folder
import com.android.launcher3.folder.LinkedFolderActions
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.popup.SystemShortcut.Factory
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.Snackbar

private const val TAG = "AddToFolderShortcut"

/** Puts an app of the app list into a folder. */
class AddToFolderShortcut
private constructor(
    target: ActivityContext,
    itemInfo: ItemInfo,
    originalView: View,
    private val app: ComponentKey,
    private val store: DrawerFolderStore,
) :
    SystemShortcut<ActivityContext>(
        R.drawable.ic_folder,
        R.string.drawer_add_to_folder,
        target,
        itemInfo,
        originalView,
        /* isCollapsible= */ false,
    ) {

    override fun onClick(view: View) {
        val folders = store.foldersFor(app, mTarget.appsView.appsStore.apps.asList())
        if (folders.isEmpty()) {
            addToFolder(mTarget, store, app, null)
            return
        }
        // An open folder holds the icon that the chooser is shown at.
        AbstractFloatingView.closeAllOpenViewsExcept(mTarget, TYPE_FOLDER)
        DrawerFolderChooser(mTarget.asContext(), mOriginalView, app, store, folders).show()
    }

    companion object {
        @JvmField
        val ADD_TO_FOLDER =
            Factory<ActivityContext> { context, itemInfo, originalView ->
                create(
                    context,
                    itemInfo,
                    originalView,
                    DrawerFolderStore.INSTANCE.get(context.asContext()),
                )
            }

        @VisibleForTesting
        fun create(
            context: ActivityContext,
            itemInfo: ItemInfo,
            originalView: View,
            store: DrawerFolderStore,
        ): AddToFolderShortcut? =
            groupableApp(context, itemInfo, store)?.let {
                AddToFolderShortcut(context, itemInfo, originalView, it, store)
            }
    }
}

/** Takes an app out of one folder. */
class RemoveFromFolderShortcut
private constructor(
    target: ActivityContext,
    itemInfo: ItemInfo,
    originalView: View,
    private val folderId: String,
    private val app: ComponentKey,
    private val store: DrawerFolderStore,
) :
    SystemShortcut<ActivityContext>(
        R.drawable.ic_remove_no_shadow,
        R.string.drawer_remove_from_folder,
        target,
        itemInfo,
        originalView,
        /* isCollapsible= */ false,
    ) {

    override fun onClick(view: View) {
        closeThenEdit(mTarget) {
            var removed: Removed? = null
            // The folder is only returned if this was its last app.
            removed =
                store.removeApp(folderId, app) { success ->
                    if (success) {
                        removed?.let { LinkedFolderActions.removeFolders(mTarget, folderId, it) }
                    } else {
                        Log.w(TAG, "Failed to remove an app from its folder")
                    }
                }
        }
    }

    companion object {
        @JvmField
        val REMOVE_FROM_FOLDER =
            Factory<ActivityContext> { context, itemInfo, originalView ->
                create(
                    context,
                    itemInfo,
                    originalView,
                    DrawerFolderStore.INSTANCE.get(context.asContext()),
                )
            }

        @VisibleForTesting
        fun create(
            context: ActivityContext,
            itemInfo: ItemInfo,
            originalView: View,
            store: DrawerFolderStore,
        ): RemoveFromFolderShortcut? {
            val app = groupableApp(context, itemInfo, store) ?: return null
            val folders = store.foldersOf(app)
            val open =
                originalView.ancestors.firstNotNullOfOrNull {
                    (it as? Folder)?.info as? DrawerFolderInfo
                }
            // Outside of a folder nothing tells which one of several is meant.
            val folder =
                if (open == null) folders.singleOrNull()
                else folders.find { it.id == open.folderId }
            return folder?.let {
                RemoveFromFolderShortcut(context, itemInfo, originalView, it.id, app, store)
            }
        }
    }
}

/** The key of [item] if it is an app of an app list that shows folders, or null. */
private fun groupableApp(
    context: ActivityContext,
    item: ItemInfo,
    store: DrawerFolderStore,
): ComponentKey? =
    item.componentKey?.takeIf {
        (item.container == CONTAINER_ALL_APPS || item.container == CONTAINER_ALL_APPS_PREDICTION) &&
            context.supportsDrawerFolders() &&
            // The paged style does not show folders.
            !AppDrawerStyle.isVerticalPaged(AppDrawerStyle.get(context.asContext())) &&
            store.canHold(item)
    }

internal fun DrawerFolder.displayName(context: Context): String =
    title.takeUnless { it.isNullOrBlank() } ?: context.getString(R.string.unnamed_folder)

/** Adds [app] to [folder], or to a new folder if that is null, and tells its name. */
internal fun addToFolder(
    context: ActivityContext,
    store: DrawerFolderStore,
    app: ComponentKey,
    folder: DrawerFolder?,
) =
    closeThenEdit(context) {
        var target = folder
        val done = { success: Boolean ->
            val name = target?.displayName(context.asContext())
            if (success && name != null) {
                Snackbar.show(
                    context,
                    context.asContext().getString(R.string.drawer_added_to_folder, name),
                    /* onDismissed= */ {},
                )
            } else {
                Log.w(TAG, "Failed to add an app to a folder")
            }
        }
        if (folder == null) {
            target = store.create(app) { done(it) }
        } else {
            store.addApp(folder.id, app) { done(it) }
        }
    }

/** Closes all popups and the open folder, and runs [edit] once the folder is gone. */
private fun closeThenEdit(context: ActivityContext, edit: () -> Unit) {
    // A folder that is already closing does not count as open.
    val folder: Folder? = AbstractFloatingView.getAnyView<Folder>(context, TYPE_FOLDER)
    AbstractFloatingView.closeAllOpenViews(context)
    if (folder == null || folder.isClosed) {
        edit()
        return
    }
    folder.addOnFolderStateChangedListener(
        object : Folder.OnFolderStateChangedListener {
            private var isPosted = false

            override fun onFolderStateChanged(newState: Int) {
                if (newState != Folder.STATE_CLOSED || isPosted) return
                isPosted = true
                val listener = this
                // Posted, as the folder is iterating over its listeners.
                context.uiExecutor.post {
                    folder.removeOnFolderStateChangedListener(listener)
                    edit()
                }
            }
        }
    )
}
