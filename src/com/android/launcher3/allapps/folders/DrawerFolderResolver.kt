/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.LabelComparator
import com.android.launcher3.util.UserIconInfo

class UserLookup(private val profiles: List<UserIconInfo>) {
    private val clones = profiles.filter { it.isCloned }
    private val work = profiles.filter { it.isWork }

    fun app(key: ComponentKey): FolderApp? {
        val info = profiles.find { it.user == key.user } ?: return null
        val type =
            when {
                info.isMain -> UserType.MAIN
                info.isWork -> UserType.WORK
                info.isCloned -> UserType.CLONE
                else -> return null
            }
        return FolderApp(key.componentName, info.userSerial, type)
    }

    fun key(app: FolderApp): ComponentKey? {
        val profile =
            when (app.type) {
                UserType.MAIN -> profiles.singleOrNull { it.isMain }
                UserType.WORK -> work.find { it.userSerial == app.serial }
                UserType.CLONE ->
                    clones.find { it.userSerial == app.serial } ?: clones.singleOrNull()
            } ?: return null
        return ComponentKey(app.component, profile.user)
    }

    internal fun normalize(folders: List<DrawerFolder>, afterRestore: Boolean): List<DrawerFolder> {
        val replacement = work.singleOrNull()?.takeIf { afterRestore }
        val seen = mutableSetOf<FolderApp>()
        return folders.mapNotNull { folder ->
            val apps =
                folder.apps.mapNotNull { stored ->
                    val app =
                        if (
                            replacement != null &&
                                stored.type == UserType.WORK &&
                                profiles.none { it.userSerial == stored.serial }
                        ) {
                            stored.copy(serial = replacement.userSerial)
                        } else stored
                    // A fallback profile can stand in for several temporarily absent users.
                    app.takeIf(seen::add)
                }
            if (apps.isEmpty()) null else folder.copy(apps = apps)
        }
    }
}

object DrawerFolderResolver {
    class Resolved(val folder: DrawerFolder, val apps: List<AppInfo>)

    class Result(val folders: List<Resolved>, val loose: List<AppInfo>)

    @JvmStatic
    fun resolve(folders: List<DrawerFolder>, apps: List<AppInfo>, users: UserLookup): Result {
        return result(folders, apps, matches(folders, apps, users))
    }

    internal fun result(
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        matches: MutableMap<FolderApp, AppInfo>,
    ): Result {
        val assigned = matches.values.toSet()
        val comparator = LabelComparator()
        val resolved =
            folders
                .mapNotNull { folder ->
                    val contents = folder.apps.mapNotNull { matches.remove(it) }
                    if (contents.isEmpty()) null else Resolved(folder, contents)
                }
                .sortedWith { a, b ->
                    comparator.compare(a.folder.title.orEmpty(), b.folder.title.orEmpty())
                }
        return Result(resolved, apps.filterNot { it in assigned })
    }

    internal fun matches(
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        users: UserLookup,
    ): MutableMap<FolderApp, AppInfo> {
        val byKey =
            apps
                .mapNotNull { app -> app.componentName?.let { ComponentKey(it, app.user) to app } }
                .toMap()
        val packages = byKey.keys.groupBy { it.componentName.packageName to it.user }
        val matches = mutableMapOf<FolderApp, AppInfo>()
        val claimed = mutableSetOf<ComponentKey>()
        val stored = folders.flatMap { it.apps }.associateWith { users.key(it) }
        // Reserve exact matches across all folders before trying renamed activities.
        for ((app, key) in stored) {
            if (key != null && key in byKey && claimed.add(key)) matches[app] = byKey.getValue(key)
        }
        for ((app, key) in stored) {
            if (key == null || key in byKey) continue
            val only = packages[app.component.packageName to key.user]?.singleOrNull() ?: continue
            if (claimed.add(only)) matches[app] = byKey.getValue(only)
        }
        return matches
    }
}
