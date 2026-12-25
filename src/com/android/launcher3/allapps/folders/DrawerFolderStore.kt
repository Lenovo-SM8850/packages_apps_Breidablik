/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import com.android.launcher3.LauncherPrefs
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

class Removed internal constructor(val folder: DrawerFolder, val index: Int)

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
) {
    @VisibleForTesting
    constructor(
        context: Context,
        prefs: SharedPreferences,
        device: SharedPreferences,
        users: () -> UserLookup,
        afterRestore: Boolean,
        model: Executor,
        main: Executor,
    ) : this(context, { prefs }, { device }, users, model, main, afterRestore = afterRestore)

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
        if (prefs !== loadedStorage) visible.clear()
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

    /** Keep renamed activity matches for subsequent edits, separately for each profile. */
    fun resolve(apps: List<AppInfo>): DrawerFolderResolver.Result {
        val lookup = users()
        val profiles = apps.map { it.user }.toSet()
        visible.entries.removeAll { it.value.user in profiles }
        val matches = DrawerFolderResolver.matches(folders, apps, lookup)
        matches.forEach { (app, info) ->
            visible[app] = ComponentKey(requireNotNull(info.targetComponent), info.user)
        }
        return DrawerFolderResolver.result(folders, apps, matches)
    }

    private fun UserLookup.current(app: FolderApp): ComponentKey? {
        val exact = this.key(app) ?: return null
        return visible[app]?.takeIf { it.user == exact.user } ?: exact
    }

    fun folderOf(app: ComponentKey): DrawerFolder? {
        val lookup = users()
        return folders.find { folder -> folder.apps.any { lookup.current(it) == app } }
    }

    fun canHold(app: ItemInfo): Boolean {
        val component = app.targetComponent ?: return false
        return app.itemType == ITEM_TYPE_APPLICATION &&
            users().app(ComponentKey(component, app.user)) != null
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
            if (kept.isEmpty()) null else folder.copy(apps = kept)
        }

    @JvmOverloads
    fun setApps(
        folderId: String,
        shown: Set<ComponentKey>,
        ticked: List<ComponentKey>,
        done: Consumer<Boolean>? = null,
    ): Removed? {
        if (!ready(done)) return null
        val folder = folders.find { it.id == folderId } ?: return reject(done)
        val lookup = users()
        val selected = ticked.toSet()
        val kept =
            folder.apps.filter {
                val key = lookup.current(it)
                key !in shown || key in selected
            }
        val existing = kept.mapNotNull { lookup.current(it) }.toSet()
        val additions = selected - existing
        val apps =
            kept +
                additions.map {
                    val app = lookup.app(it) ?: return reject(done)
                    if ((app.type == UserType.WORK) != folder.work) return reject(done)
                    app
                }
        // An empty result has no additions, so undo only needs this folder and its position.
        if (apps.isEmpty()) return remove(folderId, done)
        val next =
            without(additions, lookup).map {
                if (it.id == folderId) folder.copy(apps = apps) else it
            }
        publish(next, done)
        return null
    }

    @JvmOverloads
    fun rename(folderId: String, title: String?, manual: Boolean, done: Consumer<Boolean>? = null) {
        update(folderId, done) { folder ->
            if (title.isNullOrBlank()) {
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
        val folder = folders.find { it.id == id }
        if (folder == null) {
            reject(done)
            return
        }
        publish(folders.map { if (it.id == id) change(it) else it }, done)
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
        val occupied = folders.flatMap { it.apps }.toSet()
        val keys = occupied.mapNotNull { lookup.current(it) }.toSet()
        val apps = removed.folder.apps.filterNot { it in occupied || lookup.current(it) in keys }
        if (apps.isEmpty() || folders.any { it.id == removed.folder.id }) {
            reject(done)
            return
        }
        val next = folders.toMutableList()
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
            list.map { it.copy(apps = Collections.unmodifiableList(it.apps)) }
        )

    private class Write(
        val before: List<DrawerFolder>,
        val after: List<DrawerFolder>,
        val callbacks: MutableList<Consumer<Boolean>>,
        val relink: Boolean,
    )

    private fun publish(
        next: List<DrawerFolder>,
        done: Consumer<Boolean>?,
        relink: Boolean = false,
    ) {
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
