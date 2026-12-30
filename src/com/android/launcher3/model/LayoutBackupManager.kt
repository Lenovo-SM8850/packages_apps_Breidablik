/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherFiles
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.AUTO_LAYOUT_BACKUP
import com.android.launcher3.LauncherPrefs.Companion.DRAWER_FOLDERS
import com.android.launcher3.LauncherPrefs.Companion.HOME_BUTTON_APP
import com.android.launcher3.LauncherPrefs.Companion.HOME_PAGES
import com.android.launcher3.LauncherPrefs.Companion.LAST_LAYOUT_BACKUP
import com.android.launcher3.LauncherPrefs.Companion.SWIPE_DOWN_APP
import com.android.launcher3.LauncherPrefs.Companion.TASKBAR_PINNING
import com.android.launcher3.LauncherPrefs.Companion.TASKBAR_PINNING_IN_DESKTOP_MODE
import com.android.launcher3.LauncherPrefs.Companion.TWO_FINGER_DOUBLE_TAP_APP
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.allapps.folders.FolderApp
import com.android.launcher3.allapps.folders.FolderJson
import com.android.launcher3.allapps.folders.UserType
import com.android.launcher3.customization.IconDatabase
import com.android.launcher3.customization.IconPhotoStore
import com.android.launcher3.deviceprofile.GridSizeRange
import com.android.launcher3.deviceprofile.parser.GridOption
import com.android.launcher3.logging.FileLog
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.CustomAppNameStore
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.GestureActions
import com.android.launcher3.util.GestureApp
import com.android.launcher3.widget.WidgetManagerHelper
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiConsumer
import java.util.function.Function
import kotlin.system.exitProcess
import org.json.JSONException
import org.json.JSONObject

/** A file of the list. Without a [manifest] it is damaged and can only be deleted. */
data class LayoutBackup(val id: String, val manifest: LayoutManifest?, val size: Long)

/** What a restore would do, to be confirmed by the user. */
data class RestorePreview(
    val manifest: LayoutManifest,
    /** Whether the grid is another one than now. */
    val changesGrid: Boolean,
    /** For the layout that is shown afterwards. */
    val shown: StoreChanges,
    /** For the free or the normal layout that is not shown, if the backup has it. */
    val other: StoreChanges?,
)

/**
 * Keeps backups of the home screen layout in the app data, and puts one back.
 *
 * Every function that is not static throws [BackupException]. Those that need the stores have to be
 * called on [MODEL_EXECUTOR], the others on any worker thread; [run] does both. A backup holds the
 * published grid, also while [ModelDbController.isStandInStore].
 */
class LayoutBackupManager
@VisibleForTesting
constructor(
    private val context: Context,
    private val prefs: LauncherPrefs,
    private val controller: () -> ModelDbController,
    /** The users whose items are saved, which excludes the private space. */
    private val users: () -> List<BackupUser>,
    /** Whether the package is hidden for the user of a serial, or for any user if that is null. */
    private val isHidden: (String, Long?) -> Boolean,
    private val grids: GridLookup,
    private val widgets: WidgetLookup,
    private val restart: () -> Unit,
) {
    interface GridLookup {
        /** The store of each grid that this device offers, by grid name. */
        fun stores(isFixedLandscape: Boolean): Map<String, String?>

        fun fitsCustomSize(columns: Int, rows: Int): Boolean
    }

    constructor(
        context: Context
    ) : this(
        context.applicationContext,
        LauncherPrefs.get(context),
        { LauncherAppState.getInstance(context).model.modelDbController },
        { savedUsers(context) },
        { packageName, serial -> isHiddenFor(context, packageName, serial) },
        DeviceGrids(context),
        DeviceWidgets(context),
        { endProcess() },
    )

    private val directory = File(context.filesDir, DIRECTORY)

    @Suppress("DEPRECATION")
    private val storage: SharedPreferences
        get() = prefs.backedUpPrefs

    /** The newest one first. */
    @WorkerThread
    fun list(): List<LayoutBackup> {
        requireUnlocked()
        return directory
            .listFiles()
            .orEmpty()
            .filter { it.name.endsWith(LayoutBackupFile.EXTENSION) }
            .map { file ->
                val manifest =
                    try {
                        LayoutBackupFile.readManifest(file)
                    } catch (e: Exception) {
                        FileLog.e(TAG, "Unreadable layout backup ${file.name}", e)
                        null
                    }
                LayoutBackup(file.name, manifest, file.length())
            }
            .sortedByDescending { it.manifest?.time ?: Long.MIN_VALUE }
    }

    /** Saves the layout as it is. Call this on [MODEL_EXECUTOR]. */
    @WorkerThread
    fun create(name: String): LayoutBackup = failing {
        requireRoom()
        inWorkDir { dir -> store(dir, capture(dir, BackupKind.MANUAL, cleanName(name))) }
    }

    /** Keep the last verified copy until its replacement has passed the same checks. */
    @WorkerThread
    @JvmOverloads
    fun beforeGridChange(
        target: InvariantDeviceProfile,
        previous: LayoutBackup? = null,
    ): LayoutBackup = failing {
        check(previous == null || previous.manifest?.kind == BackupKind.GRID_CHANGE)
        val lookup = if (grids is DeviceGrids) DeviceGrids(context, target) else grids
        val backup = inWorkDir { dir ->
            store(dir, capture(dir, BackupKind.GRID_CHANGE, "", lookup))
        }
        try {
            inWorkDir { dir ->
                val manifest = file(backup.id).inputStream().use { open(it, dir, lookup) }
                prepare(dir, manifest)
            }
        } catch (e: Exception) {
            delete(backup.id)
            throw e
        }
        if (previous != null) {
            try {
                delete(previous.id)
            } catch (e: Exception) {
                FileLog.e(TAG, "Failed to delete previous grid backup", e)
            }
        }
        backup
    }

    @WorkerThread
    fun finishGridChange(backup: LayoutBackup) {
        rotate(BackupKind.GRID_CHANGE, MAX_GRID_CHANGES, backup.id)
    }

    /** Checks a file from outside and adds it to the list. Does not close [input]. */
    @WorkerThread
    fun importFrom(input: InputStream, defaultName: String = ""): LayoutBackup = failing {
        requireUnlocked()
        requireRoom()
        inWorkDir { dir ->
            val manifest = LayoutBackupFile.read(input, dir)
            removeOtherPhotos(dir, readSettings(dir).icons)
            // The rotation must not delete it.
            val name = cleanName(manifest.name.ifBlank { defaultName })
            store(dir, manifest.copy(name = name, kind = BackupKind.MANUAL))
        }
    }

    /**
     * Writes a backup without the apps that are hidden from the launcher. Does not close [out].
     * Returns how many items that left out.
     */
    @WorkerThread
    fun export(id: String, out: OutputStream): Int = failing {
        inWorkDir { dir ->
            val manifest = file(id).inputStream().use { LayoutBackupFile.read(it, dir) }
            writeVisible(dir, manifest, out)
        }
    }

    /**
     * Writes the layout as it is like [export], without adding a backup to the list. Call this on
     * [MODEL_EXECUTOR].
     */
    @WorkerThread
    fun exportCurrent(out: OutputStream): Int = failing {
        inWorkDir { dir -> writeVisible(dir, capture(dir, BackupKind.MANUAL, ""), out) }
    }

    /** Removes the hidden apps from the backup in [dir] and writes it. Returns their number. */
    private fun writeVisible(dir: File, manifest: LayoutManifest, out: OutputStream): Int {
        val present = mapUsers(manifest)
        val serials = present.entries.associate { it.key.serial to it.value.serial }
        val ids = present.entries.associate { it.key.id to it.value.serial }
        var count = 0
        for (file in storeFiles(dir)) {
            count +=
                StoreFile.remove(file) { row ->
                    row.packageName?.let { isHidden(it, serials[row.serial]) } == true
                }
        }
        val settings = readSettings(dir)
        fun visible(entries: Map<String, String>, separator: Char) =
            entries.filterKeys { key ->
                !isHidden(key.substringBefore('/'), ids[userId(key, separator)])
            }
        val launcher = settings.launcher.toMutableMap()
        editFolders(launcher) { app ->
            app.takeUnless { isHidden(it.component.packageName, serials[it.serial]) }
        }
        editGestureApps(launcher) { app ->
            app.takeUnless { isHidden(it.component.packageName, serials[it.serial]) }
        }
        val icons = visible(settings.icons, ICON_SEPARATOR)
        removeOtherPhotos(dir, icons)
        Settings(launcher, settings.taskbar, visible(settings.names, NAME_SEPARATOR), icons)
            .write(dir)
        LayoutBackupFile.write(dir, manifest.copy(leftOut = manifest.leftOut + count), out)
        return count
    }

    @WorkerThread
    fun delete(id: String) {
        val file = file(id)
        if (!file.delete() && file.exists()) {
            throw BackupException(BackupError.FAILED, "Cannot delete $id")
        }
    }

    /** Checks whether [restore] is possible and what it would change, without doing it. */
    @WorkerThread
    fun preview(id: String): RestorePreview = failing {
        inWorkDir { dir ->
            val manifest = open(id, dir)
            preview(manifest, prepare(dir, manifest))
        }
    }

    private fun preview(
        manifest: LayoutManifest,
        changes: Map<String, StoreChanges>,
    ): RestorePreview {
        val free = WorkspaceFreeMode.freeDbName(manifest.database)
        val order =
            listOf(manifest.database, free).let { if (manifest.isFreeLayout) it.reversed() else it }
        val found = order.mapNotNull { changes[it] }
        val now = DeviceGridState(prefs)
        return RestorePreview(
            manifest,
            now.columns != manifest.columns ||
                now.rows != manifest.rows ||
                now.dbFile != manifest.database,
            found.first(),
            found.getOrNull(1),
        )
    }

    /**
     * Replaces the layout and the settings, after saving the present ones, and ends the process.
     * Call this on [MODEL_EXECUTOR]. It only returns by an exception, and then the present layout
     * is untouched. If the replacement itself fails the process ends too, and the next start has
     * the whole old or the whole new layout.
     */
    @WorkerThread
    fun restore(id: String) = replaceAndRestart(id, {}) { dir -> open(id, dir) }

    /**
     * Does what [restore] does with a backup that is not in the list, and does not add it. Does not
     * close [input]. The process ends soon after [done], which gets the number of items that were
     * left out, or null if the replacement failed and the next start decides.
     */
    @WorkerThread
    fun restoreFrom(input: InputStream, done: (Int?) -> Unit) =
        replaceAndRestart(null, done) { dir -> open(input, dir) }

    private fun replaceAndRestart(
        id: String?,
        done: (Int?) -> Unit,
        open: (File) -> LayoutManifest,
    ) {
        if (!restoring.compareAndSet(false, true)) {
            throw BackupException(BackupError.BUSY, "A restore is running")
        }
        try {
            val leftOut =
                try {
                    failing { inWorkDir { dir -> replace(id, dir, open(dir)) } }
                } catch (e: ModelDbController.RestoreInterrupted) {
                    FileLog.e(TAG, "Restore interrupted, the next start decides", e)
                    null
                }
            done(leftOut)
            restart()
        } finally {
            restoring.set(false)
        }
    }

    /** Returns how many items were left out, also of the layout that is not shown. */
    private fun replace(id: String?, dir: File, manifest: LayoutManifest): Int {
        val stores = controller()
        // Opens the store.
        stores.databaseName
        if (stores.isStandInStore()) {
            throw BackupException(BackupError.STAND_IN, "The layout is not the published one")
        }
        val safety = inWorkDir { copy -> store(copy, capture(copy, BackupKind.SAFETY, "")) }
        rotate(BackupKind.SAFETY, MAX_SAFETY, id, safety.id)

        val leftOut = prepare(dir, manifest).values.sumOf { it.itemsLeftOut }
        val settings = readSettings(dir)
        val present = mapUsers(manifest)
        val serials = present.entries.associate { it.key.serial to it.value.serial }
        val ids = present.entries.associate { it.key.id to it.value.id }
        val launcher = settings.launcher.toMutableMap()
        // Apps of an absent user stay, as DrawerFolderStore keeps them.
        editFolders(launcher) { it.copy(serial = serials[it.serial] ?: it.serial) }
        // Without its type the serial number of an absent user can be that of another one.
        editGestureApps(launcher) { app -> serials[app.serial]?.let { app.copy(serial = it) } }
        val savedIds = users().map { it.id }
        fun merged(name: String, saved: Map<String, String>, separator: Char): Map<String, String> {
            // The backup does not know about the private space.
            val kept = strings(name).filterKeys { userId(it, separator) !in savedIds }
            val mapped =
                saved.mapNotNull { (key, value) ->
                    ids[userId(key, separator)]?.let {
                        key.substringBeforeLast(separator) + separator + it to value
                    }
                }
            return kept + mapped
        }
        val icons = merged(IconDatabase.PREF_FILE_NAME, settings.icons, ICON_SEPARATOR)
        removeOtherPhotos(dir, icons)
        LayoutBackupFile.photos(dir).forEach { IconPhotoStore.add(context, it) }
        val appData =
            Settings(
                    emptyMap(),
                    settings.taskbar,
                    merged(CustomAppNameStore.CUSTOM_NAMES_PREFS, settings.names, NAME_SEPARATOR),
                    icons,
                )
                .toJson()
        val files = storeFiles(dir).associateBy { storeName(it, manifest) }
        stores.replaceStores(manifest.database, files, appData) {
            for (key in storage.all.keys) {
                if (isSetting(key) && key !in launcher) remove(key)
            }
            for ((key, value) in launcher) putAny(key, value)
            for (key in LayoutManifest.GRID_KEYS.keys) {
                // The type of this device does not come from a backup.
                if (key == LauncherPrefs.DEVICE_TYPE.sharedPrefKey) continue
                val value = manifest.grid[key]
                if (value == null) remove(key) else putAny(key, value)
            }
            val pages = pages()
            for (name in storeNames(manifest.database)) {
                pages.remove(name)
                manifest.pages.optJSONObject(name)?.let { pages.put(name, it) }
            }
            putString(HOME_PAGES.sharedPrefKey, pages.toString())
        }
        return leftOut
    }

    /** Makes an automatic backup if the layout or a setting is not that of the newest one. */
    @VisibleForTesting
    @WorkerThread
    fun backUpAutomatically(now: Long): LayoutBackup? = failing {
        val made = inWorkDir { dir ->
            val manifest = capture(dir, BackupKind.AUTOMATIC, "")
            val newest = list().find { it.manifest?.kind == BackupKind.AUTOMATIC }
            if (newest?.manifest?.content == manifest.content) null else store(dir, manifest)
        }
        if (made != null) rotate(BackupKind.AUTOMATIC, MAX_AUTOMATIC, made.id)
        prefs.putSync(LAST_LAYOUT_BACKUP.to(now))
        made
    }

    /** Writes the present stores and settings to [dir]. */
    private fun capture(
        dir: File, kind: BackupKind, name: String, lookup: GridLookup = grids,
    ): LayoutManifest {
        requireUnlocked()
        val stores = controller()
        // Opens the store and ends an interrupted restore, which can change the preferences.
        stores.databaseName
        val state = DeviceGridState(prefs)
        val isFree = prefs.get(LauncherPrefs.WORKSPACE_FREE_MODE)
        val names =
            storeNames(state.dbFile)
                .let { if (isFree) it.reversed() else it }
                .filter { WorkspaceFreeMode.storeExists(context, it) }
        if (state.dbFile !in LauncherFiles.GRID_DB_FILES || names.isEmpty()) {
            throw BackupException(BackupError.NOT_LOADED, "No published layout")
        }
        val saved = users()
        if (saved.none { it.type == UserType.MAIN }) {
            throw BackupException(BackupError.FAILED, "The users are not known")
        }
        val serials = saved.map { it.serial }
        var leftOut = 0
        for (store in names) {
            val file =
                if (WorkspaceFreeMode.isFreeDb(store)) File(dir, LayoutBackupFile.FREE_STORE)
                else File(dir, LayoutBackupFile.GRID_STORE)
            try {
                stores.exportStore(store, file)
                StoreFile.validate(file, format = null)
                leftOut += StoreFile.remove(file) { it.serial !in serials }
            } catch (e: Exception) {
                // A grid change fits both layouts, so its backup must cover both.
                if (store == names.first() || kind == BackupKind.GRID_CHANGE) {
                    throw BackupException(BackupError.FAILED, "Cannot copy $store", e)
                }
                FileLog.e(TAG, "Backup without the unreadable store $store", e)
                file.delete()
            }
        }
        val values = storage.all
        val ids = saved.map { it.id }
        fun known(entries: Map<String, String>, separator: Char) =
            entries.filterKeys { userId(it, separator) in ids }
        val icons =
            // Photos are only deleted with this lock, so all of these are still there.
            synchronized(IconPhotoStore) {
                known(strings(IconDatabase.PREF_FILE_NAME), ICON_SEPARATOR).also {
                    copyPhotos(dir, it)
                }
            }
        val launcher =
            values
                .filter { isSetting(it.key) }
                .mapValues { requireNotNull(it.value) }
                .toMutableMap()
        // The private space is not saved, and an app of a user that is not saved is not restored.
        editGestureApps(launcher) { app -> app.takeIf { it.serial in serials } }
        val taskbar =
            mapOf(
                TASKBAR_PINNING.sharedPrefKey to prefs.get(TASKBAR_PINNING),
                TASKBAR_PINNING_IN_DESKTOP_MODE.sharedPrefKey to
                    prefs.get(TASKBAR_PINNING_IN_DESKTOP_MODE),
            )
        val appNames = known(strings(CustomAppNameStore.CUSTOM_NAMES_PREFS), NAME_SEPARATOR)
        Settings(launcher, taskbar, appNames, icons).write(dir)

        val present = pages()
        val pages = JSONObject()
        val digest = MessageDigest.getInstance("SHA-256")
        for (file in storeFiles(dir)) {
            val store =
                if (file.name == LayoutBackupFile.FREE_STORE) {
                    WorkspaceFreeMode.freeDbName(state.dbFile)
                } else state.dbFile
            present.optJSONObject(store)?.let { pages.put(store, it) }
            digest.update(store.toByteArray())
            digest.update(pages.optString(store).toByteArray())
            StoreFile.addContent(file, digest)
        }
        val grid = gridValues(state, values, lookup)
        // All that a restore puts back. Without it here, a change alone would be in no backup.
        val restoredGrid = grid - LauncherPrefs.DEVICE_TYPE.sharedPrefKey
        for (section in listOf(restoredGrid, launcher, taskbar, appNames, icons)) {
            for ((key, value) in section.toSortedMap()) {
                // A set has no order.
                val text = if (value is Set<*>) value.map { "$it" }.sorted() else value
                digest.update("$key=$text\n".toByteArray())
            }
        }
        return LayoutManifest(
            name,
            System.currentTimeMillis(),
            kind,
            DatabaseHelper.SCHEMA_VERSION,
            grid,
            saved,
            pages,
            digest.digest().joinToString("") { "%02x".format(it) },
            leftOut,
        )
    }

    /**
     * The grid keys of the published grid. The chosen grid can already be another one, whose
     * migration failed.
     */
    private fun gridValues(
        state: DeviceGridState, values: Map<String, *>, lookup: GridLookup,
    ): Map<String, Any> {
        val grid = mutableMapOf<String, Any>()
        for (key in LayoutManifest.GRID_KEYS.keys) values[key]?.let { grid[key] = it }
        val columns = LauncherPrefs.GRID_COLUMNS.sharedPrefKey
        val rows = LauncherPrefs.GRID_ROWS.sharedPrefKey
        val name = LauncherPrefs.GRID_NAME.sharedPrefKey
        if (grid[ModelDbController.CUSTOM_GRID_DB] == state.dbFile) {
            grid[columns] = state.columns
            grid[rows] = state.rows
        } else {
            grid.remove(columns)
            grid.remove(rows)
            val offered =
                lookup.stores(grid[LauncherPrefs.FIXED_LANDSCAPE_MODE.sharedPrefKey] == true)
            if (offered[grid[name]] != state.dbFile) {
                offered.entries.find { it.value == state.dbFile }?.let { grid[name] = it.key }
            }
        }
        return grid
    }

    /** Extracts a backup that can be restored here. */
    private fun open(id: String, dir: File): LayoutManifest =
        file(id).inputStream().use { open(it, dir) }

    private fun open(input: InputStream, dir: File, lookup: GridLookup = grids): LayoutManifest {
        requireUnlocked()
        val manifest = LayoutBackupFile.read(input, dir)
        readSettings(dir)
        val offered = lookup.stores(manifest.isFixedLandscape)
        val name = manifest.gridName
        val isOffered =
            name in offered &&
                if (manifest.isCustomSize) {
                    // Larger icons must not make a backup of a size that was chosen unusable.
                    (manifest.columns in CUSTOM_COUNTS && manifest.rows in CUSTOM_COUNTS ||
                        lookup.fitsCustomSize(manifest.columns, manifest.rows)) &&
                        manifest.database ==
                            LauncherFiles.getGridDbFile(manifest.columns, manifest.rows)
                } else {
                    offered[name] == manifest.database
                }
        if (!isOffered) {
            throw BackupException(BackupError.UNSUPPORTED_GRID, "No grid $name on this device")
        }
        return manifest
    }

    /** Turns the extracted stores into those of this device. Returns the changes by store name. */
    private fun prepare(dir: File, manifest: LayoutManifest): Map<String, StoreChanges> {
        val main =
            users().find { it.type == UserType.MAIN }
                ?: throw BackupException(BackupError.FAILED, "The users are not known")
        val serials = mapUsers(manifest).entries.associate { it.key.serial to it.value.serial }
        return storeFiles(dir).associate {
            storeName(it, manifest) to StoreFile.convert(it, serials, main.serial, widgets)
        }
    }

    /** The user of this device for each user of the backup that has one. */
    private fun mapUsers(manifest: LayoutManifest): Map<BackupUser, BackupUser> = buildMap {
        val present = users()
        for (user in manifest.users) {
            val same = present.filter { it.type == user.type }
            val match = same.find { it.serial == user.serial } ?: same.singleOrNull()
            if (match != null) put(user, match)
        }
    }

    /**
     * Applies [edit] to every app of the app list folders, and removes those it returns null for.
     */
    private fun editFolders(settings: MutableMap<String, Any>, edit: (FolderApp) -> FolderApp?) {
        val key = DRAWER_FOLDERS.sharedPrefKey
        val text = settings[key] as? String ?: return
        val folders = FolderJson.decode(text) {} ?: return
        val edited =
            folders.map { folder ->
                folder.copy(
                    apps = folder.apps.mapNotNull(edit).distinct(),
                    excluded = folder.excluded.mapNotNull(edit).distinct(),
                )
            }
        // Text that is only partly readable stays as it is if nothing has to change.
        if (edited != folders) settings[key] = FolderJson.encode(edited.filter { it.isKept })
    }

    /** Applies [edit] to the apps that gestures open, and removes those it returns null for. */
    private fun editGestureApps(
        settings: MutableMap<String, Any>,
        edit: (GestureApp) -> GestureApp?,
    ) {
        for (item in listOf(SWIPE_DOWN_APP, TWO_FINGER_DOUBLE_TAP_APP, HOME_BUTTON_APP)) {
            val key = item.sharedPrefKey
            val value = settings[key] as? String ?: continue
            val app = GestureApp.decode(value)?.let(edit)
            if (app == null) settings.remove(key) else settings[key] = app.encode()
        }
    }

    private fun readSettings(dir: File): Settings {
        val settings =
            try {
                Settings.fromJson(JSONObject(File(dir, LayoutBackupFile.SETTINGS).readText()))
            } catch (e: JSONException) {
                throw damaged("Unreadable settings", e)
            } catch (e: IllegalArgumentException) {
                throw damaged("Invalid settings", e)
            }
        val present = storage.all
        for ((key, value) in settings.launcher) {
            // Reading a value of another type crashes, and some are read at every start.
            val now = present[key] ?: continue
            if (!TypedValues.isSameType(now, value)) throw damaged("Wrong type of $key")
        }
        if (IconDatabase.getPhotos(settings.icons).values.any { !File(dir, it).isFile }) {
            throw damaged("Missing photo")
        }
        return settings
    }

    /** Copies the photos of [icons] to [dir]. There is no backup if one is missing. */
    private fun copyPhotos(dir: File, icons: Map<String, String>) =
        IconDatabase.getPhotos(icons).values.toSet().forEach {
            IconPhotoStore.copyTo(context, it, dir)
        }

    /** Deletes the photos in [dir] that are not of [icons]. */
    private fun removeOtherPhotos(dir: File, icons: Map<String, String>) {
        val names = IconDatabase.getPhotos(icons).values.toSet()
        LayoutBackupFile.photos(dir).filter { it.name !in names }.forEach { it.delete() }
    }

    private fun pages(): JSONObject =
        try {
            JSONObject(prefs.get(HOME_PAGES))
        } catch (e: JSONException) {
            // Also HomePages reads this as nothing stored.
            JSONObject()
        }

    private fun strings(file: String): Map<String, String> = readStrings(context, file)

    private fun storeFiles(dir: File): List<File> =
        listOf(LayoutBackupFile.GRID_STORE, LayoutBackupFile.FREE_STORE)
            .map { File(dir, it) }
            .filter { it.exists() }

    private fun storeName(file: File, manifest: LayoutManifest): String =
        if (file.name == LayoutBackupFile.FREE_STORE) {
            WorkspaceFreeMode.freeDbName(manifest.database)
        } else manifest.database

    private fun storeNames(gridDb: String) = listOf(gridDb, WorkspaceFreeMode.freeDbName(gridDb))

    private fun store(dir: File, manifest: LayoutManifest): LayoutBackup {
        val file = File(directory, UUID.randomUUID().toString() + LayoutBackupFile.EXTENSION)
        lateinit var written: LayoutManifest
        LayoutBackupFile.save(file) { written = LayoutBackupFile.write(dir, manifest, it) }
        return LayoutBackup(file.name, written, file.length())
    }

    /** The [keptIds] stay. A new copy can look old, because the clock can have been set back. */
    private fun rotate(kind: BackupKind, max: Int, vararg keptIds: String?) {
        list()
            .filter { it.manifest?.kind == kind }
            .sortedByDescending { kind == BackupKind.GRID_CHANGE && it.id in keptIds }
            .drop(max)
            .forEach { if (it.id !in keptIds) delete(it.id) }
    }

    private fun file(id: String): File {
        requireUnlocked()
        val name = id.removeSuffix(LayoutBackupFile.EXTENSION)
        val isValid =
            name != id &&
                runCatching { UUID.fromString(name).toString() == name }.getOrDefault(false)
        return File(directory, id).takeIf { isValid && it.isFile }
            ?: throw BackupException(BackupError.MISSING, "No backup $id")
    }

    private fun requireUnlocked() {
        if (!isUnlocked(context)) throw BackupException(BackupError.LOCKED, "The user is locked")
    }

    private fun requireRoom() {
        if (list().count { it.manifest?.kind == BackupKind.MANUAL } >= MAX_MANUAL) {
            throw BackupException(BackupError.TOO_MANY, "There are $MAX_MANUAL backups")
        }
    }

    private fun <T> inWorkDir(work: (File) -> T): T {
        removeLeftovers(directory)
        val dir = File(directory, WORK_PREFIX + UUID.randomUUID())
        if (!dir.mkdirs()) throw BackupException(BackupError.FAILED, "Cannot create $dir")
        try {
            return work(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun <T> failing(work: () -> T): T =
        try {
            work()
        } catch (e: BackupException) {
            throw e
        } catch (e: ModelDbController.RestoreInterrupted) {
            throw e
        } catch (e: Exception) {
            throw BackupException(BackupError.FAILED, "Layout backup failed", e)
        }

    /** What `settings.json` holds. [names] and [icons] are the ones the user gave to apps. */
    private class Settings(
        val launcher: Map<String, Any>,
        val taskbar: Map<String, Boolean>,
        val names: Map<String, String>,
        val icons: Map<String, String>,
    ) {
        fun toJson(): JSONObject =
            JSONObject()
                .put("launcher", TypedValues.toJson(launcher))
                .put("taskbar", TypedValues.toJson(taskbar))
                .put("names", TypedValues.toJson(names))
                .put("icons", TypedValues.toJson(icons))

        fun write(dir: File) = File(dir, LayoutBackupFile.SETTINGS).writeText(toJson().toString())

        companion object {
            fun fromJson(json: JSONObject): Settings {
                fun section(name: String) = TypedValues.fromJson(json.getJSONObject(name))
                fun strings(name: String) =
                    section(name).mapValues {
                        it.value as? String ?: throw JSONException("Not a text: ${it.key}")
                    }
                val pinning =
                    setOf(
                        TASKBAR_PINNING.sharedPrefKey,
                        TASKBAR_PINNING_IN_DESKTOP_MODE.sharedPrefKey,
                    )
                return Settings(
                    section("launcher").filterKeys { isSetting(it) },
                    section("taskbar")
                        .filterKeys { it in pinning }
                        .mapValues {
                            it.value as? Boolean ?: throw JSONException("Not a switch: ${it.key}")
                        },
                    strings("names"),
                    strings("icons"),
                )
            }
        }
    }

    private class DeviceGrids(
        private val context: Context,
        private val target: InvariantDeviceProfile? = null,
    ) : GridLookup {
        private val idp: InvariantDeviceProfile
            get() = target ?: InvariantDeviceProfile.INSTANCE.get(context)

        override fun stores(isFixedLandscape: Boolean): Map<String, String?> =
            GridOption.parseAllValid(context, idp.displayInfo, idp.deviceType, isFixedLandscape)
                .associate { it.name to it.dbFile }

        override fun fitsCustomSize(columns: Int, rows: Int): Boolean {
            val range = GridSizeRange.get(idp)
            return columns in range.columns && rows in range.rows
        }
    }

    private class DeviceWidgets(private val context: Context) : WidgetLookup {
        private val users = UserCache.INSTANCE.get(context)

        override fun isBound(id: Int, provider: ComponentName, serial: Long): Boolean {
            val info = AppWidgetManager.getInstance(context).getAppWidgetInfo(id) ?: return false
            return info.provider == provider && users.getSerialNumberForUser(info.profile) == serial
        }

        override fun isMissing(provider: ComponentName, serial: Long): Boolean {
            val state = users.userManagerState
            val user = state.getUser(serial)
            val profile = state.getCachedInfoOrNull(user) ?: return false
            // An inaccessible profile cannot tell us that a provider has gone away.
            if (
                profile.iconInfo.userSerial != serial ||
                    !profile.isUnlocked ||
                    profile.isQuietModeEnabled ||
                    context.packageManager.isSafeMode
            ) return false
            return WidgetManagerHelper(context).findProvider(provider, user) == null
        }

        override fun hasSetup(provider: ComponentName, serial: Long): Boolean =
            WidgetManagerHelper(context)
                .findProvider(provider, users.getUserForSerialNumber(serial))
                ?.configure != null
    }

    companion object {
        private const val TAG = "LayoutBackupManager"
        const val MAX_MANUAL = 20
        const val MAX_NAME_LENGTH = 40
        const val MAX_AUTOMATIC = 5
        const val MAX_SAFETY = 3
        const val MAX_GRID_CHANGES = 3
        const val DIRECTORY = "layout_backups"
        private const val WORK_PREFIX = "work-"
        private val CUSTOM_COUNTS = 2..10
        private const val NAME_SEPARATOR = '/'
        private const val ICON_SEPARATOR = '#'

        /** What describes this installation or what the user has seen, and not a choice. */
        private val OTHER_KEYS =
            LayoutManifest.GRID_KEYS.keys +
                setOf(
                    HOME_PAGES.sharedPrefKey,
                    ModelDbController.RESTORE_TOKEN,
                    LauncherPrefs.RESTORE_DEVICE.sharedPrefKey,
                    LauncherPrefs.APP_WIDGET_IDS.sharedPrefKey,
                    LauncherPrefs.OLD_APP_WIDGET_IDS.sharedPrefKey,
                    LauncherPrefs.WORK_EDU_STEP.sharedPrefKey,
                )
        private val OTHER_PREFIXES =
            listOf(
                "launcher.",
                "ambient_cue_show_",
                "migration_src_",
                ModelDbController.EMPTY_DATABASE_CREATED,
            )

        private val restoring = AtomicBoolean()

        /** Whether the layout is being replaced, or was and the process is about to end. */
        @JvmStatic fun isRestoring(): Boolean = restoring.get()

        private var hasRemovedLeftovers = false
        @Volatile private var retryTime = 0L

        /**
         * Runs [task] on [executor] and gives [done] its result or the error, on the main thread.
         * Use [MODEL_EXECUTOR] for [create] and [restore].
         */
        @JvmStatic
        fun <T : Any> run(
            context: Context,
            executor: Executor,
            task: Function<LayoutBackupManager, T>,
            done: BiConsumer<T?, BackupError?>,
        ) {
            executor.execute {
                var result: T? = null
                var error: BackupError? = null
                try {
                    result = task.apply(LayoutBackupManager(context))
                } catch (e: Exception) {
                    FileLog.e(TAG, "Layout backup task failed", e)
                    error = (e as? BackupException)?.error ?: BackupError.FAILED
                }
                MAIN_EXECUTOR.execute { done.accept(result, error) }
            }
        }

        /** Starts an automatic backup if the user wants them and the period has passed. */
        @JvmStatic
        fun backUpIfDue(context: Context) {
            val app = context.applicationContext
            val now = System.currentTimeMillis()
            if (!isDue(LauncherPrefs.get(app), now)) return
            MODEL_EXECUTOR.execute {
                // Two triggers can come before the first one has run.
                if (!isDue(LauncherPrefs.get(app), now) || !isUnlocked(app)) return@execute
                try {
                    LayoutBackupManager(app).backUpAutomatically(now)
                } catch (e: Exception) {
                    FileLog.e(TAG, "Automatic layout backup failed", e)
                    retryTime = SystemClock.elapsedRealtime() + TimeUnit.HOURS.toMillis(1)
                }
            }
        }

        @VisibleForTesting
        internal fun isDue(prefs: LauncherPrefs, now: Long): Boolean {
            val days =
                when (prefs.get(AUTO_LAYOUT_BACKUP)) {
                    "daily" -> 1L
                    "weekly" -> 7L
                    else -> return false
                }
            if (SystemClock.elapsedRealtime() < retryTime) return false
            // The clock can have been set back.
            return now - prefs.get(LAST_LAYOUT_BACKUP) !in 0 until TimeUnit.DAYS.toMillis(days)
        }

        /**
         * Stores the taskbar settings, names and icons of a restore. They are in other files than
         * the rest, so [ModelDbController] repeats this until it was completed once.
         */
        internal fun applyAppData(context: Context, prefs: LauncherPrefs, json: JSONObject) {
            val data = Settings.fromJson(json)
            for (item in listOf(TASKBAR_PINNING, TASKBAR_PINNING_IN_DESKTOP_MODE)) {
                data.taskbar[item.sharedPrefKey]?.let { prefs.putSync(item.to(it)) }
            }
            writeStrings(context, CustomAppNameStore.CUSTOM_NAMES_PREFS, data.names)
            if (readStrings(context, IconDatabase.PREF_FILE_NAME) != data.icons) {
                // The icon cache does not notice that the icon of a single app was changed. First,
                // because a repetition skips both once the icons are written.
                context.deleteDatabase(LauncherFiles.APP_ICONS_DB)
                writeStrings(context, IconDatabase.PREF_FILE_NAME, data.icons)
                IconDatabase.onValuesChanged()
            }
        }

        private fun writeStrings(context: Context, file: String, values: Map<String, String>) {
            val editor = context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().clear()
            for ((key, value) in values) editor.putString(key, value)
            check(editor.commit()) { "Failed to store $file" }
        }

        private fun readStrings(context: Context, file: String): Map<String, String> = buildMap {
            for ((key, value) in context.getSharedPreferences(file, Context.MODE_PRIVATE).all) {
                if (value is String) put(key, value)
            }
        }

        internal fun isUnlocked(context: Context): Boolean =
            context.getSystemService(UserManager::class.java)?.isUserUnlocked == true

        private fun isSetting(key: String): Boolean =
            key !in OTHER_KEYS &&
                key !in GestureActions.RETIRED_KEYS &&
                OTHER_PREFIXES.none { key.startsWith(it) }

        private fun userId(key: String, separator: Char): Int? =
            key.substringAfterLast(separator, "").toIntOrNull()

        private fun cleanName(name: String): String =
            name.replace(Regex("\\s+"), " ").trim().take(MAX_NAME_LENGTH)

        private fun SharedPreferences.Editor.putAny(key: String, value: Any) {
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is Long -> putLong(key, value)
                is Float -> putFloat(key, value)
                is String -> putString(key, value)
                is Set<*> -> putStringSet(key, value.mapTo(mutableSetOf()) { it as String })
                else -> throw IllegalArgumentException("No type for the value of $key")
            }
        }

        /** What a killed process left behind. Only once, because others can be at work later. */
        @Synchronized
        private fun removeLeftovers(directory: File) {
            if (hasRemovedLeftovers) return
            hasRemovedLeftovers = true
            directory
                .listFiles()
                .orEmpty()
                .filter {
                    it.name.startsWith(WORK_PREFIX) || it.name.endsWith(LayoutBackupFile.TEMP)
                }
                .forEach { it.deleteRecursively() }
        }

        private fun savedUsers(context: Context): List<BackupUser> {
            val state = UserCache.INSTANCE.get(context).userManagerState
            return state.userProfiles.mapNotNull { user ->
                val info = state.getUserInfo(user)
                val type =
                    when {
                        user == Process.myUserHandle() -> UserType.MAIN
                        info.isWork -> UserType.WORK
                        info.isCloned -> UserType.CLONE
                        else -> return@mapNotNull null
                    }
                BackupUser(info.userSerial, user.identifier, type)
            }
        }

        private fun isHiddenFor(context: Context, packageName: String, serial: Long?): Boolean {
            val hidden = HiddenApps.INSTANCE.get(context)
            val users = UserCache.INSTANCE.get(context)
            return if (serial == null) users.userProfiles.any { hidden.isHidden(packageName, it) }
            else hidden.isHidden(packageName, users.getUserForSerialNumber(serial))
        }

        private fun endProcess() {
            Utilities.restart()
            // The loaded model belongs to the old stores. Without this thread it cannot write to
            // the new ones.
            SystemClock.sleep(TimeUnit.SECONDS.toMillis(3))
            exitProcess(0)
        }
    }
}
