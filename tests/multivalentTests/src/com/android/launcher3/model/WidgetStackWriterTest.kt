/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.appwidget.AppWidgetHost
import android.content.ComponentName
import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.SparseArray
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.android.launcher3.CellLayout
import com.android.launcher3.DeleteDropTarget
import com.android.launcher3.DropTarget
import com.android.launcher3.DropTargetHandler
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherApplication
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.UndoDeleteController
import com.android.launcher3.Workspace
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.WorkspaceSelectionActions
import com.android.launcher3.celllayout.CellInfo
import com.android.launcher3.celllayout.CellPosMapper
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.model.BgDataModel.ModificationSource.ModelTask
import com.android.launcher3.model.WidgetStackRows.POSITION_MASK
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceItemCoordinates
import com.android.launcher3.model.repository.HomeScreenRepository
import com.android.launcher3.organizer.OrganizerTransactionContext
import com.android.launcher3.provider.LauncherDbUtils.SQLiteTransaction
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.ui.LauncherUiStateNotifier
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.SQLiteTable
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.util.WriteProtectedSQLiteTable
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.Cells
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.LauncherWidgetHolder
import com.android.launcher3.widget.PendingAddWidgetInfo
import com.android.launcher3.widget.WidgetManagerHelper
import com.android.launcher3.widget.WidgetReplaceController
import com.android.launcher3.widget.WidgetReplacePlacement
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.function.Predicate
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.*

@RunWith(AndroidJUnit4::class)
class WidgetStackWriterTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var connection: SQLiteDatabase
    private val db: SQLiteDatabase
        get() {
            if (!::connection.isInitialized || !connection.isOpen) {
                connection =
                    SQLiteDatabase.openOrCreateDatabase(folder.root.resolve("writer.db"), null)
                connection.setForeignKeyConstraintsEnabled(true)
            }
            return connection
        }

    private val table
        get() = SQLiteTable(db, TABLE_NAME)

    private val controller = mock<ModelDbController>()
    private val model = mock<LauncherModel>()
    private val app = mock<LauncherApplication>()
    private val repo = HomeScreenRepository()
    private val data = spy(BgDataModel(mock(), { repo }, mock(), mock()))
    private val notifier = mock<LauncherUiStateNotifier>()
    private val direct = Executor { it.run() }
    private val reloads = mutableListOf<String>()
    private var now = 0L
    private val requests = WriteReloads(model, data, { now }, direct)
    private val slot = 1 shl POSITION_MASK.countTrailingZeroBits()
    private val writer = writer()
    private lateinit var undo: UndoDeleteController

    private fun writer() =
        ModelWriter(app, model, data, CellPosMapper.DEFAULT, ModelTask, notifier, null, direct)

    @Before
    fun setup() {
        val component = mock<LauncherAppComponent>()
        whenever(app.applicationContext).thenReturn(app)
        whenever(app.appComponent).thenReturn(component)
        val users = mock<com.android.launcher3.pm.UserCache>()
        whenever(component.userCache).thenReturn(users)
        whenever(model.modelDbController).thenReturn(controller)
        whenever(model.writeReloads).thenReturn(requests)
        whenever(controller.getTable()).thenAnswer { table }
        whenever(controller.writerTable()).thenAnswer { table }
        whenever(controller.writerGrid()).thenReturn(GridFit.Grid(10, 8, true))
        whenever(controller.openStoreName).thenReturn("home.db")
        whenever(controller.newTransaction()).thenAnswer { table.newTransaction() }
        whenever(controller.deleteForWriter(any())).thenAnswer {
            WidgetStackRows.deleteAndPromote(table, it.getArgument(0), null)
        }
        whenever(controller.update(any(), any(), isNull())).thenAnswer {
            WriteProtectedSQLiteTable(db, TABLE_NAME)
                .update(it.getArgument<ContentValues>(0), it.getArgument(1))
        }
        doNothing().whenever(data).updateShortcutPinnedState(any(), any())
        whenever(model.reloadIfActive(any())).thenAnswer {
            check(!db.inTransaction())
            reloads.add(it.getArgument(0))
            load(it.getArgument(0))
            CompletableFuture.completedFuture(Unit)
        }
        val activity = mock<ActivityContext>()
        whenever(activity.modelWriter).thenReturn(writer)
        undo = UndoDeleteController(activity) { model.reloadIfActive("Undo") }

        addTableToDb(db, 0, false)
        val desktop = CONTAINER_DESKTOP
        for ((id, parent) in
            listOf(1 to desktop, 2 to 1, 3 to 1, 4 to 1, 5 to desktop, 6 to 5, 7 to desktop)) {
            val member = parent > 0
            val options = 9 + if (member) slot * (id - parent) else 0
            db.execSQL(
                """INSERT INTO $TABLE_NAME
                ($_ID,$CONTAINER,$ITEM_TYPE,$SCREEN,$CELLX,$CELLY,$SPANX,$SPANY,$RANK,
                 $FREEX,$FREEY,$FREE_SCALE,$FREE_ROTATION,$APPWIDGET_ID,$APPWIDGET_PROVIDER,
                 $OPTIONS,$INTENT,$RESTORED,$APPWIDGET_SOURCE) VALUES
                ($id,$parent,$ITEM_TYPE_APPWIDGET,${if (member) 99 else id},$id,2,3,4,5,
                 17,29,1.25,23.5,${100+id},'pkg/W$id',$options,${if (member) "'keep'" else "NULL"},0,12)"""
            )
        }
        load()
    }

    @After fun close() = db.close()

    private fun rows(): Map<Int, ContentValues> =
        table.query(null, sortOrder = _ID) {
            buildMap {
                while (moveToNext()) {
                    val values = ContentValues()
                    DatabaseUtils.cursorRowToContentValues(this@query, values)
                    put(values.getAsInteger(_ID), values)
                }
            }
        }

    private fun load(reason: String = "test") {
        requests.onLoadStarted(reason)
        val items = SparseArray<ItemInfo>()
        for ((row, values) in rows()) {
            val widget = LauncherAppWidgetInfo(100 + row, ComponentName("pkg", "W$row"))
            widget.id = row
            widget.readFromValues(values)
            widget.options = values.getAsInteger(OPTIONS)
            widget.restoreStatus = values.getAsInteger(RESTORED)
            widget.sourceContainer = values.getAsInteger(APPWIDGET_SOURCE)
            items.put(row, widget)
        }
        data.dataLoadComplete(items, reason)
        requests.onLoadCompleted(reason)
    }

    private fun item(id: Int) = data.itemsIdMap[id] as LauncherAppWidgetInfo

    private fun assertPromoted(id: Int) {
        val promoted = item(id)
        assertThat(promoted.container).isEqualTo(CONTAINER_DESKTOP)
        assertThat(promoted.screenId).isEqualTo(1)
        assertThat(promoted.cellX).isEqualTo(1)
        assertThat(promoted.freeRotation).isEqualTo(23.5f)
        assertThat(promoted.options).isEqualTo(9)
        assertThat(item(4).container).isEqualTo(id)
        assertThat(data.itemsIdMap.widgetStacks[id]).isEqualTo(((id + 1)..4).toList())
    }

    // Keep the writer's SQLite connection and use the real controller for ownership checks.
    private fun useWidgetStores(
        pendingId: Int = -1,
        cleanupHolder: LauncherWidgetHolder? = null,
        active: String = "home.db",
    ): LauncherPrefs {
        val prefs = mock<LauncherPrefs>()
        whenever(prefs.get(LauncherPrefs.DB_FILE)).thenReturn("home.db")
        whenever(prefs.get(LauncherPrefs.PENDING_WIDGET_ID)).thenReturn(pendingId)
        val other = WorkspaceFreeMode.otherDbName(active)
        whenever(app.getDatabasePath(other)).thenReturn(folder.root.resolve(other))
        val helper = mock<DatabaseHelper>()
        whenever(helper.databaseName).thenReturn(active)
        whenever(helper.readableDatabase).thenAnswer { db }
        whenever(helper.writableDatabase).thenAnswer { db }
        if (cleanupHolder != null) {
            whenever(helper.newLauncherWidgetHolder()).thenReturn(cleanupHolder)
            doCallRealMethod().whenever(helper).removeGhostWidgets(any(), any())
        }
        val stores = ModelDbController(app, mock(), prefs, mock(), mock(), mock())
        ModelDbController::class.java.getDeclaredField("openHelper").apply {
            isAccessible = true
            set(stores, helper)
        }
        whenever(model.modelDbController).thenReturn(stores)
        return prefs
    }

    @Test
    fun plainWidgetReleasedOnceAfterCommitWithoutStacks() {
        useWidgetStores()
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $CONTAINER > 0")
        load()
        val holder = mock<LauncherWidgetHolder>()
        doAnswer {
                assertThat(db.inTransaction()).isFalse()
                assertThat(rows()).doesNotContainKey(7)
                Unit
            }
            .whenever(holder)
            .deleteAppWidgetId(107)
        writer.deleteWidgetInfo(item(7), holder, "plain")
        verify(holder).deleteAppWidgetId(107)
        verifyNoMoreInteractions(holder)
    }

    @Test
    fun rollbackAfterDeletionKeepsWidgetId() {
        useWidgetStores()
        val holder = mock<LauncherWidgetHolder>()
        writer.scheduleTransaction<Unit> {
            it.deleteWidgetInfo(item(7), holder, "rollback")
            assertThat(rows()).doesNotContainKey(7)
            error("rollback")
        }
        assertThat(rows()).containsKey(7)
        verifyNoInteractions(holder)
    }

    @Test
    fun otherStoreMemberKeepsWidgetId() {
        useWidgetStores()
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("home_free.db"), null).use {
            addTableToDb(it, 0, false)
            it.execSQL(
                """INSERT INTO $TABLE_NAME ($_ID,$CONTAINER,$ITEM_TYPE,$APPWIDGET_ID,$OPTIONS)
                VALUES (8,$CONTAINER_DESKTOP,$ITEM_TYPE_APPWIDGET,108,0),
                       (9,8,$ITEM_TYPE_APPWIDGET,107,$slot)"""
            )
        }
        val holder = mock<LauncherWidgetHolder>()
        writer.deleteWidgetInfo(item(7), holder, "shared")
        assertThat(rows()).doesNotContainKey(7)
        verifyNoInteractions(holder)
    }

    @Test
    fun unreadableOtherStoreDefersRelease() {
        useWidgetStores()
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("home_free.db"), null).use {
            it.execSQL("CREATE TABLE unrelated (id INTEGER)")
        }
        val holder = mock<LauncherWidgetHolder>()
        writer.deleteWidgetInfo(item(7), holder, "unreadable")
        assertThat(rows()).doesNotContainKey(7)
        verifyNoInteractions(holder)
    }

    @Test
    fun survivingMemberWithSameWidgetIdKeepsIt() {
        useWidgetStores()
        db.execSQL("UPDATE $TABLE_NAME SET $APPWIDGET_ID=107 WHERE $_ID=3")
        val holder = mock<LauncherWidgetHolder>()
        writer.deleteWidgetInfo(item(7), holder, "duplicate")
        assertThat(rows().getValue(3).getAsInteger(APPWIDGET_ID)).isEqualTo(107)
        assertThat(rows()).doesNotContainKey(7)
        verifyNoInteractions(holder)
    }

    @Test
    fun removalDoesNotConsumeReplacementUndoId() {
        val prefs = useWidgetStores(pendingId = 107)
        val holder = mock<LauncherWidgetHolder>()
        writer.deleteWidgetInfo(item(7), holder, "pending")
        verifyNoInteractions(holder)
        verify(prefs, never()).removeSync(LauncherPrefs.PENDING_WIDGET_ID)
        model.modelDbController.releaseWidgetId(107) { holder.deleteAppWidgetId(107) }
        verify(holder).deleteAppWidgetId(107)
        verify(prefs).removeSync(LauncherPrefs.PENDING_WIDGET_ID)
    }

    @Test
    fun freeLayoutCleanupKeepsBothStoresAndPendingWidgetIds() {
        val holder = mock<LauncherWidgetHolder>()
        whenever(holder.appWidgetIds).thenReturn(intArrayOf(101, 102, 108, 109, 110, 111))
        useWidgetStores(pendingId = 110, cleanupHolder = holder, active = "home_free.db")
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("home.db"), null).use {
            addTableToDb(it, 0, false)
            it.execSQL(
                """INSERT INTO $TABLE_NAME ($_ID,$CONTAINER,$ITEM_TYPE,$APPWIDGET_ID,$OPTIONS)
                   VALUES (8,$CONTAINER_DESKTOP,$ITEM_TYPE_APPWIDGET,108,0),
                          (9,8,$ITEM_TYPE_APPWIDGET,109,$slot)"""
            )
        }
        model.modelDbController.removeGhostWidgets()
        verify(holder).deleteAppWidgetId(111)
        verify(holder, times(1)).deleteAppWidgetId(any())
    }

    @Test
    fun destroyedHolderDoesNotFailTheCommitOrBlockOtherReleases() {
        val fresh = mock<LauncherWidgetHolder>()
        whenever(fresh.appWidgetIds).thenReturn(intArrayOf(102, 103, 104, 107))
        useWidgetStores(cleanupHolder = fresh)
        val gone = mock<LauncherWidgetHolder>()
        val active = mock<LauncherWidgetHolder>()
        doThrow(IllegalStateException("destroyed")).whenever(gone).deleteAppWidgetId(107)
        val token = undo.begin()
        undo.deleteWidget(item(7), gone, "plain")
        undo.deleteWidget(item(1), active, "anchor")
        gone.destroy()
        undo.commit(token)
        assertThat(rows()).doesNotContainKey(7)
        verify(gone).deleteAppWidgetId(107)
        verify(active).deleteAppWidgetId(101)
        verify(notifier).notifyModelChanged(any(), isNull())
        assertPromoted(2)
        model.modelDbController.removeGhostWidgets()
        verify(fresh).deleteAppWidgetId(107)
        verify(fresh, times(1)).deleteAppWidgetId(any())
    }

    @Test
    fun dragWaitsForCommitAndUndoDiscardsTheDelete() {
        useWidgetStores()
        val holder = mock<LauncherWidgetHolder>()
        repeat(2) { attempt ->
            val token = undo.begin()
            writer.deleteWidgetInfo(item(1), holder, "drag")
            assertThat(rows()).hasSize(7)
            verifyNoInteractions(holder)
            if (attempt == 0) undo.abort(token) else undo.commit(token)
        }
        verify(holder).deleteAppWidgetId(101)
        verifyNoMoreInteractions(holder)
        assertThat(reloads).containsExactly("Undo", "Widget promotion").inOrder()
        assertPromoted(2)
    }

    @Test
    fun restoreReleasesOnlyUnusedIdsAndKeepsPendingReplacement() {
        val prefs = useWidgetStores(pendingId = 120)
        val host = mock<AppWidgetHost>()
        RestoreDbTask.releaseUnused(model.modelDbController, host, setOf(102, 120, 121))
        verify(host).deleteAppWidgetId(121)
        verifyNoMoreInteractions(host)
        verify(prefs, never()).removeSync(LauncherPrefs.PENDING_WIDGET_ID)
    }

    @Test
    fun replacementOfFrontWidgetIsRejectedBeforePlacement() {
        useWidgetStores()
        val before = rows()
        val host = mock<WidgetReplaceController.Host>()
        val provider =
            object : LauncherAppWidgetProviderInfo() {
                init {
                    provider = ComponentName("pkg", "New")
                    providerInfo =
                        android.content.pm.ActivityInfo().apply {
                            applicationInfo = android.content.pm.ApplicationInfo()
                        }
                    minSpanX = 1
                    minSpanY = 1
                }
            }
        whenever(host.canStart()).thenReturn(true)
        whenever(host.isEditAllowed).thenReturn(true)
        whenever(host.store).thenReturn("home.db")
        whenever(host.placement("home.db")).thenReturn(WidgetReplacePlacement(10, 8, false, false))
        whenever(host.findWidget(1)).thenReturn(item(1))
        whenever(host.allocateId(provider)).thenReturn(120)
        whenever(host.bind(any(), any(), any(), any())).thenReturn(true)
        doAnswer {
                val callback = it.getArgument<(WidgetSwap.Result) -> Unit>(1)
                writer.swapWidget(it.getArgument(0)) { result ->
                    assertThat(result).isEqualTo(WidgetSwap.Result.REJECTED)
                    callback(result)
                }
            }
            .whenever(host)
            .swap(any(), any())
        doAnswer { it.getArgument<() -> Unit>(0).invoke() }.whenever(host).runOnMain(any())
        val replacement = WidgetReplaceController(host)
        val pending = PendingAddWidgetInfo(provider, CONTAINER_WIDGETS_TRAY)
        assertThat(replacement.start(1, pending, CONTAINER_WIDGETS_TRAY)).isTrue()
        verify(host).swap(any(), any())
        verify(host).release(120)
        verify(host, never()).release(101)
        verify(host).showFailure()
        assertThat(replacement.isOpen).isFalse()
        assertThat(rows()).isEqualTo(before)
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(2, 3, 4).inOrder()
        verifyNoInteractions(notifier)
    }

    private fun launcherForRemoval(holder: LauncherWidgetHolder): Launcher {
        val launcher = mock<Launcher>(defaultAnswer = org.mockito.Mockito.CALLS_REAL_METHODS)
        doReturn(mock<Workspace<*>>()).whenever(launcher).workspace
        doReturn(model).whenever(launcher).model
        doReturn(writer).whenever(launcher).modelWriter
        doReturn(holder).whenever(launcher).appWidgetHolder
        whenever(model.widgetStackMembers(any())).thenAnswer {
            val anchor = it.getArgument<LauncherAppWidgetInfo>(0)
            data.itemsIdMap.widgetStacks[anchor.id].orEmpty().map(::item)
        }
        return launcher
    }

    @Test
    fun dragStackHasOneUndoAndOnlyReleasesUnsharedIdsAfterCommit() {
        useWidgetStores()
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("home_free.db"), null).use {
            addTableToDb(it, 0, false)
            it.execSQL(
                """INSERT INTO $TABLE_NAME ($_ID,$CONTAINER,$ITEM_TYPE,$APPWIDGET_ID,$OPTIONS)
                VALUES (8,$CONTAINER_DESKTOP,$ITEM_TYPE_APPWIDGET,102,0)"""
            )
        }
        val before = rows()
        val holder = mock<LauncherWidgetHolder>()
        val launcher = launcherForRemoval(holder)
        doAnswer {
                assertThat(db.inTransaction()).isFalse()
                assertThat(rows().keys).containsExactly(5, 6, 7)
                Unit
            }
            .whenever(holder)
            .deleteAppWidgetId(any())
        repeat(2) { attempt ->
            val view = mock<View>()
            val token = undo.begin()
            assertThat(launcher.removeItem(view, item(1), true, "drag")).isTrue()
            verify(launcher.workspace).removeWorkspaceItem(view)
            assertThat(rows()).isEqualTo(before)
            verifyNoInteractions(holder)
            if (attempt == 0) undo.abort(token) else undo.commit(token)
        }
        assertThat(reloads).containsExactly("Undo")
        assertThat(data.itemsIdMap.widgetStacks).containsExactly(5, listOf(6))
        verify(holder).deleteAppWidgetId(101)
        verify(holder).deleteAppWidgetId(103)
        verify(holder).deleteAppWidgetId(104)
        verifyNoMoreInteractions(holder)
        verify(notifier).notifyModelChanged(any(), isNull())
    }

    @Test
    fun failedDragCommitKeepsEntireStackAndAllIds() {
        useWidgetStores()
        db.execSQL(
            """CREATE TABLE child (owner INTEGER REFERENCES $TABLE_NAME($_ID)
                       DEFERRABLE INITIALLY DEFERRED)"""
        )
        db.execSQL("INSERT INTO child VALUES (3)")
        val before = rows()
        val holder = mock<LauncherWidgetHolder>()
        val launcher = launcherForRemoval(holder)
        val token = undo.begin()
        assertThat(launcher.removeItem(mock(), item(1), true, "drag")).isTrue()
        undo.commit(token)
        assertThat(reloads).containsExactly("ModelWriter rollback")
        assertThat(rows()).isEqualTo(before)
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(2, 3, 4).inOrder()
        verifyNoInteractions(holder, notifier)
    }

    @Test
    fun unavailableStackKeepsViewAndEndsDropWithoutUndo() {
        val holder = mock<LauncherWidgetHolder>()
        val launcher = launcherForRemoval(holder)
        val view = mock<LauncherAppWidgetHostView>()
        val before = rows()
        val anchor = item(1)
        val workspace = launcher.workspace
        val page = mock<CellLayout>()
        val drag =
            mock<DropTarget.DragObject>().apply {
                dragInfo = anchor
                originalDragInfo = anchor
                dragView = mock()
            }
        Workspace::class.java.getDeclaredField("mDragInfo").apply {
            isAccessible = true
            set(workspace, CellInfo(view, 1, CONTAINER_DESKTOP, 1, 2, 3, 4))
        }
        whenever(workspace.getViewByItemId(1)).thenReturn(view)
        whenever(workspace.getParentCellLayoutForView(view)).thenReturn(page)
        doCallRealMethod().whenever(workspace).onDropCompleted(any(), any(), any())
        doReturn(null).whenever(model).widgetStackMembers(anchor)
        val handler = DropTargetHandler(launcher, undo, mock(), direct)
        handler.prepareToUndoDelete(anchor)
        workspace.onDropCompleted(mock<DeleteDropTarget>(), drag, true)
        verify(drag.dragView).detachContentView(true)
        verify(page).markCellsAsOccupiedForView(view)
        handler.onDeleteComplete(anchor, null)
        verify(view).visibility = View.VISIBLE
        verify(launcher.workspace, never()).removeWorkspaceItem(anyOrNull())
        verify(launcher.workspace, never()).stripEmptyScreens()
        assertThat(undo.hasPending()).isFalse()
        assertThat(rows()).isEqualTo(before)
        verifyNoInteractions(holder, notifier)
    }

    @Test
    fun plainDropDeletesOnlyItsOwnWidget() {
        useWidgetStores()
        val holder = mock<LauncherWidgetHolder>()
        val launcher = launcherForRemoval(holder)
        assertThat(launcher.removeItem(mock(), item(7), true, "drag")).isTrue()
        assertThat(rows().keys).containsExactly(1, 2, 3, 4, 5, 6)
        verify(holder).deleteAppWidgetId(107)
        verifyNoMoreInteractions(holder)
    }

    @Test
    fun queuedDropAndBatchCannotOverwritePromotions() {
        val original = rows()
        for (size in 2..3) {
            for (batch in listOf(false, true)) {
                db.delete(TABLE_NAME, null, null)
                for (id in (1..size) + listOf(5, 7)) {
                    db.insertOrThrow(TABLE_NAME, null, original.getValue(id))
                }
                load()
                val before = rows()
                fun queueDrop(): Int {
                    val token = undo.begin()
                    undo.deleteItem(item(1), "drag")
                    if (batch) {
                        item(7).cellX = 1
                        writer.moveItemsInDatabase(listOf(item(5), item(7)), CONTAINER_DESKTOP, 1)
                    } else {
                        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 1, 1, 2)
                    }
                    return token
                }
                undo.abort(queueDrop())
                assertThat(rows()).isEqualTo(before)
                undo.commit(queueDrop())
                val after = rows()
                assertThat(after.keys).isEqualTo(before.keys - 1)
                assertThat(after[7]).isEqualTo(before[7])
                assertThat(after[5]).isEqualTo(before[5])
                assertThat(item(7).screenId).isEqualTo(7)
                assertThat(item(2).container).isEqualTo(CONTAINER_DESKTOP)
                assertThat(item(2).screenId).isEqualTo(1)
                if (size == 3) assertThat(item(3).container).isEqualTo(2)
                assertThat(requests.promoted).isEmpty()
            }
        }
    }

    @Test
    fun freeLayoutAllowsCommittedOverlap() {
        whenever(controller.openStoreName).thenReturn("home_free.db")
        val token = undo.begin()
        undo.deleteItem(item(1), "drag")
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 1, 1, 2)
        undo.commit(token)
        assertPromoted(2)
        assertThat(item(7).screenId).isEqualTo(1)
        assertThat(item(7).cellX).isEqualTo(1)
    }

    @Test
    fun providerPromotionsAlsoProtectMovesAndInsertsUntilLoad() {
        val provider = ModelProxyProvider(app, model, controller, direct, mock())
        val before = rows()
        assertThat(provider.deleteItems("$_ID IN (1, 2)", null)).isEqualTo(2)
        assertPromoted(3)
        assertThat(data.itemsIdMap[2]).isNull()
        val values =
            ContentValues().apply {
                put(SCREEN, 1)
                put(CELLX, 1)
                put(CELLY, 2)
            }
        assertThat(provider.updateItems(values, "$_ID=7", null)).isEqualTo(0)
        assertThat(rows()[7]).isEqualTo(before[7])
        whenever(controller.generateNewItemId()).thenReturn(20)
        whenever(controller.insert(any())).thenAnswer {
            db.insertOrThrow(TABLE_NAME, null, it.getArgument(0)).toInt()
        }
        val inserted = ContentValues(before.getValue(7))
        inserted.putAll(values)
        inserted.put(APPWIDGET_ID, 120)
        val uri = android.net.Uri.parse("content://launcher/favorites")
        assertThat(provider.insertItem(uri, inserted)).isNotNull()
        load()
        assertPromoted(3)
        assertThat(item(20).cellY).isEqualTo(0)
    }

    @Test
    fun promotionIsPublishedBeforeReloadAndAdditionFindsAnotherPlace() {
        whenever(controller.insert(any())).thenAnswer {
            db.insertOrThrow(TABLE_NAME, null, it.getArgument(0)).toInt()
        }
        val token = undo.begin()
        writer().deleteItemFromDatabase(item(1), "package")
        assertThat(reloads).isEmpty()
        assertPromoted(2)
        val next =
            LauncherAppWidgetInfo(120, ComponentName("pkg", "New")).apply {
                id = 20
                spanX = 1
                spanY = 1
            }
        writer.addItemToDatabase(next, CONTAINER_DESKTOP, 1, 1, 2)
        undo.commit(token)
        assertThat(rows().keys).containsExactly(2, 3, 4, 5, 6, 7, 20)
        assertPromoted(2)
        assertThat(item(20).screenId).isEqualTo(1)
        assertThat(item(20).cellY).isEqualTo(0)
        assertThat(requests.promoted).isEmpty()
    }

    @Test
    fun twoUnpinsCommitTheFirstAndIgnoreItsLateCallbacks() {
        val first = undo.begin()
        undo.deleteItem(item(7), "unpin")
        val second = undo.begin()
        undo.deleteItem(item(5), "unpin")
        undo.commit(first)
        undo.abort(first)
        assertThat(undo.isCurrent(second)).isTrue()
        assertThat(rows()).doesNotContainKey(7)
        undo.abort(second)
        assertThat(rows()).containsKey(5)
        assertThat(reloads).containsExactly("Undo")
    }

    @Test
    fun promotingCommitDropsInstallTaskButRetryDrainsQueueOnlyOnce() {
        val file = folder.root.resolve("apps_to_install.xml")
        whenever(app.getFileStreamPath(any())).thenReturn(file)
        val parser = mock<WorkspaceItemSerializer>()
        val finder = mock<WorkspaceItemSpaceFinder>()
        val queue = ItemInstallQueue(app, { finder }, parser, { model })
        val pending = SerializedItemItem("install", android.os.Process.myUserHandle())
        queue.pauseModelPush(ItemInstallQueue.FLAG_LOADER_RUNNING)
        queue.queueItem(pending)
        MODEL_EXECUTOR.submit {}.get()
        assertThat(file.exists()).isTrue()
        val taskController = mock<ModelTaskController>()
        val added =
            LauncherAppWidgetInfo(120, ComponentName("pkg", "New")).apply {
                id = 20
                spanX = 1
                spanY = 1
            }
        whenever(parser.decode(pending)).thenAnswer {
            assertThat(file.exists()).isFalse()
            added
        }
        whenever(finder.findSpaceForItem(any(), any(), any(), any()))
            .thenReturn(WorkspaceItemCoordinates(9, 0, 0))
        whenever(taskController.getModelWriter()).thenReturn(writer)
        whenever(taskController.context).thenReturn(app)
        whenever(controller.insert(any())).thenAnswer {
            db.insertOrThrow(TABLE_NAME, null, it.getArgument(0)).toInt()
        }
        val surface = mock<ActivityContext>()
        val layer = mock<com.android.launcher3.views.BaseDragLayer<*>>()
        whenever(surface.dragLayer).thenReturn(layer)
        whenever(surface.undoDeleteController).thenReturn(undo)
        queue.setIconUISurface(surface)
        fun flush(count: Int = 1) {
            repeat(count) { queue.resumeModelPush(ItemInstallQueue.FLAG_LOADER_RUNNING) }
            MODEL_EXECUTOR.submit {}.get()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            MODEL_EXECUTOR.submit {}.get()
        }
        undo.begin()
        undo.deleteItem(item(1), "drag")
        doAnswer { CompletableFuture<Unit>() }.whenever(model).reloadIfActive(any())
        flush()
        assertThat(requests.promoted).containsExactly(2)
        verify(model).enqueueModelUpdateTask(any())
        assertThat(file.exists()).isTrue()
        verifyNoInteractions(parser)
        load("Widget promotion")
        doAnswer {
                it.getArgument<LauncherModel.ModelUpdateTask>(0)
                    .execute(taskController, data, mock())
            }
            .whenever(model)
            .enqueueModelUpdateTask(any())
        flush(2)
        verify(parser).decode(pending)
        assertThat(file.exists()).isFalse()
        assertThat(rows()).containsKey(20)

        // Fail inside the accepted add. Neither this queue nor a restart should retry it.
        val bad = SerializedItemItem("bad", android.os.Process.myUserHandle())
        queue.pauseModelPush(ItemInstallQueue.FLAG_LOADER_RUNNING)
        queue.queueItem(bad)
        MODEL_EXECUTOR.submit {}.get()
        assertThat(file.exists()).isTrue()
        val failure = IllegalStateException("decode")
        whenever(parser.decode(bad)).thenThrow(failure)
        doAnswer {
                val task = it.getArgument<LauncherModel.ModelUpdateTask>(0)
                val result = runCatching { task.execute(taskController, data, mock()) }
                assertThat(result.exceptionOrNull()).isSameInstanceAs(failure)
                Unit
            }
            .whenever(model)
            .enqueueModelUpdateTask(any())
        flush()
        assertThat(file.exists()).isFalse()
        flush()
        verify(parser).decode(bad)
    }

    @Test
    fun selectedStackAndPlainWidgetShareOneUndoAndOneDelete() {
        whenever(model.widgetStackMembers(any())).thenAnswer {
            val anchor = it.getArgument<LauncherAppWidgetInfo>(0)
            data.itemsIdMap.widgetStacks[anchor.id].orEmpty().map(::item)
        }
        val before = rows()
        repeat(2) { attempt ->
            val items =
                WorkspaceSelectionActions.withStackMembers(listOf(item(1), item(7)), model)!!
            val token = WorkspaceSelectionActions.prepareRemoval(undo, items)
            assertThat(rows()).isEqualTo(before)
            if (attempt == 0) undo.abort(token) else undo.commit(token)
        }
        verify(controller).deleteForWriter(any())
        assertThat(reloads).containsExactly("Undo")
        assertThat(rows().keys).containsExactly(5, 6)
        assertThat(data.itemsIdMap.widgetStacks).containsExactly(5, listOf(6))
    }

    @Test
    fun selectionReleasesEachIdOnlyOnceAfterCommit() {
        useWidgetStores(pendingId = 103)
        val holder = mock<LauncherWidgetHolder>()
        val before = rows()
        repeat(2) { attempt ->
            val items = listOf(2, 3, 4, 1, 7).map(::item)
            val token = WorkspaceSelectionActions.prepareRemoval(undo, items, holder)
            verifyNoInteractions(holder)
            assertThat(rows()).isEqualTo(before)
            if (attempt == 0) undo.abort(token) else undo.commit(token)
        }
        assertThat(rows().keys).containsExactly(5, 6)
        for (id in listOf(101, 102, 104, 107)) verify(holder).deleteAppWidgetId(id)
        verifyNoMoreInteractions(holder)
    }

    @Test
    fun explicitAnchorOnlyBatchPromotesWithOneReload() {
        val token =
            WorkspaceSelectionActions.prepareRemoval(undo, listOf(item(1), item(5), item(7)))
        assertThat(reloads).isEmpty()
        undo.commit(token)
        assertThat(reloads).hasSize(1)
        assertThat(rows().keys).containsExactly(2, 3, 4, 6)
        assertPromoted(2)
        assertThat(item(6).screenId).isEqualTo(5)
    }

    @Test
    fun taskbarUndoRebindsAgainAfterLauncherWritesItsPendingRemoval() {
        val surface = mock<ActivityContext>()
        whenever(surface.modelWriter).thenAnswer { writer() }
        val taskbar = UndoDeleteController(surface) { model.reloadIfActive("Undo") }
        undo.begin()
        undo.deleteItem(item(7), "launcher")
        taskbar.begin()
        taskbar.deleteItem(item(2), "taskbar")
        taskbar.abort()
        assertThat(reloads).containsExactly("Undo")
        assertThat(item(2).container).isEqualTo(1)
        assertThat(rows()).containsKey(7)
        undo.commit()
        assertThat(reloads).containsExactly("Undo", "Commit after undo").inOrder()
        assertThat(rows()).doesNotContainKey(7)
        assertThat(data.itemsIdMap[7]).isNull()
        assertThat(item(2).container).isEqualTo(1)
    }

    @Test
    fun appRemovalDuringUndoIsNeverDiscarded() {
        val token = WorkspaceSelectionActions.prepareRemoval(undo, listOf(item(5), item(7)))
        writer().deleteItemsFromDatabase(Predicate { it?.id in setOf(1, 2) }, "package")
        assertThat(reloads).isEmpty()
        assertThat(rows().keys).containsExactly(3, 4, 5, 6, 7)
        undo.abort(token)
        assertThat(reloads).containsExactly("Undo")
        assertPromoted(3)
        assertThat(item(6).container).isEqualTo(5)
    }

    @Test
    fun appRemovalThenTimeoutDrainsQueuedWritesBeforeReload() {
        val token = WorkspaceSelectionActions.prepareRemoval(undo, listOf(item(5), item(7)))
        writer.updateItemInDatabase(item(3).apply { options = 13 })
        writer().deleteItemsFromDatabase(Predicate { it?.id == 1 }, "package")
        assertThat(reloads).isEmpty()
        undo.commit(token)
        assertThat(reloads).hasSize(1)
        assertPromoted(2)
        assertThat(item(6).screenId).isEqualTo(5)
        assertThat(item(3).options).isEqualTo(2 * slot + 13)
        assertThat(rows()).doesNotContainKey(7)
    }

    @Test
    fun loopNeverPromotesAnItemDeletedLaterInTheBatch() {
        db.execSQL(
            """CREATE TRIGGER no_transient BEFORE UPDATE ON $TABLE_NAME
                    WHEN OLD.$_ID = 2 BEGIN SELECT RAISE(ABORT,'transient'); END"""
        )
        writer.scheduleTransaction { tx ->
            for (id in listOf(1, 2, 7)) tx.deleteItemFromDatabase(item(id), "batch")
        }
        assertThat(reloads).hasSize(1)
        assertThat(rows().keys).containsExactly(3, 4, 5, 6)
        assertPromoted(3)
        verify(controller).deleteForWriter(any())
    }

    @Test
    fun pageDeletesTheWholeStackThenShiftsOnlyDesktopRows() {
        repo.dispatchWorkspaceDataChange(
            data.itemsIdMap.copy(),
            com.android.launcher3.model.data.WorkspaceChangeEvent.FullRefresh("page"),
        )
        val before = rows()
        writer.scheduleTransaction {
            OrganizerTransactionContext(it, app, data, mock(), repo, controller).deleteScreen(1)
        }
        assertThat(reloads).isEmpty()
        val after = rows()
        assertThat(after.keys).containsExactly(5, 6, 7)
        assertThat(after[6]).isEqualTo(before[6])
        assertThat(after[5]!!.getAsInteger(SCREEN)).isEqualTo(4)
        assertThat(data.itemsIdMap[2]).isNull()
    }

    @Test
    fun memberUpdatesKeepPayloadAndPlacementAndAnchorMoveSelectsTheWholeStack() {
        val expected = rows()
        val member = item(2)
        member.options = 13
        member.restoreStatus = 4
        writer.updateItemInDatabase(member)
        val row = expected.getValue(2)
        row.put(OPTIONS, (slot + 13).toString())
        row.put(RESTORED, "4")
        assertThat(rows()).isEqualTo(expected)
        assertThat(member.options).isEqualTo(slot + 13)
        writer.modifyItemInDatabase(member, CONTAINER_DESKTOP, 2, 8, 9, 2, 2)
        assertThat(rows()).isEqualTo(expected)
        assertThat(member.container).isEqualTo(1)
        val anchor = item(1)
        anchor.options = POSITION_MASK or 5
        writer.updateItemInDatabase(anchor)
        expected.getValue(1).put(OPTIONS, "5")
        assertThat(rows()).isEqualTo(expected)
        member.container = CONTAINER_DESKTOP
        member.screenId = 8
        member.cellX = 4
        writer.moveItemsInDatabase(listOf(anchor, member), CONTAINER_DESKTOP, 8)
        expected.getValue(1).put(SCREEN, "8")
        assertThat(rows()).isEqualTo(expected)
        assertThat(member.screenId).isEqualTo(99)
        assertThat(member.container).isEqualTo(1)
        assertThat(member.cellX).isEqualTo(2)
        fun page(id: Int) =
            table.query(arrayOf(_ID), WidgetStackRows.selectionForLoad("$SCREEN=$id")) {
                buildSet { while (moveToNext()) add(getInt(0)) }
            }
        assertThat(page(8)).containsExactly(1, 2, 3, 4)
        assertThat(page(1)).isEmpty()
        assertThat(page(99)).isEmpty()
        assertThat(reloads).isEmpty()
    }

    @Test
    fun providerCannotMoveAMemberEvenInAMixedUpdate() {
        val provider = ModelProxyProvider(app, model, controller, direct, mock())
        val before = rows()
        val values = ContentValues().apply { put(FREEX.uppercase(), 63) }
        assertThat(provider.updateItems(values, "$_ID IN (1,2)", null)).isEqualTo(0)
        assertThat(rows()).isEqualTo(before)
        assertThat(provider.updateItems(values, "$_ID=1", null)).isEqualTo(1)
        before.getValue(1).put(FREEX, "63")
        assertThat(rows()).isEqualTo(before)
    }

    @Test
    fun memberOnlyRemovalLeavesTheAnchorAndGaps() {
        val before = rows()
        writer.deleteItemsFromDatabase(Predicate { it?.id == 3 }, "member")
        assertThat(rows()).isEqualTo(before - 3)
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(2, 4).inOrder()
        assertThat(reloads).isEmpty()
    }

    @Test
    fun insertThenFailureOnAnOrdinaryHomeRemovesOptimisticItem() {
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $CONTAINER > 0")
        load()
        whenever(controller.insert(any())).thenAnswer {
            db.insertOrThrow(TABLE_NAME, null, it.getArgument(0)).toInt()
        }
        val before = rows()
        val next =
            LauncherAppWidgetInfo(120, ComponentName("pkg", "New")).apply {
                id = 20
                container = CONTAINER_DESKTOP
                screenId = 0
            }
        writer.scheduleTransaction<Unit> {
            it.addItemToDatabase(next)
            check(data.itemsIdMap[20] === next)
            error("insert")
        }
        assertThat(reloads).hasSize(1)
        assertThat(data.itemsIdMap[20]).isNull()
        assertThat(rows()).isEqualTo(before)
        verifyNoInteractions(notifier)
    }

    @Test
    fun noStacksKeepOneDeleteScanAndOneNotificationPerWrite() {
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $CONTAINER > 0")
        load()
        val observed = spy(table)
        whenever(controller.writerTable()).thenReturn(observed)
        whenever(controller.deleteForWriter(any())).thenAnswer {
            WidgetStackRows.deleteAndPromote(observed, it.getArgument(0), null)
        }
        writer.updateItemInDatabase(item(1))
        writer.moveItemsInDatabase(listOf(item(1), item(5)), CONTAINER_DESKTOP, 9)
        writer.deleteItemFromDatabase(item(7), "ordinary")
        verify(controller, never()).getTable()
        verify(observed, times(3)).update(any(), any(), isNull())
        verify(controller, never()).writerGrid()
        verify(controller).deleteForWriter(any())
        verify(observed).rawQuery(any())
        verify(observed, never()).query(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        verify(notifier, times(3)).notifyModelChanged(any(), isNull())
        assertThat(reloads).isEmpty()
        assertThat(rows().keys).containsExactly(1, 5)
    }

    @Test
    fun rollbackAfterEveryOperationRepairsModelWithoutNotifying() {
        val before = rows()
        for (failAt in 1..4) {
            load("fresh")
            var committed: Boolean? = null
            writer.scheduleTransaction<Unit>({ ok, _ -> committed = ok }) {
                it.deleteWidgetInfo(item(7), null, "widget")
                check(failAt != 1)
                it.updateItemInDatabase(item(1).apply { options = 17 })
                check(failAt != 2)
                val moves = listOf(item(1), item(5)).onEach { widget -> widget.screenId = 8 }
                it.moveItemsInDatabase(moves, CONTAINER_DESKTOP, 8)
                check(failAt != 3)
                it.deleteCollectionAndContentsFromDatabase(FolderInfo().apply { id = 80 })
                error("collection")
            }
            assertThat(committed).isFalse()
            assertThat(reloads).hasSize(failAt)
            assertThat(rows()).isEqualTo(before)
            assertThat(item(7).id).isEqualTo(7)
            assertThat(item(1).options).isEqualTo(9)
            assertThat(item(5).screenId).isEqualTo(5)
        }
        verifyNoInteractions(notifier)
    }

    @Test
    fun sqliteErrorOnSecondMoveRollsBackFirst() {
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $CONTAINER > 0")
        load()
        val before = rows()
        db.execSQL(
            """CREATE TRIGGER fail_move BEFORE UPDATE ON $TABLE_NAME
                    WHEN OLD.$_ID = 5 BEGIN SELECT RAISE(ABORT,'move'); END"""
        )
        writer.moveItemsInDatabase(listOf(item(1), item(5)), CONTAINER_DESKTOP, 10)
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).hasSize(1)
        assertThat(item(1).screenId).isEqualTo(1)
        verifyNoInteractions(notifier)
    }

    @Test
    fun missingPlainRowDoesNotCancelOtherMovesOrReload() {
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $CONTAINER > 0")
        load()
        val batch = listOf(item(1), item(5), item(7))
        writer.suspendWrites()
        writer.moveItemsInDatabase(batch, CONTAINER_DESKTOP, 8)
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID = 5")
        data.removeItems(app, listOf(batch[1]), ModelTask)
        writer.resumeWrites()
        val after = rows()
        assertThat(after.keys).containsExactly(1, 7)
        assertThat(after.values.map { it.getAsInteger(SCREEN) }).containsExactly(8, 8)
        assertThat(data.itemsIdMap[5]).isNull()
        assertThat(reloads).isEmpty()
        verify(notifier).notifyModelChanged(any(), isNull())
    }

    @Test
    fun goneUpdatesAreHarmlessForPlainItemsAnchorsAndMembers() {
        val gone = listOf(item(7), item(1), item(2))
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID IN (1,2,3,4,7)")
        val before = rows()
        gone.forEach { writer.updateItemInDatabase(it) }
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).isEmpty()
        verify(notifier, times(3)).notifyModelChanged(any(), isNull())
    }

    @Test
    fun destroyingSurfaceWithPerLookupWritersEndsItsUndoAndAllowsLaterPromotion() {
        val surface = mock<ActivityContext>()
        whenever(surface.modelWriter).thenAnswer { writer() }
        val controller = UndoDeleteController(surface) { model.reloadIfActive("Undo") }
        val cleanup = argumentCaptor<SafeCloseable>()
        verify(surface).closeOnDestroy(cleanup.capture())
        controller.prepareToUndoDelete()
        controller.deleteItem(item(7), "unpin")
        writer.deleteItemFromDatabase(item(5), "package")
        assertThat(reloads).isEmpty()
        cleanup.firstValue.close()
        assertThat(controller.hasPending()).isFalse()
        assertThat(rows()).doesNotContainKey(7)
        assertThat(item(6).container).isEqualTo(CONTAINER_DESKTOP)
        assertThat(reloads).hasSize(1)
        writer().deleteItemFromDatabase(item(1), "later")
        assertThat(reloads).hasSize(2)
        assertPromoted(2)
    }

    @Test
    fun regularCommitAndAbortResumeTheSuspendedWriterOnTaskbar() {
        val surface = mock<ActivityContext>()
        whenever(surface.modelWriter).thenAnswer { writer() }
        val controller = UndoDeleteController(surface) { model.reloadIfActive("Undo") }
        controller.prepareToUndoDelete()
        controller.commit()
        controller.prepareToUndoDelete()
        controller.abort()
        writer.deleteItemFromDatabase(item(1), "later")
        assertThat(reloads).containsExactly("Undo", "Widget promotion").inOrder()
        assertPromoted(2)
    }

    private val target = Cells(1, 1, 2, 4, 3)

    private fun resize(
        anchor: LauncherAppWidgetInfo = item(1),
        to: Cells = target,
        moved: Map<ItemInfo, Cells> = emptyMap(),
        store: String = "home.db",
        narrow: Int = -1,
    ) {
        val providers = mock<WidgetManagerHelper>()
        whenever(providers.getLauncherAppWidgetInfo(any(), any())).thenAnswer { call ->
            check(db.inTransaction())
            object : LauncherAppWidgetProviderInfo() {
                init {
                    provider = call.getArgument(1)
                    resizeMode = RESIZE_BOTH
                    minSpanX = 2
                    minSpanY = 1
                    maxSpanX = if (call.getArgument<Int>(0) == narrow) 3 else 6
                    maxSpanY = 6
                }
            }
        }
        writer.scheduleTransaction {
            (it as ModelWriter.TransactionContextImpl).resizeWidgetStack(
                anchor,
                store,
                3,
                4,
                to,
                moved,
                providers,
            )
        }
    }

    @Test
    fun resizePublishesAfterCommitAndSurvivesLoad() {
        val before = rows()
        val anchor = item(1)
        val other = item(7)
        doAnswer { call ->
                check(!db.inTransaction())
                call.callRealMethod()
            }
            .whenever(data)
            .updateItems(any(), any())
        resize(moved = mapOf(other to Cells(1, 6, 2, 3, 4)))
        assertThat(reloads).isEmpty()
        assertThat(anchor.spanX).isEqualTo(4)
        assertThat(other.cellX).isEqualTo(6)
        load()
        assertThat(item(1).spanX).isEqualTo(4)
        assertThat(item(1).spanY).isEqualTo(3)
        assertThat(item(7).screenId).isEqualTo(1)
        for (id in 2..4) assertThat(rows()[id]).isEqualTo(before[id])
    }

    @Test
    fun staleResizeCannotOverwriteTheStoredSize() {
        db.execSQL("UPDATE $TABLE_NAME SET $SPANX = 2 WHERE $_ID = 1")
        val before = rows()
        resize()
        assertThat(rows()).isEqualTo(before)
        assertThat(item(1).spanX).isEqualTo(2)
        assertThat(reloads).hasSize(1)
    }

    @Test
    fun resizeReadsNewMemberFromStoreEvenBeforeRebind() {
        db.execSQL("UPDATE $TABLE_NAME SET $CONTAINER=1, $OPTIONS=${slot * 4} WHERE $_ID=7")
        val before = rows()
        resize(narrow = 107)
        assertThat(reloads).hasSize(1)
        assertThat(rows()).isEqualTo(before)
    }

    @Test
    fun resizeRejectsPendingMemberAndStoreSwitch() {
        db.execSQL("UPDATE $TABLE_NAME SET $RESTORED=1 WHERE $_ID=2")
        val before = rows()
        resize()
        resize(store = "home_free.db")
        assertThat(reloads).hasSize(2)
        assertThat(rows()).isEqualTo(before)
    }

    @Test
    fun resizeCannotFollowPromotion() {
        val anchor = item(1)
        WidgetStackRows.delete(db, setOf(1))
        val before = rows()
        resize(anchor)
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).hasSize(1)
        assertPromoted(2)
    }

    @Test
    fun resizeChecksFinalCellsAndRollsBackOtherMoves() {
        val before = rows()
        resize(moved = mapOf(item(7) to Cells(1, 4, 2, 3, 4)))
        resize(to = Cells(0, 0, 0, 4, 3))
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).hasSize(2)
    }

    @Test
    fun freeResizeKeepsTransformAndAllowsOverlap() {
        whenever(controller.openStoreName).thenReturn("home_free.db")
        val before = rows().getValue(1)
        resize(to = Cells(5, 5, 2, 4, 3), store = "home_free.db")
        load()
        assertThat(reloads).isEmpty()
        assertThat(item(1).spanX).isEqualTo(4)
        assertThat(item(1).screenId).isEqualTo(5)
        for (key in listOf(FREEX, FREEY, FREE_ROTATION, FREE_SCALE, RANK)) {
            assertThat(rows().getValue(1)[key]).isEqualTo(before[key])
        }
    }

    @Test
    fun failedResizeCommitPublishesNothing() {
        db.execSQL(
            "CREATE TABLE child (owner INTEGER REFERENCES $TABLE_NAME($_ID) " +
                "DEFERRABLE INITIALLY DEFERRED)"
        )
        db.execSQL(
            "CREATE TRIGGER fail_resize AFTER UPDATE OF $SPANX ON $TABLE_NAME " +
                "BEGIN INSERT INTO child VALUES (999); END"
        )
        val before = rows()
        val anchor = item(1)
        val other = item(7)
        resize(moved = mapOf(other to Cells(1, 6, 2, 3, 4)))
        assertThat(reloads).containsExactly(WriteReloads.REPAIR)
        assertThat(anchor.spanX).isEqualTo(3)
        assertThat(other.cellX).isEqualTo(7)
        assertThat(rows()).isEqualTo(before)
        verifyNoInteractions(notifier)
    }

    private fun changeStoredSizeAndLoad(): Map<Int, ContentValues> {
        db.execSQL("UPDATE $TABLE_NAME SET $SPANX = 4, $SPANY = 5 WHERE $_ID = 1")
        load()
        return rows()
    }

    @Test
    fun heldSingleWriteMovesOnlyWithTheNewStoredSize() {
        writer.suspendWrites()
        writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 8, 6, 3)
        val expected = changeStoredSizeAndLoad()
        writer.resumeWrites()
        expected.getValue(1).apply {
            put(SCREEN, "8")
            put(CELLX, "6")
            put(CELLY, "3")
        }
        assertThat(rows()).isEqualTo(expected)
        assertThat(item(1).screenId).isEqualTo(8)
        assertThat(item(1).spanX).isEqualTo(4)
        assertThat(item(1).spanY).isEqualTo(5)
        assertThat(reloads).hasSize(1)
    }

    @Test
    fun staleSingleWriteOutsideGridOrOnPinnedRowLeavesStoreUnchanged() {
        for ((page, x, y) in listOf(Triple(8, 7, 3), Triple(8, 6, 4), Triple(0, 0, 0))) {
            db.execSQL("UPDATE $TABLE_NAME SET $SPANX = 3, $SPANY = 4 WHERE $_ID = 1")
            load()
            writer.suspendWrites()
            writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, page, x, y)
            val before = changeStoredSizeAndLoad()
            writer.resumeWrites()
            assertThat(rows()).isEqualTo(before)
            assertThat(item(1).screenId).isEqualTo(1)
        }
        assertThat(reloads).hasSize(3)
    }

    @Test
    fun staleAnchorCanMoveAgainBeforeTheBatchCommits() {
        val stale = item(1)
        val expected = changeStoredSizeAndLoad()
        writer.scheduleTransaction {
            stale.cellX = 9
            it.updateItemInDatabase(stale)
            stale.cellX = 2
            it.updateItemInDatabase(stale)
        }
        expected.getValue(1).put(CELLX, "2")
        assertThat(rows()).isEqualTo(expected)
        assertThat(item(1).cellX).isEqualTo(2)
        assertThat(reloads).hasSize(1)
    }

    @Test
    fun deletionAfterAStaleMoveValidatesTheSurvivingRowsOnly() {
        val stale = item(5)
        db.execSQL("UPDATE $TABLE_NAME SET $SPANX = 4 WHERE $_ID = 5")
        load()
        val before = rows()
        writer.scheduleTransaction {
            stale.cellX = 9
            it.updateItemInDatabase(stale)
            it.deleteItemsFromDatabase(listOf(item(5), item(6)), "page")
        }
        assertThat(rows()).isEqualTo(before - setOf(5, 6))
        assertThat(data.itemsIdMap[5]).isNull()
    }

    @Test
    fun promotionCannotInheritAnInvalidStaleMove() {
        val stale = item(1)
        val before = changeStoredSizeAndLoad()
        writer.scheduleTransaction {
            stale.cellX = 9
            it.updateItemInDatabase(stale)
            it.deleteItemFromDatabase(stale, "anchor")
        }
        assertThat(rows()).isEqualTo(before)
        assertThat(item(2).container).isEqualTo(1)
        assertThat(reloads).hasSize(1)
    }

    @Test
    fun staleSingleWriteCannotCoverAnExistingItemInTheGrid() {
        writer.suspendWrites()
        writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 7, 4, 2)
        val before = changeStoredSizeAndLoad()
        writer.resumeWrites()
        assertThat(rows()).isEqualTo(before)
        assertThat(item(1).screenId).isEqualTo(1)
        assertThat(reloads).hasSize(1)
    }

    @Test
    fun freeStoreAllowsOverlapAtTheStoredSize() {
        whenever(controller.openStoreName).thenReturn("home_free.db")
        writer.suspendWrites()
        writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 7, 4, 2)
        val expected = changeStoredSizeAndLoad()
        writer.resumeWrites()
        expected.getValue(1).apply {
            put(SCREEN, "7")
            put(CELLX, "4")
        }
        assertThat(rows()).isEqualTo(expected)
        assertThat(item(1).screenId).isEqualTo(7)
        assertThat(reloads).hasSize(1)
    }

    @Test
    fun staleBatchChecksNewFootprintAgainstFinalDestinations() {
        writer.suspendWrites()
        val other = item(7).apply { cellX = 4 }
        writer.moveItemsInDatabase(listOf(item(1), other), CONTAINER_DESKTOP, 8)
        val before = changeStoredSizeAndLoad()
        writer.resumeWrites()
        assertThat(rows()).isEqualTo(before)
        assertThat(item(7).screenId).isEqualTo(7)
        assertThat(item(1).spanX).isEqualTo(4)
        assertThat(reloads).hasSize(1)
    }

    @Test
    fun staleBatchAllowsValidMoveAndPreservesMemberRows() {
        writer.suspendWrites()
        writer.moveItemsInDatabase(listOf(item(1), item(7)), CONTAINER_DESKTOP, 8)
        val expected = changeStoredSizeAndLoad()
        writer.resumeWrites()
        for (id in listOf(1, 7)) expected.getValue(id).put(SCREEN, "8")
        assertThat(rows()).isEqualTo(expected)
        assertThat(item(1).screenId).isEqualTo(8)
        assertThat(item(1).spanX).isEqualTo(4)
        assertThat(reloads).hasSize(1)
    }

    @Test
    fun abortAfterEachPromotionWriteAndAfterDeleteRollsBackTheBatch() {
        val before = rows()
        val faults = listOf("UPDATE" to 2, "UPDATE" to 3, "UPDATE" to 4, "DELETE" to 1)
        faults.forEachIndexed { index, (operation, id) ->
            load("fresh")
            db.execSQL(
                """CREATE TRIGGER fail_write AFTER $operation ON $TABLE_NAME
                       WHEN OLD.$_ID = $id BEGIN SELECT RAISE(ABORT,'write'); END"""
            )
            writer.scheduleTransaction { it.deleteItemFromDatabase(item(1), "anchor") }
            assertThat(reloads).hasSize(index + 1)
            assertThat(rows()).isEqualTo(before)
            assertThat(item(2).container).isEqualTo(1)
            db.execSQL("DROP TRIGGER fail_write")
        }
        verifyNoInteractions(notifier)
    }

    @Test
    fun firstSuccessAfterSkippedRepairReloadsTheRolledBackMoveOnce() {
        db.execSQL(
            """CREATE TRIGGER fail_move BEFORE UPDATE ON $TABLE_NAME
                    WHEN OLD.$_ID = 7 BEGIN SELECT RAISE(ABORT,'disk full'); END"""
        )
        repeat(2) { writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 8, 3, 2) }
        assertThat(reloads).containsExactly(WriteReloads.REPAIR)
        assertThat(item(7).screenId).isEqualTo(8)
        writer.moveItemInDatabase(item(5), CONTAINER_DESKTOP, 9, 2, 1)
        assertThat(reloads).containsExactly(WriteReloads.REPAIR, WriteReloads.REPAIR)
        for ((id, row) in rows()) {
            assertThat(item(id).screenId).isEqualTo(row.getAsInteger(SCREEN))
            assertThat(item(id).cellX).isEqualTo(row.getAsInteger(CELLX))
            assertThat(item(id).cellY).isEqualTo(row.getAsInteger(CELLY))
        }
        writer.updateItemInDatabase(item(5))
        assertThat(reloads).hasSize(2)
    }

    @Test
    fun failedBeginRepairsOptimisticChangesAndCompletedLoadClearsSkippedRepair() {
        val before = rows()
        doThrow(SQLiteException("locked")).whenever(controller).newTransaction()
        writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 9, 3, 3)
        assertThat(item(1).screenId).isEqualTo(1)
        writer.moveItemsInDatabase(listOf(item(5), item(7)), CONTAINER_DESKTOP, 10)
        writer.modifyItemInDatabase(item(1), CONTAINER_DESKTOP, 8, 2, 3, 2, 2)
        assertThat(reloads).containsExactly(WriteReloads.REPAIR)
        assertThat(rows()).isEqualTo(before)
        load("external")
        doAnswer { table.newTransaction() }.whenever(controller).newTransaction()
        writer.updateItemInDatabase(item(7))
        assertThat(reloads).hasSize(1)
        assertThat(item(1).spanX).isEqualTo(3)
        assertThat(item(5).screenId).isEqualTo(5)
    }

    @Test
    fun failedDatabaseCloseStillRepairsAndCompletes() {
        val transaction = mock<SQLiteTransaction>()
        val database = mock<SQLiteDatabase>()
        whenever(transaction.db).thenReturn(database)
        doThrow(SQLiteException("commit")).whenever(transaction).close()
        doThrow(SQLiteException("close")).whenever(database).close()
        doReturn(transaction).whenever(controller).newTransaction()
        var completed: Boolean? = null
        writer.scheduleTransaction({ success, _ -> completed = success }) {
            it.updateItemInDatabase(item(7))
        }
        verify(database).close()
        assertThat(completed).isFalse()
        assertThat(reloads).containsExactly(WriteReloads.REPAIR)
        verifyNoInteractions(notifier)
    }

    @Test
    fun occupiedDropsAlwaysReloadAndLeaveTheNextFailedRemovalItsRepair() {
        val stale = item(1)
        val before = rows()
        db.execSQL(
            """CREATE TRIGGER fail_delete BEFORE DELETE ON $TABLE_NAME
                    WHEN OLD.$_ID = 7 BEGIN SELECT RAISE(ABORT,'disk full'); END"""
        )
        fun failRemoval() =
            writer.scheduleTransaction { it.deleteItemFromDatabase(item(7), "drop") }
        failRemoval()
        repeat(2) {
            writer.moveItemInDatabase(stale, CONTAINER_DESKTOP, 7, 5, 2)
            assertThat(item(1).screenId).isEqualTo(1)
            assertThat(writer.failedWidget(1)).isFalse()
        }
        failRemoval()
        assertThat(reloads)
            .containsExactly(
                WriteReloads.REPAIR,
                "Rejected widget placement",
                "Rejected widget placement",
                WriteReloads.REPAIR,
            )
            .inOrder()
        assertThat(rows()).isEqualTo(before)
        assertThat(item(7).screenId).isEqualTo(7)
    }

    @Test
    fun repairWindowStartsAtCompletionAndRestartsAfterLateFailure() {
        doThrow(SQLiteException("locked")).whenever(controller).newTransaction()
        doAnswer {
                reloads.add(it.getArgument(0))
                now += 20_000
                load(it.getArgument(0))
                CompletableFuture.completedFuture(Unit)
            }
            .whenever(model)
            .reloadIfActive(any())
        fun fail() = writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 8, 3, 2)
        fail()
        repeat(2) { index ->
            fail()
            now += 10_000
            fail()
            assertThat(reloads).hasSize(index + 1)
            now++
            fail()
            assertThat(reloads).hasSize(index + 2)
            assertThat(item(7).screenId).isEqualTo(7)
        }
    }

    @Test
    fun repeatedWriteFailuresRepairOnlyOnceUntilSuccessOrExternalLoad() {
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $CONTAINER > 0")
        load()
        db.execSQL(
            """CREATE TRIGGER fail_move BEFORE UPDATE ON $TABLE_NAME
                    WHEN OLD.$_ID = 5 BEGIN SELECT RAISE(ABORT,'disk full'); END"""
        )
        fun fail() = writer.updateItemInDatabase(item(5))
        doAnswer {
                reloads.add(it.getArgument(0))
                load(it.getArgument(0))
                check(reloads.size <= 3)
                fail()
                CompletableFuture.completedFuture(Unit)
            }
            .whenever(model)
            .reloadIfActive(any())
        fail()
        requests.onLoadStarted("interrupted")
        fail()
        assertThat(reloads).hasSize(1)
        writer.updateItemInDatabase(item(7))
        fail()
        assertThat(reloads).hasSize(2)
        load("external")
        fail()
        assertThat(reloads).hasSize(3)
    }

    @Test
    fun failedCloseRepairsOnceAndDefersAutomaticInflation() {
        useWidgetStores()
        val holder = mock<LauncherWidgetHolder>()
        db.execSQL(
            """CREATE TABLE child (owner INTEGER REFERENCES $TABLE_NAME($_ID)
                       DEFERRABLE INITIALLY DEFERRED)"""
        )
        db.execSQL("INSERT INTO child VALUES (1)")
        val before = rows()
        repeat(2) {
            writer.scheduleTransaction { it.deleteWidgetInfo(item(1), holder, "inflate") }
            verifyNoInteractions(holder)
            requests.onLoadStarted("ModelWriter rollback")
            assertThat(rows()).isEqualTo(before)
            assertThat(item(1).cellX).isEqualTo(1)
            assertThat(writer.failedWidget(1)).isTrue()
            assertThat(writer.failedWidget(2)).isFalse()
        }
        assertThat(reloads).containsExactly("ModelWriter rollback")
        load("external")
        assertThat(writer.failedWidget(1)).isFalse()
        verifyNoInteractions(notifier)
    }
}
