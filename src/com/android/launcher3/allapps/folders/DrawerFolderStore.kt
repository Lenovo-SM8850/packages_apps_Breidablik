/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.DRAWER_CATEGORY_FOLDERS
import com.android.launcher3.LauncherPrefs.Companion.DRAWER_FOLDERS
import com.android.launcher3.LauncherPrefs.Companion.UNREADABLE_DRAWER_FOLDERS
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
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

/**
 * What brings back a folder that is gone. Whoever gets this ends the offer to do so, either with
 * [DrawerFolderStore.restore] or with [DrawerFolderStore.forget]. If a move emptied the folder,
 * [move] takes back both sides of it.
 */
class Removed
internal constructor(val folder: DrawerFolder, val index: Int, internal val move: Move? = null) {
    /** All folders before and after a move. */
    internal class Move(val before: List<DrawerFolder>, val after: List<DrawerFolder>)
}

/** An app is in [target] now. [removed] is set if that emptied the folder it came from. */
class Moved internal constructor(val target: DrawerFolder, val removed: Removed?)

/** What a [DrawerFolderStore] held at one time. For use on one thread at a time. */
class DrawerFolderSnapshot
internal constructor(
    private val folders: List<DrawerFolder>,
    private val users: UserLookup,
    source: CategorySource,
    internal val isComplete: Boolean,
    private val offered: Set<String>,
) {
    /** Sorting is slow, and every folder needs the same apps sorted. */
    private val categories: CategorySource =
        object : CategorySource by source {
            private val sorted = mutableMapOf<List<AppInfo>, Map<String, List<AppInfo>>>()

            override fun sort(apps: List<AppInfo>): Map<String, List<AppInfo>> =
                sorted.getOrPut(apps) { source.sort(apps) }
        }

    /** See [DrawerFolderStore.resolveFolder]. */
    fun resolveFolder(id: String, apps: List<AppInfo>): DrawerFolderResolver.Resolved? =
        DrawerFolderResolver.resolveFolder(id, folders, apps, users, categories)

    /**
     * Whether there is no user folder of [id] and none will come back. False while that is not
     * known, because the folders cannot be read.
     */
    fun isGone(id: String): Boolean =
        isComplete &&
            !DrawerFolder.isAutomaticId(id) &&
            id !in offered &&
            folders.none { it.id == id }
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
    // The apps of the last resolve, and the shown automatic folder that has them by category.
    private val known = mutableMapOf<ComponentKey, AppInfo>()
    private val sorted = mutableMapOf<ComponentKey, String>()
    // The removed user folders that undo is offered for.
    private val offered = mutableSetOf<String>()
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
                categorySource.addListener { main.execute { notifyListeners() } }
                categorySource.prepare()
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

    /** Whether the app list makes folders for categories. */
    fun showsCategories(): Boolean = LauncherPrefs.get(context).get(DRAWER_CATEGORY_FOLDERS)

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
        val installed = InstalledApps(apps)
        for (app in folders.flatMap { it.apps + it.excluded }) {
            val info = lookup.key(app)?.let(installed::find) ?: continue
            visible[app] = ComponentKey(requireNotNull(info.componentName), info.user)
        }
        val categories = categorySource.takeIf { showsCategories() }
        val result = DrawerFolderResolver.resolve(folders, apps, lookup, categories)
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
     * The folder of [id] made from [apps], even if the app list does not show it. Its apps are all
     * it has now, which can be one or none. Null if there is no such folder.
     */
    fun resolveFolder(id: String, apps: List<AppInfo>): DrawerFolderResolver.Resolved? =
        snapshot().resolveFolder(id, apps)

    /** The folders as they are now, to be resolved on another thread. */
    fun snapshot(): DrawerFolderSnapshot {
        val current = folders
        // Before the first unlock the preferences are those of another storage.
        val isUnlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true
        return DrawerFolderSnapshot(
            current,
            users(),
            categorySource,
            isUnlocked && !unreadable && !partial,
            offered.toSet(),
        )
    }

    private fun entry(id: String, list: List<DrawerFolder> = folders): DrawerFolder? =
        list.find { it.id == id } ?: DrawerFolder.unchanged(id)

    private fun categoryOf(app: ComponentKey): String? =
        known[app]?.let { categorySource.sort(listOf(it)).keys.firstOrNull() }

    private fun UserLookup.current(app: FolderApp): ComponentKey? {
        val exact = this.key(app) ?: return null
        return visible[app]?.takeIf { it.user == exact.user } ?: exact
    }

    /** The folders of the app list that have [app]. */
    fun foldersOf(app: ComponentKey): List<DrawerFolder> {
        val lookup = users()
        val categorized = showsCategories()
        val holders =
            folders.filter { folder ->
                (categorized || folder.category == null) &&
                    folder.apps.any { lookup.current(it) == app }
            }
        val automatic =
            sorted[app]
                ?.takeIf { categorized }
                ?.let { entry(it) }
                ?.takeIf { folder -> folder.excluded.none { lookup.current(it) == app } }
        return (holders + listOfNotNull(automatic)).map { it.id }.distinct().mapNotNull(::folder)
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

    /** The folders that [app] can be added to: those of its kind that show one of [apps] now. */
    fun foldersFor(app: ComponentKey, apps: List<AppInfo>): List<DrawerFolder> {
        val work = users().app(app)?.type == UserType.WORK
        return resolve(apps).folders.map { it.folder }.filter { it.work == work }
    }

    private fun automaticName(apps: List<FolderApp>): String {
        val manager = categories ?: return context.getString(R.string.default_new_folder_name)
        val lookup = users()
        return apps
            .mapNotNull { app ->
                lookup.key(app)?.let { manager.categoryOf(app.component.packageName, it.user) }
            }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key ?: context.getString(R.string.default_new_folder_name)
    }

    /** Returned folders and undo snapshots are provisional until [done] reports success. */
    @JvmOverloads
    fun create(app: ComponentKey, done: Consumer<Boolean>? = null): DrawerFolder? {
        if (!ready(done)) return null
        val folder = newFolder(app) ?: return reject(done)
        publish(folders + folder, done)
        return folder
    }

    private fun newFolder(app: ComponentKey): DrawerFolder? {
        val stored = users().app(app) ?: return null
        val apps = listOf(stored)
        return DrawerFolder(
            UUID.randomUUID().toString(),
            automaticName(apps),
            false,
            FolderInfo.COLOR_DEFAULT,
            stored.type == UserType.WORK,
            apps,
        )
    }

    @JvmOverloads
    fun addApp(folderId: String, app: ComponentKey, done: Consumer<Boolean>? = null) {
        setApps(folderId, emptySet(), listOf(app), done)
    }

    @JvmOverloads
    fun removeApp(folderId: String, app: ComponentKey, done: Consumer<Boolean>? = null): Removed? {
        if (!ready(done)) return null
        if (foldersOf(app).none { it.id == folderId }) return reject(done)
        return setApps(folderId, setOf(app), emptyList(), done)
    }

    /**
     * Takes [app] out of the folder [from] and adds it to the folder [to], or to a new one if that
     * is null, in one write.
     */
    @JvmOverloads
    fun moveApp(
        from: String,
        to: String?,
        app: ComponentKey,
        done: Consumer<Boolean>? = null,
    ): Moved? {
        if (!ready(done)) return null
        if (from == to || foldersOf(app).none { it.id == from }) return reject(done)
        val before = folders
        val left = edited(before, from, setOf(app), emptyList()) ?: return reject(done)
        val target = (if (to == null) newFolder(app) else folder(to)) ?: return reject(done)
        val after =
            if (to == null) left.folders + target
            else edited(left.folders, to, emptySet(), listOf(app))?.folders ?: return reject(done)
        val removed =
            left.removed?.let {
                Removed(it.folder, it.index, Removed.Move(before, after.filter { it.isKept }))
            }
        publish(Edit(after, removed), done)
        return Moved(target, removed)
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
        val edit = edited(folders, folderId, shown, ticked) ?: return reject(done)
        publish(edit, done)
        return edit.removed
    }

    private class Edit(val folders: List<DrawerFolder>, val removed: Removed?)

    /** What [setApps] makes of [list], or null if it is not possible. */
    private fun edited(
        list: List<DrawerFolder>,
        folderId: String,
        shown: Set<ComponentKey>,
        ticked: List<ComponentKey>,
    ): Edit? {
        val folder = entry(folderId, list) ?: return null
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
                val app = lookup.app(it) ?: return null
                if ((app.type == UserType.WORK) != folder.work) return null
                it to app
            }
        val index = list.indexOfFirst { it.id == folderId }
        if (folder.category == null) {
            val apps = kept + added.map { it.second }
            // An empty result has no additions, so undo only needs this folder and its position.
            return if (apps.isEmpty()) Edit(list - folder, Removed(folder, index))
            else Edit(replaced(list, folder.copy(apps = apps)), null)
        }
        val removed = shown - selected
        val excluded = folder.excluded.filterNot { lookup.current(it) in selected }.toMutableList()
        for (key in removed) {
            // Without this an added app of the category would stay in the folder.
            val byHand = folder.apps.any { lookup.current(it) == key }
            if (byHand && categoryOf(key) != folder.category) continue
            val app = lookup.app(key) ?: return null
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
        val undo = if (emptied) Removed(folder, if (index < 0) list.size else index) else null
        return Edit(replaced(list, folder.copy(apps = apps, excluded = excluded)), undo)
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
                val shown = folder.apps.filter { it in visible }.distinctBy { visible[it] }
                folder.copy(title = automaticName(shown), manualTitle = false)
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

    @JvmOverloads
    fun setShape(folderId: String, shape: Int, done: Consumer<Boolean>? = null) {
        if (shape !in 0..FolderInfo.SHAPE_MAX) {
            reject(done)
            return
        }
        update(folderId, done) { it.copy(shape = shape) }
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
        publish(Edit(folders - removed.folder, removed), done)
        return removed
    }

    /** Ends the offer to bring back [removed]. */
    fun forget(removed: Removed) {
        if (offered.remove(removed.folder.id)) notifyListeners()
    }

    /** Ends the offers of a screen that is gone. */
    fun forgetAll() {
        if (offered.isEmpty()) return
        offered.clear()
        notifyListeners()
    }

    @JvmOverloads
    fun restore(removed: Removed, done: Consumer<Boolean>? = null) {
        if (!ready(done)) return
        offered.remove(removed.folder.id)
        if (removed.move != null && folders == removed.move.after) {
            publish(removed.move.before, done)
            return
        }
        // Other changes made since a move are kept, and the app is in both folders then.
        val automatic = removed.folder.category != null
        if (!automatic && folders.any { it.id == removed.folder.id }) {
            reject(done)
            return
        }
        // The entry of an emptied automatic folder can still be there, and is replaced.
        val next = folders.filterNot { it.id == removed.folder.id }.toMutableList()
        next.add(removed.index.coerceAtMost(next.size), removed.folder)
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

    private fun publish(edit: Edit, done: Consumer<Boolean>?) {
        edit.removed?.folder?.let { if (it.category == null) offered.add(it.id) }
        publish(edit.folders, done)
    }

    private fun publish(
        changed: List<DrawerFolder>,
        done: Consumer<Boolean>?,
        relink: Boolean = false,
    ) {
        val next = changed.filter { it.isKept }
        if (!relink && next == folders) {
            // Later in any case, as callers use what the edit returns.
            if (done != null) {
                pendingWrites.lastOrNull()?.callbacks?.add(done)
                    ?: main.execute { done.accept(true) }
            }
            return
        }
        val write = Write(folders, snapshot(next), listOfNotNull(done).toMutableList(), relink)
        pendingWrites.addLast(write)
        folders = write.after
        if (pendingWrites.size == 1) commit(write)
        notifyListeners()
    }

    private fun notifyListeners() = listeners.toList().forEach { it.run() }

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
                    // Those whose removal failed are back.
                    offered.removeAll { id -> folders.any { it.id == id } }
                    notifyListeners()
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
