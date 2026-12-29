/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import com.android.launcher3.LauncherFiles
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.allapps.folders.DrawerFolder
import com.android.launcher3.allapps.folders.UserType
import com.android.launcher3.customization.IconPhotoStore
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.provider.LauncherDbUtils.SQLiteTransaction
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.util.SQLiteTable
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URISyntaxException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class BackupError {
    /** The user has not unlocked the device yet. */
    LOCKED,
    /** There is no stored layout yet. */
    NOT_LOADED,
    /** The home screen shows a fallback because its own layout could not be opened. */
    STAND_IN,
    BUSY,
    /** There are [LayoutBackupManager.MAX_MANUAL] manual backups. */
    TOO_MANY,
    /** The backup is not in the list anymore. */
    MISSING,
    DAMAGED,
    NEWER_VERSION,
    UNSUPPORTED_GRID,
    /** Reading or writing failed, for example because the storage is full. */
    FAILED,
}

class BackupException(val error: BackupError, message: String, cause: Throwable? = null) :
    Exception(message, cause)

internal fun damaged(message: String, cause: Throwable? = null) =
    BackupException(BackupError.DAMAGED, message, cause)

enum class BackupKind {
    MANUAL,
    AUTOMATIC,
    SAFETY,
    GRID_CHANGE,
}

/** A user of the device that made the backup. [id] is the one that names and icons are kept by. */
data class BackupUser(val serial: Long, val id: Int, val type: UserType)

/** What `manifest.json` says. [grid] has the preferences that must match the stores. */
data class LayoutManifest(
    val name: String,
    val time: Long,
    val kind: BackupKind,
    val schema: Int,
    val grid: Map<String, Any>,
    val users: List<BackupUser>,
    /** The kept pages and the main page by store name, as in [LauncherPrefs.HOME_PAGES]. */
    val pages: JSONObject,
    /** Tells whether two backups have the same layout. */
    val content: String,
    /** The items that were not written, such as those of the private space. */
    val leftOut: Int,
) {
    private val size = (grid.getValue(SIZE) as String).split(",").map { it.toInt() }
    val columns: Int
        get() = size[0]

    val rows: Int
        get() = size[1]

    val dockCount: Int
        get() = grid[LauncherPrefs.HOTSEAT_COUNT.sharedPrefKey] as? Int ?: -1

    val gridName: String?
        get() = grid[LauncherPrefs.GRID_NAME.sharedPrefKey] as? String

    val database: String
        get() = grid.getValue(DATABASE) as String

    val isCustomSize: Boolean
        get() = grid[ModelDbController.CUSTOM_GRID_DB] == database

    val isFreeLayout: Boolean
        get() = grid[LauncherPrefs.WORKSPACE_FREE_MODE.sharedPrefKey] == true

    val isFixedLandscape: Boolean
        get() = grid[LauncherPrefs.FIXED_LANDSCAPE_MODE.sharedPrefKey] == true

    internal fun toJson(format: Int, widgets: JSONArray, entries: JSONObject): JSONObject =
        JSONObject()
            .put("format", format)
            .put("schema", schema)
            .put("name", name)
            .put("time", time)
            // Older launchers keep manual copies and ignore the extra field.
            .put("kind", if (kind == BackupKind.GRID_CHANGE) BackupKind.MANUAL.name else kind.name)
            .apply { if (kind == BackupKind.GRID_CHANGE) put("beforeGridChange", true) }
            .put("grid", TypedValues.toJson(grid))
            .put(
                "users",
                JSONArray(
                    users.map {
                        JSONObject()
                            .put("serial", it.serial)
                            .put("id", it.id)
                            .put("type", it.type.name)
                    }
                ),
            )
            .put("widgets", widgets)
            .put("pages", pages)
            .put("content", content)
            .put("leftOut", leftOut)
            .put("entries", entries)

    companion object {
        private val SIZE = LauncherPrefs.WORKSPACE_SIZE.sharedPrefKey
        private val DATABASE = LauncherPrefs.DB_FILE.sharedPrefKey

        /** The keys of [grid], each with a value of its type. */
        internal val GRID_KEYS: Map<String, Any> =
            mapOf(
                SIZE to "",
                DATABASE to "",
                LauncherPrefs.HOTSEAT_COUNT.sharedPrefKey to 0,
                LauncherPrefs.DEVICE_TYPE.sharedPrefKey to 0,
                LauncherPrefs.GRID_TYPE.sharedPrefKey to 0,
                ModelDbController.CUSTOM_GRID_DB to "",
                LauncherPrefs.GRID_NAME.sharedPrefKey to "",
                LauncherPrefs.NON_FIXED_LANDSCAPE_GRID_NAME.sharedPrefKey to "",
                LauncherPrefs.GRID_COLUMNS.sharedPrefKey to 0,
                LauncherPrefs.GRID_ROWS.sharedPrefKey to 0,
                LauncherPrefs.FIXED_LANDSCAPE_MODE.sharedPrefKey to false,
                LauncherPrefs.WORKSPACE_FREE_MODE.sharedPrefKey to false,
            )

        @Throws(BackupException::class)
        internal fun fromJson(json: JSONObject): LayoutManifest =
            try {
                if (
                    json.getInt("format") > LayoutBackupFile.FORMAT ||
                        json.getInt("schema") > DatabaseHelper.SCHEMA_VERSION
                ) {
                    throw BackupException(BackupError.NEWER_VERSION, "Made by a newer version")
                }
                require(json.getInt("format") >= LayoutBackupFile.FORMAT_WITHOUT_PHOTOS)
                val grid = TypedValues.fromJson(json.getJSONObject("grid"))
                for ((key, value) in grid) {
                    // These are read at every start, where a wrong type would crash.
                    require(TypedValues.isSameType(GRID_KEYS.getValue(key), value))
                }
                require(grid[DATABASE] in LauncherFiles.GRID_DB_FILES)
                require((grid.getValue(SIZE) as String).matches(Regex("\\d{1,2},\\d{1,2}")))
                val users = json.getJSONArray("users")
                LayoutManifest(
                    json.getString("name"),
                    json.getLong("time"),
                    BackupKind.valueOf(json.getString("kind")).let {
                        if (it == BackupKind.MANUAL && json.optBoolean("beforeGridChange")) {
                            BackupKind.GRID_CHANGE
                        } else it
                    },
                    json.getInt("schema"),
                    grid,
                    (0 until users.length()).map {
                        val user = users.getJSONObject(it)
                        BackupUser(
                            user.getLong("serial"),
                            user.getInt("id"),
                            UserType.valueOf(user.getString("type")),
                        )
                    },
                    json.getJSONObject("pages"),
                    json.getString("content"),
                    json.getInt("leftOut"),
                )
            } catch (e: JSONException) {
                throw damaged("Unreadable manifest", e)
            } catch (e: IllegalArgumentException) {
                throw damaged("Invalid manifest", e)
            } catch (e: NoSuchElementException) {
                throw damaged("Incomplete manifest", e)
            }
    }
}

/** Preference values with their types, which JSON does not keep. */
internal object TypedValues {
    fun toJson(values: Map<String, *>): JSONObject {
        val json = JSONObject()
        for ((key, value) in values) {
            val typed =
                when (value) {
                    is Boolean -> JSONArray().put("boolean").put(value)
                    is Int -> JSONArray().put("int").put(value)
                    is Long -> JSONArray().put("long").put(value)
                    is Float -> JSONArray().put("float").put(value.toString())
                    is String -> JSONArray().put("string").put(value)
                    is Set<*> -> JSONArray().put("set").put(JSONArray(value.toList()))
                    else -> throw IllegalArgumentException("No type for the value of $key")
                }
            json.put(key, typed)
        }
        return json
    }

    fun fromJson(json: JSONObject): Map<String, Any> = buildMap {
        for (key in json.keys()) {
            val typed = json.getJSONArray(key)
            val value: Any =
                when (typed.getString(0)) {
                    "boolean" -> typed.getBoolean(1)
                    "int" -> typed.getInt(1)
                    "long" -> typed.getLong(1)
                    "float" -> typed.getString(1).toFloat()
                    "string" -> typed.getString(1)
                    "set" -> {
                        val items = typed.getJSONArray(1)
                        (0 until items.length()).mapTo(mutableSetOf<String>()) {
                            items.getString(it)
                        }
                    }
                    else -> throw JSONException("Unknown type of $key")
                }
            put(key, value)
        }
    }

    fun isSameType(a: Any, b: Any): Boolean =
        if (a is Set<*>) b is Set<*> else a.javaClass == b.javaClass
}

/** The backup file: a zip with a manifest, one or two stores, the settings and icon photos. */
internal object LayoutBackupFile {
    const val FORMAT = 3
    private const val FORMAT_WITH_PHOTOS = 2
    /** Still written if there are no photos, so that older versions can read it. */
    const val FORMAT_WITHOUT_PHOTOS = 1
    const val EXTENSION = ".homebackup"
    const val GRID_STORE = "layout.db"
    const val FREE_STORE = "layout_free.db"
    const val SETTINGS = "settings.json"
    private const val MANIFEST = "manifest.json"
    private const val MAX_ENTRY_BYTES = 20L * 1024 * 1024
    /** For all photos together, which is more than 200 usual ones. */
    private const val MAX_PHOTO_BYTES = 64L * 1024 * 1024
    private const val MAX_PHOTOS = 500
    private val DATA = listOf(GRID_STORE, FREE_STORE, SETTINGS)

    /** The photos of [IconPhotoStore] in [dir]. */
    fun photos(dir: File): List<File> =
        dir.listFiles().orEmpty().filter { IconPhotoStore.isValidName(it.name) }.sorted()

    /** Writes the entries that are in [dir]. Does not close [out]. */
    fun write(dir: File, manifest: LayoutManifest, out: OutputStream): LayoutManifest {
        val data = DATA.map { File(dir, it) }.filter { it.exists() }
        val photos = photos(dir)
        // Otherwise it could not be read again.
        if (
            photos.size > MAX_PHOTOS ||
                photos.any { it.length() > IconPhotoStore.MAX_FILE_BYTES } ||
                photos.sumOf { it.length() } > MAX_PHOTO_BYTES
        ) {
            throw IOException("The photos are too large")
        }
        val files = data + photos
        val entries = JSONObject()
        val widgets = JSONArray()
        // One format covers both stores. Older backups can have widgets inside folders.
        val stores = data.filter { it.name != SETTINGS }.associateWith(StoreFile::stackRows)
        val hasStacks = stores.values.any { it.members.isNotEmpty() }
        var leftOut = manifest.leftOut
        if (hasStacks) {
            for ((file, rows) in stores) {
                if (rows.invalid.isNotEmpty()) {
                    leftOut += StoreFile.remove(file) { it.id in rows.invalid }
                }
            }
        }
        for (file in files) {
            if (file.length() > MAX_ENTRY_BYTES) throw IOException("${file.name} is too large")
            if (file in stores) {
                StoreFile.widgets(file).forEach { widgets.put(it) }
            }
            entries.put(
                file.name,
                JSONObject().put("size", file.length()).put("sha256", hash(file)),
            )
        }
        val zip = ZipOutputStream(out)
        zip.putNextEntry(ZipEntry(MANIFEST))
        val format =
            when {
                hasStacks -> FORMAT
                photos.isEmpty() -> FORMAT_WITHOUT_PHOTOS
                else -> FORMAT_WITH_PHOTOS
            }
        val written = manifest.copy(leftOut = leftOut)
        zip.write(written.toJson(format, widgets, entries).toString().toByteArray())
        zip.closeEntry()
        for (file in files) {
            zip.putNextEntry(ZipEntry(file.name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        zip.finish()
        zip.flush()
        return written
    }

    /** Extracts [input] into the empty [dir] and checks everything that needs no device state. */
    @Throws(BackupException::class, IOException::class)
    fun read(input: InputStream, dir: File): LayoutManifest {
        var json: JSONObject? = null
        var manifest: LayoutManifest? = null
        val found = mutableSetOf<String>()
        var photoCount = 0
        var photoBytes = 0L
        try {
            val zip = ZipInputStream(input)
            while (true) {
                val name = (zip.nextEntry ?: break).name
                if (name == MANIFEST && json == null) {
                    json = parse(ByteArrayOutputStream().also { copy(zip, it) }.toString("UTF-8"))
                    // Before the other entries, because a newer format can have more of them.
                    manifest = LayoutManifest.fromJson(json)
                    continue
                }
                // Neither kind of name can lead out of the directory.
                val isPhoto = IconPhotoStore.isValidName(name)
                if ((!isPhoto && name !in DATA) || !found.add(name)) {
                    throw damaged("Unexpected entry")
                }
                if (isPhoto && ++photoCount > MAX_PHOTOS) throw damaged("Too many photos")
                val file = File(dir, name)
                val limit = if (isPhoto) IconPhotoStore.MAX_FILE_BYTES else MAX_ENTRY_BYTES
                file.outputStream().use { copy(zip, it, limit) }
                if (isPhoto) {
                    photoBytes += file.length()
                    if (photoBytes > MAX_PHOTO_BYTES) throw damaged("The photos are too large")
                    if (!IconPhotoStore.isValidFile(file)) throw damaged("Unusable photo")
                }
            }
        } catch (e: ZipException) {
            throw damaged("Not a complete zip file", e)
        } catch (e: EOFException) {
            throw damaged("Truncated file", e)
        } catch (e: IllegalArgumentException) {
            throw damaged("Invalid entry name", e)
        }
        if (json == null || manifest == null) throw damaged("No manifest")
        try {
            val entries = json.getJSONObject("entries")
            if (
                entries.keys().asSequence().toSet() != found ||
                    SETTINGS !in found ||
                    (GRID_STORE !in found && FREE_STORE !in found)
            ) {
                throw damaged("Missing entry")
            }
            for (name in found) {
                val file = File(dir, name)
                val entry = entries.getJSONObject(name)
                if (
                    entry.getLong("size") != file.length() ||
                        entry.getString("sha256") != hash(file)
                ) {
                    throw damaged("$name was changed")
                }
                if (name == GRID_STORE || name == FREE_STORE) {
                    StoreFile.validate(file, json.getInt("format"))
                }
            }
        } catch (e: JSONException) {
            throw damaged("Unreadable list of entries", e)
        }
        return manifest
    }

    /** Only reads the manifest, for the list. */
    @Throws(BackupException::class, IOException::class)
    fun readManifest(file: File): LayoutManifest {
        val text =
            try {
                ZipFile(file).use { zip ->
                    val entry = zip.getEntry(MANIFEST) ?: throw damaged("No manifest")
                    val bytes = ByteArrayOutputStream()
                    zip.getInputStream(entry).use { copy(it, bytes) }
                    bytes.toString("UTF-8")
                }
            } catch (e: ZipException) {
                throw damaged("Not a complete zip file", e)
            }
        return LayoutManifest.fromJson(parse(text))
    }

    /** Creates [target] as a whole or not at all. */
    fun save(target: File, write: (OutputStream) -> Unit) {
        val temp = File(target.path + TEMP)
        try {
            FileOutputStream(temp).use {
                write(it)
                it.fd.sync()
            }
            move(temp, target)
            sync(requireNotNull(target.parentFile))
        } finally {
            temp.delete()
        }
    }

    fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /** Waits until the content of the file, or the names in the directory, are on the disk. */
    fun sync(file: File) =
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { it.force(true) }

    private fun parse(text: String): JSONObject =
        try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw damaged("Unreadable JSON", e)
        }

    private fun copy(input: InputStream, out: OutputStream, limit: Long = MAX_ENTRY_BYTES) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return
            total += count
            if (total > limit) throw damaged("Entry is too large")
            out.write(buffer, 0, count)
        }
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.forEachBlock { bytes, count -> digest.update(bytes, 0, count) }
        return digest.digest().toHexString()
    }

    private fun ByteArray.toHexString() = joinToString("") { "%02x".format(it) }

    const val TEMP = ".tmp"
}

/** What a restore changes in one store. */
data class StoreChanges(
    /** Items omitted during conversion, including the groups that this breaks. */
    val itemsLeftOut: Int,
    /** Widgets that get a new id, for which the system can ask the user. */
    val widgetsToBind: Int,
    /** Those of [widgetsToBind] that have a setup screen. */
    val widgetsToSetUp: Int,
)

/** Whether the widgets of a backup are still there. */
interface WidgetLookup {
    fun isBound(id: Int, provider: ComponentName, serial: Long): Boolean

    fun hasSetup(provider: ComponentName, serial: Long): Boolean

    fun isMissing(provider: ComponentName, serial: Long): Boolean = false
}

/** Work on a copy of a store that nothing else has open. */
internal object StoreFile {
    /** The oldest schema that a backup was ever written with. */
    private const val MIN_SCHEMA = 32
    private const val NEW_TABLE = "favorites_restored"
    private val NOT_CONTENT = setOf(Favorites.MODIFIED, Favorites.RESTORED, Favorites.ICON)
    private val FREE_COLUMNS =
        setOf(Favorites.FREEX, Favorites.FREEY, Favorites.FREE_SCALE, Favorites.FREE_ROTATION)

    class Row(
        val id: Int,
        val container: Int,
        val type: Int,
        val serial: Long?,
        private val intent: String?,
        val provider: String?,
    ) {
        /** Such a folder gets its items from the app list. */
        val isLinkedFolder: Boolean
            get() = type == Favorites.ITEM_TYPE_FOLDER && DrawerFolder.idOrNull(intent) != null

        val packageName: String?
            get() {
                provider
                    ?.let { ComponentName.unflattenFromString(it) }
                    ?.let {
                        return it.packageName
                    }
                if (type == Favorites.ITEM_TYPE_FOLDER || intent == null) return null
                return try {
                    Intent.parseUri(intent, 0).let { it.component?.packageName ?: it.`package` }
                } catch (e: URISyntaxException) {
                    null
                }
            }
    }

    // The default error handler would delete the file.
    private fun open(file: File): SQLiteDatabase =
        SQLiteDatabase.openDatabase(
            file.path,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ) {
            error("Corrupt store ${file.name}")
        }

    @Throws(BackupException::class)
    // Capture checks the schema before filtering. Only the final copies decide the format.
    fun validate(file: File, format: Int? = LayoutBackupFile.FORMAT): Unit =
        guarded(file) { db ->
            if (db.version > DatabaseHelper.SCHEMA_VERSION) {
                throw BackupException(BackupError.NEWER_VERSION, "Made by a newer version")
            }
            check(DatabaseUtils.stringForQuery(db, "PRAGMA integrity_check", null) == "ok")
            // DatabaseHelper empties a store that is too old for its upgrades.
            check(db.version >= MIN_SCHEMA)
            check(
                DatabaseUtils.longForQuery(
                    db,
                    "SELECT COUNT(*) FROM sqlite_master WHERE type IN ('trigger', 'view')",
                    null,
                ) == 0L
            )
            val columns =
                db.rawQuery("PRAGMA table_info(${Favorites.TABLE_NAME})", null).use { c ->
                    val name = c.getColumnIndexOrThrow("name")
                    buildSet { while (c.moveToNext()) add(c.getString(name)) }
                }
            check(columns.containsAll(Favorites.getColumnsToTypes(0).keys - FREE_COLUMNS))
            if (format != null) {
                val groups = stackRows(db)
                if (format < LayoutBackupFile.FORMAT) {
                    check(groups.members.isEmpty()) { "Widget stack in an older format" }
                } else {
                    check(groups.invalid.isEmpty()) { "Invalid widget links" }
                }
            }
        }

    fun stackRows(file: File): WidgetStackRows.Groups = guarded(file) { stackRows(it) }

    private fun stackRows(db: SQLiteDatabase) =
        WidgetStackRows.read(SQLiteTable(db, Favorites.TABLE_NAME))

    private fun <T> guarded(file: File, work: (SQLiteDatabase) -> T): T =
        try {
            open(file).use(work)
        } catch (e: SQLiteFullException) {
            throw storageFailed(file, e)
        } catch (e: SQLiteDiskIOException) {
            throw storageFailed(file, e)
        } catch (e: SQLiteCantOpenDatabaseException) {
            throw storageFailed(file, e)
        } catch (e: RuntimeException) {
            throw damaged("Unusable store ${file.name}", e)
        }

    private fun storageFailed(file: File, cause: Exception) =
        BackupException(BackupError.FAILED, "Cannot use ${file.name}", cause)

    /** Deletes the rows that [isDropped] and leaves nothing of them in the file. */
    fun remove(file: File, isDropped: (Row) -> Boolean): Int =
        guarded(file) { db ->
            val count = SQLiteTransaction(db).use { t -> drop(db, isDropped).also { t.commit() } }
            if (count > 0) db.execSQL("VACUUM")
            count
        }

    /** Also drops what the loader would delete because of it, so that all of it is counted. */
    private fun drop(db: SQLiteDatabase, isDropped: (Row) -> Boolean): Int {
        val rows = rows(db)
        val children =
            rows.filter { it.type != Favorites.ITEM_TYPE_APPWIDGET }.groupBy { it.container }
        val dropped = rows.filter(isDropped).mapTo(mutableSetOf()) { it.id }
        do {
            val more =
                rows.filter { row ->
                    val items = children[row.id].orEmpty()
                    val lost = items.count { it.id in dropped }
                    row.type != Favorites.ITEM_TYPE_APPWIDGET &&
                        row.id !in dropped &&
                        (row.container in dropped ||
                            lost > 0 && row.type == Favorites.ITEM_TYPE_APP_GROUP ||
                            lost > 0 && lost == items.size && !row.isLinkedFolder)
                }
            more.forEach { dropped.add(it.id) }
        } while (more.isNotEmpty())
        if (dropped.isEmpty()) return 0
        val table = SQLiteTable(db, Favorites.TABLE_NAME)
        if (WidgetStackRows.read(table).members.isNotEmpty()) {
            check(WidgetStackRows.delete(db, dropped) == dropped.size)
            return dropped.size
        }
        for (id in dropped) {
            check(db.delete(Favorites.TABLE_NAME, "_id = ?", arrayOf(id.toString())) == 1)
        }
        return dropped.size
    }

    private fun rows(db: SQLiteDatabase): List<Row> =
        db.query(
                Favorites.TABLE_NAME,
                arrayOf(
                    Favorites._ID,
                    Favorites.CONTAINER,
                    Favorites.ITEM_TYPE,
                    Favorites.PROFILE_ID,
                    Favorites.INTENT,
                    Favorites.APPWIDGET_PROVIDER,
                ),
                null,
                null,
                null,
                null,
                null,
            )
            .use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(
                            Row(
                                c.getInt(0),
                                c.getInt(1),
                                c.getInt(2),
                                if (c.isNull(3)) null else c.getLong(3),
                                c.getString(4),
                                c.getString(5),
                            )
                        )
                    }
                }
            }

    /** Makes the store one of this device. [users] has the new serial of each old one. */
    fun convert(
        file: File,
        users: Map<Long, Long>,
        mainSerial: Long,
        lookup: WidgetLookup,
    ): StoreChanges =
        guarded(file) { db ->
            SQLiteTransaction(db).use { transaction ->
                renewTable(db, mainSerial)
                val groups = stackRows(db)
                // A legacy store has no stacks. Its folder rows passed validation on read.
                check(groups.members.isEmpty() || groups.invalid.isEmpty()) {
                    "Invalid widget links"
                }
                val stacked = groups.members.keys + groups.members.values.flatten()
                val missing = mutableMapOf<Pair<ComponentName, Long>, Boolean>()
                val leftOut =
                    drop(db) { row ->
                        val serial = users[row.serial] ?: return@drop true
                        if (row.type != Favorites.ITEM_TYPE_APPWIDGET || row.id !in stacked) {
                            return@drop false
                        }
                        val provider =
                            row.provider?.let(ComponentName::unflattenFromString)
                                ?: return@drop true
                        missing.getOrPut(provider to serial) { lookup.isMissing(provider, serial) }
                    }
                // Through negative serials, because an old one can be the new one of another user.
                for ((old, new) in users) {
                    if (old != new) RestoreDbTask().migrateProfileId(db, old, -1 - new)
                }
                db.execSQL("UPDATE favorites SET profileId = -1 - profileId WHERE profileId < 0")
                val (toBind, toSetUp) = resetWidgets(db, lookup)
                transaction.commit()
                StoreChanges(leftOut, toBind, toSetUp)
            }
        }

    /**
     * Gives the table the columns and the default user of this device. By name: in a store that was
     * upgraded, the free layout columns are the last ones.
     */
    private fun renewTable(db: SQLiteDatabase, mainSerial: Long) {
        val table = Favorites.TABLE_NAME
        val count = DatabaseUtils.queryNumEntries(db, table)
        Favorites.ensureFreePositionColumns(db, table)
        Favorites.addTableToDb(db, mainSerial, false, NEW_TABLE)
        val columns = Favorites.getColumns(mainSerial)
        db.execSQL("INSERT INTO $NEW_TABLE ($columns) SELECT $columns FROM $table")
        check(DatabaseUtils.queryNumEntries(db, NEW_TABLE) == count)
        db.execSQL("DROP TABLE $table")
        db.execSQL("ALTER TABLE $NEW_TABLE RENAME TO $table")
    }

    private fun resetWidgets(db: SQLiteDatabase, lookup: WidgetLookup): Pair<Int, Int> {
        val cleared = mutableListOf<Int>()
        var toSetUp = 0
        queryWidgets(db) { id, widgetId, provider, serial ->
            val component = provider?.let { ComponentName.unflattenFromString(it) }
            val isKept =
                widgetId <= LauncherAppWidgetInfo.CUSTOM_WIDGET_ID ||
                    component != null && lookup.isBound(widgetId, component, serial)
            if (!isKept) {
                cleared.add(id)
                if (component != null && lookup.hasSetup(component, serial)) toSetUp++
            }
        }
        val values =
            ContentValues().apply {
                put(Favorites.APPWIDGET_ID, LauncherAppWidgetInfo.NO_ID)
                put(
                    Favorites.RESTORED,
                    LauncherAppWidgetInfo.FLAG_ID_NOT_VALID or
                        LauncherAppWidgetInfo.FLAG_PROVIDER_NOT_READY or
                        LauncherAppWidgetInfo.FLAG_UI_NOT_READY,
                )
            }
        for (id in cleared) {
            check(db.update(Favorites.TABLE_NAME, values, "_id = ?", arrayOf(id.toString())) == 1)
        }
        return cleared.size to toSetUp
    }

    fun widgets(file: File): List<JSONObject> =
        guarded(file) { db ->
            buildList<JSONObject> {
                queryWidgets(db) { _, widgetId, provider, serial ->
                    add(
                        JSONObject()
                            .put("id", widgetId)
                            .put("provider", provider)
                            .put("user", serial)
                    )
                }
            }
        }

    private fun queryWidgets(db: SQLiteDatabase, visit: (Int, Int, String?, Long) -> Unit) {
        db.query(
                Favorites.TABLE_NAME,
                arrayOf(
                    Favorites._ID,
                    Favorites.APPWIDGET_ID,
                    Favorites.APPWIDGET_PROVIDER,
                    Favorites.PROFILE_ID,
                ),
                "${Favorites.ITEM_TYPE} = ${Favorites.ITEM_TYPE_APPWIDGET}",
                null,
                null,
                null,
                Favorites._ID,
            )
            .use { c ->
                while (c.moveToNext()) visit(c.getInt(0), c.getInt(1), c.getString(2), c.getLong(3))
            }
    }

    /** Adds all rows to [digest], without what changes when the layout does not. */
    fun addContent(file: File, digest: MessageDigest) =
        guarded(file) { db ->
            db.query(Favorites.TABLE_NAME, null, null, null, null, null, Favorites._ID).use { c ->
                val columns = c.columnNames.filter { it !in NOT_CONTENT }.sorted()
                val indices = columns.map { c.getColumnIndexOrThrow(it) }
                while (c.moveToNext()) {
                    val row = JSONArray()
                    for (i in indices) {
                        row.put(
                            if (c.getType(i) == Cursor.FIELD_TYPE_NULL) null else c.getString(i)
                        )
                    }
                    digest.update(row.toString().toByteArray())
                }
            }
        }
}
