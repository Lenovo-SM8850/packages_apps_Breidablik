/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.util.Log
import com.android.launcher3.DropTarget.DragObject
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
import com.android.launcher3.UtilitiesKt.isPersistedModelItem
import com.android.launcher3.allapps.folders.DrawerFolderShortcuts
import com.android.launcher3.allapps.folders.DrawerFolderStore
import com.android.launcher3.allapps.folders.Removed
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_QUIET_USER
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.Snackbar
import java.util.function.Consumer

/**
 * What the user does to a home folder with a [FolderInfo.getSourceId]. All of it changes that
 * folder of the app list, and every home folder linked to it follows.
 */
object LinkedFolderActions {

    private const val TAG = "LinkedFolderActions"

    private fun store(context: ActivityContext) =
        DrawerFolderStore.INSTANCE.get(context.asContext())

    private fun appKey(item: ItemInfo): ComponentKey? =
        if (item.itemType == ITEM_TYPE_APPLICATION) item.componentKey else null

    /** Whether [item] can be dropped on [folder]. */
    @JvmStatic
    fun accepts(context: ActivityContext, folder: FolderInfo, item: ItemInfo): Boolean {
        val sourceId = folder.sourceId ?: return false
        if (context !is Launcher) return false
        if (item.container == folder.id) return true
        val app = appKey(item) ?: return false
        // The source does not show an app that is still to be installed, so its icon would be lost.
        // Home folders get the apps of a paused profile only when it runs again.
        val shown = context.appsView.appsStore.getApp(app) ?: return false
        return shown.runtimeStatusFlags and FLAG_DISABLED_QUIET_USER == 0 &&
            store(context).accepts(sourceId, item)
    }

    /** The item that a drag brings to a new place: a copy if it comes out of a linked folder. */
    @JvmStatic
    fun draggedItem(d: DragObject): ItemInfo {
        val item = d.dragInfo
        val from = d.dragSource as? Folder
        if (from?.info?.sourceId == null || item !is WorkspaceItemInfo) return item
        return item.clone().also { it.id = ItemInfo.NO_ID }
    }

    /**
     * Adds the app [item] to the source of [folder]. The row of a home icon is deleted once the
     * source has the app, so that a failure cannot lose it.
     */
    @JvmStatic
    fun drop(launcher: Launcher, folder: FolderInfo, item: ItemInfo) {
        val sourceId = folder.sourceId ?: return
        val app = appKey(item) ?: return
        if (item.container == folder.id) return
        edit(launcher, sourceId, emptySet(), listOf(app)) { success ->
            if (!success) {
                // Posted, as the drop may still remove the view and the folder it came from.
                launcher.workspace.post { putBack(launcher, item) }
            } else if (item.isPersistedModelItem()) {
                delete(launcher, setOf(item.id))
            }
        }
    }

    private fun putBack(launcher: Launcher, item: ItemInfo) {
        if (launcher.isDestroyed) return
        if (item.isPersistedModelItem()) {
            val from = if (item.container < 0) null else launcher.findFolderIcon(item.container)
            if (item.container < 0 || from?.folder?.isDestroyed == false) {
                launcher.model.reloadIfActive(TAG)
            } else {
                // The folder gave way to its last item, which deletes the row of this one.
                launcher.accessibilityDelegate.addToWorkspace(item, false, null)
            }
        }
        showFailure(launcher)
    }

    private fun showFailure(launcher: Launcher) {
        if (launcher.isDestroyed) return
        Snackbar.show(launcher, R.string.something_went_wrong, /* onDismissed= */ {})
    }

    /**
     * Takes the app [item] out of the source of [folder], as a part of the deletion that waits for
     * undo: the home folders lose it now, the source when the deletion is written. Folders without
     * any other app go as well. Returns false if [item] is no app.
     */
    @JvmStatic
    fun removeApp(launcher: Launcher, folder: FolderInfo, item: ItemInfo): Boolean {
        val sourceId = folder.sourceId ?: return false
        val app = appKey(item) ?: return false
        val emptied = mutableSetOf<Int>()
        for (icon in icons(launcher, sourceId)) {
            val contents = icon.mInfo.getContents()
            val gone = contents.filter { appKey(it) == app }
            if (gone.isEmpty()) continue
            if (gone.size < contents.size) {
                icon.folder.removeFolderContent(true, *gone.toTypedArray())
            } else {
                // Its rows stay until the source is changed, which can fail.
                emptied.add(icon.mInfo.id)
                hide(launcher, icon)
            }
        }
        launcher.undoDeleteController.onCommit {
            var removed: Removed? = null
            removed =
                edit(launcher, sourceId, setOf(app), emptyList()) { success ->
                    if (!success) {
                        launcher.model.reloadIfActive(TAG)
                        showFailure(launcher)
                    } else {
                        if (emptied.isNotEmpty()) {
                            // The source can have got another app in the meantime.
                            if (hasApps(launcher, sourceId)) launcher.model.reloadIfActive(TAG)
                            else delete(launcher, emptied)
                        }
                        // After the deletion, as home folders without a source become normal ones.
                        removed?.let(store(launcher)::forget)
                    }
                }
        }
        return true
    }

    /**
     * Removes the home folders of a source that lost its last app, and offers to bring back both.
     * [removed] is what the source needs for that.
     */
    fun removeFolders(
        context: ActivityContext,
        sourceId: String,
        removed: Removed,
        message: CharSequence = context.asContext().getText(R.string.drawer_folder_removed),
    ) {
        val launcher = (context as? Launcher)?.takeUnless { it.isDestroyed }
        val icons = launcher?.let { icons(it, sourceId) }.orEmpty()
        if (launcher == null || icons.isEmpty()) {
            DrawerFolderShortcuts.showRemoved(context, store(context), removed, message)
            return
        }
        val undo = launcher.undoDeleteController
        val token = undo.begin()
        for (icon in icons) {
            undo.deleteCollection(icon.mInfo)
            hide(launcher, icon)
        }
        launcher.workspace.stripEmptyScreens()
        Snackbar.show(
            launcher,
            message,
            R.string.undo,
            /* onDismissed= */ {
                undo.commit(token)
                store(launcher).forget(removed)
            },
            /* onActionClicked= */ {
                // Something else can have written the deletion while the message was closing.
                if (undo.isCurrent(token)) {
                    store(launcher).restore(removed) { restored ->
                        if (!restored) Log.w(TAG, "Failed to restore the source of a home folder")
                    }
                    undo.abort(token)
                } else {
                    store(launcher).forget(removed)
                }
            },
        )
    }

    /** Names the source. An empty [title] gives it its automatic name back. */
    @JvmStatic
    fun rename(context: ActivityContext, folder: FolderInfo, title: String) {
        val sourceId = folder.sourceId ?: return
        if (title == folder.title?.toString().orEmpty()) return
        val store = store(context)
        // The automatic name of a user folder is made from the apps that the store resolved last.
        if (title.isBlank() && context is Launcher) store.resolve(apps(context))
        var rejected = false
        store.rename(sourceId, title, true) { success ->
            if (!success) {
                rejected = true
                Log.w(TAG, "Failed to rename the source of a home folder")
            }
        }
        // At once if the store cannot be read, and then it does not know the folder either.
        if (rejected) return
        // Saved here as well, because an update by the model would close the open folder.
        val source = store.folder(sourceId) ?: return
        folder.title = source.title
        folder.setOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME, source.manualTitle, null)
        context.modelWriter.updateItemInDatabase(folder)
    }

    /** Gives the source the color [colorIndex]. */
    fun setColor(context: ActivityContext, folder: FolderInfo, colorIndex: Int) {
        val sourceId = folder.sourceId ?: return
        val store = store(context)
        var rejected = false
        store.setColor(sourceId, colorIndex) { success ->
            if (!success) {
                rejected = true
                Log.w(TAG, "Failed to change the color of the source of a home folder")
            }
        }
        // At once if the store cannot be read, and then it does not know the folder either.
        if (rejected) return
        // Saved here as well, because an update by the model would close the open folder.
        val source = store.folder(sourceId) ?: return
        folder.setColorIndex(source.color, context.modelWriter)
    }

    /** Gives the source the shape [shapeIndex]. */
    fun setShape(context: ActivityContext, folder: FolderInfo, shapeIndex: Int) {
        val sourceId = folder.sourceId ?: return
        val store = store(context)
        var rejected = false
        store.setShape(sourceId, shapeIndex) { success ->
            if (!success) {
                rejected = true
                Log.w(TAG, "Failed to change the shape of the source of a home folder")
            }
        }
        // At once if the store cannot be read, and then it does not know the folder either.
        if (rejected) return
        val source = store.folder(sourceId) ?: return
        folder.setShapeIndex(source.shape, context.modelWriter)
    }

    /** Whether the source has an app now, even if the app list shows no category folders. */
    private fun hasApps(launcher: Launcher, sourceId: String): Boolean =
        store(launcher).resolveFolder(sourceId, apps(launcher))?.apps?.isNotEmpty() == true

    private fun edit(
        launcher: Launcher,
        sourceId: String,
        removed: Set<ComponentKey>,
        added: List<ComponentKey>,
        done: Consumer<Boolean>,
    ): Removed? {
        val store = store(launcher)
        // The store knows the category of the apps it resolved last, and the app list may not
        // have asked for any yet.
        store.resolve(apps(launcher))
        return store.setApps(sourceId, removed, added, done)
    }

    private fun apps(launcher: Launcher): List<AppInfo> {
        val users = UserCache.INSTANCE.get(launcher)
        return launcher.appsView.appsStore.apps.filterNot { users.getUserInfo(it.user).isPrivate }
    }

    private fun icons(launcher: Launcher, sourceId: String): List<FolderIcon> = buildList {
        launcher.workspace.mapOverItems { info, view ->
            if (view is FolderIcon && info is FolderInfo && info.sourceId == sourceId) add(view)
            false
        }
    }

    private fun hide(launcher: Launcher, icon: FolderIcon) {
        Folder.getOpen(launcher)?.takeIf { it === icon.folder }?.close(false)
        launcher.removeItem(icon, icon.mInfo, /* deleteFromDb= */ false)
    }

    /**
     * Deletes the items of [ids] with their contents. The writer of the launcher would drop this if
     * the user undid another deletion meanwhile, but the source is changed already.
     */
    private fun delete(launcher: Launcher, ids: Set<Int>) {
        launcher.model.enqueueModelUpdateTask { controller, _, _ ->
            controller.deleteAndBindComponentsRemoved(
                { it != null && (it.id in ids || it.container in ids) },
                TAG,
            )
        }
    }
}
