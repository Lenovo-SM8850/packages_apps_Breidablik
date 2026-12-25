/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.os.UserHandle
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
        fun relink(stored: FolderApp) =
            if (
                replacement != null &&
                    stored.type == UserType.WORK &&
                    profiles.none { it.userSerial == stored.serial }
            ) {
                stored.copy(serial = replacement.userSerial)
            } else stored
        return folders.mapNotNull { folder ->
            // A fallback profile can stand in for several temporarily absent users.
            val apps = folder.apps.map(::relink).filter(seen::add)
            val excluded = folder.excluded.map(::relink).distinct()
            folder.copy(apps = apps, excluded = excluded).takeIf { it.isKept }
        }
    }
}

object DrawerFolderResolver {
    class Resolved(val folder: DrawerFolder, val apps: List<AppInfo>)

    class Result(val folders: List<Resolved>, val loose: List<AppInfo>)

    /** An automatic folder with the apps its category gives it and those added by hand. */
    private class Automatic(
        val folder: DrawerFolder,
        val label: String,
        val sorted: List<AppInfo>,
        val added: List<AppInfo>,
    ) {
        fun resolved() = Resolved(folder, sorted + added)
    }

    /** Without [categories] there are no automatic folders, and their entries claim no app. */
    @JvmStatic
    fun resolve(
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        users: UserLookup,
        categories: CategorySource? = null,
    ): Result {
        val used = if (categories == null) folders.filter { it.category == null } else folders
        return result(used, apps, matches(used, apps, users), users, categories)
    }

    /** User folders claim their apps first, then added apps, then categories take the rest. */
    internal fun result(
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        matches: MutableMap<FolderApp, AppInfo>,
        users: UserLookup,
        categories: CategorySource?,
    ): Result {
        val assigned = matches.values.toMutableSet()
        val comparator = LabelComparator()
        val resolved =
            folders
                .filter { it.category == null }
                .mapNotNull { folder ->
                    val contents = folder.apps.mapNotNull { matches.remove(it) }
                    if (contents.isEmpty()) null else Resolved(folder, contents)
                }
                .sortedWith { a, b ->
                    comparator.compare(a.folder.title.orEmpty(), b.folder.title.orEmpty())
                }
        if (categories == null) return Result(resolved, apps.filterNot { it in assigned })
        val rest = apps.filterNot { it in assigned }
        val automatic =
            automatic(folders, apps, rest, matches, users, categories)
                // One app of a category alone stays loose, unless the user took the others out:
                // they
                // could not be put back without the folder.
                .filter {
                    it.added.isNotEmpty() ||
                        it.sorted.size >= 2 ||
                        (it.sorted.isNotEmpty() && it.folder.excluded.isNotEmpty())
                }
                .map { it.resolved() }
        automatic.forEach { assigned.addAll(it.apps) }
        return Result(resolved + automatic, apps.filterNot { it in assigned })
    }

    /**
     * The automatic folder of [id] with all the apps it has now, however few those are, or null if
     * [id] is not one of an automatic folder.
     */
    internal fun resolveAutomatic(
        id: String,
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        users: UserLookup,
        categories: CategorySource,
    ): Resolved? {
        val entry = folders.find { it.id == id } ?: DrawerFolder.unchanged(id) ?: return null
        val category = entry.category ?: return null
        val matches = matches(folders, apps, users)
        val assigned = matches.values.toSet()
        val rest = apps.filterNot { it in assigned }
        return automatic(folders, apps, rest, matches, users, categories)
            .find { it.folder.id == id }
            ?.resolved() ?: Resolved(titled(entry, categories.label(category)), emptyList())
    }

    private fun titled(entry: DrawerFolder, label: String) =
        if (entry.manualTitle) entry else entry.copy(title = label)

    private fun automatic(
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        rest: List<AppInfo>,
        matches: MutableMap<FolderApp, AppInfo>,
        users: UserLookup,
        categories: CategorySource,
    ): List<Automatic> {
        val entries = folders.filter { it.category != null }.associateBy { it.id }
        val excluded = excluded(folders, apps, users)
        val sorted = mutableMapOf<String, List<AppInfo>>()
        val found = mutableMapOf<String, DrawerFolder>()
        // Work apps have folders of their own. Apps of other profiles have none.
        rest
            .mapNotNull { info ->
                val key = info.componentName?.let { ComponentKey(it, info.user) }
                key?.let(users::app)?.let { (it.type == UserType.WORK) to info }
            }
            .groupBy({ it.first }, { it.second })
            .forEach { (work, kind) ->
                categories.sort(kind).forEach { (category, members) ->
                    val id = DrawerFolder.automaticId(category, work)
                    val entry = entries[id] ?: requireNotNull(DrawerFolder.unchanged(id))
                    val removed = entry.excluded.mapNotNull { excluded[it] }.toSet()
                    found[id] = entry
                    sorted[id] =
                        members.filterNot {
                            ComponentKey(requireNotNull(it.componentName), it.user) in removed
                        }
                }
            }
        return (entries + found)
            .values
            .map { entry ->
                val label = categories.label(requireNotNull(entry.category))
                val added = entry.apps.mapNotNull { matches.remove(it) }
                Automatic(titled(entry, label), label, sorted[entry.id].orEmpty(), added)
            }
            .sortedWith(compareBy<Automatic> { it.label }.thenBy { it.folder.work })
    }

    private fun byKey(apps: List<AppInfo>): Map<ComponentKey, AppInfo> =
        apps
            .mapNotNull { app -> app.componentName?.let { ComponentKey(it, app.user) to app } }
            .toMap()

    private fun packages(
        keys: Set<ComponentKey>
    ): Map<Pair<String, UserHandle>, List<ComponentKey>> =
        keys.groupBy { it.componentName.packageName to it.user }

    /** Where the apps taken out of automatic folders are now, following renamed activities. */
    internal fun excluded(
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        users: UserLookup,
    ): Map<FolderApp, ComponentKey> {
        val stored = folders.flatMap { it.excluded }
        if (stored.isEmpty()) return emptyMap()
        val byKey = byKey(apps)
        val packages = packages(byKey.keys)
        return stored
            .mapNotNull { app ->
                val key = users.key(app) ?: return@mapNotNull null
                val now =
                    if (key in byKey) key
                    else {
                        packages[app.component.packageName to key.user]?.singleOrNull() ?: key
                    }
                app to now
            }
            .toMap()
    }

    internal fun matches(
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        users: UserLookup,
    ): MutableMap<FolderApp, AppInfo> {
        val byKey = byKey(apps)
        val packages = packages(byKey.keys)
        val matches = mutableMapOf<FolderApp, AppInfo>()
        val claimed = mutableSetOf<ComponentKey>()
        val stored =
            folders
                .sortedBy { it.category != null }
                .flatMap { it.apps }
                .associateWith { users.key(it) }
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
