/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.os.UserHandle
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.Utilities
import com.android.launcher3.allapps.AppInfoComparator
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.TransactionContext
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_NOT_PINNABLE
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.UserIconInfo
import java.util.concurrent.Executor
import java.util.function.Consumer

/** The apps of a folder on the home screen or in the dock. */
class HomeFolderApps(private val folderId: Int, private val home: Home) : FolderApps {

    /** What this needs of the home screen. */
    interface Home {
        val apps: Array<AppInfo>
        val order: Comparator<AppInfo>
        val writer: IModelWriter
        val db: ModelDbController
        val loadId: Int
        val main: Executor

        fun userInfo(user: UserHandle): UserIconInfo

        /** The folder shown now, or null if it is gone. */
        fun folder(id: Int): FolderInfo?

        fun canEdit(): Boolean

        /** Closes the open folder and commits a deletion that can still be undone. */
        fun close()

        fun makeItem(app: AppInfo): WorkspaceItemInfo

        /** Shows a change that is written. */
        fun show(folder: FolderInfo, added: List<ItemInfo>, removed: List<ItemInfo>)

        fun reload()
    }

    constructor(launcher: Launcher, folderId: Int) : this(folderId, LauncherHome(launcher))

    override val title: CharSequence?
        get() = home.folder(folderId)?.title

    override fun rows(): List<FolderApps.Row> {
        val folder = home.folder(folderId) ?: return emptyList()
        val inFolder = folder.getContents().mapNotNull { appKey(it) }
        val held = inFolder.toSet()
        val apps =
            home.apps.filter { !home.userInfo(it.user).isPrivate && (it.key in held || canPin(it)) }
        return folderRows(apps, inFolder, home.order) { app, ticked ->
            FolderApps.Row(app, ticked, emptyList(), isPaused(app, home::userInfo))
        }
    }

    override fun apply(
        atOpen: Set<ComponentKey>,
        ticked: List<ComponentKey>,
        done: Consumer<FolderApps.Result>,
    ) {
        if (!home.canEdit()) {
            done.accept(FolderApps.Result.Failed)
            return
        }
        home.close()
        val folder = home.folder(folderId)
        if (folder == null) {
            done.accept(FolderApps.Result.Failed)
            return
        }
        val toggles = toggles(atOpen, ticked, home.apps, home::userInfo)
        val before = folder.getContents().toList()
        val held = before.mapNotNull { appKey(it) }.toSet()
        val removed = before.filter { appKey(it) in toggles.removed }
        val added: List<ItemInfo> =
            toggles.added.filter { it.key !in held && canPin(it) }.map { home.makeItem(it) }
        if (added.isEmpty() && removed.isEmpty()) {
            done.accept(FolderApps.Result.Updated)
            return
        }

        val loadId = home.loadId
        val store = home.db.openStoreName
        home.writer.scheduleTransaction<Unit>({ success, _ ->
            home.main.execute {
                // A reload or another edit meanwhile: only the database is known to be right.
                if (
                    success &&
                        home.loadId == loadId &&
                        home.folder(folderId) === folder &&
                        folder.getContents() == before
                ) {
                    home.show(folder, added, removed)
                } else {
                    // A failed transaction is rolled back, but the model in memory is not.
                    home.reload()
                }
                done.accept(if (success) FolderApps.Result.Updated else FolderApps.Result.Failed)
            }
        }) {
            check(home.loadId == loadId) { "The workspace was loaded again" }
            check(home.db.openStoreName == store) { "Another store is open" }
            write(it, folder, before, added, removed)
        }
    }

    /** Writes the whole change, or throws so that nothing of it is committed. */
    private fun write(
        transaction: TransactionContext,
        folder: FolderInfo,
        before: List<ItemInfo>,
        added: List<ItemInfo>,
        removed: List<ItemInfo>,
    ) {
        val inFolder = "${Favorites.CONTAINER}=${folder.id}"
        val folderRow = "${Favorites._ID}=${folder.id}"
        // A row that the screen does not show would be left without a folder.
        check(ids(inFolder) == before.map { it.id }.toSet()) { "Rows of the folder differ" }
        check(ids(folderRow).size == 1) { "No row of the folder" }

        val kept = before.filterNot { it in removed }
        val result = kept + added
        added.forEach {
            it.container = folder.id
            it.screenId = 0
            it.rank = result.indexOf(it)
        }
        // Add before removing, as the folder view does.
        if (added.isNotEmpty()) transaction.addItemsToDatabase(added)
        if (removed.isNotEmpty()) transaction.deleteItemsFromDatabase(removed, REASON)

        val replaced = result.size <= 1
        if (replaced) {
            result.firstOrNull()?.let { last ->
                last.container = folder.container
                last.screenId = folder.screenId
                last.cellX = folder.cellX
                last.cellY = folder.cellY
                last.freeX = folder.freeX
                last.freeY = folder.freeY
                transaction.updateItemInDatabase(last)
                check(ids("${Favorites._ID}=${last.id}").size == 1) { "Last item is lost" }
            }
            transaction.deleteItemsFromDatabase(listOf<ItemInfo>(folder), REASON)
        } else {
            val moved = kept.filterIndexed { rank, item -> item.rank != rank }
            moved.forEach { it.rank = kept.indexOf(it) }
            if (moved.isNotEmpty()) transaction.moveItemsInDatabase(moved, folder.id, 0)
        }

        val expected = if (replaced) emptySet() else result.map { it.id }.toSet()
        check(ids(inFolder) == expected) { "Wrong rows in the folder" }
        check(ids(folderRow).size == if (replaced) 0 else 1) { "Wrong row of the folder" }
    }

    private fun ids(selection: String): Set<Int> =
        home.db.query(arrayOf(Favorites._ID), selection, null, null).use { cursor ->
            val ids = mutableSetOf<Int>()
            while (cursor.moveToNext()) ids.add(cursor.getInt(0))
            ids
        }

    /** App pairs, shortcuts and files are not apps of the folder, whatever they open. */
    private fun appKey(item: ItemInfo): ComponentKey? {
        if (item.itemType != ITEM_TYPE_APPLICATION) return null
        return item.targetComponent?.let { ComponentKey(it, item.user) }
    }

    private fun canPin(app: AppInfo) = app.runtimeStatusFlags and FLAG_NOT_PINNABLE == 0

    private class LauncherHome(private val launcher: Launcher) : Home {
        override val apps: Array<AppInfo>
            get() = launcher.appsView.appsStore.apps

        override val order: Comparator<AppInfo> = AppInfoComparator(launcher)

        override val writer: IModelWriter
            get() = launcher.modelWriter

        override val db: ModelDbController
            get() = launcher.model.modelDbController

        override val loadId: Int
            get() = launcher.model.lastLoadId

        override val main: Executor = MAIN_EXECUTOR

        override fun userInfo(user: UserHandle): UserIconInfo =
            UserCache.INSTANCE.get(launcher).getUserInfo(user)

        private fun icon(id: Int): FolderIcon? =
            if (launcher.isDestroyed) null
            else launcher.workspace.getViewByItemId(id) as? FolderIcon

        override fun folder(id: Int): FolderInfo? =
            icon(id)?.folder?.takeUnless { it.isDestroyed }?.info

        override fun canEdit() =
            Utilities.isWorkspaceEditAllowed(launcher) &&
                !launcher.isWorkspaceLocked &&
                !launcher.dragController.isDragging

        override fun close() {
            AbstractFloatingView.closeOpenViews(
                launcher,
                false,
                AbstractFloatingView.TYPE_FOLDER or AbstractFloatingView.TYPE_SNACKBAR,
            )
        }

        override fun makeItem(app: AppInfo): WorkspaceItemInfo = app.makeWorkspaceItem(launcher)

        override fun show(folder: FolderInfo, added: List<ItemInfo>, removed: List<ItemInfo>) {
            checkNotNull(icon(folder.id)).folder.applyContentBatch(added, removed)
            if (folder(folder.id) == null) return
            // The change of the database came before the contents, so the taskbar drew the old
            // ones.
            launcher.model.callbacks
                .filter { it !== launcher.modelCallbacks }
                .forEach { it.bindItemsUpdated(setOf(folder)) }
        }

        override fun reload() {
            launcher.model.reloadIfActive(REASON)
        }
    }

    private companion object {
        const val REASON = "HomeFolderApps"
    }
}
