/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.DRAWER_CATEGORY_FOLDERS
import com.android.launcher3.LauncherPrefs.Companion.DRAWER_FOLDERS
import com.android.launcher3.LauncherPrefs.Companion.UNREADABLE_DRAWER_FOLDERS
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
import com.android.launcher3.allapps.AppDrawerStyle
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.flowerpot.Flowerpot
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.DaggerSingletonObject
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.SafeCloseable
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executor
import java.util.function.Consumer
import javax.inject.Inject

class Removed internal constructor(val folder: DrawerFolder, val index: Int)

/** What a [DrawerFolderStore] held at one time. For use on one thread at a time. */
class DrawerFolderSnapshot
internal constructor(
    private val folders: List<DrawerFolder>,
    private val users: UserLookup,
    source: CategorySource,
) {
    /** Sorting is slow, and every folder needs the same apps sorted. */
    private val categories: CategorySource =
        object : CategorySource by source {
            private val sorted = mutableMapOf<List<AppInfo>, Map<String, List<AppInfo>>>()

            override fun sort(apps: List<AppInfo>): Map<String, List<AppInfo>> =
                sorted.getOrPut(apps) { source.sort(apps) }
        }

    /** See [DrawerFolderStore.resolveAutomatic]. */
    fun resolveAutomatic(id: String, apps: List<AppInfo>): DrawerFolderResolver.Resolved? =
        DrawerFolderResolver.resolveAutomatic(id, folders, apps, users, categories)
}

@LauncherAppSingleton
@MainThread
class DrawerFolderStore
@VisibleForTesting
constructor(
    private val context: Context,
    private val storage: () -> SharedPreferences,
    private val deviceStorage: () -> SharedPreferences,
    private val users: () -> UserLookup,
    private val model: Executor,
    private val main: Executor,
    loadCategories: (() -> Flowerpot.Manager)? = null,
    afterRestore: Boolean = false,
    private val categorySource: CategorySource = DrawerCategories(context),
) {
    @VisibleForTesting
    @JvmOverloads
    constructor(
        context: Context,
        prefs: SharedPreferences,
        device: SharedPreferences,
        users: () -> UserLookup,
        afterRestore: Boolean,
        model: Executor,
        main: Executor,
        categorySource: CategorySource = DrawerCategories(context),
    ) : this(
        context,
        { prefs },
        { device },
        users,
        model,
        main,
        afterRestore = afterRestore,
        categorySource = categorySource,
    )

    @Inject
    @Suppress("DEPRECATION")
    constructor(
        @ApplicationContext context: Context,
        prefs: LauncherPrefs,
        cache: UserCache,
    ) : this(
        context,
        { prefs.backedUpPrefs },
        { prefs.devicePrefs },
        {
            val state = cache.userManagerState
            UserLookup(state.userProfiles.map(state::getUserInfo))
        },
        MODEL_EXECUTOR,
        MAIN_EXECUTOR,
        { Flowerpot.Manager.getInstance(context) },
    )

    private val listeners = mutableSetOf<Runnable>()
    private val visible = mutableMapOf<FolderApp, ComponentKey>()
    // The apps of the last resolve, and of those the ones an automatic folder took by category.
    private val known = mutableMapOf<ComponentKey, AppInfo>()
    private val sorted = mutableMapOf<ComponentKey, String>()
    private val key = DRAWER_FOLDERS.sharedPrefKey
    private var loadedText: String? = null
    private var unreadable = false
    private var partial = false
    private var loadedStorage: SharedPreferences? = null
    @Volatile private var categories: Flowerpot.Manager? = null
    var folders: List<DrawerFolder> = emptyList()
        get() {
            if (pendingWrites.isEmpty() && storage() !== loadedStorage) load()
            return field
        }
        private set

    private val pendingWrites = ArrayDeque<Write>()

    init {
        if (loadCategories != null) {
            model.execute {
                val manager = loadCategories()
                manager.getAllPots().forEach { it.ensureLoaded() }
                categories = manager
            }
        }
        load(afterRestore)
    }

    private fun load(afterRestore: Boolean = false): Boolean {
        val prefs = storage()
        val device = deviceStorage()
        val raw = prefs.getString(key, "").orEmpty()
        val relink = afterRestore || device.getBoolean(RELINK_PENDING.sharedPrefKey, false)
        if (prefs === loadedStorage && raw == loadedText && !relink) return !unreadable
        if (prefs !== loadedStorage) {
            visible.clear()
            known.clear()
            sorted.clear()
        }
        loadedStorage = prefs
        loadedText = raw
        partial = false
        val decoded = FolderJson.decode(raw) { partial = true }
        unreadable = decoded == null
        if (decoded == null || partial) {
            model.execute {
                device.edit().putString(UNREADABLE_DRAWER_FOLDERS.sharedPrefKey, raw).commit()
            }
        }
        if (decoded == null) {
            folders = emptyList()
            return false
        }
        val lookup = users()
        folders = snapshot(lookup.normalize(decoded, false))
        if (relink) publish(lookup.normalize(decoded, true), null, true)
        return true
    }

    fun addListener(listener: Runnable): SafeCloseable {
        listeners.add(listener)
        return SafeCloseable { listeners.remove(listener) }
    }

    /** Whether the app list makes folders for categories. The paged style has no folders. */
    fun showsCategories(): Boolean =
        LauncherPrefs.get(context).get(DRAWER_CATEGORY_FOLDERS) &&
            !AppDrawerStyle.isVerticalPaged(AppDrawerStyle.get(context))

    /** Keep renamed activity matches for subsequent edits, separately for each profile. */
    fun resolve(apps: List<AppInfo>): DrawerFolderResolver.Result {
        val lookup = users()
        val profiles = apps.map { it.user }.toSet()
        visible.entries.removeAll { it.value.user in profiles }
        known.keys.removeAll { it.user in profiles }
        sorted.keys.removeAll { it.user in profiles }
        apps.forEach { info ->
            info.componentName?.let { known[ComponentKey(it, info.user)] = info }
        }
        val categories = categorySource.takeIf { showsCategories() }
        val used = if (categories == null) folders.filter { it.category == null } else folders
        val matches = DrawerFolderResolver.matches(used, apps, lookup)
        matches.forEach { (app, info) ->
            visible[app] = ComponentKey(requireNotNull(info.targetComponent), info.user)
        }
        DrawerFolderResolver.excluded(used, apps, lookup).forEach { (app, key) ->
            visible.putIfAbsent(app, key)
        }
        val result = DrawerFolderResolver.result(used, apps, matches, lookup, categories)
        for (resolved in result.folders) {
            if (resolved.folder.category == null) continue
            val added = resolved.folder.apps.mapNotNull { lookup.current(it) }.toSet()
            resolved.apps.forEach { info ->
                val key = ComponentKey(requireNotNull(info.componentName), info.user)
                if (key !in added) sorted[key] = resolved.folder.id
            }
        }
        return result
    }

    /** The folder of [id] with its current name. An automatic folder needs no entry for this. */
    fun folder(id: String): DrawerFolder? {
        val folder = entry(id) ?: return null
        val category = folder.category ?: return folder
        return if (folder.manualTitle) folder
        else folder.copy(title = categorySource.label(category))
    }

    /**
     * The automatic folder of [id] made from [apps], even if the app list shows no category
     * folders. Its apps are all it has now, which can be one or none.
     */
    fun resolveAutomatic(id: String, apps: List<AppInfo>): DrawerFolderResolver.Resolved? =
        snapshot().resolveAutomatic(id, apps)

    /** The folders as they are now, to be resolved on another thread. */
    fun snapshot() = DrawerFolderSnapshot(folders, users(), categorySource)

    private fun entry(id: String): DrawerFolder? =
        folders.find { it.id == id } ?: DrawerFolder.unchanged(id)

    private fun categoryOf(app: ComponentKey): String? =
        known[app]?.let { categorySource.sort(listOf(it)).keys.firstOrNull() }

    private fun UserLookup.current(app: FolderApp): ComponentKey? {
        val exact = this.key(app) ?: return null
        return visible[app]?.takeIf { it.user == exact.user } ?: exact
    }

    fun folderOf(app: ComponentKey): DrawerFolder? {
        val lookup = users()
        val categorized = showsCategories()
        val holder =
            folders.find { folder ->
                (categorized || folder.category == null) &&
                    folder.apps.any { lookup.current(it) == app }
            }
        if (holder != null) return if (holder.category == null) holder else folder(holder.id)
        if (!categorized) return null
        val automatic = sorted[app]?.let(::folder) ?: return null
        return automatic.takeIf { it.excluded.none { removed -> lookup.current(removed) == app } }
    }

    fun canHold(app: ItemInfo): Boolean {
        val component = app.targetComponent ?: return false
        return app.itemType == ITEM_TYPE_APPLICATION &&
            users().app(ComponentKey(component, app.user)) != null
    }

    /** Whether the folder of [folderId] can take [app] now. A folder has apps of one kind only. */
    fun accepts(folderId: String, app: ItemInfo): Boolean {
        if (!canHold(app) || !ready(null)) return false
        val folder = entry(folderId) ?: return false
        val key = app.componentKey ?: return false
        return (users().app(key)?.type == UserType.WORK) == folder.work
    }

    /** The folders that [app] can be moved to: those of its kind that show one of [apps] now. */
    fun foldersFor(app: ComponentKey, apps: List<AppInfo>): List<DrawerFolder> {
        val work = users().app(app)?.type == UserType.WORK
        return resolve(apps).folders.map { it.folder }.filter { it.work == work }
    }

    private fun automaticName(apps: List<FolderApp>): String {
        val manager = categories ?: return context.getString(R.string.default_new_folder_name)
        return apps
            .mapNotNull { manager.categoryOf(it.component.packageName) }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key ?: context.getString(R.string.default_new_folder_name)
    }

    /** Returned folders and undo snapshots are provisional until [done] reports success. */
    @JvmOverloads
    fun create(app: ComponentKey, done: Consumer<Boolean>? = null): DrawerFolder? {
        if (!ready(done)) return null
        val lookup = users()
        val stored = lookup.app(app) ?: return reject(done)
        val apps = listOf(stored)
        val folder =
            DrawerFolder(
                UUID.randomUUID().toString(),
                automaticName(apps),
                false,
                FolderInfo.COLOR_DEFAULT,
                stored.type == UserType.WORK,
                apps,
            )
        publish(without(setOf(app), lookup) + folder, done)
        return folder
    }

    @JvmOverloads
    fun addApp(folderId: String, app: ComponentKey, done: Consumer<Boolean>? = null) {
        setApps(folderId, emptySet(), listOf(app), done)
    }

    @JvmOverloads
    fun removeApp(app: ComponentKey, done: Consumer<Boolean>? = null): Removed? {
        if (!ready(done)) return null
        val folder = folderOf(app) ?: return reject(done)
        return setApps(folder.id, setOf(app), emptyList(), done)
    }

    private fun without(keys: Set<ComponentKey>, lookup: UserLookup): List<DrawerFolder> =
        folders.mapNotNull { folder ->
            val kept = folder.apps.filterNot { lookup.current(it) in keys }
            folder.copy(apps = kept).takeIf { it.isKept }
        }

    /**
     * Takes the apps of [shown] that are not in [ticked] out of the folder and adds those of
     * [ticked]. Returns what [restore] needs if this emptied the folder.
     */
    @JvmOverloads
    fun setApps(
        folderId: String,
        shown: Set<ComponentKey>,
        ticked: List<ComponentKey>,
        done: Consumer<Boolean>? = null,
    ): Removed? {
        if (!ready(done)) return null
        val folder = entry(folderId) ?: return reject(done)
        val lookup = users()
        val selected = ticked.toSet()
        val kept =
            folder.apps.filter {
                val key = lookup.current(it)
                key !in shown || key in selected
            }
        val existing = kept.mapNotNull { lookup.current(it) }.toSet()
        val additions = selected - existing
        val added =
            additions.map {
                val app = lookup.app(it) ?: return reject(done)
                if ((app.type == UserType.WORK) != folder.work) return reject(done)
                it to app
            }
        if (folder.category == null) {
            val apps = kept + added.map { it.second }
            // An empty result has no additions, so undo only needs this folder and its position.
            if (apps.isEmpty()) return remove(folderId, done)
            publish(replaced(without(additions, lookup), folder.copy(apps = apps)), done)
            return null
        }
        val removed = shown - selected
        val excluded = folder.excluded.filterNot { lookup.current(it) in selected }.toMutableList()
        for (key in removed) {
            // Without this an added app of the category would stay in the folder.
            val byHand = folder.apps.any { lookup.current(it) == key }
            if (byHand && categoryOf(key) != folder.category) continue
            val app = lookup.app(key) ?: return reject(done)
            if (app !in excluded) excluded.add(app)
        }
        // An app of the category needs no place in [DrawerFolder.apps].
        val apps = kept + added.filter { categoryOf(it.first) != folder.category }.map { it.second }
        val emptied =
            removed.isNotEmpty() &&
                additions.isEmpty() &&
                // Added apps that are not installed now do not show the folder.
                apps.none { lookup.current(it) in known } &&
                sorted.none { (key, id) ->
                    id == folderId && key !in removed && excluded.none { lookup.current(it) == key }
                }
        val index = folders.indexOfFirst { it.id == folderId }
        val undo = if (emptied) Removed(folder, if (index < 0) folders.size else index) else null
        val changed = folder.copy(apps = apps, excluded = excluded)
        publish(replaced(without(additions, lookup), changed), done)
        return undo
    }

    private fun replaced(list: List<DrawerFolder>, folder: DrawerFolder): List<DrawerFolder> =
        if (list.any { it.id == folder.id }) list.map { if (it.id == folder.id) folder else it }
        else list + folder

    @JvmOverloads
    fun rename(folderId: String, title: String?, manual: Boolean, done: Consumer<Boolean>? = null) {
        update(folderId, done) { folder ->
            if (folder.category != null) {
                // Without a name of its own the folder follows the name of its category.
                val typed =
                    manual &&
                        !title.isNullOrBlank() &&
                        title.trim() != categorySource.label(folder.category)
                folder.copy(title = title.takeIf { typed }, manualTitle = typed)
            } else if (title.isNullOrBlank()) {
                folder.copy(
                    title = automaticName(folder.apps.filter { it in visible }),
                    manualTitle = false,
                )
            } else folder.copy(title = title, manualTitle = manual)
        }
    }

    @JvmOverloads
    fun setColor(folderId: String, color: Int, done: Consumer<Boolean>? = null) {
        if (color !in 0 until FolderInfo.COLOR_COUNT) {
            reject(done)
            return
        }
        update(folderId, done) { it.copy(color = color) }
    }

    private fun update(
        id: String,
        done: Consumer<Boolean>?,
        change: (DrawerFolder) -> DrawerFolder,
    ) {
        if (!ready(done)) return
        val folder = entry(id)
        if (folder == null) {
            reject(done)
            return
        }
        publish(replaced(folders, change(folder)), done)
    }

    @JvmOverloads
    fun remove(folderId: String, done: Consumer<Boolean>? = null): Removed? {
        if (!ready(done)) return null
        val index = folders.indexOfFirst { it.id == folderId }
        if (index < 0) return reject(done)
        val removed = Removed(folders[index], index)
        publish(folders - removed.folder, done)
        return removed
    }

    @JvmOverloads
    fun restore(removed: Removed, done: Consumer<Boolean>? = null) {
        if (!ready(done)) return
        val lookup = users()
        val automatic = removed.folder.category != null
        // The entry of an emptied automatic folder can still be there, and is replaced.
        val others = folders.filterNot { automatic && it.id == removed.folder.id }
        val occupied = others.flatMap { it.apps }.toSet()
        val keys = occupied.mapNotNull { lookup.current(it) }.toSet()
        val apps = removed.folder.apps.filterNot { it in occupied || lookup.current(it) in keys }
        if (!automatic && (apps.isEmpty() || folders.any { it.id == removed.folder.id })) {
            reject(done)
            return
        }
        val next = others.toMutableList()
        next.add(removed.index.coerceAtMost(next.size), removed.folder.copy(apps = apps))
        publish(next, done)
    }

    private fun ready(done: Consumer<Boolean>?): Boolean {
        if (pendingWrites.isNotEmpty() || load()) return true
        reject(done)
        return false
    }

    private fun reject(done: Consumer<Boolean>?): Nothing? {
        done?.accept(false)
        return null
    }

    private fun snapshot(list: List<DrawerFolder>): List<DrawerFolder> =
        Collections.unmodifiableList(
            list.map {
                it.copy(
                    apps = Collections.unmodifiableList(it.apps),
                    excluded = Collections.unmodifiableList(it.excluded),
                )
            }
        )

    private class Write(
        val before: List<DrawerFolder>,
        val after: List<DrawerFolder>,
        val callbacks: MutableList<Consumer<Boolean>>,
        val relink: Boolean,
    )

    private fun publish(
        changed: List<DrawerFolder>,
        done: Consumer<Boolean>?,
        relink: Boolean = false,
    ) {
        val next = changed.filter { it.isKept }
        if (!relink && next == folders) {
            if (done != null) pendingWrites.lastOrNull()?.callbacks?.add(done) ?: done.accept(true)
            return
        }
        val write = Write(folders, snapshot(next), listOfNotNull(done).toMutableList(), relink)
        pendingWrites.addLast(write)
        folders = write.after
        if (pendingWrites.size == 1) commit(write)
        listeners.toList().forEach { it.run() }
    }

    private fun commit(write: Write) {
        val expected = loadedText
        val source = loadedStorage
        val preserve = partial
        model.execute {
            val prefs = storage()
            val device = deviceStorage()
            val previous = prefs.getString(key, null)
            val changed = write.before != write.after
            val encoded =
                if (changed) {
                    runCatching { FolderJson.encode(write.after) }.getOrNull()
                } else expected
            val unchanged = prefs === source && previous.orEmpty() == expected
            val success =
                unchanged &&
                    encoded != null &&
                    runCatching {
                            if (changed && preserve) {
                                val backup =
                                    device
                                        .edit()
                                        .putString(
                                            UNREADABLE_DRAWER_FOLDERS.sharedPrefKey,
                                            previous,
                                        )
                                check(backup.commit())
                            }
                            if (changed) check(prefs.edit().putString(key, encoded).commit())
                            if (write.relink)
                                check(device.edit().remove(RELINK_PENDING.sharedPrefKey).commit())
                            true
                        }
                        .getOrDefault(false)
            // SharedPreferences changes its in-memory map even when the disk write fails.
            if (unchanged && !success) {
                if (write.relink)
                    runCatching {
                        device.edit().putBoolean(RELINK_PENDING.sharedPrefKey, true).commit()
                    }
                runCatching { prefs.edit().putString(key, previous).commit() }
            }
            main.execute {
                pendingWrites.removeFirst()
                if (success) {
                    loadedText = encoded
                    if (changed) partial = false
                    pendingWrites.firstOrNull()?.let(::commit)
                } else {
                    // Later snapshots depend on this failed edit and cannot be committed.
                    pendingWrites.forEach { write.callbacks.addAll(it.callbacks) }
                    pendingWrites.clear()
                    folders = write.before
                    if (!unchanged) load()
                    listeners.toList().forEach { it.run() }
                }
                write.callbacks.forEach { it.accept(success) }
            }
        }
    }

    companion object {
        @JvmField
        val RELINK_PENDING = LauncherPrefs.nonRestorableItem("drawer_folder_relink_pending", false)

        @JvmField val INSTANCE = DaggerSingletonObject(LauncherAppComponent::getDrawerFolderStore)
    }
}
