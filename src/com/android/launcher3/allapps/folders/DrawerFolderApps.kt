/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.os.UserHandle
import com.android.launcher3.Launcher
import com.android.launcher3.Utilities
import com.android.launcher3.allapps.AppInfoComparator
import com.android.launcher3.folder.FolderApps
import com.android.launcher3.folder.folderRows
import com.android.launcher3.folder.isPaused
import com.android.launcher3.folder.key
import com.android.launcher3.folder.toggles
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.UserIconInfo
import java.util.function.Consumer

/**
 * The apps of an app list folder. With [linked] a home folder shows it, also while the app list
 * shows no category folders.
 */
class DrawerFolderApps(
    private val folderId: String,
    private val store: DrawerFolderStore,
    private val apps: () -> Array<AppInfo>,
    private val userInfo: (UserHandle) -> UserIconInfo,
    private val order: Comparator<AppInfo>,
    private val canEdit: () -> Boolean,
    private val linked: Boolean = false,
) : FolderApps {

    constructor(
        launcher: Launcher,
        folderId: String,
        linked: Boolean = false,
    ) : this(
        folderId,
        DrawerFolderStore.INSTANCE.get(launcher),
        { launcher.appsView.appsStore.apps },
        { UserCache.INSTANCE.get(launcher).getUserInfo(it) },
        AppInfoComparator(launcher),
        { Utilities.isWorkspaceEditAllowed(launcher) },
        linked,
    )

    private fun folder() =
        store.folder(folderId)?.takeIf { linked || it.category == null || store.showsCategories() }

    private fun listed() = apps().filterNot { userInfo(it.user).isPrivate }

    override val title: CharSequence?
        get() = folder()?.title

    override fun rows(): List<FolderApps.Row> {
        val folder = folder() ?: return emptyList()
        val all = listed()
        val resolved = store.resolve(all).folders
        val shown =
            if (linked) store.resolveAutomatic(folderId, all)
            else resolved.find { it.folder.id == folderId }
        val inFolder = shown?.apps?.map { it.key }.orEmpty()
        val others = mutableMapOf<ComponentKey, MutableList<String>>()
        for (other in resolved) {
            val name = other.folder.title
            if (other.folder.id == folderId || name.isNullOrBlank()) continue
            other.apps.forEach { others.getOrPut(it.key) { mutableListOf() }.add(name) }
        }
        val ofKind = all.filter { userInfo(it.user).isWork == folder.work }
        return folderRows(ofKind, inFolder, order) { app, ticked ->
            FolderApps.Row(app, ticked, others[app.key].orEmpty(), isPaused(app, userInfo))
        }
    }

    override fun apply(
        atOpen: Set<ComponentKey>,
        ticked: List<ComponentKey>,
        done: Consumer<FolderApps.Result>,
    ) {
        if (folder() == null || !canEdit()) {
            done.accept(FolderApps.Result.Failed)
            return
        }
        val toggles = toggles(atOpen, ticked, apps(), userInfo)
        if (toggles.added.isEmpty() && toggles.removed.isEmpty()) {
            done.accept(FolderApps.Result.Updated)
            return
        }
        // The store keeps every app that is not passed as shown, so pass the toggled ones only.
        // [done] of the store runs after its commit, when this is already set.
        var gone: Removed? = null
        gone =
            store.setApps(folderId, toggles.removed, toggles.added.map { it.key }) { success ->
                // Without category folders the store does not know which apps are left.
                val snapshot =
                    gone.takeUnless {
                        linked &&
                            store.resolveAutomatic(folderId, listed())?.apps?.isNotEmpty() == true
                    }
                done.accept(
                    when {
                        !success -> FolderApps.Result.Failed
                        snapshot != null -> FolderApps.Result.Removed(snapshot)
                        else -> FolderApps.Result.Updated
                    }
                )
            }
    }
}
