/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.app.Activity
import android.content.Context
import android.util.Log
import android.view.View
import androidx.annotation.VisibleForTesting
import androidx.core.view.ancestors
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_FOLDER
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS_PREDICTION
import com.android.launcher3.LockedDragNotice
import com.android.launcher3.R
import com.android.launcher3.Utilities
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
        AbstractFloatingView.closeAllOpenViews(mTarget)
        DrawerFolderChooser(
                mTarget.asContext(),
                mOriginalView,
                app,
                R.string.drawer_add_to_folder,
                folders,
                holders = store.foldersOf(app).map { it.id },
            ) {
                addToFolder(mTarget, store, app, it)
            }
            .show()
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
        ): AddToFolderShortcut? {
            // An open folder offers to move the app.
            if (openListFolder(originalView) != null) return null
            return groupableApp(context, itemInfo, store)?.let {
                AddToFolderShortcut(context, itemInfo, originalView, it, store)
            }
        }
    }
}

/** Puts an app of an open app list folder, or of its copy on the home screen, into another one. */
class MoveToFolderShortcut
private constructor(
    target: ActivityContext,
    itemInfo: ItemInfo,
    originalView: View,
    private val folderId: String,
    private val fromList: Boolean,
    private val app: ComponentKey,
    private val store: DrawerFolderStore,
) :
    SystemShortcut<ActivityContext>(
        R.drawable.ic_move_to_folder,
        R.string.drawer_move_to_folder,
        target,
        itemInfo,
        originalView,
        /* isCollapsible= */ false,
    ) {

    override fun onClick(view: View) {
        if (!canMove()) return
        // The open folder holds the icon that the chooser is shown at.
        AbstractFloatingView.closeAllOpenViewsExcept(mTarget, TYPE_FOLDER)
        DrawerFolderChooser(
                mTarget.asContext(),
                mOriginalView,
                app,
                R.string.drawer_move_to_folder,
                folders(),
            ) {
                if (canMove()) moveToFolder(mTarget, store, app, folderId, it)
            }
            .show()
    }

    private fun canMove(): Boolean {
        if (fromList || Utilities.isWorkspaceEditAllowed(mTarget.asContext())) return true
        AbstractFloatingView.closeAllOpenViewsExcept(mTarget, TYPE_FOLDER)
        LockedDragNotice.show(mTarget)
        return false
    }

    /** The folders to choose from. One that has the app already keeps it. */
    @VisibleForTesting
    fun folders(): List<DrawerFolder> =
        store.foldersFor(app, mTarget.appsView.appsStore.apps.asList()).filter { it.id != folderId }

    companion object {
        @JvmField
        val MOVE_TO_FOLDER =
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
        ): MoveToFolderShortcut? {
            val list = openListFolder(originalView)
            val folderId = list?.folderId ?: linkedFolderId(context, originalView) ?: return null
            val app =
                (if (list != null) groupableApp(context, itemInfo, store)
                else
                    itemInfo.componentKey?.takeIf {
                        context.supportsDrawerFolders() && store.canHold(itemInfo)
                    }) ?: return null
            if (store.foldersOf(app).none { it.id == folderId }) return null
            return MoveToFolderShortcut(
                context,
                itemInfo,
                originalView,
                folderId,
                list != null,
                app,
                store,
            )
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
            val open = openListFolder(originalView)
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

/** The app list folder whose open view holds [icon], or null. */
private fun openListFolder(icon: View): DrawerFolderInfo? =
    icon.ancestors.firstNotNullOfOrNull { (it as? Folder)?.info as? DrawerFolderInfo }

/** The app list folder that the open home folder around [icon] is a copy of, or null. */
private fun linkedFolderId(context: ActivityContext, icon: View): String? =
    icon.ancestors
        .firstNotNullOfOrNull { (it as? Folder)?.info }
        ?.sourceId
        ?.takeIf { Utilities.isWorkspaceEditAllowed(context.asContext()) }

/** The key of [item] if it is an app of an app list that shows folders, or null. */
private fun groupableApp(
    context: ActivityContext,
    item: ItemInfo,
    store: DrawerFolderStore,
): ComponentKey? =
    item.componentKey?.takeIf {
        (item.container == CONTAINER_ALL_APPS || item.container == CONTAINER_ALL_APPS_PREDICTION) &&
            context.supportsDrawerFolders() &&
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
                showAdded(
                    context,
                    context.asContext().getString(R.string.drawer_added_to_folder, name),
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

/** Moves [app] from [from] to [folder], or to a new folder if that is null, and tells its name. */
internal fun moveToFolder(
    context: ActivityContext,
    store: DrawerFolderStore,
    app: ComponentKey,
    from: String,
    folder: DrawerFolder?,
) =
    closeThenEdit(context) {
        var moved: Moved? = null
        moved =
            store.moveApp(from, folder?.id, app) { success ->
                val result = moved
                if (success && result != null) {
                    val name = result.target.displayName(context.asContext())
                    val text = context.asContext().getString(R.string.drawer_added_to_folder, name)
                    if (result.removed == null) showAdded(context, text)
                    else LinkedFolderActions.removeFolders(context, from, result.removed, text)
                } else {
                    Log.w(TAG, "Failed to move an app to another folder")
                }
            }
    }

private fun showAdded(context: ActivityContext, text: String) {
    // The write can outlast the activity.
    if ((context as? Activity)?.isDestroyed == true) return
    Snackbar.show(context, text, /* onDismissed= */ {})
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
