/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.ContentValues
import android.content.Context
import android.os.UserHandle
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefChangeListener
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.APP_DRAWER_SORT_MODE
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.R
import com.android.launcher3.allapps.AlphabeticalAppsList.PRIVATE_SPACE_PACKAGE
import com.android.launcher3.allapps.AppInfoComparator
import com.android.launcher3.allapps.folders.DrawerFolderResolver
import com.android.launcher3.allapps.folders.DrawerFolderSnapshot
import com.android.launcher3.allapps.folders.DrawerFolderStore
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.folder.Folder
import com.android.launcher3.folder.key
import com.android.launcher3.model.BgDataModel.ModificationSource.ModelTask
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo.FLAG_AUTOINSTALL_ICON
import com.android.launcher3.model.data.WorkspaceItemInfo.FLAG_RESTORED_ICON
import com.android.launcher3.pm.UserCache
import com.android.launcher3.provider.LauncherDbUtils.itemIdMatch
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.ContentWriter
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.ItemInfoMatcher
import com.android.launcher3.util.LabelComparator
import java.util.TreeMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Provider

/**
 * Keeps the home folders with a [FolderInfo.getSourceId] equal to that automatic folder of the app
 * list. Only their contents, name and color change; no folder is made or removed here.
 *
 * [DrawerFolderStore] belongs to the main thread and the rows to the model thread, so each run
 * takes a snapshot on the main thread and hands it to a model task. Tasks run one after another: a
 * package task has removed its rows before the run that it scheduled reads them. What a run changes
 * in the contents of a folder is posted to the main thread, behind the removals of that task.
 */
@LauncherAppSingleton
class LinkedFolders
@VisibleForTesting
constructor(
    private val context: Context,
    private val model: LauncherModel,
    private val dataModel: BgDataModel,
    private val store: () -> DrawerFolderStore,
    private val prefs: LauncherPrefs,
    private val main: Executor,
    private val isAvailable: (UserHandle) -> Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        model: LauncherModel,
        dataModel: BgDataModel,
        store: Provider<DrawerFolderStore>,
        prefs: LauncherPrefs,
        userCache: UserCache,
    ) : this(
        context,
        model,
        dataModel,
        { store.get() },
        prefs,
        MAIN_EXECUTOR,
        { user ->
            val info = userCache.userManagerState.getCachedInfoOrNull(user)
            info != null && info.isUnlocked && !info.isQuietModeEnabled
        },
    )

    private val requested = AtomicBoolean()
    private val lastSnapshot = AtomicInteger()
    private val order by lazy { AppInfoComparator(context) }

    // Preferences only keep a weak reference to their listeners.
    private val sortListener = LauncherPrefChangeListener { key ->
        if (key == APP_DRAWER_SORT_MODE.sharedPrefKey) request()
    }
    private var listening = false

    /** Runs once the current model task is done. Without linked folders this does nothing. */
    @WorkerThread
    fun schedule() {
        if (linkedFolders().isNotEmpty()) request()
    }

    private fun request() {
        if (requested.compareAndSet(false, true)) main.execute { takeSnapshot() }
    }

    @MainThread
    private fun takeSnapshot() {
        requested.set(false)
        val store = store()
        if (!listening) {
            listening = true
            store.addListener { request() }
            prefs.addListener(sortListener, APP_DRAWER_SORT_MODE)
        }
        val snapshot = store.snapshot()
        val number = lastSnapshot.incrementAndGet()
        // Dropped while the model is loading, which ends with a run of its own.
        model.enqueueModelUpdateTask { controller, _, apps ->
            // The task of a newer snapshot is in the queue already.
            if (number == lastSnapshot.get()) update(controller, snapshot, apps.data)
        }
    }

    private fun linkedFolders(): List<FolderInfo> =
        synchronized(dataModel) {
            dataModel.itemsIdMap.filterIsInstance<FolderInfo>().filter { it.sourceId != null }
        }

    @WorkerThread
    private fun update(
        controller: ModelTaskController,
        snapshot: DrawerFolderSnapshot,
        data: List<AppInfo>,
    ) {
        val folders = linkedFolders()
        if (folders.isEmpty()) return
        val apps = inListOrder(data)
        // The others may have more apps than the list knows now.
        val users = apps.map { it.user }.distinct().filter(isAvailable).toSet()
        for (folder in folders) {
            val id = folder.sourceId ?: continue
            snapshot.resolveAutomatic(id, apps)?.let { update(controller, folder, it, users) }
        }
    }

    /** The apps as the app list sorts them, which is the order in its folders. */
    private fun inListOrder(data: List<AppInfo>): List<AppInfo> {
        order.prepareForSort()
        val apps = data.filter { it.targetPackage != PRIVATE_SPACE_PACKAGE }.sortedWith(order)
        val bySection =
            order.isAlphabetical && context.resources.getBoolean(R.bool.config_appsListSortSections)
        if (!bySection) return apps
        val sections = TreeMap<String, MutableList<AppInfo>>(LabelComparator())
        return apps.groupByTo(sections) { it.sectionName }.values.flatten()
    }

    private class Plan(
        val items: List<ItemInfo>,
        val added: List<ItemInfo>,
        val removed: List<ItemInfo>,
    )

    private fun update(
        controller: ModelTaskController,
        folder: FolderInfo,
        source: DrawerFolderResolver.Resolved,
        users: Set<UserHandle>,
    ) {
        val rows =
            synchronized(dataModel) { dataModel.itemsIdMap.filter { it.container == folder.id } }
                .sortedWith(Folder.ITEM_POS_COMPARATOR)
        val plan = plan(folder, rows, source.apps, users)
        val moved = plan.items.withIndex().filter { (rank, item) -> item.rank != rank }
        val title = source.folder.title
        val look = FolderInfo()
        look.options = folder.options
        look.setOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME, source.folder.manualTitle, null)
        look.setColorIndex(source.folder.color, null)
        if (
            plan.added.isEmpty() &&
                plan.removed.isEmpty() &&
                moved.isEmpty() &&
                title == folder.title?.toString() &&
                look.options == folder.options
        ) {
            return
        }

        try {
            write(folder, rows, plan, moved, title, look.options)
        } catch (e: Exception) {
            // Nothing is written or changed in memory. The next run tries again.
            Log.e(TAG, "Failed to update folder ${folder.id}", e)
            return
        }

        moved.forEach { (rank, item) -> item.rank = rank }
        folder.title = title
        folder.options = look.options
        // Before the events below, on which the folder view would remove the items by itself and
        // replace a folder that has only one left.
        main.execute { show(folder, rows, plan) }
        if (plan.added.isNotEmpty()) dataModel.addItems(context, plan.added, ModelTask)
        if (plan.removed.isNotEmpty()) {
            dataModel.removeItems(context, plan.removed, ModelTask)
            val matcher = ItemInfoMatcher.ofItems(plan.removed)
            controller.scheduleCallbackTask { it.bindWorkspaceComponentsRemoved(matcher) }
        }
        val updates = listOf<ItemInfo>(folder) + moved.map { it.value }
        dataModel.updateItems(updates, ModelTask)
        controller.bindUpdatedWorkspaceItems(updates)
    }

    /** What to do so that [rows] are the apps of [source], followed by what is no app of it. */
    private fun plan(
        folder: FolderInfo,
        rows: List<ItemInfo>,
        source: List<AppInfo>,
        users: Set<UserHandle>,
    ): Plan {
        val left = rows.toMutableList()
        val items = mutableListOf<ItemInfo>()
        val added = mutableListOf<ItemInfo>()
        for (app in source) {
            val row = left.find { appKey(it) == app.key }
            if (row != null) {
                left.remove(row)
                items.add(row)
            } else if (app.user in users) {
                val item = app.makeWorkspaceItem(context)
                item.id = ItemInfo.NO_ID
                item.container = folder.id
                item.screenId = 0
                item.rank = items.size
                items.add(item)
                added.add(item)
            }
        }
        val removed = left.filter { appKey(it) != null && it.user in users && !isInstalling(it) }
        left.removeAll(removed)
        left.sortBy { appKey(it) == null }
        items.addAll(left)
        // The uninstall of the last app decides about a folder without any.
        return if (source.isEmpty() || items.isEmpty()) Plan(emptyList(), emptyList(), emptyList())
        else Plan(items, added, removed)
    }

    private fun appKey(item: ItemInfo): ComponentKey? =
        if (item.itemType == Favorites.ITEM_TYPE_APPLICATION) item.componentKey else null

    /** Whether the app is still to be installed, for example after a restore. */
    private fun isInstalling(item: ItemInfo): Boolean =
        item is WorkspaceItemInfo && item.hasStatusFlag(FLAG_RESTORED_ICON or FLAG_AUTOINSTALL_ICON)

    /**
     * Writes the whole change, or throws so that nothing of it is committed. This does not use a
     * [TransactionContext], which publishes each change before the transaction is complete.
     */
    private fun write(
        folder: FolderInfo,
        rows: List<ItemInfo>,
        plan: Plan,
        moved: List<IndexedValue<ItemInfo>>,
        title: String?,
        options: Int,
    ) {
        val db = model.modelDbController
        db.newTransaction().use { transaction ->
            // Another store can be open already, until the model is loaded from it.
            val stored = mutableSetOf<Int>()
            db.query(arrayOf(Favorites._ID), "${Favorites.CONTAINER}=${folder.id}", null, null)
                .use { while (it.moveToNext()) stored.add(it.getInt(0)) }
            check(stored.containsAll(rows.map { it.id })) { "Rows of the folder differ" }

            for (item in plan.removed) {
                check(db.delete(itemIdMatch(item.id), null) == 1) { "No row ${item.id}" }
            }
            for (item in plan.added) {
                item.id = db.generateNewItemId()
                val writer = ContentWriter(context)
                item.onAddToDatabase(writer)
                writer.put(Favorites._ID, item.id)
                check(db.insert(writer.getValues(context)) >= 0) { "Failed to insert ${item.id}" }
            }
            for ((rank, item) in moved) {
                val values = ContentValues().apply { put(Favorites.RANK, rank) }
                check(db.update(values, itemIdMatch(item.id), null) == 1) { "No row ${item.id}" }
            }
            val values =
                ContentValues().apply {
                    put(Favorites.TITLE, title)
                    put(Favorites.OPTIONS, options)
                }
            val link = "${itemIdMatch(folder.id)} AND ${Favorites.INTENT}=?"
            check(db.update(values, link, arrayOf(checkNotNull(folder.sourceId))) == 1) {
                "No row of the folder"
            }
            transaction.commit()
        }
    }

    /** Shows [plan] in the contents, but keeps what the user added or took out meanwhile. */
    @MainThread
    private fun show(folder: FolderInfo, rows: List<ItemInfo>, plan: Plan) {
        if (plan.items.isEmpty()) return
        val contents = folder.getContents()
        val shown = contents.toList()
        contents.clear()
        plan.items.filterTo(contents) { it in plan.added || it in shown }
        shown.filterTo(contents) { it !in rows }
    }

    private companion object {
        const val TAG = "LinkedFolders"
    }
}
