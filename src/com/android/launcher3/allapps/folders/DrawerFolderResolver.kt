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
            val apps = folder.apps.map(::relink).distinct()
            val excluded = folder.excluded.map(::relink).distinct()
            folder.copy(apps = apps, excluded = excluded).takeIf { it.isKept }
        }
    }
}

/** The apps there are now. */
internal class InstalledApps(val all: List<AppInfo>) {
    private val byKey =
        all.mapNotNull { app -> app.componentName?.let { ComponentKey(it, app.user) to app } }
            .toMap()
    private val byPackage =
        byKey.entries.groupBy({ it.key.componentName.packageName to it.key.user }, { it.value })

    operator fun get(key: ComponentKey): AppInfo? = byKey[key]

    /** The app of [key] or, if its activity was renamed, the only one of its package. */
    fun find(key: ComponentKey): AppInfo? =
        byKey[key] ?: byPackage[key.componentName.packageName to key.user]?.singleOrNull()
}

/** An app can be in several folders. The loose apps are those in none of the shown folders. */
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

    /** Without [categories] there are no automatic folders, and their entries hold no app. */
    @JvmStatic
    fun resolve(
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        users: UserLookup,
        categories: CategorySource? = null,
    ): Result {
        val installed = InstalledApps(apps)
        val comparator = LabelComparator()
        val own =
            folders
                .filter { it.category == null }
                .map { Resolved(it, stored(it, installed, users)) }
                .filter { it.apps.isNotEmpty() }
                .sortedWith { a, b ->
                    comparator.compare(a.folder.title.orEmpty(), b.folder.title.orEmpty())
                }
        val automatic =
            if (categories == null) emptyList()
            else
                automatic(folders, installed, users, categories)
                    // One app of a category alone makes no folder, unless the user took the others
                    // out: they could not be put back without the folder.
                    .filter {
                        it.added.isNotEmpty() ||
                            it.sorted.size >= 2 ||
                            (it.sorted.isNotEmpty() && it.folder.excluded.isNotEmpty())
                    }
                    .map { it.resolved() }
        val shown = own + automatic
        val held = shown.flatMap { it.apps }.toSet()
        return Result(shown, apps.filterNot { it in held })
    }

    /**
     * The folder of [id] with all the apps it has now, however few those are, or null if there is
     * no such folder.
     */
    internal fun resolveFolder(
        id: String,
        folders: List<DrawerFolder>,
        apps: List<AppInfo>,
        users: UserLookup,
        categories: CategorySource,
    ): Resolved? {
        val entry = folders.find { it.id == id } ?: DrawerFolder.unchanged(id) ?: return null
        val installed = InstalledApps(apps)
        val category = entry.category ?: return Resolved(entry, stored(entry, installed, users))
        return automatic(folders, installed, users, categories)
            .find { it.folder.id == id }
            ?.resolved() ?: Resolved(titled(entry, categories.label(category)), emptyList())
    }

    private fun titled(entry: DrawerFolder, label: String) =
        if (entry.manualTitle) entry else entry.copy(title = label)

    private fun automatic(
        folders: List<DrawerFolder>,
        installed: InstalledApps,
        users: UserLookup,
        categories: CategorySource,
    ): List<Automatic> {
        val entries = folders.filter { it.category != null }.associateBy { it.id }
        val sorted = mutableMapOf<String, List<AppInfo>>()
        val found = mutableMapOf<String, DrawerFolder>()
        // Work apps have folders of their own. Apps of other profiles have none.
        installed.all
            .mapNotNull { info ->
                val key = info.componentName?.let { ComponentKey(it, info.user) }
                key?.let(users::app)?.let { (it.type == UserType.WORK) to info }
            }
            .groupBy({ it.first }, { it.second })
            .forEach { (work, kind) ->
                categories.sort(kind).forEach { (category, members) ->
                    val id = DrawerFolder.automaticId(category, work)
                    found[id] = entries[id] ?: requireNotNull(DrawerFolder.unchanged(id))
                    sorted[id] = members
                }
            }
        return (entries + found)
            .values
            .map { entry ->
                val label = categories.label(requireNotNull(entry.category))
                val added = stored(entry, installed, users)
                val removed =
                    entry.excluded.mapNotNull { app -> users.key(app)?.let(installed::find) }
                val left = sorted[entry.id].orEmpty() - (added + removed).toSet()
                Automatic(titled(entry, label), label, left, added)
            }
            .sortedWith(compareBy<Automatic> { it.label }.thenBy { it.folder.work })
    }

    /** The apps in [DrawerFolder.apps], each once, even if several entries stand for it. */
    private fun stored(
        folder: DrawerFolder,
        installed: InstalledApps,
        users: UserLookup,
    ): List<AppInfo> {
        val keys = folder.apps.mapNotNull(users::key)
        val exact = keys.mapNotNull { installed[it] }.toSet()
        // An exact match sets the place of the app, not the old name of its activity.
        return keys
            .mapNotNull { key -> installed[key] ?: installed.find(key)?.takeIf { it !in exact } }
            .distinct()
    }
}
