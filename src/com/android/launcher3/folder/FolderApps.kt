/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.os.UserHandle
import com.android.launcher3.allapps.folders.Removed as RemovedFolder
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_QUIET_USER
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_SUSPENDED
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.UserIconInfo
import java.util.function.Consumer

/** The apps of one folder, for a screen that lets the user choose them. */
interface FolderApps {

    /**
     * An app to choose. [ticked] tells whether the folder holds it, [otherFolders] names the other
     * app list folders that do. A [paused] app is never removed.
     */
    data class Row(
        val app: AppInfo,
        val ticked: Boolean,
        val otherFolders: List<String>,
        val paused: Boolean,
    )

    sealed interface Result {
        /** The change is stored, or there was nothing to change. */
        data object Updated : Result

        /** No app was left, so the app list folder is gone. [folder] can restore it. */
        class Removed(val folder: RemovedFolder) : Result

        data object Failed : Result
    }

    val title: CharSequence?

    /** The apps in the folder in folder order, then the others by name. Empty without folder. */
    fun rows(): List<Row>

    /**
     * Applies what the user toggled: the difference between [atOpen], the apps ticked when the
     * screen was opened, and [ticked]. Other changes of the folder since then are kept. [done] runs
     * once on the main thread, after the change is stored.
     */
    fun apply(atOpen: Set<ComponentKey>, ticked: List<ComponentKey>, done: Consumer<Result>)
}

internal val AppInfo.key: ComponentKey
    get() = ComponentKey(componentName, user)

internal fun isPaused(app: AppInfo, userInfo: (UserHandle) -> UserIconInfo): Boolean =
    app.runtimeStatusFlags and (FLAG_DISABLED_QUIET_USER or FLAG_DISABLED_SUSPENDED) != 0 &&
        userInfo(app.user).isWork

internal class Toggles(val added: List<AppInfo>, val removed: Set<ComponentKey>)

/** What the user ticked and unticked, as far as the [apps] there are now allow it. */
internal fun toggles(
    atOpen: Set<ComponentKey>,
    ticked: List<ComponentKey>,
    apps: Array<AppInfo>,
    userInfo: (UserHandle) -> UserIconInfo,
): Toggles {
    val present = apps.filterNot { userInfo(it.user).isPrivate }.associateBy { it.key }
    val selected = ticked.toSet()
    val added = selected.filterNot { it in atOpen }.mapNotNull { present[it] }
    // An app that is paused or missing now may only look unused.
    val removed =
        (atOpen - selected).filterTo(mutableSetOf()) { key ->
            present[key]?.let { !isPaused(it, userInfo) } == true
        }
    return Toggles(added, removed)
}

internal fun folderRows(
    apps: List<AppInfo>,
    inFolder: List<ComponentKey>,
    order: Comparator<AppInfo>,
    row: (AppInfo, Boolean) -> FolderApps.Row,
): List<FolderApps.Row> {
    val byKey = apps.associateBy { it.key }
    val held = inFolder.toSet()
    return inFolder.distinct().mapNotNull { byKey[it] }.map { row(it, true) } +
        apps.filterNot { it.key in held }.sortedWith(order).map { row(it, false) }
}
