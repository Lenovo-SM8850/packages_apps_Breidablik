/*
 * Copyright (C) 2023 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.model

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.net.Uri.Builder
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.text.TextUtils
import android.util.Log
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import com.android.launcher3.ConstantItem
import com.android.launcher3.DefaultLayoutParser
import com.android.launcher3.EncryptionType.ENCRYPTED
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherAppState.Companion.getIDP
import com.android.launcher3.LauncherFiles
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.backedUpItem
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.R
import com.android.launcher3.Utilities.firstPagePinnedItemEnabled
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.backuprestore.LauncherRestoreEventLogger
import com.android.launcher3.backuprestore.LauncherRestoreEventLogger.RestoreError.Companion.GRID_MIGRATION_FAILURE
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.logging.FileLog
import com.android.launcher3.model.GridMigrationOption.Companion.from
import com.android.launcher3.model.GridSizeMigrationDBController.needsToMigrate
import com.android.launcher3.pm.UserCache
import com.android.launcher3.provider.LauncherDbUtils.SQLiteTransaction
import com.android.launcher3.provider.LauncherDbUtils.tableExists
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.provider.RestoreDbTask.Companion.sendMetricsForFailedMigration
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.SQLiteTable
import com.android.launcher3.util.SandboxContext
import com.android.launcher3.util.WriteProtectedSQLiteTable
import com.android.launcher3.widget.LauncherWidgetHolder
import java.util.concurrent.CancellationException
import javax.inject.Inject
import javax.inject.Provider

/**
 * Utility class which maintains an instance of Launcher database and provides utility methods
 * around it.
 */
@LauncherAppSingleton
class ModelDbController
@Inject
internal constructor(
    @ApplicationContext private val context: Context,
    private val idp: InvariantDeviceProfile,
    private val prefs: LauncherPrefs,
    private val userCache: UserCache,
    private val layoutParserFactory: LayoutParserFactory,
    private val migrationLogicFactory: Provider<GridSizeMigrationLogic>,
) {

    private lateinit var openHelper: DatabaseHelper

    val databaseName: String
        @Synchronized
        get() {
            createDbIfNotExists()
            return openHelper.databaseName
        }

    @Synchronized
    private fun createDbIfNotExists() {
        if (!::openHelper.isInitialized) {
            if (!RestoreDbTask.isPending(prefs)) {
                openHelper = openActiveStoreLocked()
                return
            }
            val source = DeviceGridState(prefs)
            // createRestoreTask removes every other grid file before returning.
            if (!validStore(source) || !hasFavorites(source.dbFile)) {
                FileLog.e(TAG, "Missing restore source, retaining other launcher databases")
                prefs.removeSync(LauncherPrefs.RESTORE_DEVICE)
                openHelper = openActiveStoreLocked()
                return
            }
            val restoreTask = RestoreDbTask.createRestoreTask(context)
            openHelper = createDatabaseHelper(forMigration = false, source.dbFile)
            restoreTask.accept(this)
            if (WorkspaceFreeMode.isEnabled(context)) switchActiveStore()
        }
    }

    private fun gridDbFile(): String = prefs.get(LauncherPrefs.DB_FILE).ifEmpty { idp.dbFile }

    private fun resolveActiveDbFile(gridDb: String = gridDbFile()): String =
        if (WorkspaceFreeMode.isEnabled(context)) WorkspaceFreeMode.freeDbName(gridDb) else gridDb

    private fun openActiveStoreLocked(): DatabaseHelper {
        val gridDb = gridDbFile()
        val target = resolveActiveDbFile(gridDb)
        if (
            WorkspaceFreeMode.isEnabled(context) &&
                !WorkspaceFreeMode.storeExists(context, target)
        ) {
            val original = createDatabaseHelper(forMigration = false, gridDb)
            try {
                WorkspaceFreeMode.copyStore(context, original.writableDatabase, target)
            } catch (e: Exception) {
                FileLog.e(TAG, "Failed to copy free-layout store", e)
                return original
            }
            if (original.databaseName != target) {
                original.close()
            }
        }
        return createDatabaseHelper(forMigration = false, target)
    }

    /**
     * Opens the grid or free-layout database matching the current preference. First enable copies
     * the original store when the free store is missing.
     */
    @Synchronized
    @WorkerThread
    fun switchActiveStore() {
        createDbIfNotExists()
        val target = resolveActiveDbFile()
        if (openHelper.databaseName == target) {
            return
        }
        if (
            WorkspaceFreeMode.isEnabled(context) &&
                !WorkspaceFreeMode.storeExists(context, target)
        ) {
            try {
                WorkspaceFreeMode.copyStore(context, openHelper.writableDatabase, target)
            } catch (e: Exception) {
                FileLog.e(TAG, "Failed to copy free-layout store", e)
                return
            }
        }
        val oldHelper = openHelper
        openHelper = createDatabaseHelper(forMigration = false, target)
        if (openHelper !== oldHelper) {
            oldHelper.close()
        }
        FileLog.d(TAG, "Switched launcher store to ${openHelper.databaseName}")
    }

    /**
     * Deletes free-layout databases. The grid store is left in place. When free layout is on,
     * a new free store is copied from the grid store afterwards.
     */
    @Synchronized
    @WorkerThread
    fun clearFreeStore() {
        createDbIfNotExists()
        val freeName = WorkspaceFreeMode.freeDbName(gridDbFile())
        if (openHelper.databaseName == freeName) {
            val gridHelper = createDatabaseHelper(forMigration = false, gridDbFile())
            val oldHelper = openHelper
            openHelper = gridHelper
            if (oldHelper !== gridHelper) {
                oldHelper.close()
            }
        }
        val names = linkedSetOf(freeName)
        val dir = context.getDatabasePath(freeName).parentFile
        dir?.list()?.forEach { entry ->
            if (entry.endsWith("_free.db")) {
                names.add(entry)
            }
        }
        for (name in names) {
            if (name == openHelper.databaseName) {
                continue
            }
            context.deleteDatabase(name)
        }
        if (WorkspaceFreeMode.isEnabled(context)) {
            switchActiveStore()
        }
        FileLog.d(TAG, "Cleared free-layout store; open=${openHelper.databaseName}")
    }

    private fun createDatabaseHelper(forMigration: Boolean, dbFile: String): DatabaseHelper {
        // Set the flag for empty DB
        val onEmptyDbCreateCallback =
            if (forMigration) Runnable {}
            else Runnable { prefs.putSync(getEmptyDbCreatedKey(dbFile).to(true)) }

        val databaseHelper = DatabaseHelper(context, dbFile, onEmptyDbCreateCallback)
        try {
            // Table creation sometimes fails silently, which leads to a crash loop.
            // This way, we will try to create a table every time after crash, so the device
            // would eventually be able to recover.
            if (!tableExists(databaseHelper.readableDatabase, Favorites.TABLE_NAME)) {
                Log.e(TAG, "Tables are missing after onCreate has been called. Trying to recreate")
                // This operation is a no-op if the table already exists.
                Favorites.addTableToDb(
                    databaseHelper.writableDatabase,
                    getSerialNumberForUser(Process.myUserHandle()),
                    true, /* optional */
                )
            }
            databaseHelper.initIds()
            return databaseHelper
        } catch (e: Exception) {
            databaseHelper.close()
            throw e
        }
    }

    /** Refer [SQLiteDatabase.query] */
    @WorkerThread
    fun query(
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor =
        getTable().query(projection, selection, selectionArgs, sortOrder).apply {
            extras = Bundle().apply { putString(EXTRA_DB_NAME, openHelper.databaseName) }
        }

    /** Refer [SQLiteDatabase.insert] */
    @WorkerThread
    fun insert(initialValues: ContentValues?): Int {
        createDbIfNotExists()
        return openHelper.insertAndCheck(openHelper.writableDatabase, initialValues)
    }

    /** Refer [SQLiteDatabase.delete] */
    @WorkerThread
    fun delete(selection: String?, selectionArgs: Array<String>?): Int =
        getTable().delete(selection, selectionArgs)

    /** Refer [SQLiteDatabase.update] */
    @WorkerThread
    fun update(values: ContentValues, selection: String?, selectionArgs: Array<String>?): Int =
        getTable().update(values, selection, selectionArgs)

    /** Clears a previously set flag corresponding to empty db creation */
    @WorkerThread
    fun clearEmptyDbFlag() {
        createDbIfNotExists()
        clearFlagEmptyDbCreated()
    }

    /**
     * Updates the generated item ID counter for test, so that next item addition doesn't conflict
     * with preloaded data
     */
    @VisibleForTesting
    fun updateMaxIdForTest(itemId: Int) {
        createDbIfNotExists()
        openHelper.updateMaxId(itemId)
    }

    /** Generates an id to be used for new item in the favorites table */
    @WorkerThread
    fun generateNewItemId(): Int {
        createDbIfNotExists()
        return openHelper.generateNewItemId()
    }

    /** Generates an id to be used for new workspace screen */
    @get:WorkerThread
    val newScreenId: Int
        get() {
            createDbIfNotExists()
            return openHelper.newScreenId
        }

    /** Creates an empty DB clearing all existing data */
    @WorkerThread
    fun createEmptyDB() {
        createDbIfNotExists()
        openHelper.createEmptyDB(openHelper.writableDatabase)
        prefs.putSync(emptyDbCreatedKey.to(true))
    }

    /** Removes any widget which are present in the framework, but not in out internal DB */
    @WorkerThread
    fun removeGhostWidgets() {
        createDbIfNotExists()
        val extraValid =
            WorkspaceFreeMode.widgetIdsInStore(context, WorkspaceFreeMode.otherDbName(openHelper.databaseName))
        openHelper.removeGhostWidgets(openHelper.writableDatabase, extraValid)
    }

    /** Returns a new [SQLiteTransaction] */
    @WorkerThread
    fun newTransaction(): SQLiteTransaction {
        createDbIfNotExists()
        return SQLiteTransaction(openHelper.writableDatabase)
    }

    /** Resets the launcher DB if we should reset it. */
    private fun resetLauncherDb(restoreEventLogger: LauncherRestoreEventLogger?) {
        restoreEventLogger?.sendMetricsForFailedMigration(getTable(), GRID_MIGRATION_FAILURE)
        FileLog.d(TAG, "resetLauncherDb: Migration failed: resetting launcher database")
        createEmptyDB()
        prefs.putSync(getEmptyDbCreatedKey(openHelper.databaseName).to(true))

        // Write the grid state to avoid another migration
        DeviceGridState(idp).writeToPrefs(context)
    }

    /** Determines if we should reset the DB. */
    private fun shouldResetDb(): Boolean {
        // If we already have a new DB, ignore migration
        if (prefs.get(emptyDbCreatedKey)) {
            FileLog.d(TAG, "isThereExistingDb: new DB already created, skipping migration")
            return true
        }
        if (!needsToMigrate(context, idp)) {
            FileLog.d(TAG, "isGridMigrationNecessary: no grid migration needed")
            return false
        }
        val targetDbName = resolveActiveDbFile(DeviceGridState(idp).dbFile)
        val currentDbName = openHelper.databaseName
        if (TextUtils.equals(targetDbName, currentDbName)) {
            FileLog.e(
                TAG,
                "isCurrentDbSameAsTarget: target db is same as current current db: $currentDbName target db: $targetDbName",
            )
            return true
        }
        return false
    }

    @JvmOverloads
    @Synchronized
    @Throws(Exception::class)
    fun attemptMigrateDb(
        restoreEventLogger: LauncherRestoreEventLogger?,
        modelDelegate: ModelDelegate,
        grid: GridFit.Grid =
            GridFit.Grid(idp.numColumns, idp.numRows, firstPagePinnedItemEnabled(context)),
    ) {
        val src = DeviceGridState(prefs)
        val dest = DeviceGridState(idp)
        val custom = idp.hasCustomGridSize
        checkCurrent(dest, grid, custom)
        // A custom size can use a listed file, even after the user cleared both size keys.
        val wasCustom = prefs.backedUpPrefs.getString(CUSTOM_GRID_DB, null) == src.dbFile
        val afterRestore = prefs.get(LauncherPrefs.IS_FIRST_LOAD_AFTER_RESTORE)
        val target = from(dest.columns, dest.rows)
        val legacy =
            target != null && validStore(src) &&
                from(src.columns, src.rows)?.canMigrate(target, afterRestore) == true
        if (custom || wasCustom || (src.dbFile.isNotEmpty() && !legacy)) {
            try {
                check(validStore(dest))
                if (src.dbFile.isEmpty()) {
                    check(prefs.get(LauncherPrefs.WORKSPACE_SIZE).isEmpty())
                    check(!RestoreDbTask.isPending(prefs))
                } else {
                    check(validStore(src))
                    if (!src.isCompatible(dest) && !::openHelper.isInitialized) {
                        // Opening a missing source would manufacture an empty database and flag.
                        check(hasFavorites(src.dbFile))
                    }
                }
                createDbIfNotExists()
                checkCurrent(dest, grid, custom)
                if (src.dbFile.isEmpty() || src.isCompatible(dest)) {
                    check(WorkspaceFreeMode.baseDbName(openHelper.databaseName) == dest.dbFile)
                    val populated = listOf(dest.dbFile, WorkspaceFreeMode.freeDbName(dest.dbFile))
                        .filter { prefs.get(getEmptyDbCreatedKey(it)) && hasFavorites(it) }
                    if (src.dbFile.isEmpty() || custom != wasCustom || populated.isNotEmpty()) {
                        publishGrid(dest, custom, populated)
                    }
                } else {
                    migrateStores(src, dest, grid, custom)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLog.e(TAG, "Failed to change grid", e)
                MAIN_EXECUTOR.execute {
                    if (idp.dbFile == dest.dbFile && idp.hasCustomGridSize == custom) {
                        if (validStore(src)) idp.setGridSize(src.columns, src.rows)
                        // A preview only changes its own copy.
                        if (context !is SandboxContext) {
                            Toast.makeText(context, R.string.grid_size_failed, Toast.LENGTH_SHORT)
                                .show()
                        }
                    }
                }
                throw CancellationException("Grid migration failed").apply { initCause(e) }
            }
            return
        }

        createDbIfNotExists()
        if (shouldResetDb()) {
            resetLauncherDb(restoreEventLogger)
            return
        }
        if (src.isCompatible(dest)) return
        val oldHelper = openHelper
        try {
            openHelper = createDatabaseHelper(forMigration = true, resolveActiveDbFile(dest.dbFile))
            migrationLogicFactory.get().migrateGrid(
                src, dest, openHelper, oldHelper.writableDatabase, modelDelegate
            )
        } catch (e: Exception) {
            resetLauncherDb(restoreEventLogger)
            throw Exception("attemptMigrateDb: Failed to migrate grid", e)
        } finally {
            if (openHelper !== oldHelper) oldHelper.close()
        }
    }

    private fun validStore(state: DeviceGridState): Boolean =
        state.dbFile in LauncherFiles.GRID_DB_FILES &&
            runCatching {
                state.dbFile == LauncherFiles.getGridDbFile(state.columns, state.rows)
            }.getOrDefault(false)

    private fun checkCurrent(dest: DeviceGridState, grid: GridFit.Grid, custom: Boolean) {
        if (dest.columns != grid.columns || dest.rows != grid.rows ||
            idp.numColumns != grid.columns || idp.numRows != grid.rows ||
            idp.dbFile != dest.dbFile || idp.hasCustomGridSize != custom
        ) throw CancellationException("Grid changed during migration")
    }

    private fun readStore(name: String): SQLiteDatabase =
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).absolutePath, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ) { error("Corrupt launcher store") }

    private fun hasFavorites(name: String): Boolean =
        WorkspaceFreeMode.storeExists(context, name) &&
            readStore(name).use { DatabaseUtils.queryNumEntries(it, TABLE_NAME) > 0 }

    private fun migrateStores(
        src: DeviceGridState, dest: DeviceGridState, grid: GridFit.Grid, custom: Boolean,
    ) {
        val old = openHelper
        check(WorkspaceFreeMode.baseDbName(old.databaseName) == src.dbFile)
        val free = WorkspaceFreeMode.freeDbName(src.dbFile)
        val sources = mutableListOf(src.dbFile)
        if (context.getDatabasePath(free).exists()) sources.add(free)
        check(old.databaseName in sources)
        val copies = sources.associate { name ->
            val target = if (name == free) WorkspaceFreeMode.freeDbName(dest.dbFile) else dest.dbFile
            check(WorkspaceFreeMode.storeExists(context, name))
            val rows =
                if (name == old.databaseName) snapshot(old.readableDatabase)
                else readStore(name).use { snapshot(it) }
            check(rows.isNotEmpty())
            target to rows
        }
        val active = resolveActiveDbFile(dest.dbFile)
        check(active in copies)
        for ((name, rows) in copies) {
            // SQLiteOpenHelper can reset an incompatible database before our transaction starts.
            if (WorkspaceFreeMode.storeExists(context, name)) {
                readStore(name).use { check(it.version == DatabaseHelper.SCHEMA_VERSION) }
            }
            createDatabaseHelper(true, name).use { helper ->
                val db = helper.writableDatabase
                SQLiteTransaction(db).use { transaction ->
                    val count = DatabaseUtils.queryNumEntries(db, TABLE_NAME)
                    check(db.delete(TABLE_NAME, null, null).toLong() == count)
                    for (row in rows.values) {
                        check(db.insertOrThrow(TABLE_NAME, null, row) >= 0)
                    }
                    verifyCopy(db, rows)
                    GridFit.fitInTransaction(db, grid, WorkspaceFreeMode.isFreeDb(name), false) {
                        id, values ->
                        val row = rows.getValue(id)
                        for (key in values.keySet()) row.put(key, values.getAsLong(key))
                    }
                    verifyCopy(db, rows)
                    transaction.commit()
                }
            }
        }

        // Reopening initializes the next item id from the copied rows.
        val next = createDatabaseHelper(true, active)
        try {
            verifyCopy(next.readableDatabase, copies.getValue(active))
            checkCurrent(dest, grid, custom)
            check(active == resolveActiveDbFile(dest.dbFile))
            publishGrid(dest, custom, copies.keys)
        } catch (e: Exception) {
            next.close()
            throw e
        }
        openHelper = next
        try {
            old.close()
        } catch (e: Exception) {
            FileLog.e(TAG, "Failed to close previous grid", e)
        }
    }

    private fun snapshot(db: SQLiteDatabase): Map<Int, ContentValues> {
        val rows = mutableMapOf<Int, ContentValues>()
        db.query(TABLE_NAME, null, null, null, null, null, null).use { c ->
            val names = c.columnNames
            while (c.moveToNext()) {
                val row = ContentValues(names.size)
                names.forEachIndexed { i, key ->
                    when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> row.putNull(key)
                        Cursor.FIELD_TYPE_INTEGER -> row.put(key, c.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> row.put(key, c.getDouble(i))
                        Cursor.FIELD_TYPE_BLOB -> row.put(key, c.getBlob(i))
                        else -> row.put(key, c.getString(i))
                    }
                }
                val id = Math.toIntExact(checkNotNull(row.getAsLong(_ID)))
                check(rows.put(id, row) == null)
            }
            check(rows.size == c.count)
        }
        return rows
    }

    private fun verifyCopy(db: SQLiteDatabase, expected: Map<Int, ContentValues>) {
        val actual = snapshot(db)
        check(actual.keys == expected.keys)
        for ((id, row) in expected) {
            val copy = actual.getValue(id)
            check(row.keySet() == copy.keySet())
            check(row.keySet().all { java.util.Objects.deepEquals(row.get(it), copy.get(it)) })
        }
    }

    private fun publishGrid(dest: DeviceGridState, custom: Boolean, targets: Collection<String>) {
        val storage = prefs.backedUpPrefs
        val changes = storage.edit()
            .putString(LauncherPrefs.WORKSPACE_SIZE.sharedPrefKey, "${dest.columns},${dest.rows}")
            .putInt(LauncherPrefs.HOTSEAT_COUNT.sharedPrefKey, dest.numHotseat)
            .putInt(LauncherPrefs.DEVICE_TYPE.sharedPrefKey, dest.deviceType)
            .putInt(LauncherPrefs.GRID_TYPE.sharedPrefKey, dest.gridType)
            .putString(LauncherPrefs.DB_FILE.sharedPrefKey, dest.dbFile)
            .putString(CUSTOM_GRID_DB, if (custom) dest.dbFile else null)
        for (name in targets) changes.remove(getEmptyDbCreatedKey(name).sharedPrefKey)
        // A failed commit still updates the in-process SharedPreferences map.
        val before = storage.all
        try {
            check(changes.commit()) { "Failed to publish grid" }
        } catch (e: Exception) {
            val rollback = storage.edit()
            val keys = listOf(
                LauncherPrefs.WORKSPACE_SIZE,
                LauncherPrefs.HOTSEAT_COUNT,
                LauncherPrefs.DEVICE_TYPE,
                LauncherPrefs.GRID_TYPE, LauncherPrefs.DB_FILE,
            ).map { it.sharedPrefKey } + CUSTOM_GRID_DB +
                targets.map { getEmptyDbCreatedKey(it).sharedPrefKey }
            for (key in keys) {
                when (val value = before[key]) {
                    is String -> rollback.putString(key, value)
                    is Int -> rollback.putInt(key, value)
                    is Boolean -> rollback.putBoolean(key, value)
                    else -> rollback.remove(key)
                }
            }
            rollback.commit()
            throw e
        }
    }

    @Synchronized
    @WorkerThread
    fun fitWorkspace(grid: GridFit.Grid): Int {
        GridFit.fitIfNeeded(
            openHelper.writableDatabase, grid, WorkspaceFreeMode.isFreeDb(openHelper.databaseName)
        )
        return relocateHotseatOverflow(grid)
    }

    @WorkerThread
    fun relocateHotseatOverflow(): Int =
        relocateHotseatOverflow(
            GridFit.Grid(idp.numColumns, idp.numRows, firstPagePinnedItemEnabled(context))
        )

    private fun relocateHotseatOverflow(grid: GridFit.Grid): Int {
        val count = idp.numDatabaseHotseatIcons
        HotseatOverflow.relocate(
            openHelper.writableDatabase,
            count,
            grid.columns,
            grid.rows,
            grid.pinnedFirstRow,
            WorkspaceFreeMode.isFreeDb(openHelper.databaseName),
        )
        return count
    }

    /** Returns the underlying model database */
    @Deprecated("Use [getTable] instead")
    val db: SQLiteDatabase
        get() {
            createDbIfNotExists()
            return openHelper.writableDatabase
        }

    /** Returns the underlying [SQLiteTable] for making persistent model changes */
    fun getTable(): SQLiteTable {
        createDbIfNotExists()
        return WriteProtectedSQLiteTable(openHelper.writableDatabase, TABLE_NAME)
    }

    private fun clearFlagEmptyDbCreated() {
        prefs.removeSync(emptyDbCreatedKey)
    }

    /**
     * Loads the default workspace based on the following priority scheme:
     * 1) From the app restrictions
     * 2) From a package provided by play store
     * 3) From a partner configuration APK, already in the system image
     * 4) The default configuration for the particular device
     *
     * Returns true if default favorites was loaded, false if a valid data already exists
     */
    @WorkerThread
    @Synchronized
    fun loadDefaultFavoritesIfNecessary(): Boolean {
        createDbIfNotExists()

        if (prefs.get(emptyDbCreatedKey)) {
            if (WorkspaceFreeMode.isFreeDb(openHelper.databaseName)) {
                val count =
                    android.database.DatabaseUtils.queryNumEntries(
                        openHelper.readableDatabase,
                        Favorites.TABLE_NAME,
                    )
                if (count > 0) {
                    FileLog.d(TAG, "Skip default workspace, free-layout store has $count items")
                    clearFlagEmptyDbCreated()
                    return false
                }
            }
            Log.d(TAG, "loading default workspace")

            val widgetHolder = openHelper.newLauncherWidgetHolder()
            try {
                var loader =
                    layoutParserFactory.createExternalLayoutParser(widgetHolder, openHelper)

                val usingExternallyProvidedLayout = loader != null
                if (loader == null) {
                    loader = getDefaultLayoutParser(widgetHolder)
                }

                // There might be some partially restored DB items, due to buggy restore logic in
                // previous versions of launcher.
                openHelper.createEmptyDB(openHelper.writableDatabase)
                // Populate favorites table with initial favorites
                if (
                    (openHelper.loadFavorites(openHelper.writableDatabase, loader) <= 0) &&
                        usingExternallyProvidedLayout
                ) {
                    // Unable to load external layout. Cleanup and load the internal layout.
                    openHelper.createEmptyDB(openHelper.writableDatabase)
                    openHelper.loadFavorites(
                        openHelper.writableDatabase,
                        getDefaultLayoutParser(widgetHolder),
                    )
                }
                clearFlagEmptyDbCreated()
                return true
            } finally {
                widgetHolder.destroy()
            }
        }
        return false
    }

    private fun getDefaultLayoutParser(widgetHolder: LauncherWidgetHolder): DefaultLayoutParser {
        return DefaultLayoutParser(
            context,
            widgetHolder,
            openHelper,
            context.resources,
            idp.defaultLayoutId,
        )
    }

    private val emptyDbCreatedKey: ConstantItem<Boolean>
        get() = getEmptyDbCreatedKey(openHelper.databaseName)

    /**
     * Re-composite given key in respect to database. If the current db is
     * [LauncherFiles.LAUNCHER_DB], return the key as-is. Otherwise append the db name to given key.
     * e.g. consider key="EMPTY_DATABASE_CREATED", dbName="minimal.db", the returning string will be
     * "EMPTY_DATABASE_CREATED@minimal.db".
     */
    private fun getEmptyDbCreatedKey(dbName: String): ConstantItem<Boolean> {
        val key =
            if (TextUtils.equals(dbName, LauncherFiles.LAUNCHER_DB)) EMPTY_DATABASE_CREATED
            else "$EMPTY_DATABASE_CREATED@$dbName"
        return backedUpItem(key, false, /* default value */ ENCRYPTED)
    }

    /** Returns the serial number for the provided user */
    fun getSerialNumberForUser(user: UserHandle): Long {
        return userCache.getSerialNumberForUser(user)
    }

    companion object {
        private const val TAG = "ModelDbController"
        private const val CUSTOM_GRID_DB = "custom_grid_db"

        private const val EMPTY_DATABASE_CREATED = "EMPTY_DATABASE_CREATED"
        const val EXTRA_DB_NAME: String = "db_name"

        fun getLayoutUri(authority: String?, ctx: Context): Uri {
            val grid = getIDP(ctx)
            return Builder()
                .scheme("content")
                .authority(authority)
                .path("launcher_layout")
                .appendQueryParameter("version", "1")
                .appendQueryParameter("gridWidth", grid.numColumns.toString())
                .appendQueryParameter("gridHeight", grid.numRows.toString())
                .appendQueryParameter("hotseatSize", grid.numDatabaseHotseatIcons.toString())
                .build()
        }
    }
}
