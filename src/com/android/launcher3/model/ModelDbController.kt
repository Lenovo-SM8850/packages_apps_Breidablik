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

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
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
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.logging.FileLog
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.preview.PreviewContext
import com.android.launcher3.provider.LauncherDbUtils.SQLiteTransaction
import com.android.launcher3.provider.LauncherDbUtils.itemIdMatch
import com.android.launcher3.provider.LauncherDbUtils.tableExists
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.util.ContentWriter
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.SQLiteTable
import com.android.launcher3.util.SandboxContext
import com.android.launcher3.util.WriteProtectedSQLiteTable
import com.android.launcher3.widget.Cells
import com.android.launcher3.widget.DesktopCells
import com.android.launcher3.widget.LauncherWidgetHolder
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.CancellationException
import javax.inject.Inject
import javax.inject.Provider
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Utility class which maintains an instance of Launcher database and provides utility methods
 * around it.
 */
@LauncherAppSingleton
class ModelDbController
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val idp: InvariantDeviceProfile,
    private val prefs: LauncherPrefs,
    private val userCache: UserCache,
    private val layoutParserFactory: LayoutParserFactory,
    private val migrationLogicFactory: Provider<GridSizeMigrationLogic>,
) {

    @Volatile private lateinit var openHelper: DatabaseHelper

    /** Keep the source visible while publishing the new store. */
    @Volatile private var migrationSource: String? = null

    private val homePages = HomePages(prefs) { openStoreName }

    /** Guards the widget ids of the host together with [LauncherPrefs.PENDING_WIDGET_ID]. */
    private val pendingWidgetLock = Any()

    // A dismissed offer can yield the slot before its queued two-store check finishes.
    private var retiringWidgetId = -1

    internal val activePendingWidgetId: Int
        get() = synchronized(pendingWidgetLock) {
            val id = prefs.get(LauncherPrefs.PENDING_WIDGET_ID)
            if (id == retiringWidgetId) -1 else id
        }

    internal fun retirePendingWidgetId(id: Int) {
        synchronized(pendingWidgetLock) {
            if (id > 0 && prefs.get(LauncherPrefs.PENDING_WIDGET_ID) == id) retiringWidgetId = id
        }
    }

    /** Whether a restore that was interrupted has been completed or taken back. */
    private var hasRecovered = false

    /**
     * The store that really is open. The preferences can already name another one. Unlike
     * [databaseName] this does not wait for a running migration.
     */
    val openStoreName: String
        get() =
            migrationSource
                ?: if (::openHelper.isInitialized) openHelper.databaseName else databaseName

    val databaseName: String
        @Synchronized
        get() {
            createDbIfNotExists()
            return openHelper.databaseName
        }

    @Synchronized
    private fun createDbIfNotExists() {
        if (!::openHelper.isInitialized) {
            recoverRestore()
            if (!RestoreDbTask.isPending(prefs)) {
                openHelper = openActiveStoreLocked()
                return
            }
            val source = DeviceGridState(prefs)
            // Validate before createRestoreTask removes the other unretained grid files.
            if (source.dbFile !in LauncherFiles.GRID_DB_FILES || !hasStore(source.dbFile)) {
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

    private fun gridDbFile(): String =
        prefs.get(LauncherPrefs.DB_FILE).ifEmpty { idp.dbFile ?: LauncherFiles.LAUNCHER_DB }

    private fun openBase() = WorkspaceFreeMode.baseDbName(openHelper.databaseName)

    /** Whether the open store only stands in for the published one, whose copy failed. */
    @WorkerThread
    fun isStandInStore(): Boolean =
        ::openHelper.isInitialized && openBase() != prefs.get(LauncherPrefs.DB_FILE)

    private fun resolveActiveDbFile(gridDb: String): String =
        if (WorkspaceFreeMode.isEnabled(context)) WorkspaceFreeMode.freeDbName(gridDb) else gridDb

    private fun copyWithEmptyFlag(source: DatabaseHelper, target: String) {
        val db = source.writableDatabase
        val needsDefaults = prefs.get(getEmptyDbCreatedKey(source.databaseName)) &&
            DatabaseUtils.queryNumEntries(db, TABLE_NAME) == 0L
        // The flag first: a copied store with an old flag would be replaced by the defaults.
        prefs.putSync(getEmptyDbCreatedKey(target).to(needsDefaults))
        WorkspaceFreeMode.copyStore(context, db, target)
    }

    private fun openActiveStoreLocked(gridDb: String = gridDbFile()): DatabaseHelper {
        val target = resolveActiveDbFile(gridDb)
        val other = WorkspaceFreeMode.otherDbName(target)
        if (!WorkspaceFreeMode.storeExists(context, target) &&
            (target != gridDb || WorkspaceFreeMode.storeExists(context, other))
        ) {
            val original = createDatabaseHelper(forMigration = false, other)
            // Pages first: once the store exists, a restarted process does not copy again.
            if (!homePages.copy(other, target)) {
                FileLog.e(TAG, "Failed to copy the pages of the free-layout store")
                return original
            }
            try {
                copyWithEmptyFlag(original, target)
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
        val target = resolveActiveDbFile(openBase())
        if (openHelper.databaseName == target) {
            return
        }
        if (openHelper.databaseName == WorkspaceFreeMode.otherDbName(target) &&
            !WorkspaceFreeMode.storeExists(context, target)
        ) {
            // Pages first, as in openActiveStoreLocked.
            if (!homePages.copy(openHelper.databaseName, target)) {
                FileLog.e(TAG, "Failed to copy the pages of the free-layout store")
                return
            }
            try {
                copyWithEmptyFlag(openHelper, target)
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
        // A session-only grid must not clear the source that will be retried.
        if (isStandInStore()) return
        val freeName = WorkspaceFreeMode.freeDbName(openBase())
        if (openHelper.databaseName == freeName) {
            val gridHelper = createDatabaseHelper(forMigration = false, openBase())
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
            homePages.clear(name)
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
        WidgetStackRows.delete(getTable(), selection, selectionArgs)

    // A missing row is harmless. SQLite errors must propagate to roll back the batch.
    @WorkerThread
    internal fun writerTable(): SQLiteTable {
        createDbIfNotExists()
        return SQLiteTable(openHelper.writableDatabase, TABLE_NAME)
    }

    internal fun writerGrid() =
        GridFit.Grid(idp.numColumns, idp.numRows, firstPagePinnedItemEnabled(context))

    internal fun writerNewPage(lastUsed: Int) =
        WorkspaceItemSpaceFinder.newScreenId(
            lastUsed, homePages.lastKept(), WorkspaceItemSpaceFinder.hasTwoPanels(idp),
        )

    @WorkerThread
    internal fun deleteForWriter(selection: String): WidgetStackRows.Deletion =
        WidgetStackRows.deleteAndPromote(writerTable(), selection, null)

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
        homePages.clear(openHelper.databaseName)
        prefs.putSync(emptyDbCreatedKey.to(true))
    }

    /** Removes any widget which are present in the framework, but not in out internal DB */
    @WorkerThread
    fun removeGhostWidgets() {
        createDbIfNotExists()
        if (isStandInStore()) return
        val extraValid =
            WorkspaceFreeMode.widgetIdsInStore(context, WorkspaceFreeMode.otherDbName(openHelper.databaseName))
                // An id that the other store holds would look unused.
                ?: return
        synchronized(pendingWidgetLock) {
            val pendingId = prefs.get(LauncherPrefs.PENDING_WIDGET_ID)
            // Retry a dismissed id if its queued release couldn't read the other store.
            val retired = pendingId > 0 && pendingId == retiringWidgetId
            if (pendingId > 0 && !retired) extraValid.add(pendingId)
            openHelper.removeGhostWidgets(openHelper.writableDatabase, extraValid)
            if (retired) setPendingWidgetId(-1)
        }
    }

    /** Stores the new widget id that [allocate] returns as the one that has no row. */
    fun allocatePendingWidgetId(allocate: () -> Int): Int =
        synchronized(pendingWidgetLock) {
            if (activePendingWidgetId > 0) return INVALID_APPWIDGET_ID
            allocate().also { if (it > 0) setPendingWidgetId(it) }
        }

    /** Keep a margin below the host limit, where allocation evicts the oldest widget. */
    internal fun allocateStackWidgetId(holder: LauncherWidgetHolder): StackAllocation =
        synchronized(pendingWidgetLock) {
            if (activePendingWidgetId > 0) return StackAllocation(refusal = StackAddResult.Busy)
            if (holder.appWidgetIds.size >= 190)
                return StackAllocation(refusal = StackAddResult.IdLimit)
            val id = allocatePendingWidgetId { holder.allocateAppWidgetId() }
            if (id > 0) StackAllocation(id) else StackAllocation(refusal = StackAddResult.Failed)
        }

    fun setPendingWidgetId(id: Int) {
        synchronized(pendingWidgetLock) {
            retiringWidgetId = -1
            if (id > 0) prefs.putSync(LauncherPrefs.PENDING_WIDGET_ID.to(id))
            else prefs.removeSync(LauncherPrefs.PENDING_WIDGET_ID)
        }
    }

    /** A committed member already has a row, even if the other store is unreadable. */
    @WorkerThread
    internal fun stackWidgetStored(id: Int) {
        synchronized(pendingWidgetLock) {
            if (prefs.get(LauncherPrefs.PENDING_WIDGET_ID) == id) setPendingWidgetId(-1)
        }
    }

    // An ordinary removal must not finish a pending request or its undo.
    @WorkerThread
    fun releaseWidgetId(id: Int, holder: LauncherWidgetHolder) {
        releaseWidgetId(id, finishPending = false) { holder.deleteAppWidgetId(id) }
    }

    @WorkerThread
    fun releaseWidgetId(id: Int, host: AppWidgetHost) {
        releaseWidgetId(id, finishPending = false) { host.deleteAppWidgetId(id) }
    }

    // Orphan cleanup runs behind any swap still in flight during activity recreation.
    // Retire before checking either store, even if deletion has to wait for a later load.
    @WorkerThread
    fun releaseWidgetId(id: Int, delete: () -> Unit) {
        retirePendingWidgetId(id)
        releaseWidgetId(id, finishPending = true, delete)
    }

    private fun releaseWidgetId(id: Int, finishPending: Boolean, delete: () -> Unit) {
        if (id <= 0) return
        try {
            createDbIfNotExists()
            if (isStandInStore()) return
            val db = openHelper.readableDatabase
            if (db.inTransaction()) return
            val name = openHelper.databaseName
            val other =
                WorkspaceFreeMode.widgetIdsInStore(context, WorkspaceFreeMode.otherDbName(name))
                    ?: return
            val selection = "$APPWIDGET_ID=$id AND $ITEM_TYPE=$ITEM_TYPE_APPWIDGET"
            val isUsed =
                other.contains(id) || DatabaseUtils.queryNumEntries(db, TABLE_NAME, selection) > 0
            synchronized(pendingWidgetLock) {
                if (prefs.get(LauncherPrefs.PENDING_WIDGET_ID) == id) {
                    if (!finishPending) return
                    setPendingWidgetId(-1)
                }
                // A newer request may own the slot while the dismissed id still needs deletion.
                if (!isUsed) delete()
            }
        } catch (e: RuntimeException) {
            // The next load checks for ghost widgets with a fresh holder.
            Log.w(TAG, "Could not release widget $id", e)
        }
    }

    /**
     * Writes the new row and deletes the old one in one transaction.
     *
     * @return false if the store or the old row is not the expected one. Nothing is written then,
     *   and neither if this throws.
     */
    @WorkerThread
    @Throws(Exception::class)
    fun swapWidget(swap: WidgetSwap): Boolean {
        createDbIfNotExists()
        if (openHelper.databaseName != swap.store) return false
        newTransaction().use { transaction ->
            val db = transaction.db
            val stacks = WidgetStackRows.read(getTable())
            if (swap.removed.id in stacks || swap.added.id in stacks) return false
            val row = widgetRow(db, swap.removed)
            if (row == null && swap.mustExist) return false
            swap.place(row, desktopCells(db, swap.removed.id))

            val added = swap.added
            val isIdTaken =
                DatabaseUtils.queryNumEntries(db, TABLE_NAME, itemIdMatch(added.id)) > 0
            if (added.id == ItemInfo.NO_ID || isIdTaken) added.id = generateNewItemId()
            val writer = ContentWriter(context)
            added.onAddToDatabase(writer)
            writer.put(_ID, added.id)
            check(openHelper.insertAndCheck(db, writer.getValues(context)) == added.id) {
                "Failed to insert widget ${added.id}"
            }
            if (row != null) {
                check(db.delete(TABLE_NAME, itemIdMatch(row.id), null) == 1) {
                    "Failed to delete widget ${row.id}"
                }
            }
            transaction.commit()
        }
        return true
    }

    /** The position in the row of [widget], or null if the row is gone or has another widget. */
    private fun widgetRow(db: SQLiteDatabase, widget: LauncherAppWidgetInfo): ItemInfo? {
        val selection =
            "${itemIdMatch(widget.id)} AND $ITEM_TYPE=${widget.itemType}" +
                " AND $APPWIDGET_ID=${widget.appWidgetId}" +
                " AND $PROFILE_ID=${getSerialNumberForUser(widget.user)}" +
                " AND $CONTAINER=$CONTAINER_DESKTOP"
        return db.query(TABLE_NAME, null, selection, null, null, null, null).use { c ->
            if (!c.moveToFirst()) return null
            val values = ContentValues()
            DatabaseUtils.cursorRowToContentValues(c, values)
            ItemInfo().apply {
                readFromValues(values)
                id = widget.id
            }
        }
    }

    private fun desktopCells(db: SQLiteDatabase, exceptId: Int): DesktopCells {
        val columns = arrayOf(_ID, SCREEN, CELLX, CELLY, SPANX, SPANY)
        val items = mutableListOf<Cells>()
        val pages = homePages.kept().toMutableSet()
        val selection = "$CONTAINER=$CONTAINER_DESKTOP"
        db.query(TABLE_NAME, columns, selection, null, null, null, null).use { c ->
            while (c.moveToNext()) {
                pages.add(c.getInt(1))
                if (c.getInt(0) != exceptId) {
                    items +=
                        Cells(c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getInt(5))
                }
            }
        }
        return DesktopCells(items, pages, maxOf(openHelper.newScreenId, homePages.lastKept() + 1))
    }

    /** Returns a new [SQLiteTransaction] */
    @WorkerThread
    fun newTransaction(): SQLiteTransaction {
        createDbIfNotExists()
        return SQLiteTransaction(openHelper.writableDatabase)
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
        // LoaderTask posts activate() behind the already queued profile update.
        if (idp.gridUpdatePending) throw CancellationException("Waiting for saved grid")
        val dest = synchronized(idp) { DeviceGridState(idp) }
        recoverRestore()
        val src = DeviceGridState(prefs)
        if (dest.dbFile == null) {
            createDbIfNotExists()
            return
        }
        val custom = idp.hasCustomGridSize
        checkCurrent(dest, grid, custom)
        // A custom size can use a listed file, even after the user cleared both size keys.
        val wasCustom = prefs.backedUpPrefs.getString(CUSTOM_GRID_DB, null) == src.dbFile
        val restoring = RestoreDbTask.isPending(prefs)
        try {
            if (src.dbFile.isEmpty() || src.isCompatible(dest)) {
                // Partner and Go profiles can override the dimensions of a listed file.
                createDbIfNotExists()
                checkCurrent(dest, grid, custom)
                if (WorkspaceFreeMode.baseDbName(openHelper.databaseName) != dest.dbFile) {
                    openDestination(dest.dbFile)
                }
                val populated = listOf(dest.dbFile, WorkspaceFreeMode.freeDbName(dest.dbFile))
                    .filter { prefs.get(getEmptyDbCreatedKey(it)) && hasFavorites(it) }
                if (src.dbFile.isEmpty() || custom != wasCustom || populated.isNotEmpty() ||
                    pendingChange(dest.dbFile, grid)
                ) {
                    publishGrid(dest, custom, populated)
                } else if (src.numHotseat != dest.numHotseat) {
                    // The grid is the same, so a full disk must not count as a failed change.
                    try {
                        publishGrid(dest, custom, populated)
                    } catch (e: Exception) {
                        FileLog.e(TAG, "Failed to publish dock size", e)
                    }
                }
            } else {
                check(
                    src.dbFile in LauncherFiles.GRID_DB_FILES &&
                        dest.dbFile in LauncherFiles.GRID_DB_FILES
                )
                if (restoring) {
                    // Restore opens the source for writing and removes other grid files.
                    val source = activeSource(src.dbFile)
                    readSource(source, ::snapshot)
                    if (source != src.dbFile && !canSnapshot(src.dbFile)) {
                        prefs.removeSync(LauncherPrefs.RESTORE_DEVICE)
                    }
                    preserveUnreadableTarget(dest.dbFile)
                    createDbIfNotExists()
                }
                migrateStores(src, dest, grid, custom)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            checkCurrent(dest, grid, custom)
            FileLog.e(TAG, "Failed to change grid", e)
            if (context !is SandboxContext) {
                MAIN_EXECUTOR.execute {
                    Toast.makeText(context, R.string.grid_size_failed, Toast.LENGTH_SHORT).show()
                }
            }
            // setGridSize schedules onConfigChanged only after saving the requested dimensions.
            if (e !is UnavailableSource && !restoring &&
                validStore(src) && !idp.isFixedLandscape &&
                idp.deviceType != InvariantDeviceProfile.TYPE_DESKTOP &&
                src.columns in 2..10 && src.rows in 2..10 &&
                (src.columns != dest.columns || src.rows != dest.rows) &&
                runCatching { idp.setGridSize(src.columns, src.rows) }.getOrDefault(false)
            ) {
                if (pendingChange(dest.dbFile, grid)) idp.pendingGridChange = null
                throw CancellationException("Grid migration failed").apply { initCause(e) }
            }

            if (RestoreDbTask.isPending(prefs)) prefs.removeSync(LauncherPrefs.RESTORE_DEVICE)
            if (dest.dbFile != src.dbFile) {
                preserveUnreadableTarget(dest.dbFile)
                preserveUnreadableTarget(WorkspaceFreeMode.freeDbName(dest.dbFile))
            }
            openDestination(dest.dbFile)
            val active = openHelper.databaseName
            val empty = DatabaseUtils.queryNumEntries(openHelper.readableDatabase, TABLE_NAME) == 0L
            if (src.dbFile != dest.dbFile && src.dbFile in LauncherFiles.GRID_DB_FILES &&
                canSnapshot(activeSource(src.dbFile))
            ) {
                // Keep the original authoritative until both copies commit on a later load.
                prefs.putSync(getEmptyDbCreatedKey(active).to(empty))
                return
            }
            val defaults = if (empty) setOf(active) else emptySet()
            try {
                publishGrid(dest, custom, listOf(active), defaults)
            } catch (failure: Exception) {
                FileLog.e(TAG, "Failed to save fallback grid", failure)
                prefs.putSync(getEmptyDbCreatedKey(active).to(empty))
            }
        }
    }

    private fun activeSource(base: String): String {
        val active = resolveActiveDbFile(base)
        return if (WorkspaceFreeMode.storeExists(context, active)) {
            active
        } else WorkspaceFreeMode.otherDbName(active)
    }

    private fun canSnapshot(name: String): Boolean =
        WorkspaceFreeMode.storeExists(context, name) && try {
            readSource(name, ::snapshot)
            true
        } catch (_: UnavailableSource) {
            false
        }

    private fun preserveUnreadableTarget(name: String, originalName: String = name) {
        if (!context.getDatabasePath(name).exists() || canSnapshot(name)) return
        val suffixes = STORE_SUFFIXES
        var kept = "$originalName.kept"
        while (suffixes.any { context.getDatabasePath(kept + it).exists() }) kept += ".kept"
        for (suffix in suffixes) {
            val file = context.getDatabasePath(name + suffix)
            if (file.exists()) {
                Files.move(file.toPath(), context.getDatabasePath(kept + suffix).toPath())
            }
        }
    }

    /** Copies the store [name] to [target], from the open one if it is that. */
    @Synchronized
    @WorkerThread
    @Throws(Exception::class)
    fun exportStore(name: String, target: File) {
        createDbIfNotExists()
        val copy = "$name.copy"
        context.deleteDatabase(copy)
        try {
            if (openHelper.databaseName == name) {
                WorkspaceFreeMode.copyStore(context, openHelper.writableDatabase, copy)
            } else {
                readSource(name) { WorkspaceFreeMode.copyStore(context, it, copy) }
            }
            Files.move(
                context.getDatabasePath(copy).toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            context.deleteDatabase(copy)
        }
    }

    /** The replacement had begun, so this process must end. See [replaceStores]. */
    class RestoreInterrupted(cause: Exception) : Exception(cause)

    /**
     * Puts [files], by store name, in the place of both stores of [gridDb], together with the
     * preferences of [edit] and with [appData]. The process must end afterwards.
     *
     * The commit of the preferences decides: if the process dies before it, the next start puts the
     * old stores back, and otherwise it completes the rest. Any exception other than
     * [RestoreInterrupted] means that nothing was changed.
     */
    @Synchronized
    @WorkerThread
    @Throws(Exception::class)
    fun replaceStores(
        gridDb: String,
        files: Map<String, File>,
        appData: JSONObject,
        edit: SharedPreferences.Editor.() -> Unit,
    ) {
        createDbIfNotExists()
        val names = listOf(gridDb, WorkspaceFreeMode.freeDbName(gridDb))
        check(!isStandInStore() && files.isNotEmpty() && names.containsAll(files.keys))
        val marker = restoreMarker()
        check(!marker.exists()) { "The last restore was not completed" }
        val old = JSONObject()
        val saved = JSONObject()
            .put(KEY_TOKEN, UUID.randomUUID().toString())
            .put(KEY_OLD, old)
            .put(KEY_APP_DATA, appData)
        try {
            for (name in names) {
                deleteStore(name + BEFORE_RESTORE)
                deleteStore(name + RESTORED_STORE)
            }
            for ((name, file) in files) {
                val target = context.getDatabasePath(name + RESTORED_STORE)
                Files.move(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                LayoutBackupFile.sync(target)
            }
            // It opens again by itself if this fails.
            openHelper.close()
            for (name in names) {
                val present =
                    STORE_SUFFIXES.filter { context.getDatabasePath(name + it).exists() }
                old.put(name, JSONArray(present))
            }
            marker.parentFile?.mkdirs()
            LayoutBackupFile.save(marker) { it.write(saved.toString().toByteArray()) }
        } catch (e: Exception) {
            marker.delete()
            names.forEach { deleteStore(it + RESTORED_STORE) }
            throw e
        }
        try {
            for (name in names) {
                for (suffix in STORE_SUFFIXES) {
                    val file = context.getDatabasePath(name + suffix)
                    if (file.exists()) {
                        LayoutBackupFile.move(
                            file, context.getDatabasePath(name + BEFORE_RESTORE + suffix),
                        )
                    }
                }
                if (name in files) {
                    LayoutBackupFile.move(
                        context.getDatabasePath(name + RESTORED_STORE),
                        context.getDatabasePath(name),
                    )
                }
            }
            syncStores(gridDb)
            // [edit] reads the home pages and writes them back. Lock order: this, then theirs.
            homePages.commitLayoutRestore {
                val editor = prefs.backedUpPrefs.edit()
                editor.edit()
                // Defaults would replace the restored rows.
                names.forEach { editor.remove(getEmptyDbCreatedKey(it).sharedPrefKey) }
                editor.putString(RESTORE_TOKEN, saved.getString(KEY_TOKEN))
                check(editor.commit()) { "Failed to store the restored preferences" }
            }
        } catch (e: Exception) {
            // Not taken back here: a failed commit is in memory, and a later one can still write
            // it. Only the next process knows what is on the disk.
            throw RestoreInterrupted(e)
        }
        completeRestore(saved)
    }

    private fun restoreMarker(): File =
        File(File(context.filesDir, LayoutBackupManager.DIRECTORY), "restore.json")

    private fun syncStores(name: String) =
        LayoutBackupFile.sync(checkNotNull(context.getDatabasePath(name).parentFile))

    private fun deleteStore(name: String) {
        SQLiteDatabase.deleteDatabase(context.getDatabasePath(name))
    }

    /** Ends a restore that was interrupted, before anything opens a store. */
    private fun recoverRestore() {
        // A preview shares the files of the launcher but has stores and preferences of its own.
        if (hasRecovered || context is PreviewContext) return
        // The marker and the preferences cannot be read before.
        if (!LayoutBackupManager.isUnlocked(context)) return
        val marker = restoreMarker()
        if (marker.exists()) {
            try {
                val saved = JSONObject(marker.readText())
                val token = prefs.backedUpPrefs.getString(RESTORE_TOKEN, null)
                if (token == saved.getString(KEY_TOKEN)) completeRestore(saved)
                else takeBackRestore(saved)
            } catch (e: JSONException) {
                // It is only ever written as a whole, so the storage itself was damaged.
                FileLog.e(TAG, "Unreadable restore marker", e)
                LayoutBackupFile.move(marker, File(marker.path + ".kept"))
            }
        }
        hasRecovered = true
    }

    private fun takeBackRestore(saved: JSONObject) {
        FileLog.e(TAG, "Taking back an interrupted restore")
        val old = saved.getJSONObject(KEY_OLD)
        val names = old.keys().asSequence().toList()
        for (name in names) {
            val present = old.getJSONArray(name).let { list ->
                (0 until list.length()).map { list.getString(it) }
            }
            for (suffix in STORE_SUFFIXES) {
                val file = context.getDatabasePath(name + suffix)
                val before = context.getDatabasePath(name + BEFORE_RESTORE + suffix)
                // An old file without a copy was not moved yet, or is back already.
                if (before.exists()) LayoutBackupFile.move(before, file)
                else if (suffix !in present) file.delete()
            }
            deleteStore(name + RESTORED_STORE)
        }
        syncStores(names.first())
        restoreMarker().delete()
    }

    /** The marker stays if this fails, so that the next start tries again. */
    private fun completeRestore(saved: JSONObject) {
        try {
            LayoutBackupManager.applyAppData(context, prefs, saved.getJSONObject(KEY_APP_DATA))
            for (name in saved.getJSONObject(KEY_OLD).keys()) {
                preserveUnreadableTarget(name + BEFORE_RESTORE, name)
                deleteStore(name + BEFORE_RESTORE)
            }
            restoreMarker().delete()
        } catch (e: Exception) {
            FileLog.e(TAG, "Failed to complete the restore", e)
        }
    }

    private fun openDestination(name: String) {
        val old = if (::openHelper.isInitialized) openHelper else null
        openHelper = openActiveStoreLocked(name)
        try {
            old?.close()
        } catch (e: Exception) {
            FileLog.e(TAG, "Failed to close previous grid", e)
        }
    }

    private class UnavailableSource(cause: Exception? = null) : Exception(cause)

    private fun <T> readSource(name: String, read: (SQLiteDatabase) -> T): T =
        try {
            readStore(name).use {
                check(it.version <= DatabaseHelper.SCHEMA_VERSION)
                read(it)
            }
        } catch (e: Exception) {
            throw UnavailableSource(e)
        }

    private fun validStore(state: DeviceGridState): Boolean =
        state.dbFile in LauncherFiles.GRID_DB_FILES &&
            runCatching {
                state.dbFile == LauncherFiles.getGridDbFile(state.columns, state.rows)
            }.getOrDefault(false)

    private fun pendingChange(file: String, grid: GridFit.Grid) =
        idp.pendingGridChange == GridChangePlanner.Pending(file, grid.columns, grid.rows)

    private fun checkCurrent(dest: DeviceGridState, grid: GridFit.Grid, custom: Boolean) {
        if (idp.gridUpdatePending || dest.columns != grid.columns || dest.rows != grid.rows ||
            idp.numColumns != grid.columns || idp.numRows != grid.rows ||
            idp.dbFile != dest.dbFile || idp.hasCustomGridSize != custom
        ) throw CancellationException("Grid changed during migration")
    }

    private fun readStore(name: String): SQLiteDatabase =
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).absolutePath, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ) { error("Corrupt launcher store") }

    private fun hasStore(name: String): Boolean =
        try {
            WorkspaceFreeMode.storeExists(context, name) &&
                readStore(name).use { tableExists(it, TABLE_NAME) }
        } catch (_: Exception) {
            false
        }

    private fun hasFavorites(name: String): Boolean =
        try {
            WorkspaceFreeMode.storeExists(context, name) &&
                readStore(name).use { DatabaseUtils.queryNumEntries(it, TABLE_NAME) > 0 }
        } catch (_: Exception) {
            false
        }

    private fun migrationSources(
        src: String, dest: String, active: String,
    ): MutableMap<String, String> {
        val free = WorkspaceFreeMode.freeDbName(src)
        val freeTarget = WorkspaceFreeMode.freeDbName(dest)
        val gridExists = WorkspaceFreeMode.storeExists(context, src)
        val freeExists = WorkspaceFreeMode.storeExists(context, free)
        check(gridExists || freeExists)
        val sources = mutableMapOf(dest to if (gridExists) src else free)
        if (freeExists || active == freeTarget) {
            sources[freeTarget] = if (freeExists) free else src
        }
        return sources
    }

    @Synchronized
    @WorkerThread
    fun previewGridChange(target: InvariantDeviceProfile): GridChangePlanner.Review {
        check(!LayoutBackupManager.isRestoring() && !RestoreDbTask.isPending(prefs))
        recoverRestore()
        // A pending selection or an open stand-in does not supersede the published stores.
        val source = DeviceGridState(prefs).dbFile
        val dest = target.dbFile
        check(source in LauncherFiles.GRID_DB_FILES && dest in LauncherFiles.GRID_DB_FILES)
        val active = resolveActiveDbFile(dest)
        val grid =
            GridFit.Grid(target.numColumns, target.numRows, firstPagePinnedItemEnabled(context))
        val planner = GridChangePlanner(context, target, grid, target.numDatabaseHotseatIcons)
        val stores = migrationSources(source, dest, active).mapValues { (name, from) ->
            val snapshot = readSource(from, ::gridSnapshot)
            planner.store(snapshot, WorkspaceFreeMode.isFreeDb(name), homePages.lastKept(from))
        }
        return GridChangePlanner.Review(source, active, grid, stores)
    }

    private fun migrateStores(
        src: DeviceGridState, dest: DeviceGridState, grid: GridFit.Grid, custom: Boolean,
    ) {
        val old = if (::openHelper.isInitialized) openHelper else null
        val freeTarget = WorkspaceFreeMode.freeDbName(dest.dbFile)
        val active = resolveActiveDbFile(dest.dbFile)
        val sources = migrationSources(src.dbFile, dest.dbFile, active)
        val planner = GridChangePlanner(context, idp, grid, dest.numHotseat)
        val useMinimums = pendingChange(dest.dbFile, grid)
        // A failed copy may have left this very destination open for the previous load.
        if (old != null && old.databaseName !in sources.values) old.close()
        // Opening an old source through SQLiteOpenHelper can reset it during upgrade.
        val primary = sources.getValue(active)
        val copies = sources.toMap().mapValues { (target, source) ->
            try {
                readSource(source, ::gridSnapshot)
            } catch (e: UnavailableSource) {
                if (source == primary) throw e
                // GridFit changes its snapshot, so each target needs its own rows.
                sources[target] = primary
                readSource(primary, ::gridSnapshot)
            }
        }
        val defaults = sources.filter { (target, source) ->
            copies.getValue(target).rows.isEmpty() && prefs.get(getEmptyDbCreatedKey(source))
        }.keys
        preserveUnreadableTarget(dest.dbFile)
        preserveUnreadableTarget(freeTarget)
        var expected = copies.getValue(active).rows
        for ((name, snapshot) in copies) {
            val rows = snapshot.rows
            val source = sources.getValue(name)
            val lastKept = homePages.lastKept(source)
            val free = WorkspaceFreeMode.isFreeDb(name)
            val plan = planner.store(snapshot, free, lastKept, useMinimums, loading = true)
            createDatabaseHelper(true, name).use { helper ->
                val db = helper.writableDatabase
                SQLiteTransaction(db).use { transaction ->
                    val count = DatabaseUtils.queryNumEntries(db, TABLE_NAME)
                    check(db.delete(TABLE_NAME, null, null).toLong() == count)
                    for (row in rows.values) {
                        check(db.insertOrThrow(TABLE_NAME, null, row) >= 0)
                    }
                    verifyCopy(db, rows)
                    GridFit.applyChanges(db, plan.fit.changes, free) { id, values ->
                        val row = rows.getValue(id)
                        for (key in values.keySet()) row.put(key, values.getAsLong(key))
                    }
                    verifyCopy(db, rows)
                    if (useMinimums && plan.dockMoves > 0) {
                        HotseatOverflow.relocate(
                            db, dest.numHotseat, grid.columns, grid.rows, grid.pinnedFirstRow,
                            free, lastKept,
                        )
                        if (name == active) expected = snapshot(db)
                    }
                    // Pages before the rows are committed, so that no copied store lacks them.
                    check(homePages.copy(source, name)) { "Failed to copy the home pages" }
                    transaction.commit()
                }
            }
        }

        // Reopening initializes the next item id from the copied rows.
        val next = createDatabaseHelper(true, active)
        migrationSource = old?.databaseName ?: sources.getValue(active)
        try {
            verifyCopy(next.readableDatabase, expected)
            checkCurrent(dest, grid, custom)
            check(active == resolveActiveDbFile(dest.dbFile))
            publishGrid(dest, custom, copies.keys, defaults)
            if (useMinimums) idp.pendingGridChange = null
            openHelper = next
        } catch (e: Exception) {
            next.close()
            throw e
        } finally {
            migrationSource = null
        }
        try {
            old?.close()
        } catch (e: Exception) {
            FileLog.e(TAG, "Failed to close previous grid", e)
        }
    }

    private fun gridSnapshot(db: SQLiteDatabase) =
        GridChangePlanner.Source(snapshot(db), SQLiteTable(db, TABLE_NAME))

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
            check(copy.keySet().containsAll(row.keySet()))
            check(row.keySet().all { java.util.Objects.deepEquals(row.get(it), copy.get(it)) })
        }
    }

    private fun publishGrid(
        dest: DeviceGridState, custom: Boolean, targets: Collection<String>,
        defaults: Set<String> = emptySet(),
    ) {
        val storage = prefs.backedUpPrefs
        val changes = storage.edit()
            .putString(LauncherPrefs.WORKSPACE_SIZE.sharedPrefKey, "${dest.columns},${dest.rows}")
            .putInt(LauncherPrefs.HOTSEAT_COUNT.sharedPrefKey, dest.numHotseat)
            .putInt(LauncherPrefs.DEVICE_TYPE.sharedPrefKey, dest.deviceType)
            .putInt(LauncherPrefs.GRID_TYPE.sharedPrefKey, dest.gridType)
            .putString(LauncherPrefs.DB_FILE.sharedPrefKey, dest.dbFile)
            .putString(CUSTOM_GRID_DB, if (custom) dest.dbFile else null)
        for (name in targets) {
            val key = getEmptyDbCreatedKey(name).sharedPrefKey
            if (name in defaults) changes.putBoolean(key, true) else changes.remove(key)
        }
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
        val db = openHelper.writableDatabase
        val free = WorkspaceFreeMode.isFreeDb(openHelper.databaseName)
        val lastKept = homePages.lastKept(openHelper.databaseName)
        val count = idp.numDatabaseHotseatIcons
        if (!isStandInStore() && pendingChange(openBase(), grid) && openBase() == idp.dbFile &&
            grid.columns == idp.numColumns && grid.rows == idp.numRows
        ) {
            // A compatible resize fits only the open store. The hidden store is fitted when opened.
            val plan = GridChangePlanner(context, idp, grid, count)
                .store(gridSnapshot(db), free, lastKept, loading = true)
            SQLiteTransaction(db).use {
                GridFit.applyChanges(db, plan.fit.changes, free)
                relocateHotseatOverflow(grid, count)
                it.commit()
            }
            idp.pendingGridChange = null
            return count
        }
        GridFit.fitIfNeeded(db, grid, free, lastKept)
        return relocateHotseatOverflow(grid, count)
    }

    @WorkerThread
    fun relocateHotseatOverflow(): Int =
        relocateHotseatOverflow(
            GridFit.Grid(idp.numColumns, idp.numRows, firstPagePinnedItemEnabled(context))
        )

    private fun relocateHotseatOverflow(
        grid: GridFit.Grid, count: Int = idp.numDatabaseHotseatIcons,
    ): Int {
        HotseatOverflow.relocate(
            openHelper.writableDatabase,
            count,
            grid.columns,
            grid.rows,
            grid.pinnedFirstRow,
            WorkspaceFreeMode.isFreeDb(openHelper.databaseName),
            homePages.lastKept(openHelper.databaseName),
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
                homePages.clear(openHelper.databaseName)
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
        internal const val CUSTOM_GRID_DB = "custom_grid_db"
        /** Which restore the preferences are from. */
        internal const val RESTORE_TOKEN = "layout_restore_token"

        private val STORE_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
        private const val BEFORE_RESTORE = ".before"
        private const val RESTORED_STORE = ".restored"
        private const val KEY_TOKEN = "token"
        private const val KEY_OLD = "old"
        private const val KEY_APP_DATA = "appData"

        internal const val EMPTY_DATABASE_CREATED = "EMPTY_DATABASE_CREATED"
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
