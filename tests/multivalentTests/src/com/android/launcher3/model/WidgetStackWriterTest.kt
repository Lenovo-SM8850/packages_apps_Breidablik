/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.animation.Animator
import android.appwidget.AppWidgetHost
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.graphics.Point
import android.util.SparseArray
import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.android.launcher3.AppWidgetResizeFrameBase
import com.android.launcher3.CellLayout
import com.android.launcher3.DeleteDropTarget
import com.android.launcher3.DropTarget
import com.android.launcher3.DropTargetHandler
import com.android.launcher3.HomePageActions
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherApplication
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.LauncherState
import com.android.launcher3.ModelCallbacks
import com.android.launcher3.SecondaryDropTarget
import com.android.launcher3.ShortcutAndWidgetContainer
import com.android.launcher3.UndoDeleteController
import com.android.launcher3.Workspace
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.WorkspaceSelectionActions
import com.android.launcher3.accessibility.LauncherAccessibilityDelegate
import com.android.launcher3.celllayout.CellInfo
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.celllayout.CellPosMapper
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.folder.Folder
import com.android.launcher3.folder.FolderPagedView
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.model.BgDataModel.ModificationSource.ModelTask
import com.android.launcher3.model.WidgetStackRows.POSITION_MASK
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceItemCoordinates
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.model.repository.HomeScreenRepository
import com.android.launcher3.model.tasks.AddWorkspaceItemsTask
import com.android.launcher3.model.tasks.WidgetFeaturesUpdateTask
import com.android.launcher3.organizer.OrganizerTransactionContext
import com.android.launcher3.popup.PopupContainer
import com.android.launcher3.provider.LauncherDbUtils.SQLiteTransaction
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.ui.DefaultLauncherUiStateNotifier
import com.android.launcher3.ui.LauncherUiStateNotifier
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.GridOccupancy
import com.android.launcher3.util.ItemInfoMatcher
import com.android.launcher3.util.LauncherBindableItemsContainer.ItemOperator
import com.android.launcher3.util.SQLiteTable
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.util.WriteProtectedSQLiteTable
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.Cells
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.LauncherWidgetHolder
import com.android.launcher3.widget.PendingAddWidgetInfo
import com.android.launcher3.widget.PendingAppWidgetHostView
import com.android.launcher3.widget.StackSize
import com.android.launcher3.widget.WidgetInflater
import com.android.launcher3.widget.WidgetManagerHelper
import com.android.launcher3.widget.WidgetReplaceController
import com.android.launcher3.widget.WidgetReplacePlacement
import com.android.launcher3.widget.WidgetStackAddController
import com.android.launcher3.widget.WidgetStackHosts
import com.android.launcher3.widget.WidgetStackResize
import com.android.launcher3.widget.WidgetStackRestore
import com.android.launcher3.widget.WidgetStackView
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
import org.mockito.Mockito.clearInvocations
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
    private var delayed: ArrayDeque<Runnable>? = null
    private val writer = writer(Executor { task -> delayed?.add(task) ?: task.run() })
    private lateinit var undo: UndoDeleteController

    private fun writer(executor: Executor = direct) =
        ModelWriter(app, model, data, CellPosMapper.DEFAULT, ModelTask, notifier, null, executor)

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
        assertThat(reloads).containsExactly("Undo")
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

    private inner class QueuedHome : WidgetStackHosts() {
        fun useLayoutPrefs() {
            whenever(launcher.applicationContext).thenReturn(context.applicationContext)
            whenever(prefs.get(LauncherPrefs.WORKSPACE_LOCK)).thenReturn(false)
        }

        fun realEditChecks() {
            useDragChecks()
            useLayoutPrefs()
            whenever(prefs.get(LauncherPrefs.WIDGET_STACKS)).thenReturn(true)
            whenever(model.isModelLoaded()).thenReturn(true)
            val actions = edits
            doCallRealMethod().whenever(actions).canEdit()
            assertThat(edits.canEdit()).isTrue()
        }

        val hosts
            get() = holder

        val detached = mutableListOf<View>()
        val main = ArrayDeque<() -> Unit>()
        val grid = GridOccupancy(10, 8)
        val container = FrameLayout(context)
        val loader = ArrayDeque<() -> Unit>()
        val workspace =
            mock<Workspace<*>>(
                defaultAnswer =
                    org.mockito.stubbing.Answer {
                        when (it.method.name) {
                            "replaceStack" -> it.callRealMethod()
                            "detachWorkspaceItem" -> {
                                detached.add(it.getArgument(0))
                                container.removeView(it.getArgument<View>(0))
                                grid.markCells(1, 2, 3, 4, false)
                                null
                            }
                            else -> org.mockito.Mockito.RETURNS_DEFAULTS.answer(it)
                        }
                    }
            )
        val launcher = mock<Launcher>()
        val drag = mock<LauncherDragController>()
        val callbacks = ModelCallbacks(launcher).apply { hasBoundStacks = true }
        var restoring: WidgetInflater? = null
        var view =
            WidgetStackView(context, (1..4).map(::item), pages, holder) { row, anchor, _ ->
                    val result = if (row.id == 3) restoring?.inflateAppWidget(row, anchor) else null
                    if (result?.type == WidgetInflater.TYPE_PENDING) {
                        val id = row.appWidgetId
                        val pending = spy(PendingAppWidgetHostView(context, holder, id, provider))
                        doReturn(false).whenever(pending).isDeferredWidget
                        doReturn(true).whenever(pending).isAttachedToWindow
                        pending
                    } else {
                        if (result != null) check(result.type == WidgetInflater.TYPE_REAL)
                        holder.createView(row.appWidgetId, provider) as LauncherAppWidgetHostView
                    }
                }
                .apply { bind() }
        val layout = mock<CellLayout>()
        val children = mock<ShortcutAndWidgetContainer>()
        val slot = CellLayoutLayoutParams(1, 2, 3, 4)
        var dragging = false

        init {
            whenever(launcher.model).thenReturn(model)
            whenever(launcher.workspace).thenReturn(workspace)
            whenever(launcher.dragController).thenReturn(drag)
            val selection = mock<WorkspaceSelectionActions>()
            whenever(launcher.workspaceSelection).thenReturn(selection)
            Workspace::class.java.getDeclaredField("mLauncher").apply {
                isAccessible = true
                set(workspace, launcher)
            }
            whenever(model.widgetStackPages).thenReturn(pages)
            LauncherModel::class.java.getDeclaredField("mBgDataModel").apply {
                isAccessible = true
                set(model, data)
            }
            doCallRealMethod().whenever(model).stackRows(any())
            doCallRealMethod().whenever(model).widgetStackMembers(any())
            doCallRealMethod().whenever(model).stackLoadPending
            doCallRealMethod().whenever(model).hasWidgetStacks
            doCallRealMethod().whenever(model).isWidgetStackAnchor(any())
            container.addView(view)
            view.layoutParams = slot
            grid.markCells(item(1), true)
            whenever(workspace.dragInfo).thenAnswer {
                if (dragging) CellInfo(view, 1, CONTAINER_DESKTOP, 1, 2, 3, 4) else null
            }
            doAnswer {
                    dragging = false
                    grid.markCells(1, 2, 3, 4, true)
                }
                .whenever(drag)
                .cancelDrag()
            whenever(workspace.mapOverItems(any())).thenAnswer {
                val child = container.getChildAt(0)
                if (!dragging && child != null)
                    it.getArgument<ItemOperator>(0).evaluate(child.tag as ItemInfo, child)
                null
            }
            whenever(workspace.getParentCellLayoutForView(any())).thenReturn(layout)
            whenever(layout.shortcutsAndWidgets).thenReturn(children)
            doAnswer {
                    assertOccupied()
                    assertThat(it.getArgument<Any>(2)).isSameInstanceAs(slot)
                    container.addView(it.getArgument<View>(0), it.getArgument<Int>(1))
                }
                .whenever(children)
                .addView(any<View>(), any<Int>(), any<android.view.ViewGroup.LayoutParams>())
            doAnswer {
                    assertOccupied()
                    container.removeView(view)
                }
                .whenever(children)
                .removeView(any())
            doAnswer {
                    container.removeView(view)
                    grid.markCells(1, 2, 3, 4, false)
                    view.release()
                }
                .whenever(workspace)
                .removeWorkspaceItem(view)
            doAnswer {
                    val log = it.getArgument<IModelWriter.ChangeLog>(0)
                    main.add {
                        callbacks.refreshWidgetStacks(
                            log.itemsModified,
                            log.itemsRemoved
                                .takeIf { rows -> rows.isNotEmpty() }
                                ?.let { rows -> ItemInfoMatcher.ofItems(rows) },
                        )
                    }
                    Unit
                }
                .whenever(notifier)
                .notifyModelChanged(any(), isNull())
            doAnswer {
                    val reason = it.getArgument<String>(0)
                    loader.add {
                        load(reason)
                        main.add {
                            val anchor =
                                (1..4)
                                    .mapNotNull { data.itemsIdMap[it] }
                                    .firstOrNull { it.container == CONTAINER_DESKTOP }
                            val group = anchor?.let { model.stackRows(it.id) }
                            if (
                                container.getChildAt(0) !is WidgetStackView &&
                                    group != null &&
                                    group.size > 1
                            ) {
                                container.removeAllViews()
                                view = stack(group)
                                container.addView(view)
                                view.layoutParams = slot
                            } else if (anchor != null) callbacks.refreshWidgetStacks(listOf(anchor))
                        }
                    }
                    CompletableFuture.completedFuture(Unit)
                }
                .whenever(model)
                .reloadIfActive(any())
        }

        val results = mutableListOf<StackEditResult>()
        val releases = mock<LauncherWidgetHolder>()
        val offers = mutableListOf<Pair<Runnable, Runnable>>()
        val binding = mock<ModelCallbacks>()
        val sheets = mock<WidgetStackRestore>()
        val edits by lazy {
            whenever(launcher.modelWriter).thenReturn(writer)
            whenever(launcher.undoDeleteController).thenReturn(undo)
            whenever(launcher.appWidgetHolder).thenReturn(releases)
            whenever(launcher.widgetStackRestore).thenReturn(sheets)
            whenever(launcher.isStarted).thenReturn(true)
            whenever(launcher.cellPosMapper).thenReturn(CellPosMapper.DEFAULT)
            doReturn(mock<StatsLogManager>(defaultAnswer = org.mockito.Mockito.RETURNS_DEEP_STUBS))
                .whenever(launcher)
                .statsLogManager
            Launcher::class.java.getDeclaredField("modelCallbacks").apply {
                isAccessible = true
                set(launcher, binding)
            }
            whenever(workspace.getViewByItemId(any())).thenAnswer {
                val child = container.getChildAt(0)
                child?.takeIf { v -> (v.tag as ItemInfo).id == it.getArgument<Int>(0) }
            }
            whenever(workspace.getScreenIdForPageIndex(0)).thenReturn(1)
            whenever(workspace.getScreenWithId(1)).thenReturn(layout)
            whenever(layout.countX).thenReturn(10)
            whenever(layout.countY).thenReturn(8)
            whenever(layout.isRegionVacant(any(), any(), any(), any())).thenAnswer {
                grid.isRegionVacant(it.getArgument(0), it.getArgument(1), 1, 1)
            }
            spy(HomePageActions(launcher, direct, Executor { main.add(it::run) }) { _, _ -> })
                .also { actions ->
                    doReturn(true).whenever(actions).canEdit()
                    actions.showMemberUndo = { dismiss, restore -> offers.add(dismiss to restore) }
                }
        }

        fun remove(id: Int) = edits.removeStackMember(view, id, results::add)

        fun take(id: Int) {
            val providers = mock<WidgetManagerHelper>()
            whenever(providers.getLauncherAppWidgetInfo(any(), any())).thenAnswer { call ->
                check(db.inTransaction())
                object : LauncherAppWidgetProviderInfo() {
                    init {
                        provider = call.getArgument(1)
                        spanX = 4
                        spanY = 3
                        resizeMode = RESIZE_HORIZONTAL
                        minSpanX = 2
                        minSpanY = 1
                        maxSpanX = 6
                        maxSpanY = 6
                    }
                }
            }
            edits.editStack(view, null, id, providers, results::add)
        }

        fun drainMain() {
            while (main.isNotEmpty()) dispatch()
        }

        fun reloaded() {
            loader.removeFirst().invoke()
            drainMain()
        }

        fun otherStack() = stack(listOf(item(5), item(6)))

        fun onlyTwo() {
            writer.deleteItemsFromDatabase(listOf(item(3), item(4)), "package")
            dispatch()
        }

        fun bindOlderSnapshot() {
            container.removeAllViews()
            view.release()
            view = stack((1..4).map(::item))
            view.layoutParams = slot
            bindSnapshot()
        }

        fun bindSnapshot() {
            container.removeView(view)
            whenever(launcher.cellPosMapper).thenReturn(CellPosMapper.DEFAULT)
            whenever(launcher.applicationContext).thenReturn(context.applicationContext)
            whenever(prefs.get(LauncherPrefs.WORKSPACE_FREE_MODE)).thenReturn(false)
            for ((key, value) in
                listOf(
                    "mWorkspace" to workspace,
                    "modelCallbacks" to callbacks,
                    "mWorkspaceSelection" to launcher.workspaceSelection,
                )) {
                Launcher::class.java.getDeclaredField(key).apply {
                    isAccessible = true
                    set(launcher, value)
                }
            }
            val old = view.tag as ItemInfo
            doAnswer { container.addView(view) }.whenever(workspace).addInScreenFromBind(view, old)
            doCallRealMethod().whenever(launcher).bindInflatedItems(any(), isNull())
            launcher.bindInflatedItems(listOf(android.util.Pair<ItemInfo, View>(old, view)), null)
        }

        fun assertOccupied() {
            for (x in 1..3) for (y in 2..5) assertThat(grid.isRegionVacant(x, y, 1, 1)).isFalse()
        }

        fun dispatch() = main.removeFirst().invoke()
    }

    private inline fun queuedHome(block: QueuedHome.() -> Unit) {
        val home = QueuedHome()
        try {
            home.block()
            assertThat(model.stackEditPending).isFalse()
            assertThat(home.loader).isEmpty()
        } finally {
            home.tearDown()
        }
    }

    @Test
    fun hiddenShownMemberReturnsAtItsIndexOnUndo() = queuedHome {
        useWidgetStores()
        view.showMember(2)
        val before = rows()
        remove(3)
        assertThat(results).containsExactly(StackEditResult.DONE)
        assertThat(view.members.map { it.id }).containsExactly(1, 2, 4).inOrder()
        assertThat(view.members[view.shownIndex].id).isEqualTo(4)
        assertThat(rows()).isEqualTo(before)
        assertThat(item(3).container).isEqualTo(1)
        verifyNoInteractions(releases)
        offers.single().second.run()
        offers.single().first.run()
        reloaded()
        assertThat(view.members.map { it.id }).containsExactly(1, 2, 3, 4).inOrder()
        assertThat(view.shownIndex).isEqualTo(2)
        assertThat(rows()).isEqualTo(before)
        assertOccupied()
        verifyNoInteractions(releases)
    }

    @Test
    fun anchorUndoAndTimeoutKeepPlacementAndReleaseOnce() = queuedHome {
        useWidgetStores()
        val before = rows()
        remove(1)
        assertOccupied()
        assertThat(view.members.first().id).isEqualTo(2)
        assertThat(rows()).isEqualTo(before)
        offers.single().second.run()
        reloaded()
        assertThat(view.tag).isSameInstanceAs(item(1))
        assertThat(view.shownIndex).isEqualTo(0)
        remove(1)
        verifyNoInteractions(releases)
        repeat(2) { offers.last().first.run() }
        assertPromoted(2)
        dispatch()
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertOccupied()
        verify(releases).deleteAppWidgetId(101)
        verifyNoMoreInteractions(releases)
    }

    @Test
    fun lastPairIsPlainBeforeCommitAndUndoRestoresStack() = queuedHome {
        onlyTwo()
        val before = rows()
        remove(1)
        assertThat(container.getChildAt(0)).isNotInstanceOf(WidgetStackView::class.java)
        assertThat(container.getChildAt(0).tag).isSameInstanceAs(item(2))
        assertThat(rows()).isEqualTo(before)
        assertOccupied()
        offers.single().second.run()
        reloaded()
        assertThat(view.members.map { it.id }).containsExactly(1, 2).inOrder()
        assertThat(rows()).isEqualTo(before)
        remove(1)
        offers.last().first.run()
        dispatch()
        val plain = container.getChildAt(0)
        assertThat(plain).isNotInstanceOf(WidgetStackView::class.java)
        assertThat(plain.tag).isSameInstanceAs(item(2))
        assertThat(item(2).screenId).isEqualTo(1)
        assertOccupied()
    }

    @Test
    fun secondRemovalWaitsForPromotionAndLateUndoCannotCancelIt() = queuedHome {
        useWidgetStores()
        remove(1)
        remove(2)
        offers.first().second.run()
        drainMain()
        assertThat(offers).hasSize(2)
        assertThat(view.members.map { it.id }).containsExactly(3, 4)
        offers.last().second.run()
        reloaded()
        assertPromoted(2)
        assertThat(view.members.map { it.id }).containsExactly(2, 3, 4).inOrder()
        verify(releases).deleteAppWidgetId(101)
        verifyNoMoreInteractions(releases)
        assertOccupied()
    }

    @Test
    fun uninstallDuringUndoOnlyRestoresTheRequestedRow() = queuedHome {
        remove(3)
        writer().deleteItemFromDatabase(item(1), "uninstalled")
        dispatch()
        assertThat(view.members.map { it.id }).containsExactly(2, 4)
        offers.single().second.run()
        reloaded()
        assertPromoted(2)
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertOccupied()
    }

    @Test
    fun hostRemovalWhileWaitingIsIndependentOfUndo() = queuedHome {
        useWidgetStores()
        remove(2)
        assertThat(writer.removeStackWidgetId(103)).isTrue()
        assertThat(writer.removeStackWidgetId(107)).isFalse()
        dispatch()
        assertThat(view.members.map { it.id }).containsExactly(1, 4)
        offers.single().second.run()
        reloaded()
        assertThat(view.members.map { it.id }).containsExactly(1, 2, 4)
        verifyNoInteractions(releases)
    }

    @Test
    fun hiddenWidgetAlreadyGoneIsNotReleasedAgain() = queuedHome {
        useWidgetStores()
        remove(1)
        assertThat(writer.removeStackWidgetId(101)).isTrue()
        dispatch()
        offers.single().first.run()
        reloaded()
        assertPromoted(2)
        assertThat(view.tag).isSameInstanceAs(item(2))
        verifyNoInteractions(releases)
    }

    @Test
    fun uninstallOfHiddenMemberDoesNotResurrectItOnUndo() = queuedHome {
        useWidgetStores()
        remove(3)
        writer().deleteItemFromDatabase(item(3), "package")
        dispatch()
        offers.single().second.run()
        reloaded()
        assertThat(view.members.map { it.id }).containsExactly(1, 2, 4).inOrder()
        assertThat(rows()).doesNotContainKey(3)
        verifyNoInteractions(releases)
    }

    @Test
    fun hiddenIdRetiredEvenAfterTheOtherMemberDisappears() = queuedHome {
        useWidgetStores()
        onlyTwo()
        remove(1)
        writer().deleteItemFromDatabase(item(2), "package")
        assertThat(undo.onWidgetIdRemoved(101)).isTrue()
        offers.single().second.run()
        reloaded()
        assertThat(rows().keys).containsExactly(5, 6, 7)
        assertThat(container.childCount).isEqualTo(0)
        verify(releases, never()).deleteAppWidgetId(any())
    }

    @Test
    fun undoAfterTakingOtherMemberOffPairRestoresShownMember() = queuedHome {
        onlyTwo()
        view.showMember(1)
        remove(2)
        assertThat(container.getChildAt(0).tag).isSameInstanceAs(item(1))
        offers.single().second.run()
        reloaded()
        assertThat(view.shownIndex).isEqualTo(1)
        assertThat(view.tag).isSameInstanceAs(item(1))
        assertOccupied()
    }

    @Test
    fun processLossKeepsAllRowsAndGridSwitchCannotDeleteAnotherStore() = queuedHome {
        val before = rows()
        remove(2)
        load()
        assertThat(rows()).isEqualTo(before)
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(2, 3, 4)
        whenever(controller.openStoreName).thenReturn("new.db")
        offers.single().first.run()
        reloaded()
        assertThat(rows()).isEqualTo(before)
        verify(controller, never()).releaseWidgetId(any(), eq(releases))
    }

    @Test
    fun taskbarUndoAndReloadThenTimeoutDeleteTheSameWidgetOnce() = queuedHome {
        useWidgetStores()
        val other = mock<ActivityContext>()
        whenever(other.modelWriter).thenAnswer { writer() }
        val bar = UndoDeleteController(other) { model.reloadIfActive("taskbar") }
        remove(2)
        bar.begin()
        bar.deleteItem(item(7), "taskbar")
        bar.abort()
        reloaded()
        offers.single().first.run()
        reloaded()
        assertThat(rows()).containsKey(7)
        assertThat(view.members.map { it.id }).containsExactly(1, 3, 4)
        verify(releases).deleteAppWidgetId(102)
        verifyNoMoreInteractions(releases)
    }

    @Test
    fun wholeStackWaitsForOneUndoAndSkipsAnAlreadyRetiredId() = queuedHome {
        useWidgetStores()
        val surface = launcherForRemoval(releases)
        undo.begin()
        assertThat(surface.removeItem(view, item(1), true, "whole")).isTrue()
        assertThat(writer.removeStackWidgetId(103)).isTrue()
        undo.commit()
        drainMain()
        assertThat(container.childCount).isEqualTo(0)
        assertThat(rows().keys).containsExactly(5, 6, 7)
        verify(releases).deleteAppWidgetId(101)
        verify(releases).deleteAppWidgetId(102)
        verify(releases).deleteAppWidgetId(104)
        verifyNoMoreInteractions(releases)
        reloaded()
    }

    private fun queuedEdit(
        pair: Boolean = false,
        block: QueuedHome.(ArrayDeque<Runnable>) -> Unit,
    ) = queuedHome {
        if (pair) onlyTwo()
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        block(queue)
        assertThat(queue).isEmpty()
        assertThat(results).containsExactly(StackEditResult.DONE)
    }

    private fun QueuedHome.useDragChecks(home: Launcher = launcher): Launcher {
        whenever(home.model).thenReturn(model)
        whenever(home.dragController).thenReturn(drag)
        Launcher::class.java.getDeclaredField("mWidgetReplaceController").apply {
            isAccessible = true
            set(home, mock<WidgetReplaceController>())
        }
        Launcher::class.java.getDeclaredField("mHomePageActions").apply {
            isAccessible = true
            set(home, HomePageActions(home))
        }
        doCallRealMethod().whenever(home).isStackEditing
        doCallRealMethod().whenever(home).isWorkspaceLocked
        return home
    }

    private fun canStart(home: Launcher) =
        com.android.launcher3.touch.ItemLongClickListener.canStartDrag(home)

    private fun QueuedHome.openControls(
        view: View
    ): Pair<PopupContainer<*>, AppWidgetResizeFrameBase> {
        val types =
            org.mockito.stubbing.Answer {
                if (it.method.name == "isOfType") it.callRealMethod()
                else org.mockito.Mockito.RETURNS_DEFAULTS.answer(it)
            }
        val popup = mock<PopupContainer<*>>(defaultAnswer = types)
        val frame = mock<AppWidgetResizeFrameBase>(defaultAnswer = types)
        val layer = mock<com.android.launcher3.dragndrop.DragLayer>()
        whenever(launcher.dragLayer).thenReturn(layer)
        whenever(layer.childCount).thenReturn(2)
        whenever(layer.getChildAt(0)).thenReturn(frame)
        whenever(layer.getChildAt(1)).thenReturn(popup)
        whenever(frame.isOpen).thenReturn(true)
        whenever(popup.isOpen).thenReturn(true)
        whenever(popup.originalView).thenReturn(view)
        whenever(frame.getViewForAccessibility()).thenReturn(view)
        return popup to frame
    }

    private class AccessibleHome(home: Launcher) : LauncherAccessibilityDelegate(home) {
        override fun findSpaceOnWorkspace(info: ItemInfo, coordinates: IntArray) = 1

        fun move(view: View) = beginAccessibleDrag(view, view.tag as ItemInfo, false)
    }

    @Test
    fun cancelledAccessibleDropReleasesPageAndReportsFailureOnce() = queuedHome {
        useLayoutPrefs()
        val states = mock<StateManager<LauncherState, Launcher>>()
        whenever(launcher.stateManager).thenReturn(states)
        doReturn(mock<com.android.launcher3.dragndrop.DragLayer>()).whenever(launcher).dragLayer
        whenever(workspace.childCount).thenReturn(1)
        whenever(workspace.getChildAt(0)).thenReturn(layout)
        doCallRealMethod().whenever(layout).setDropPending(any())
        doCallRealMethod().whenever(layout).isDropPending
        val home = edits
        val finished = mutableListOf<Boolean>()
        val delegate = AccessibleHome(launcher)
        val before = rows()
        assertThat(delegate.addToWorkspace(WorkspaceItemInfo(), true, finished::add)).isTrue()
        assertThat(layout.isDropPending).isTrue()
        take(2)
        assertThat(results).containsExactly(StackEditResult.REFUSED)
        val end = argumentCaptor<Animator.AnimatorListener>()
        verify(states).goToState(eq(LauncherState.NORMAL), eq(true), end.capture())
        val animation = mock<Animator>()
        end.firstValue.onAnimationCancel(animation)
        end.firstValue.onAnimationEnd(animation)
        assertThat(finished).containsExactly(false)
        assertThat(layout.isDropPending).isFalse()
        home.reorderStack(view, listOf(1, 3, 2, 4), results::add)
        drainMain()
        assertThat(results).containsExactly(StackEditResult.REFUSED, StackEditResult.DONE).inOrder()
        assertThat(rows().keys).isEqualTo(before.keys)
        assertReload(rows())
    }

    @Test
    fun resizeFrameBlocksStackEdit() = queuedHome {
        openControls(view)
        take(2)
        assertThat(results).containsExactly(StackEditResult.REFUSED)
        assertThat(main).isEmpty()
    }

    @Test
    fun pendingReorderRefusesSecondEditAndAddition() = queuedHome {
        realEditChecks()
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        edits.reorderStack(view, listOf(1, 3, 2, 4), results::add)
        assertThat(edits.canEdit()).isFalse()
        take(2)
        assertThat(edits.stackAdd.canAdd(item(1))).isEqualTo(StackAddResult.Busy)
        assertThat(results).containsExactly(StackEditResult.REFUSED)
        queue.removeFirst().run()
        assertThat(edits.canEdit()).isFalse()
        drainMain()
        assertThat(edits.canEdit()).isTrue()
        assertThat(queue).isEmpty()
        assertThat(results).containsExactly(StackEditResult.REFUSED, StackEditResult.DONE).inOrder()
        assertReload(rows())
    }

    @Test
    fun promotedSurvivorJoinsSwipingStackAndReleasesPageHostBeforeBinding() =
        queuedEdit(pair = true) { queue ->
            remove(1)
            offers.single().first.run()
            queue.removeFirst().run()
            drainMain()
            val holder = hosts
            val plain = container.getChildAt(0) as LauncherAppWidgetHostView
            assertThat(plain.tag).isSameInstanceAs(item(2))
            assertThat(holder.views[102]).isSameInstanceAs(plain)
            val target = otherStack()
            container.addView(target, 0)
            whenever(workspace.getViewByItemId(any())).thenAnswer {
                when (it.getArgument<Int>(0)) {
                    5 -> target
                    2 -> plain.takeIf { it.parent != null }
                    else -> null
                }
            }
            doAnswer {
                    val op = it.getArgument<ItemOperator>(0)
                    for (i in 0 until container.childCount) {
                        val child = container.getChildAt(i)
                        op.evaluate(child.tag as ItemInfo, child)
                    }
                    null
                }
                .whenever(workspace)
                .mapOverItems(any())
            realEditChecks()
            whenever(launcher.appWidgetHolder).thenReturn(holder)
            doReturn(mock<WidgetReplaceController>()).whenever(launcher).widgetReplaceController
            val manager = mock<WidgetManagerHelper>()
            whenever(manager.getLauncherAppWidgetInfo(any(), any())).thenAnswer { call ->
                object : LauncherAppWidgetProviderInfo() {
                    init {
                        provider = call.getArgument(1)
                        providerInfo =
                            ActivityInfo().apply {
                                applicationInfo =
                                    ApplicationInfo().apply { uid = android.os.Process.myUid() }
                            }
                        spanX = 3
                        spanY = 4
                    }
                }
            }
            val host = mock<WidgetReplaceController.Host>()
            whenever(host.store).thenReturn("home.db")
            val add =
                WidgetStackAddController(
                    launcher,
                    direct,
                    Executor { main.add(it::run) },
                    { LauncherPrefs.get(launcher) },
                    edits::canEdit,
                    host,
                    { manager },
                )
            target.layout(0, 0, 300, 200)
            target.swipe.workspace = workspace
            whenever(workspace.canSwipeStacks()).thenReturn(true)
            whenever(workspace.getScrollDirection(any())).thenReturn(1)
            whenever(workspace.getSnapDuration(any(), any(), any())).thenReturn(300)
            assertThat(target.swipe.onGenericMotionEvent(mock())).isTrue()
            assertThat(target.swipe.isMoving).isTrue()
            val registrations = mutableListOf<Int>()
            holder.setOnViewCreationCallback {
                assertThat(holder.views[it.appWidgetId]).isNull()
                registrations.add(it.appWidgetId)
            }
            assertThat(canStart(launcher)).isTrue()
            add.addFromPage(item(5), item(2))
            verifyNoInteractions(sheets)
            assertThat(canStart(launcher)).isFalse()
            assertThat(AccessibleHome(launcher).move(target)).isFalse()
            val second = mutableListOf<StackEditResult>()
            edits.reorderStack(target, listOf(6, 5), second::add)
            assertThat(second).containsExactly(StackEditResult.REFUSED)
            val (popup, frame) = openControls(plain)
            queue.removeFirst().run()
            assertThat(canStart(launcher)).isFalse()
            dispatch()
            assertThat(canStart(launcher)).isFalse()
            drainMain()
            verify(sheets).onAdditionEnded(any(), eq(StackAddResult.Done))
            verify(host).removeEmptyPages()
            assertThat(canStart(launcher)).isTrue()
            callbacks.refreshWidgetStacks(listOf(item(2), item(5)))
            verify(frame).close(false)
            verify(popup).close(false)
            assertThat(detached).containsExactly(plain)
            assertThat(plain.parent).isNull()
            assertThat(container.childCount).isEqualTo(1)
            assertThat(target.swipe.isMoving).isFalse()
            assertThat(target.shownHost?.tag).isSameInstanceAs(item(2))
            assertThat(holder.views[102]).isSameInstanceAs(target.shownHost)
            assertThat(registrations).containsExactly(102)
            assertReload(rows())
            assertThat(model.stackRows(5)).containsExactly(item(5), item(6), item(2)).inOrder()
        }

    @Test
    fun takeOutBlocksDragUntilUiCallbackAndSkipsNewMemoryCells() = queuedEdit { queue ->
        useDragChecks()
        assertThat(canStart(launcher)).isTrue()
        take(1)
        assertThat(canStart(launcher)).isFalse()
        // A writer can already have a destination that neither the view nor the store has.
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 1, 4, 0)
        queue.removeFirst().run()
        val edited = rows()
        assertThat(item(1).cellY).isAtLeast(4)
        assertThat(canStart(launcher)).isFalse()
        dispatch()
        assertThat(canStart(launcher)).isFalse()
        dispatch()
        assertThat(canStart(launcher)).isTrue()
        queue.removeFirst().run()
        drainMain()
        assertReload(edited, 7 to Cells(1, 4, 0, 3, 4))
    }

    @Test
    fun reorderLocksReplacementUntilCallbackEvenAcrossLoad() = queuedHome {
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        val replacement = useDragChecks(mock())
        edits.reorderStack(view, listOf(2, 1, 3, 4), results::add)
        assertThat(canStart(replacement)).isFalse()
        queue.removeFirst().run()
        whenever(launcher.isDestroyed).thenReturn(true)
        val edited = rows()
        load()
        assertThat(canStart(replacement)).isFalse()
        drainMain()
        assertThat(results).isEmpty()
        assertThat(canStart(replacement)).isTrue()
        assertReload(edited)
    }

    @Test
    fun reorderHoldsLockInsideCompletionAndReleasesOnReturn() = queuedEdit { queue ->
        useDragChecks()
        edits.reorderStack(view, listOf(3, 2, 1, 4)) {
            assertThat(canStart(launcher)).isFalse()
            results.add(it)
        }
        queue.removeFirst().run()
        drainMain()
        assertThat(canStart(launcher)).isTrue()
        assertThat(view.tag).isSameInstanceAs(item(3))
        assertReload(rows())
    }

    @Test
    fun takeOutDuringRebindBindsDetachedRowOnceAfterSnapshot() = queuedEdit { queue ->
        take(2)
        val rebinding = spy(callbacks)
        doNothing().whenever(rebinding).bindItems(any(), any())
        Launcher::class.java.getDeclaredField("modelCallbacks").apply {
            isAccessible = true
            set(launcher, rebinding)
        }
        whenever(launcher.isWorkspaceLoading).thenReturn(true)
        queue.removeFirst().run()
        drainMain()
        verify(rebinding, never()).bindItems(any(), any())
        whenever(launcher.isWorkspaceLoading).thenReturn(false)
        rebinding.bindPendingTakeOut()
        rebinding.bindPendingTakeOut()
        verify(rebinding).bindItems(listOf(item(2)), false)
        assertThat(item(2).container).isEqualTo(CONTAINER_DESKTOP)
        assertReload(rows())
    }

    private fun runResize(queue: ArrayDeque<Runnable>) {
        org.mockito.Mockito.mockConstruction(WidgetManagerHelper::class.java) { helper, _ ->
                configureProviders(helper, -1)
            }
            .use { queue.removeFirst().run() }
    }

    @Test
    fun takeOutRefusedDuringDragPendingDropAndQueuedResize() = queuedHome {
        val before = rows()
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        dragging = true
        take(2)
        dragging = false
        whenever(workspace.childCount).thenReturn(1)
        whenever(workspace.getChildAt(0)).thenReturn(layout)
        whenever(layout.isDropPending).thenReturn(true)
        take(2)
        whenever(layout.isDropPending).thenReturn(false)
        val next = Cells(1, 1, 2, 4, 3)
        view.beginResize(model, StackSize(3, 4, emptyList())).commit(writer, next, emptyMap())
        take(2)
        assertThat(results).hasSize(3)
        assertThat(results.toSet()).containsExactly(StackEditResult.REFUSED)
        runResize(queue)
        drainMain()
        assertThat(queue).isEmpty()
        assertReload(before, 1 to next)
    }

    @Test
    fun ordinaryDropWithGuardDoesNotWaitForModelLock() {
        writer.resizeGuard().capture(listOf(item(1)))
        val plain = item(7)
        val tasks = ArrayDeque<Runnable>()
        delayed = tasks
        val drop =
            java.util.concurrent.FutureTask {
                writer.moveItemInDatabase(plain, CONTAINER_DESKTOP, 3, 2, 2)
            }
        val thread = Thread(drop)
        try {
            synchronized(data) {
                thread.start()
                drop.get(3, java.util.concurrent.TimeUnit.SECONDS)
            }
        } finally {
            thread.join()
        }
        tasks.single().run()
        assertThat(desktop()[7]).isEqualTo(Cells(3, 2, 2, 3, 4))
    }

    @Test
    fun rejectedMoveCannotVacateCellsForFollowingDrops() = queuedHome {
        failMove(7, 1)
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        val before = rows()
        val token = undo.begin()
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 1, 1, 2)
        undo.commit(token)
        writer.moveItemInDatabase(item(5), CONTAINER_DESKTOP, 7, 7, 2)
        writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 5, 5, 2)
        repeat(3) {
            queue.removeFirst().run()
            assertThat(rows()).isEqualTo(before)
        }
        assertThat(loader).isNotEmpty()
        while (loader.isNotEmpty()) loader.removeFirst().invoke()
        assertReload(before)
    }

    @Test
    fun laterValidMoveRebindsIfRepairRanBeforeItsWrite() {
        failMove(7, 1)
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        writer.suspendWrites()
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 1, 1, 2)
        writer.resumeWrites()
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 4, 3, 2)
        queue.removeFirst().run()
        assertThat(item(7).screenId).isEqualTo(7)
        queue.removeFirst().run()
        assertThat(desktop()[7]?.page).isEqualTo(4)
        assertThat(modelDesktop()).isEqualTo(desktop())
    }

    @Test
    fun reorderSwapsCellsTogetherAndKeepsLaterDrops() {
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        val first = Cells(7, 7, 2, 3, 4)
        val second = Cells(1, 1, 2, 3, 4)
        writer.commitReorder(mapOf(item(1) to first, item(7) to second))
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 3, 4, 2)
        queue.removeFirst().run()
        assertThat(desktop()[1]).isEqualTo(first)
        assertThat(desktop()[7]).isEqualTo(second)
        assertThat(item(7).screenId).isEqualTo(3)
        queue.removeFirst().run()
        assertThat(desktop()).isEqualTo(modelDesktop())
        assertThat(reloads).isEmpty()
    }

    @Test
    fun mappedSelectionKeepsEachPanelUntilTheNextWrite() {
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        val selection = listOf(item(1), item(7))
        item(1).screenId = 2
        item(7).screenId = 3
        writer.scheduleTransaction(
            block =
                ModelWriter.withPlacements(selection) {
                    it.moveItemsInDatabase(selection, CONTAINER_DESKTOP, 2)
                }
        )
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 4, 1, 2)
        queue.removeFirst().run()
        assertThat(desktop()[1]?.page).isEqualTo(2)
        assertThat(desktop()[7]?.page).isEqualTo(3)
        queue.removeFirst().run()
        assertThat(desktop()).isEqualTo(modelDesktop())
        assertThat(reloads).isEmpty()
    }

    @Test
    fun batchAndQueuedUpdateKeepTheirSubmittedTransforms() {
        whenever(controller.openStoreName).thenReturn("home_free.db")
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        val row = item(7)
        row.freeX = 50
        row.freeRotation = 17f
        writer.moveItemsInDatabase(listOf(item(5), row), CONTAINER_DESKTOP, 8)
        row.freeX = 75
        row.freeRotation = 30f
        row.spanX = 2
        writer.updateItemInDatabase(row)
        writer.modifyItemInDatabase(row, CONTAINER_DESKTOP, 9, 3, 3, 4, 3)
        queue.removeFirst().run()
        rows().getValue(7).apply {
            assertThat(getAsInteger(SCREEN)).isEqualTo(8)
            assertThat(getAsInteger(FREEX)).isEqualTo(50)
            assertThat(getAsFloat(FREE_ROTATION)).isEqualTo(17f)
            assertThat(getAsInteger(SPANX)).isEqualTo(3)
        }
        queue.removeFirst().run()
        rows().getValue(7).apply {
            assertThat(getAsInteger(SCREEN)).isEqualTo(8)
            assertThat(getAsInteger(FREEX)).isEqualTo(75)
            assertThat(getAsFloat(FREE_ROTATION)).isEqualTo(30f)
            assertThat(getAsInteger(SPANX)).isEqualTo(2)
        }
        queue.removeFirst().run()
        assertThat(desktop()).isEqualTo(modelDesktop())
    }

    private fun insertRow(
        id: Int,
        parent: Int,
        type: Int,
        page: Int,
        x: Int,
        y: Int,
        span: Int = 1,
    ) {
        db.execSQL(
            """INSERT INTO $TABLE_NAME
            ($_ID,$CONTAINER,$ITEM_TYPE,$SCREEN,$CELLX,$CELLY,$SPANX,$SPANY,$RANK,$OPTIONS,
             $APPWIDGET_ID,$RESTORED,$APPWIDGET_SOURCE,$APPWIDGET_PROVIDER) VALUES
            ($id,$parent,$type,$page,$x,$y,$span,$span,0,0,-1,0,0,'pkg/W$id')"""
        )
    }

    private fun homeWithFolder(): Triple<FolderInfo, WorkspaceItemInfo, WorkspaceItemInfo> {
        db.delete(TABLE_NAME, null, null)
        insertRow(20, CONTAINER_DESKTOP, ITEM_TYPE_FOLDER, 4, 3, 3)
        insertRow(21, 20, ITEM_TYPE_APPLICATION, 0, 0, 0)
        insertRow(22, 20, ITEM_TYPE_APPLICATION, 0, 1, 0)
        val items = loadApps()
        return Triple(
            items[20] as FolderInfo,
            items[21] as WorkspaceItemInfo,
            items[22] as WorkspaceItemInfo,
        )
    }

    private fun loadApps(): SparseArray<ItemInfo> {
        val items = SparseArray<ItemInfo>()
        requests.onLoadStarted("apps")
        for ((id, values) in rows()) {
            val row =
                if (values.getAsInteger(ITEM_TYPE) == ITEM_TYPE_FOLDER) FolderInfo()
                else
                    WorkspaceItemInfo().apply {
                        itemType = ITEM_TYPE_APPLICATION
                        intent = Intent("test").setPackage("pkg$id")
                        bitmap = com.android.launcher3.icons.BitmapInfo.LOW_RES_INFO
                    }
            row.id = id
            row.readFromValues(values)
            items.put(id, row)
        }
        for (i in 0 until items.size()) {
            val child = items.valueAt(i)
            if (child.container >= 0)
                (items[child.container] as FolderInfo).getContents().add(child)
        }
        data.dataLoadComplete(items, "apps")
        requests.onLoadCompleted("apps")
        return items
    }

    private fun deferReload() {
        doAnswer {
                reloads.add(it.getArgument(0))
                CompletableFuture.completedFuture(Unit)
            }
            .whenever(model)
            .reloadIfActive(any())
    }

    private fun allowInserts() {
        whenever(controller.insert(any())).thenAnswer {
            db.insertOrThrow(TABLE_NAME, null, it.getArgument(0)).toInt()
        }
    }

    private fun dissolve(parent: FolderInfo, last: ItemInfo) {
        parent.getContents().clear()
        writer.addOrMoveItemInDatabase(
            last,
            parent.container,
            parent.screenId,
            parent.cellX,
            parent.cellY,
        )
        writer.deleteCollectionAndContentsFromDatabase(parent)
    }

    // Run the real source callback. Drive the two animation completions separately.
    private fun dropChild(folder: FolderInfo, gone: ItemInfo, target: View) {
        folder.getContents().remove(gone)
        val activity = mock<ActivityContext>(defaultAnswer = org.mockito.Mockito.RETURNS_DEEP_STUBS)
        whenever(activity.modelWriter).thenReturn(writer)
        whenever(activity.deviceProfile.folderProfile.numColumns).thenReturn(3)
        whenever(activity.deviceProfile.folderProfile.numRows).thenReturn(3)
        val source = mock<Folder>()
        source.mInfo = folder
        whenever(source.context).thenReturn(app)
        whenever(app.appComponent.folderNameSuggestionLoader).thenReturn(mock())
        fun field(name: String, value: Any) {
            Folder::class.java.getDeclaredField(name).apply {
                isAccessible = true
                set(source, value)
            }
        }
        field("mOnExitAlarm", mock<com.android.launcher3.Alarm>())
        field("mContent", mock<FolderPagedView>())
        field("mActivityContext", activity)
        whenever(source.itemCount).thenReturn(folder.getContents().size)
        doCallRealMethod().whenever(source).onDropCompleted(any(), any(), any())
        val drag = mock<DropTarget.DragObject>().apply { dragInfo = gone }
        source.onDropCompleted(target, drag, true)
    }

    @Test
    fun removeDropBeforeDeleteAnimationEnds() {
        val (folder, gone, last) = homeWithFolder()
        deferReload()
        val token = undo.begin()
        dropChild(folder, gone, mock<DeleteDropTarget>())
        folder.getContents().clear()
        writer.replaceFolder(folder, last)
        writer.deleteItemFromDatabase(gone, "remove")
        undo.commit(token)
        assertThat(rows().keys).containsExactly(last.id)
        assertThat(desktop()[last.id]).isEqualTo(Cells(4, 3, 3, 1, 1))
        assertThat(reloads).isEmpty()
    }

    private fun folderAndNeighbor(): SparseArray<ItemInfo> {
        homeWithFolder()
        insertRow(23, CONTAINER_DESKTOP, ITEM_TYPE_APPLICATION, 4, 1, 1)
        deferReload()
        return loadApps()
    }

    @Test
    fun refusedDissolutionKeepsCellUntilReload() {
        val items = folderAndNeighbor()
        val folder = items[20] as FolderInfo
        val token = undo.begin()
        // An unexpected child remains until after the attempted dissolution.
        folder.getContents().clear()
        writer.replaceFolder(folder, items[22])
        writer.deleteItemFromDatabase(items[21], "remove")
        writer.commitReorder(
            mapOf(items[22] to Cells(4, 4, 3, 1, 1), items[23] to Cells(4, 3, 3, 1, 1))
        )
        undo.commit(token)
        assertThat(desktop()).containsExactly(20, Cells(4, 3, 3, 1, 1), 23, Cells(4, 1, 1, 1, 1))
        assertThat(rows().getValue(22).getAsInteger(CONTAINER)).isEqualTo(20)
        assertThat(reloads).isNotEmpty()
    }

    @Test
    fun hiddenChildDoesNotRepeatDissolutionOnBind() {
        homeWithFolder()
        deferReload()
        repeat(3) {
            val items = loadApps()
            val folder = items[20] as FolderInfo
            folder.getContents().remove(items[21])
            if (!writer.canReplaceFolder(folder)) return@repeat
            folder.getContents().clear()
            writer.replaceFolder(folder, items[22])
        }
        assertThat(reloads).hasSize(1)
        assertThat(rows().keys).containsExactly(20, 21, 22)
        val items = loadApps()
        val folder = items[20] as FolderInfo
        folder.getContents().remove(items[22])
        assertThat(writer.canReplaceFolder(folder)).isTrue()
    }

    @Test
    fun emptiedFolderDoesNotForgetTheRefusal() {
        homeWithFolder()
        deferReload()
        val items = loadApps()
        val folder = items[20] as FolderInfo
        folder.getContents().clear()
        writer.replaceFolder(folder, items[22])
        // The old view can still ask before the folder is bound again.
        writer.canReplaceFolder(folder)
        val rebound = loadApps()[20] as FolderInfo
        rebound.getContents().removeAll { it.id == 21 }
        assertThat(writer.canReplaceFolder(rebound)).isFalse()
    }

    @Test
    fun removalStoredAfterReloadBindsHomeAgain() {
        val (folder, gone, last) = homeWithFolder()
        deferReload()
        val token = undo.begin()
        dropChild(folder, gone, mock<DeleteDropTarget>())
        folder.getContents().clear()
        writer.replaceFolder(folder, last)
        // This reads the folder that the waiting batch deletes.
        loadApps()
        undo.commit(token)
        assertThat(rows().keys).containsExactly(last.id)
        assertThat(reloads).containsExactly("Write after reload")
    }

    @Test
    fun folderRemovedAfterReloadBindsHomeAgain() {
        val (folder) = homeWithFolder()
        deferReload()
        val token = undo.begin()
        undo.deleteCollection(folder)
        loadApps()
        undo.commit(token)
        assertThat(rows()).isEmpty()
        assertThat(reloads).containsExactly("Write after reload")
    }

    @Test
    fun folderRemovedWithoutReloadKeepsHome() {
        val (folder) = homeWithFolder()
        deferReload()
        val token = undo.begin()
        undo.deleteCollection(folder)
        undo.commit(token)
        assertThat(rows()).isEmpty()
        assertThat(reloads).isEmpty()
    }

    @Test
    fun refusedCollectionDeleteKeepsCell() {
        val items = folderAndNeighbor()
        val folder = items[20] as FolderInfo
        val before = rows()
        failMove(21, 5)
        writer.moveItemInDatabase(items[21], CONTAINER_DESKTOP, 5, 0, 0)
        folder.getContents().remove(items[21])
        writer.deleteCollectionAndContentsFromDatabase(folder)
        writer.moveItemInDatabase(items[23], CONTAINER_DESKTOP, 4, 3, 3)
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).contains("Rejected widget placement")
    }

    @Test
    fun reloadDuringUndoCannotDoubleBookCell() {
        twoWidgets()
        insertRow(33, CONTAINER_DESKTOP, ITEM_TYPE_APPWIDGET, 9, 1, 1)
        load()
        val token = undo.begin()
        writer.moveItemInDatabase(item(31), CONTAINER_DESKTOP, 9, 4, 4)
        load()
        writer.moveItemInDatabase(item(33), CONTAINER_DESKTOP, 9, 4, 4)
        undo.commit(token)
        assertThat(desktop().values.count { it == Cells(9, 4, 4, 1, 1) }).isEqualTo(1)
        assertThat(reloads).contains("Rejected widget placement")
    }

    @Test
    fun lastAppSurvivesRemovalDuringUndo() {
        val (parent, gone, last) = homeWithFolder()
        val token = undo.begin()
        dropChild(parent, gone, mock<DeleteDropTarget>())
        writer.deleteItemFromDatabase(gone, "remove")
        parent.getContents().clear()
        writer.replaceFolder(parent, last)
        undo.commit(token)
        assertThat(rows().keys).containsExactly(last.id)
        assertThat(desktop()[last.id]).isEqualTo(Cells(4, 3, 3, 1, 1))
        assertThat(reloads).isEmpty()
    }

    @Test
    fun undoDropAtEitherAnimationKeepsAllRows() {
        deferReload()
        for (folderFirst in listOf(false, true)) {
            for (at in 0..2) {
                val (folder, gone, last) = homeWithFolder()
                val before = rows()
                val token = undo.begin()
                dropChild(folder, gone, mock<DeleteDropTarget>())
                val dissolve = {
                    folder.getContents().clear()
                    writer.replaceFolder(folder, last)
                }
                val delete = { writer.deleteItemFromDatabase(gone, "remove") }
                val callbacks =
                    if (folderFirst) listOf(dissolve, delete) else listOf(delete, dissolve)
                callbacks.take(at).forEach { it() }
                undo.abort(token)
                undo.commit(token)
                assertThat(rows()).isEqualTo(before)
            }
        }
    }

    @Test
    fun lateDropCallbackCannotReopenUndoneFolderRemoval() {
        val (folder, gone, _) = homeWithFolder()
        deferReload()
        val before = rows()
        val launcher = mock<Launcher>()
        val handler = DropTargetHandler(launcher, undo, mock(), direct)
        handler.prepareToUndoDelete(gone)
        dropChild(folder, gone, mock<DeleteDropTarget>())
        undo.abort()
        handler.onDeleteComplete(gone, null, submitted = true)
        assertThat(undo.hasPending()).isFalse()
        assertThat(rows()).isEqualTo(before)
        verifyNoInteractions(launcher)
    }

    @Test
    fun thirdIconKeepsFolderAndWaitsForNormalDelete() {
        homeWithFolder()
        insertRow(23, 20, ITEM_TYPE_APPLICATION, 0, 2, 0)
        val items = loadApps()
        val folder = items[20] as FolderInfo
        dropChild(folder, items[21], mock<DeleteDropTarget>())
        assertThat(rows().keys).containsExactly(20, 21, 22, 23)
        writer.deleteItemFromDatabase(items[21], "remove")
        assertThat(rows().keys).containsExactly(20, 22, 23)
        assertThat(reloads).isEmpty()
    }

    @Test
    fun shortcutRemovalPreservesAppAddedDuringAnimation() {
        val (folder, gone, last) = homeWithFolder()
        deferReload()
        gone.itemType = ITEM_TYPE_DEEP_SHORTCUT
        val token = undo.begin()
        dropChild(folder, gone, mock<DeleteDropTarget>())
        insertRow(23, 20, ITEM_TYPE_APPLICATION, 0, 2, 0)
        folder.getContents().clear()
        writer.replaceFolder(folder, last)
        writer.deleteItemFromDatabase(gone, "remove")
        undo.commit(token)
        assertThat(rows().keys).containsExactly(20, 22, 23)
        assertThat(reloads).contains("Rejected widget placement")
    }

    @Test
    fun noVisibleChildrenCannotDeleteStoredChildren() {
        val (folder, _, _) = homeWithFolder()
        val before = rows()
        deferReload()
        folder.getContents().clear()
        writer.replaceFolder(folder, null)
        assertThat(rows()).isEqualTo(before)
        val rebound = loadApps()[20] as FolderInfo
        rebound.getContents().clear()
        assertThat(writer.canReplaceFolder(rebound)).isFalse()
    }

    @Test
    fun lateMoveCannotOverwriteNewerWriterAfterReload() {
        twoWidgets()
        val token = undo.begin()
        writer.moveItemInDatabase(item(31), CONTAINER_DESKTOP, 9, 4, 4)
        load()
        writer().moveItemInDatabase(item(32), CONTAINER_DESKTOP, 9, 4, 4)
        undo.commit(token)
        assertThat(desktop()[31]).isEqualTo(Cells(9, 6, 3, 1, 1))
        assertThat(desktop()[32]).isEqualTo(Cells(9, 4, 4, 1, 1))
        assertThat(reloads).contains("Rejected widget placement")
    }

    @Test
    fun confirmedUninstallMayPrecedePackageTask() {
        val (folder, gone, last) = homeWithFolder()
        deferReload()
        dropChild(folder, gone, mock<SecondaryDropTarget>())
        folder.getContents().clear()
        writer.replaceFolder(folder, last)
        writer.deleteItemFromDatabase(gone, "package removed")
        assertThat(rows().keys).containsExactly(last.id)
        assertThat(reloads).isEmpty()
    }

    @Test
    fun removingPairFromFolderDeletesItsMembersOnly() {
        val (folder, gone, last) = homeWithFolder()
        db.execSQL("UPDATE $TABLE_NAME SET $ITEM_TYPE=$ITEM_TYPE_APP_GROUP WHERE $_ID=21")
        val children =
            (24..25).map { id ->
                insertRow(id, 21, ITEM_TYPE_APPLICATION, 0, id - 24, 0)
                WorkspaceItemInfo().also {
                    it.id = id
                    it.container = 21
                }
            }
        val pair =
            AppPairInfo(children).apply {
                id = gone.id
                container = folder.id
            }
        folder.getContents().remove(gone)
        folder.add(pair)
        deferReload()
        val token = undo.begin()
        dropChild(folder, pair, mock<DeleteDropTarget>())
        folder.getContents().clear()
        writer.replaceFolder(folder, last)
        writer.deleteCollectionAndContentsFromDatabase(pair)
        undo.commit(token)
        assertThat(rows().keys).containsExactly(last.id)
        assertThat(reloads).isEmpty()
    }

    @Test
    fun failedBeginOfDissolutionProtectsFolderToo() {
        val items = folderAndNeighbor()
        doThrow(SQLiteException("locked"))
            .doAnswer { table.newTransaction() }
            .whenever(controller)
            .newTransaction()
        writer.replaceFolder(items[20] as FolderInfo, items[22])
        writer.moveItemInDatabase(items[23], CONTAINER_DESKTOP, 4, 3, 3)
        assertThat(desktop()[23]?.x).isEqualTo(1)
        assertThat(reloads).contains("Rejected widget placement")
    }

    @Test
    fun failedBeginOfUndoRemovalProtectsFolder() {
        val items = folderAndNeighbor()
        val token = undo.begin()
        undo.deleteCollection(items[20] as FolderInfo)
        writer.moveItemInDatabase(items[23], CONTAINER_DESKTOP, 4, 3, 3)
        doThrow(SQLiteException("locked"))
            .doAnswer { table.newTransaction() }
            .whenever(controller)
            .newTransaction()
        undo.commit(token)
        assertThat(desktop()[23]?.x).isEqualTo(1)
        assertThat(reloads).contains("Rejected widget placement")
    }

    @Test
    fun dockDropAndDisplacementRollBackTogether() {
        homeWithFolder()
        insertRow(23, CONTAINER_HOTSEAT, ITEM_TYPE_APPLICATION, 1, 1, 0)
        val items = loadApps()
        val before = rows()
        deferReload()
        failMove(20, 1)
        writer.commitReorder(
            mapOf(items[23] to Cells(-1, 2, 0, 1, 1), items[20] to Cells(-1, 1, 0, 1, 1)),
            CONTAINER_HOTSEAT,
        )
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).isNotEmpty()
        db.execSQL("DROP TRIGGER fail_move")
        writer.commitReorder(
            mapOf(items[23] to Cells(-1, 2, 0, 1, 1), items[20] to Cells(-1, 1, 0, 1, 1)),
            CONTAINER_HOTSEAT,
        )
        assertThat(rows().getValue(23).getAsInteger(SCREEN)).isEqualTo(2)
        assertThat(rows().getValue(20).getAsInteger(SCREEN)).isEqualTo(1)
        assertThat(rows().getValue(20).getAsInteger(CONTAINER)).isEqualTo(CONTAINER_HOTSEAT)
    }

    @Test
    fun lastAppSurvivesAfterUnrelatedFailure() {
        val (parent, moved, last) = homeWithFolder()
        deferReload()
        writer.scheduleTransaction<Unit> { error("unrelated failure") }
        writer.addOrMoveItemInDatabase(moved, CONTAINER_DESKTOP, 5, 1, 1)
        dissolve(parent, last)
        assertThat(desktop())
            .containsExactly(moved.id, Cells(5, 1, 1, 1, 1), last.id, Cells(4, 3, 3, 1, 1))
        assertThat(reloads).isEmpty()
    }

    @Test
    fun folderCreatedOnIconDuringUndoKeepsCell() {
        db.delete(TABLE_NAME, null, null)
        insertRow(30, CONTAINER_DESKTOP, ITEM_TYPE_APPLICATION, 4, 5, 5)
        insertRow(31, CONTAINER_DESKTOP, ITEM_TYPE_APPLICATION, 4, 6, 5)
        val apps = loadApps()
        allowInserts()
        val token = undo.begin()
        val made = FolderInfo().apply { id = 40 }
        writer.addItemToDatabase(made, CONTAINER_DESKTOP, 4, 5, 5)
        for (id in 30..31) writer.addOrMoveItemInDatabase(apps[id], made.id, 0, id - 30, 0)
        undo.commit(token)
        assertThat(desktop()).containsExactly(40, Cells(4, 5, 5, 1, 1))
        for (id in 30..31) assertThat(rows().getValue(id).getAsInteger(CONTAINER)).isEqualTo(40)
        assertThat(reloads).isEmpty()
    }

    private fun twoWidgets() {
        db.delete(TABLE_NAME, null, null)
        insertRow(31, CONTAINER_DESKTOP, ITEM_TYPE_APPWIDGET, 9, 6, 3)
        insertRow(32, CONTAINER_DESKTOP, ITEM_TYPE_APPWIDGET, 9, 7, 3)
        load()
    }

    @Test
    fun displacedDropBesideShrunkenRow() {
        twoWidgets()
        insertRow(30, CONTAINER_DESKTOP, ITEM_TYPE_APPWIDGET, 9, 2, 3, 2)
        load()
        repeat(3) {
            item(30).apply {
                spanX = 1
                spanY = 1
            }
            val moves =
                mapOf<ItemInfo, Cells>(
                    item(31) to Cells(9, 3, 3, 1, 1),
                    item(32) to Cells(9, 6, 3, 1, 1),
                )
            writer.commitReorder(moves)
        }
        assertThat(desktop()[31]).isEqualTo(Cells(9, 3, 3, 1, 1))
        assertThat(desktop()[32]).isEqualTo(Cells(9, 6, 3, 1, 1))
        assertThat(reloads).isEmpty()
    }

    @Test
    fun dropDuringOrdinaryLoadDoesNotReloadAgain() {
        twoWidgets()
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        requests.onLoadStarted("cold start")
        writer.moveItemInDatabase(item(31), CONTAINER_DESKTOP, 9, 1, 1)
        requests.onLoadCompleted("cold start")
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertThat(desktop()[31]).isEqualTo(Cells(9, 1, 1, 1, 1))
        assertThat(reloads).isEmpty()
    }

    @Test
    fun sequentialMovesBackDuringUndoKeepBothDestinations() {
        twoWidgets()
        val token = undo.begin()
        writer.modifyItemInDatabase(item(31), CONTAINER_DESKTOP, 9, 7, 3, 1, 1)
        writer.modifyItemInDatabase(item(32), CONTAINER_DESKTOP, 9, 8, 3, 1, 1)
        undo.commit(token)
        assertThat(desktop()).containsExactly(31, Cells(9, 7, 3, 1, 1), 32, Cells(9, 8, 3, 1, 1))
        assertThat(reloads).isEmpty()
    }

    private fun failMove(id: Int, page: Int) {
        db.execSQL(
            """CREATE TRIGGER fail_move BEFORE UPDATE ON $TABLE_NAME
            WHEN OLD.$_ID=$id AND NEW.$SCREEN=$page BEGIN SELECT RAISE(ABORT,'move'); END"""
        )
    }

    @Test
    fun failedMoveOutKeepsParentAndLastApp() {
        val (folder, moved, last) = homeWithFolder()
        val before = rows()
        deferReload()
        failMove(moved.id, 5)
        val token = undo.begin()
        folder.getContents().clear()
        writer.moveItemInDatabase(moved, CONTAINER_DESKTOP, 5, 0, 0)
        writer.replaceFolder(folder, last)
        undo.commit(token)
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).isNotEmpty()
    }

    @Test
    fun failedMoveOutOfPairSurvivesCollectionDelete() {
        val (folder, moved, last) = homeWithFolder()
        db.execSQL("UPDATE $TABLE_NAME SET $ITEM_TYPE=$ITEM_TYPE_APP_GROUP WHERE $_ID=20")
        val pair = AppPairInfo(listOf(moved, last)).apply { id = folder.id }
        val before = rows()
        deferReload()
        failMove(moved.id, 5)
        writer.moveItemInDatabase(moved, CONTAINER_DESKTOP, 5, 0, 0)
        writer.deleteCollectionAndContentsFromDatabase(pair)
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).contains("Rejected widget placement")
    }

    @Test
    fun rejectedLastAppMoveSurvivesSeparateDelete() {
        val (folder, gone, last) = homeWithFolder()
        insertRow(23, CONTAINER_DESKTOP, ITEM_TYPE_APPLICATION, 4, 3, 3)
        val other = loadApps()[23]
        deferReload()
        failMove(other.id, 6)
        writer.moveItemInDatabase(other, CONTAINER_DESKTOP, 6, 0, 0)
        writer.deleteItemFromDatabase(gone, "remove")
        dissolve(folder, last)
        assertThat(rows().keys).containsExactly(20, 22, 23)
        assertThat(rows().getValue(last.id).getAsInteger(CONTAINER)).isEqualTo(folder.id)
    }

    @Test
    fun failedBeginProtectsCellsUntilRetry() {
        twoWidgets()
        deferReload()
        doThrow(SQLiteException("locked"))
            .doAnswer { table.newTransaction() }
            .whenever(controller)
            .newTransaction()
        writer.suspendWrites()
        writer.moveItemInDatabase(item(31), CONTAINER_DESKTOP, 9, 4, 3)
        writer.moveItemInDatabase(item(32), CONTAINER_DESKTOP, 9, 6, 3)
        writer.resumeWrites()
        assertThat(desktop()[32]?.x).isEqualTo(7)
        writer.moveItemInDatabase(item(31), CONTAINER_DESKTOP, 9, 4, 3)
        writer.moveItemInDatabase(item(32), CONTAINER_DESKTOP, 9, 4, 3)
        writer.moveItemInDatabase(item(31), CONTAINER_DESKTOP, 9, 1, 3)
        assertThat(desktop()[32]?.x).isEqualTo(4)
        assertThat(desktop()[31]?.x).isEqualTo(1)
    }

    @Test
    fun failedFolderInsertDoesNotOrphanIcons() {
        db.delete(TABLE_NAME, null, null)
        insertRow(30, CONTAINER_DESKTOP, ITEM_TYPE_APPLICATION, 4, 5, 5)
        val app = loadApps()[30]
        deferReload()
        whenever(controller.insert(any())).thenReturn(-1)
        val made = FolderInfo().apply { id = 40 }
        writer.addItemToDatabase(made, CONTAINER_DESKTOP, 4, 5, 5)
        writer.addOrMoveItemInDatabase(app, made.id, 0, 0, 0)
        assertThat(desktop()).containsExactly(30, Cells(4, 5, 5, 1, 1))
    }

    @Test
    fun failedFirstChildMoveRollsBackFolderInsert() {
        db.delete(TABLE_NAME, null, null)
        insertRow(30, CONTAINER_DESKTOP, ITEM_TYPE_APPLICATION, 4, 5, 5)
        val icon = loadApps()[30]
        val before = rows()
        allowInserts()
        deferReload()
        failMove(30, 0)
        val made = FolderInfo().apply { id = 40 }
        writer.createFolderOnIcon(made, icon, CONTAINER_DESKTOP, 4, 5, 5)
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).isNotEmpty()
    }

    @Test
    fun failedReturnRollsBackEarlierDisplacement() {
        twoWidgets()
        val before = rows()
        failMove(32, 9)
        val token = undo.begin()
        writer.commitReorder(
            mapOf(item(31) to Cells(9, 7, 3, 1, 1), item(32) to Cells(9, 8, 3, 1, 1))
        )
        undo.commit(token)
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).isNotEmpty()
    }

    @Test
    fun lateFolderDeleteAfterRepairDoesNotRemoveReboundApp() {
        val (parent, gone, last) = homeWithFolder()
        failMove(last.id, 4)
        doAnswer {
                reloads.add(it.getArgument(0))
                loadApps()
                CompletableFuture.completedFuture(Unit)
            }
            .whenever(model)
            .reloadIfActive(any())
        writer.deleteItemFromDatabase(gone, "remove")
        dissolve(parent, last)
        assertThat(rows().keys).containsExactly(20, 22)
        assertThat(rows().getValue(last.id).getAsInteger(CONTAINER)).isEqualTo(parent.id)
    }

    @Test
    fun fuzzFolders() {
        allowInserts()
        deferReload()
        val seeds = 0 until 256
        for (seed in seeds) {
            val log = StringBuilder("seed=$seed")
            try {
                exerciseFolder(seed, log)
            } catch (failure: Throwable) {
                throw AssertionError("$log rows=${rows()} reloads=$reloads", failure)
            }
            clearInvocations(controller, model, data, notifier)
        }
    }

    private fun exerciseFolder(seed: Int, log: StringBuilder) {
        val random = java.util.Random(seed.toLong())
        val apps = (21..23).shuffled(random)
        val (first, second, extra) = apps
        db.delete(TABLE_NAME, null, null)
        val page = 1 + random.nextInt(6)
        val start = 1 + random.nextInt(4)
        insertRow(30, CONTAINER_DESKTOP, ITEM_TYPE_APPLICATION, page, start - 1, 2, 2)
        for ((index, id) in apps.withIndex()) {
            insertRow(id, CONTAINER_DESKTOP, ITEM_TYPE_APPLICATION, page, start + index, 2)
        }
        val icons = loadApps()
        icons[30].apply {
            spanX = 1
            spanY = 1
        }
        val made = FolderInfo().apply { id = 40 }
        reloads.clear()
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        val token = if (seed % 2 == 0) undo.begin() else null
        val removed = if (random.nextBoolean()) first else null
        val folderFirst = random.nextBoolean()
        val abort = token != null && random.nextBoolean()
        val required = (apps + 30).filterNot { !abort && it == removed }
        // A second DELETE matches no rows and cannot fire a SQLite trigger.
        val faultStep = if (random.nextInt(4) == 0) -1 else random.nextInt(7)
        val target = if (removed != null && !folderFirst && faultStep == 6) 7 else faultStep
        log.append(" undo=$token fault=$target create $apps page=$page x=$start")
        var step = 0
        fun runNext() {
            val fault = step++ == target
            if (fault) {
                for (op in listOf("INSERT", "UPDATE", "DELETE")) {
                    db.execSQL(
                        """CREATE TRIGGER fail_$op BEFORE $op ON $TABLE_NAME
                        BEGIN SELECT RAISE(ABORT,'write'); END"""
                    )
                }
            }
            log.append(" run$step")
            queue.removeFirst().run()
            if (fault) {
                for (op in listOf("INSERT", "UPDATE", "DELETE")) db.execSQL("DROP TRIGGER fail_$op")
            }
            val stored = rows()
            check(stored.keys.containsAll(required))
            // The loader shrinks the adjacent large icon. No two visible origins may coincide.
            val visible = stored.values.filter { it.getAsInteger(CONTAINER) == CONTAINER_DESKTOP }
            check(visible.distinctBy { it.getAsInteger(CELLX) }.size == visible.size)
            for (app in required) {
                val parent = stored.getValue(app).getAsInteger(CONTAINER)
                check(parent == CONTAINER_DESKTOP || parent == made.id && made.id in stored)
            }
        }
        fun drainSome() {
            while (queue.isNotEmpty() && random.nextBoolean()) runNext()
        }
        writer.createFolderOnIcon(made, icons[first], CONTAINER_DESKTOP, page, start, 2)
        drainSome()
        for ((index, id) in apps.withIndex()) {
            made.add(icons[id])
            writer.addOrMoveItemInDatabase(icons[id], made.id, 0, index, 0)
            drainSome()
        }
        fun takeOut(id: Int, x: Int) {
            log.append(" out$id@$x")
            made.getContents().remove(icons[id])
            writer.addOrMoveItemInDatabase(icons[id], CONTAINER_DESKTOP, page, x, 2)
            drainSome()
        }
        takeOut(extra, start + 2)
        if (removed != null) {
            log.append(" remove$first folderFirst=$folderFirst abort=$abort")
            made.getContents().remove(icons[first])
            // Source completion queues the removal before either animation completes.
            writer.deleteItemFromDatabase(icons[first], "drop")
            if (!folderFirst) writer.deleteItemFromDatabase(icons[first], "remove")
            drainSome()
        } else takeOut(first, start + 1)
        log.append(" dissolve$second")
        made.getContents().clear()
        writer.replaceFolder(made, icons[second])
        drainSome()
        if (removed != null && folderFirst) writer.deleteItemFromDatabase(icons[first], "remove")
        if (token != null) {
            if (abort) undo.abort(token) else undo.commit(token)
        }
        while (queue.isNotEmpty()) runNext()
        if (abort) {
            check(rows().keys == required.toSet())
            check(desktop()[first]?.x == start)
        } else if (target !in 0 until step) {
            check(reloads.isEmpty())
            check(rows().keys == required.toSet())
            check(desktop()[second] == Cells(page, start, 2, 1, 1))
            check(desktop()[extra]?.x == start + 2)
            if (removed == null) check(desktop()[first]?.x == start + 1)
            check(modelDesktop() == desktop() + (30 to Cells(page, start - 1, 2, 1, 1)))
        } else {
            check(reloads.isNotEmpty())
            if (made.id in rows()) {
                // A refused dissolution leaves the folder, not the survivor, on this cell.
                writer.commitReorder(
                    mapOf(
                        icons[second] to Cells(page, start + 3, 2, 1, 1),
                        icons[extra] to Cells(page, start, 2, 1, 1),
                    )
                )
                while (queue.isNotEmpty()) runNext()
                check(desktop()[extra]?.x != start)
            }
        }
        val loaded = loadApps()
        check(required.all { loaded[it] != null })
    }

    private fun desktop() =
        table.query(
            arrayOf(_ID, SCREEN, CELLX, CELLY, SPANX, SPANY),
            "$CONTAINER=$CONTAINER_DESKTOP",
        ) {
            buildMap {
                while (moveToNext()) {
                    put(getInt(0), Cells(getInt(1), getInt(2), getInt(3), getInt(4), getInt(5)))
                }
            }
        }

    private fun modelDesktop() =
        data.itemsIdMap
            .filter { it.container == CONTAINER_DESKTOP }
            .associate { it.id to Cells(it.screenId, it.cellX, it.cellY, it.spanX, it.spanY) }

    @Test
    fun fuzzQueuedDrops() {
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID IN (3,4)")
        db.execSQL("UPDATE $TABLE_NAME SET $SCREEN=2,$CELLX=4 WHERE $_ID=5")
        db.execSQL("UPDATE $TABLE_NAME SET $SCREEN=2,$CELLX=0,$CELLY=3 WHERE $_ID=7")
        db.execSQL(
            """INSERT INTO $TABLE_NAME
            ($_ID,$CONTAINER,$ITEM_TYPE,$SCREEN,$CELLX,$CELLY,$SPANX,$SPANY,$APPWIDGET_ID,
             $APPWIDGET_PROVIDER,$OPTIONS,$RESTORED,$APPWIDGET_SOURCE) VALUES
            (8,$CONTAINER_DESKTOP,$ITEM_TYPE_APPWIDGET,1,5,2,3,4,108,'pkg/W8',9,0,12)"""
        )
        whenever(controller.insert(any())).thenAnswer {
            db.insertOrThrow(TABLE_NAME, null, it.getArgument(0)).toInt()
        }
        val view = mock<WidgetStackView>()
        whenever(view.members).thenAnswer { listOf(item(5), item(6)) }
        val seeds = listOf(199, 298, 510, 915) + (0 until 199)
        val original = rows()
        org.mockito.Mockito.mockConstruction(WidgetManagerHelper::class.java) { helper, _ ->
                configureProviders(helper, -1)
            }
            .use {
                for (drained in listOf(false, true)) for (seed in seeds) {
                    db.delete(TABLE_NAME, null, null)
                    original.values.forEach { db.insertOrThrow(TABLE_NAME, null, it) }
                    load()
                    reloads.clear()
                    val log = StringBuilder("seed=$seed drained=$drained")
                    try {
                        exerciseDrops(view, seed, drained, log)
                    } catch (failure: Throwable) {
                        throw AssertionError(
                            "$log store=${desktop()} memory=${modelDesktop()}",
                            failure,
                        )
                    }
                    clearInvocations(controller, model, data, notifier, view)
                }
            }
    }

    private fun exerciseDrops(
        view: WidgetStackView,
        seed: Int,
        drained: Boolean,
        log: StringBuilder,
    ) {
        val r = java.util.Random(seed.toLong())
        val removed = if (r.nextInt(4) == 0) 2 else 1
        val s = 3 - removed
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        fun runNext() {
            queue.removeFirst().run()
            val stored = desktop()
            check(stored.none { (a, x) -> stored.any { (b, y) -> a < b && x.overlaps(y) } })
            check(reloads.isEmpty()) { "Unexpected reload $reloads" }
        }
        log.append(" remove$removed")
        undo.begin()
        undo.deleteWidget(item(removed), null, "remove")
        undo.showSurvivor(item(s), item(1))
        val ui =
            mutableMapOf(
                s to Cells(1, 1, 2, 3, 4),
                5 to Cells(2, 4, 2, 3, 4),
                7 to Cells(2, 0, 3, 3, 4),
                8 to Cells(1, 5, 2, 3, 4),
            )
        fun free(id: Set<Int>, w: Int, h: Int, page: Int, extra: List<Cells>): Cells? {
            val spots = mutableListOf<Cells>()
            for (y in 0..8 - h) for (x in 0..10 - w) {
                val c = Cells(page, x, y, w, h)
                if (ui.none { it.key !in id && c.overlaps(it.value) } && extra.none(c::overlaps))
                    spots.add(c)
            }
            return if (spots.isEmpty()) null else spots[r.nextInt(spots.size)]
        }
        val session = WidgetStackResize(view, "home.db", StackSize(3, 4, emptyList()))
        var committed = false
        repeat(2 + r.nextInt(5)) {
            when (r.nextInt(7)) {
                0,
                1 -> {
                    val c = ui.getValue(s)
                    free(setOf(s), c.spanX, c.spanY, 1 + r.nextInt(2), emptyList())?.let {
                        ui[s] = it
                        log.append(" move$s$it")
                        writer.moveItemInDatabase(item(s), CONTAINER_DESKTOP, it.page, it.x, it.y)
                    }
                }
                2 -> {
                    val id = 7 + r.nextInt(2)
                    val c = ui.getValue(id)
                    free(setOf(id), c.spanX, c.spanY, 1 + r.nextInt(2), emptyList())?.let {
                        ui[id] = it
                        log.append(" move$id$it")
                        if (seed % 3 == 2) {
                            val row = item(id)
                            row.cellX = it.x
                            row.cellY = it.y
                            writer.moveItemsInDatabase(listOf(row), CONTAINER_DESKTOP, it.page)
                        } else
                            writer.moveItemInDatabase(
                                item(id),
                                CONTAINER_DESKTOP,
                                it.page,
                                it.x,
                                it.y,
                            )
                    }
                }
                3 ->
                    free(
                            setOf(s),
                            2 + r.nextInt(3),
                            3 + r.nextInt(2),
                            1 + r.nextInt(2),
                            emptyList(),
                        )
                        ?.let {
                            ui[s] = it
                            log.append(" size$s$it")
                            writer.modifyItemInDatabase(
                                item(s),
                                CONTAINER_DESKTOP,
                                it.page,
                                it.x,
                                it.y,
                                it.spanX,
                                it.spanY,
                            )
                        }
                4,
                5 -> {
                    val c = ui.getValue(5)
                    val w = 3 + r.nextInt(3)
                    val h = 3 + r.nextInt(3)
                    if (w != c.spanX || h != c.spanY) {
                        val t =
                            Cells(
                                c.page,
                                minOf(maxOf(0, c.x - r.nextInt(2)), 10 - w),
                                minOf(maxOf(0, c.y - r.nextInt(2)), 8 - h),
                                w,
                                h,
                            )
                        val push = mutableMapOf<Int, Cells>()
                        var ok = true
                        for ((id, o) in ui) if (id != 5 && t.overlaps(o)) {
                            val hit = ui.filterValues { t.overlaps(it) }.keys + 5
                            val n = free(hit, o.spanX, o.spanY, c.page, push.values + t)
                            if (n == null) ok = false else push[id] = n
                        }
                        if (ok) {
                            log.append(" stack$t push$push")
                            session.commit(writer, t, push.mapKeys { (id, _) -> item(id) })
                            ui[5] = t
                            ui.putAll(push)
                        }
                    }
                }
                6 ->
                    if (!committed) {
                        committed = true
                        log.append(" commit")
                        undo.commit()
                    }
            }
            if (drained && committed) {
                while (queue.isNotEmpty()) runNext()
            }
            if (!drained && r.nextInt(3) == 0 && queue.isNotEmpty()) {
                log.append(" run")
                runNext()
            }
        }

        if (seed % 2 == 0) {
            val added =
                LauncherAppWidgetInfo(109, ComponentName("pkg", "W9")).apply {
                    id = 9
                    spanX = 1
                    spanY = 1
                }
            val dest = free(emptySet(), 1, 1, 1, emptyList())!!
            log.append(" add9$dest")
            writer.addItemToDatabase(added, CONTAINER_DESKTOP, dest.page, dest.x, dest.y)
            val next = free(emptySet(), 1, 1, 2, emptyList())!!
            log.append(" move9$next")
            writer.moveItemInDatabase(added, CONTAINER_DESKTOP, next.page, next.x, next.y)
            ui[9] = next
        }
        if (!committed) undo.commit()
        if (seed % 3 == 1) {
            log.append(" reorder5")
            val rows = listOf(5, 6).map { StackWidget(item(it), "home.db") }
            val guard = writer.resizeGuard()
            val position = guard.capture(listOf(item(5))).getValue(item(5))
            writer.scheduleTransaction {
                (it as ModelWriter.TransactionContextImpl).editStack(
                    rows,
                    listOf(6, 5),
                    null,
                    emptySet(),
                    emptyList(),
                    guard,
                    position,
                )
            }
            ui[6] = ui.remove(5)!!
        }
        while (queue.isNotEmpty()) runNext()
        check(desktop() == ui) { "Expected $ui" }
        check(modelDesktop() == ui) { "Expected $ui" }
        load()
        check(modelDesktop() == ui) { "Reload expected $ui" }
    }

    @Test
    fun lastPromotionClearsSurvivorEvenWithoutBoundStacks() {
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID IN (5,6)")
        load()
        queuedEdit(pair = true) { queue ->
            remove(1)
            offers.single().first.run()
            queue.removeFirst().run()
            callbacks.hasBoundStacks = false
            assertThat(undo.singleSurvivor).isSameInstanceAs(item(2))
            val ui = DefaultLauncherUiStateNotifier(direct, data, false, model)
            whenever(model.callbacks).thenReturn(arrayOf(callbacks))
            ui.notifyModelChanged(IModelWriter.ChangeLog(), callbacks)
            assertThat(undo.singleSurvivor).isNull()
            drainMain()
        }
    }

    @Test
    fun survivorUpdateAfterCommitBeforePromotionKeepsPlainHost() =
        queuedEdit(pair = true) { queue ->
            remove(1)
            val plain = container.getChildAt(0)
            offers.single().first.run()
            assertThat(undo.hasPending()).isFalse()
            assertThat(item(2).container).isEqualTo(1)
            callbacks.refreshWidgetStacks(listOf(item(2)))
            assertThat(container.getChildAt(0)).isSameInstanceAs(plain)
            queue.removeFirst().run()
            drainMain()
            assertThat(item(2).container).isEqualTo(CONTAINER_DESKTOP)
            assertThat(container.getChildAt(0)).isSameInstanceAs(plain)
            assertReload(rows())
        }

    @Test fun anchorUpdateDuringUndoKeepsPlainHost() = updateAnchor(commit = false)

    @Test fun anchorUpdateWhilePromotionWaitsKeepsPlainHost() = updateAnchor(commit = true)

    private fun updateAnchor(commit: Boolean) =
        queuedEdit(pair = true) { queue ->
            remove(2)
            val plain = container.getChildAt(0)
            assertThat(plain).isNotInstanceOf(WidgetStackView::class.java)
            if (commit) offers.single().first.run()
            val seen = spy(callbacks)
            doNothing().whenever(seen).bindItems(any(), any())
            seen.refreshWidgetStacks(listOf(item(1)))
            assertThat(container.getChildAt(0)).isSameInstanceAs(plain)
            verify(seen, never()).bindItems(any(), any())
            if (!commit) offers.single().first.run()
            queue.removeFirst().run()
            drainMain()
            assertThat(undo.singleSurvivor).isNull()
            assertThat(container.getChildAt(0)).isSameInstanceAs(plain)
            assertReload(rows())
        }

    @Test
    fun resizedSurvivorPushedByAnotherStackKeepsBothSizes() {
        db.execSQL("UPDATE $TABLE_NAME SET $SCREEN=1,$CELLX=5 WHERE $_ID=5")
        load()
        queuedEdit(pair = true) { queue ->
            remove(1)
            writer.modifyItemInDatabase(item(2), CONTAINER_DESKTOP, 1, 1, 2, 4, 4)
            val next = Cells(1, 4, 2, 4, 4)
            val push = Cells(1, 0, 2, 4, 4)
            otherStack()
                .beginResize(model, StackSize(3, 4, emptyList()))
                .commit(writer, next, mapOf(item(2) to push))
            offers.single().first.run()
            queue.removeFirst().run()
            val promoted = rows()
            queue.removeFirst().run()
            runResize(queue)
            drainMain()
            assertReload(promoted, 2 to push, 5 to next)
        }
    }

    @Test
    fun pushingMovedSurvivorPreservesBothDropsIntoVacatedCells() {
        db.execSQL("UPDATE $TABLE_NAME SET $SCREEN=2,$CELLX=4 WHERE $_ID=5")
        db.execSQL(
            """INSERT INTO $TABLE_NAME
            ($_ID,$CONTAINER,$ITEM_TYPE,$SCREEN,$CELLX,$CELLY,$SPANX,$SPANY,$APPWIDGET_ID,
             $APPWIDGET_PROVIDER,$OPTIONS,$RESTORED,$APPWIDGET_SOURCE) VALUES
            (8,$CONTAINER_DESKTOP,$ITEM_TYPE_APPWIDGET,8,1,2,3,4,108,'pkg/W8',9,0,12)"""
        )
        load()
        queuedEdit(pair = true) { queue ->
            remove(1)
            writer.moveItemInDatabase(item(2), CONTAINER_DESKTOP, 2, 7, 2)
            writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 1, 1, 2)
            writer.moveItemInDatabase(item(8), CONTAINER_DESKTOP, 7, 7, 2)
            val next = Cells(2, 4, 2, 4, 4)
            val push = Cells(2, 0, 2, 3, 4)
            otherStack()
                .beginResize(model, StackSize(3, 4, emptyList()))
                .commit(writer, next, mapOf(item(2) to push))
            offers.single().first.run()
            queue.removeFirst().run()
            val promoted = rows()
            repeat(3) { queue.removeFirst().run() }
            runResize(queue)
            drainMain()
            assertReload(
                promoted,
                2 to push,
                5 to next,
                7 to Cells(1, 1, 2, 3, 4),
                8 to Cells(7, 7, 2, 3, 4),
            )
        }
    }

    @Test
    fun moveThenTopLeftResizeBeforePromotionPublishesNewOrigin() = queuedEdit { queue ->
        remove(1)
        writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 2, 2, 2)
        val next = Cells(2, 1, 1, 4, 5)
        view.beginResize(model, StackSize(3, 4, emptyList())).commit(writer, next, emptyMap())
        offers.single().first.run()
        queue.removeFirst().run()
        val promoted = rows()
        queue.removeFirst().run()
        assertThat(item(2).screenId).isEqualTo(2)
        runResize(queue)
        drainMain()
        assertReload(promoted, 2 to next)
    }

    @Test fun otherResizePushesPlainSurvivorBeforeItsMove() = pushSurvivor(moveAgain = true)

    @Test
    fun pushWithoutAnotherMoveKeepsItsStoredAndVisibleDestination() =
        pushSurvivor(moveAgain = false)

    private fun pushSurvivor(moveAgain: Boolean) {
        db.execSQL("UPDATE $TABLE_NAME SET $SCREEN=1,$CELLX=4 WHERE $_ID=5")
        load()
        queuedEdit(pair = true) { queue ->
            remove(1)
            val next = Cells(1, 3, 2, 4, 4)
            val session = otherStack().beginResize(model, StackSize(3, 4, emptyList()))
            val push = Cells(1, 0, 2, 3, 4)
            session.commit(writer, next, mapOf(item(2) to push))
            if (moveAgain) writer.moveItemInDatabase(item(2), CONTAINER_DESKTOP, 2, 2, 1)
            offers.single().first.run()
            queue.removeFirst().run()
            val promoted = rows()
            runResize(queue)
            assertThat(rows().getValue(2).getAsInteger(CELLX)).isEqualTo(0)
            if (moveAgain) {
                assertThat(item(2).screenId).isEqualTo(2)
                queue.removeFirst().run()
            }
            drainMain()
            val destination = if (moveAgain) Cells(2, 2, 1, 3, 4) else push
            assertReload(promoted, 5 to next, 2 to destination)
        }
    }

    @Test
    fun queuedPairResizeSuppliesSpansToFollowingSurvivorMove() =
        queuedEdit(pair = true) { queue ->
            val next = Cells(1, 0, 1, 4, 3)
            view.beginResize(model, StackSize(3, 4, emptyList())).commit(writer, next, emptyMap())
            remove(1)
            writer.moveItemInDatabase(item(2), CONTAINER_DESKTOP, 2, 3, 2)
            offers.single().first.run()
            runResize(queue)
            queue.removeFirst().run()
            val promoted = rows()
            assertThat(promoted.getValue(2).getAsInteger(SPANX)).isEqualTo(4)
            queue.removeFirst().run()
            drainMain()
            assertReload(promoted, 2 to Cells(2, 3, 2, 4, 3))
        }

    @Test
    fun writerMoveSubmittedBeforeReorderRunsFollowsNewAnchor() = queuedEdit { queue ->
        edits.reorderStack(view, listOf(3, 1, 2, 4), results::add)
        writer.modifyItemInDatabase(item(1), CONTAINER_DESKTOP, 2, 2, 1, 3, 4)
        queue.removeFirst().run()
        val edited = rows()
        assertThat(edited.getValue(3).getAsInteger(SCREEN)).isEqualTo(1)
        assertThat(item(3).screenId).isEqualTo(2)
        assertThat(item(1).container).isEqualTo(3)
        queue.removeFirst().run()
        drainMain()
        assertThat(view.tag).isSameInstanceAs(item(3))
        assertReload(edited, 3 to Cells(2, 2, 1, 3, 4))
        assertThat(data.itemsIdMap.widgetStacks[3]).isEqualTo(listOf(1, 2, 4))
    }

    @Test
    fun writerMoveBeforeAnchorTakeOutRunsLeavesDetachedWidgetAtPickerSize() = queuedEdit { queue ->
        take(1)
        writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 2, 3, 2)
        queue.removeFirst().run()
        val edited = rows()
        assertThat(item(2).screenId).isEqualTo(2)
        assertThat(item(1).screenId).isEqualTo(1)
        assertThat(item(1).spanX).isEqualTo(4)
        assertThat(item(1).spanY).isEqualTo(3)
        queue.removeFirst().run()
        drainMain()
        assertThat(view.tag).isSameInstanceAs(item(2))
        verify(binding).bindItems(listOf(item(1)), false)
        assertReload(edited, 2 to Cells(2, 3, 2, 3, 4))
        assertThat(data.itemsIdMap.widgetStacks[2]).isEqualTo(listOf(3, 4))
    }

    @Test
    fun writerMoveBeforeMemberTakeOutRunsKeepsStackDestination() = queuedEdit { queue ->
        take(2)
        writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 2, 2, 2)
        queue.removeFirst().run()
        val edited = rows()
        assertThat(item(1).screenId).isEqualTo(2)
        assertThat(item(2).container).isEqualTo(CONTAINER_DESKTOP)
        queue.removeFirst().run()
        drainMain()
        assertReload(edited, 1 to Cells(2, 2, 2, 3, 4))
        assertThat(data.itemsIdMap.widgetStacks[1]).isEqualTo(listOf(3, 4))
    }

    @Test
    fun writerMoveBeforePairMemberTakeOutRunsKeepsOldAnchorInSlot() =
        queuedEdit(pair = true) { queue ->
            take(2)
            writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 2, 3, 2)
            queue.removeFirst().run()
            val edited = rows()
            queue.removeFirst().run()
            drainMain()
            assertThat(container.getChildAt(0).tag).isSameInstanceAs(item(1))
            verify(binding).bindItems(listOf(item(2)), false)
            assertReload(edited, 1 to Cells(2, 3, 2, 3, 4))
        }

    @Test
    fun writerMoveBeforePairAnchorTakeOutRunsKeepsNewAnchorInSlot() =
        queuedEdit(pair = true) { queue ->
            take(1)
            writer.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 2, 3, 2)
            queue.removeFirst().run()
            val edited = rows()
            queue.removeFirst().run()
            drainMain()
            assertThat(container.getChildAt(0).tag).isSameInstanceAs(item(2))
            verify(binding).bindItems(listOf(item(1)), false)
            assertReload(edited, 2 to Cells(2, 3, 2, 3, 4))
        }

    @Test
    fun writerResizeWithoutPushBeforeMemberTakeOutRunsKeepsNewSize() = queuedEdit { queue ->
        take(3)
        val next = Cells(1, 1, 2, 4, 3)
        val session = view.beginResize(model, StackSize(3, 4, emptyList()))
        session.commit(writer, next, emptyMap())
        queue.removeFirst().run()
        val edited = rows()
        assertThat(item(3).container).isEqualTo(CONTAINER_DESKTOP)
        org.mockito.Mockito.mockConstruction(WidgetManagerHelper::class.java) { helper, _ ->
                configureProviders(helper, -1)
            }
            .use { queue.removeFirst().run() }
        drainMain()
        assertReload(edited, 1 to next)
        assertThat(data.itemsIdMap.widgetStacks[1]).isEqualTo(listOf(2, 4))
    }

    @Test
    fun movePlainSurvivorBeforeUndoTimeoutKeepsDestination() =
        queuedEdit(pair = true) { queue ->
            useWidgetStores()
            val stores = spy(model.modelDbController)
            doReturn(GridFit.Grid(10, 8, true)).whenever(stores).writerGrid()
            whenever(model.modelDbController).thenReturn(stores)
            remove(1)
            val survivor = container.getChildAt(0).tag as LauncherAppWidgetInfo
            assertThat(survivor).isSameInstanceAs(item(2))
            assertThat(survivor.screenId).isEqualTo(1)
            assertThat(survivor.cellX).isEqualTo(1)
            writer.modifyItemInDatabase(survivor, CONTAINER_DESKTOP, 2, 3, 2, 3, 4)
            assertThat(survivor.container).isEqualTo(1)
            assertThat(rows().getValue(2).getAsInteger(CONTAINER)).isEqualTo(1)
            assertThat(queue).isEmpty()
            offers.single().first.run()
            queue.removeFirst().run()
            val promoted = rows()
            assertThat(promoted.getValue(2).getAsInteger(SCREEN)).isEqualTo(1)
            assertThat(survivor.screenId).isEqualTo(2)
            queue.removeFirst().run()
            drainMain()
            assertReload(promoted, 2 to Cells(2, 3, 2, 3, 4))
            assertThat(item(2).container).isEqualTo(CONTAINER_DESKTOP)
            verify(releases).deleteAppWidgetId(101)
        }

    private enum class RemovalTiming {
        WAITING,
        COMMIT_QUEUED,
        PROMOTED,
        UNDO,
    }

    private fun resizeDuringRemoval(
        removed: Int,
        timing: RemovalTiming,
        pair: Boolean = false,
        directUpdate: Boolean = false,
    ) =
        queuedEdit(pair) { queue ->
            if (!pair) {
                writer().deleteItemFromDatabase(item(4), "package")
                dispatch()
            }
            val before = rows()
            remove(removed)
            val anchor = if (removed == 1) 2 else 1
            val next = Cells(1, 0, 1, 4, 3)
            if (timing == RemovalTiming.COMMIT_QUEUED || timing == RemovalTiming.PROMOTED) {
                offers.single().first.run()
            }
            if (timing == RemovalTiming.PROMOTED) queue.removeFirst().run()
            if (pair) {
                val survivor = container.getChildAt(0).tag as LauncherAppWidgetInfo
                assertThat(survivor).isSameInstanceAs(item(anchor))
                if (directUpdate) {
                    survivor.cellX = next.x
                    survivor.cellY = next.y
                    survivor.spanX = next.spanX
                    survivor.spanY = next.spanY
                    writer.updateItemInDatabase(survivor)
                } else {
                    writer.modifyItemInDatabase(survivor, CONTAINER_DESKTOP, 1, 0, 1, 4, 3)
                }
            } else {
                val session = view.beginResize(model, StackSize(3, 4, emptyList()))
                session.commit(writer, next, emptyMap())
                assertThat(view.beginResize(model, session.limits)).isSameInstanceAs(session)
            }
            if (timing == RemovalTiming.UNDO || timing == RemovalTiming.WAITING) {
                assertThat(undo.hasPending()).isTrue()
                assertThat(queue).isEmpty()
                assertThat(rows()).isEqualTo(before)
                if (timing == RemovalTiming.UNDO) {
                    offers.single().second.run()
                    reloaded()
                    assertThat(view.members.map { it.id })
                        .isEqualTo(if (pair) listOf(1, 2) else listOf(1, 2, 3))
                    assertReload(before)
                    return@queuedEdit
                }
                offers.single().first.run()
            }
            if (timing != RemovalTiming.PROMOTED) queue.removeFirst().run()
            val committed = rows()
            assertThat(committed).doesNotContainKey(removed)
            assertThat(committed.getValue(anchor).getAsInteger(SPANX)).isEqualTo(3)
            org.mockito.Mockito.mockConstruction(WidgetManagerHelper::class.java) { helper, _ ->
                    configureProviders(helper, -1)
                }
                .use { queue.removeFirst().run() }
            drainMain()
            assertThat(container.getChildAt(0).tag).isSameInstanceAs(item(anchor))
            assertReload(committed, anchor to next)
            assertThat(data.itemsIdMap.widgetStacks[anchor].orEmpty())
                .isEqualTo(if (pair) emptyList<Int>() else listOf(3))
        }

    @Test
    fun queueResizeWhileAnchorRemovalAwaitsCommit() = resizeDuringRemoval(1, RemovalTiming.WAITING)

    @Test
    fun submitResizeBeforeAnchorPromotionRuns() =
        resizeDuringRemoval(1, RemovalTiming.COMMIT_QUEUED)

    @Test fun resizeAfterPromotionBeforeBind() = resizeDuringRemoval(1, RemovalTiming.PROMOTED)

    @Test fun undoHiddenAnchorAfterResize() = resizeDuringRemoval(1, RemovalTiming.UNDO)

    @Test fun resizePlainSurvivor() = resizeDuringRemoval(1, RemovalTiming.WAITING, pair = true)

    @Test
    fun submitPlainResizeBeforePromotionRuns() =
        resizeDuringRemoval(1, RemovalTiming.COMMIT_QUEUED, pair = true)

    @Test
    fun submitDirectPlainResizeBeforePromotion() =
        resizeDuringRemoval(1, RemovalTiming.WAITING, pair = true, directUpdate = true)

    @Test
    fun undoAfterPlainSurvivorResize() = resizeDuringRemoval(1, RemovalTiming.UNDO, pair = true)

    @Test
    fun queueResizeWhileMemberRemovalAwaitsCommit() = resizeDuringRemoval(2, RemovalTiming.WAITING)

    @Test
    fun submitResizeBeforeMemberRemovalRuns() = resizeDuringRemoval(2, RemovalTiming.COMMIT_QUEUED)

    @Test fun undoHiddenMemberAfterResize() = resizeDuringRemoval(2, RemovalTiming.UNDO)

    @Test
    fun unrelatedPlainResizeDuringMemberUndoUsesItsOwnSpans() = queuedEdit { queue ->
        remove(1)
        writer.modifyItemInDatabase(item(7), CONTAINER_DESKTOP, 7, 7, 2, 2, 3)
        assertThat(undo.hasPending()).isTrue()
        assertThat(queue).isEmpty()
        offers.single().first.run()
        queue.removeFirst().run()
        val committed = rows()
        queue.removeFirst().run()
        drainMain()
        assertReload(committed, 7 to Cells(7, 7, 2, 2, 3))
    }

    @Test
    fun hiddenAnchorDoesNotCancelDragOnPlacementOrRecreateShownHost() = queuedHome {
        remove(1)
        val shown = view.shownHost
        callbacks.refreshWidgetStacks(listOf(item(1)))
        assertThat(view.shownHost).isSameInstanceAs(shown)
        dragging = true
        callbacks.refreshWidgetStacks(listOf(item(1)))
        verify(drag, never()).cancelDrag()
        WidgetFeaturesUpdateTask(102, mock()).execute(mock(), data, mock())
        callbacks.refreshWidgetStacks(listOf(item(2)))
        verify(drag).cancelDrag()
        assertThat(view.shownHost).isNotSameInstanceAs(shown)
        assertThat(view.members.map { it.id }).isEqualTo(listOf(2, 3, 4))
        offers.single().second.run()
        reloaded()
    }

    @Test
    fun olderSnapshotDoesNotRevealHiddenMemberWhileUndoWaits() = queuedHome {
        remove(3)
        bindOlderSnapshot()
        assertThat(view.members.map { it.id }).isEqualTo(listOf(1, 2, 4))
        assertThat(view.storedMembers.map { it.id }).isEqualTo(listOf(1, 2, 3, 4))
        offers.single().second.run()
        reloaded()
        assertThat(view.members.map { it.id }).isEqualTo(listOf(1, 2, 3, 4))
    }

    @Test
    fun takeOutAnchorUsesMinimumAndKeepsPayloadAndShownSibling() = queuedHome {
        // The picker size no longer fits, but a 2x3 slot remains beside the stack.
        grid.markCells(6, 0, 4, 8, true)
        view.showMember(2)
        val before = rows()
        take(1)
        assertThat(results).isEmpty()
        drainMain()
        assertThat(results).containsExactly(StackEditResult.DONE)
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertThat(view.members[view.shownIndex].id).isEqualTo(3)
        assertPromoted(2)
        assertThat(item(1).container).isEqualTo(CONTAINER_DESKTOP)
        assertThat(item(1).screenId).isEqualTo(1)
        assertThat(item(1).spanX).isEqualTo(2)
        assertThat(item(1).spanY).isEqualTo(3)
        assertThat(grid.isRegionVacant(item(1).cellX, item(1).cellY, 2, 3)).isTrue()
        val after = rows()
        for (id in 1..4) for (key in listOf(APPWIDGET_ID, APPWIDGET_PROVIDER, INTENT, RESTORED)) {
            assertThat(after.getValue(id)[key]).isEqualTo(before.getValue(id)[key])
        }
        verify(binding).bindItems(listOf(item(1)), false)
        verifyNoInteractions(releases)
        assertOccupied()
    }

    @Test
    fun takeOutMemberOfPairLeavesTwoPlainWidgets() = queuedHome {
        onlyTwo()
        take(2)
        drainMain()
        assertThat(results).containsExactly(StackEditResult.DONE)
        assertThat(container.getChildAt(0).tag).isSameInstanceAs(item(1))
        assertThat(item(2).container).isEqualTo(CONTAINER_DESKTOP)
        assertThat(item(2).options).isEqualTo(9)
        assertThat(item(2).spanX).isEqualTo(4)
        assertThat(item(2).spanY).isEqualTo(3)
        verify(binding).bindItems(listOf(item(2)), false)
        assertOccupied()
    }

    @Test
    fun noRoomOnShownPageLeavesEverythingAlone() = queuedHome {
        val before = rows()
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        grid.markCells(0, 0, 10, 8, true)
        take(2)
        queue.removeFirst().run()
        assertThat(model.stackEditPending).isTrue()
        drainMain()
        assertThat(model.stackEditPending).isFalse()
        assertThat(results).containsExactly(StackEditResult.NO_ROOM)
        assertThat(rows()).isEqualTo(before)
        assertThat(view.members).hasSize(4)
        verify(controller, never()).writerNewPage(any())
        verifyNoInteractions(binding, releases)
    }

    @Test
    fun reorderChangesAnchorButKeepsPlacementSelectionAndOptions() = queuedHome {
        view.showMember(1)
        val order = listOf(4, 2, 1, 3)
        edits.reorderStack(view, order, results::add)
        assertThat(results).isEmpty()
        drainMain()
        assertThat(results).containsExactly(StackEditResult.DONE)
        assertThat(view.tag).isSameInstanceAs(item(4))
        assertThat(view.members.map { it.id }).isEqualTo(order)
        assertThat(view.members[view.shownIndex].id).isEqualTo(2)
        assertOccupied()
        load()
        assertThat(item(4).screenId).isEqualTo(1)
        assertThat(item(4).freeRotation).isEqualTo(23.5f)
        assertThat(item(4).rank).isEqualTo(5)
        assertThat(data.itemsIdMap.widgetStacks[4]).isEqualTo(order.drop(1))
        for ((index, id) in order.withIndex()) {
            assertThat(item(id).options).isEqualTo(9 + index * this@WidgetStackWriterTest.slot)
        }
    }

    @Test
    fun invalidAndStaleOrderAreRefusedAndDestroyedLauncherReceivesNothing() = queuedHome {
        val before = rows()
        for (order in listOf(listOf(1, 1, 3, 4), listOf(1, 2, 3), listOf(1, 2, 3, 7))) {
            edits.reorderStack(view, order, results::add)
            drainMain()
        }
        assertThat(rows()).isEqualTo(before)
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID = 4")
        edits.reorderStack(view, listOf(2, 1, 3, 4), results::add)
        drainMain()
        assertThat(results).hasSize(4)
        assertThat(results.toSet()).containsExactly(StackEditResult.REFUSED)
        edits.reorderStack(view, listOf(2, 1, 3, 4), results::add)
        whenever(launcher.isDestroyed).thenReturn(true)
        drainMain()
        remove(1)
        assertThat(results).hasSize(4)
    }

    @Test
    fun unusedMemberCoordinatesMayBeNullDuringReorderAndPromotion() = queuedHome {
        db.execSQL("UPDATE $TABLE_NAME SET $CELLX=NULL, $SCREEN=NULL WHERE $_ID=3")
        edits.reorderStack(view, listOf(2, 1, 3, 4), results::add)
        drainMain()
        assertThat(results).containsExactly(StackEditResult.DONE)
        remove(2)
        offers.single().first.run()
        drainMain()
        assertThat(view.tag).isSameInstanceAs(item(1))
        assertThat(view.members.map { it.id }).containsExactly(1, 3, 4).inOrder()
        assertThat(rows().getValue(3)[CELLX]).isNull()
        assertOccupied()
    }

    @Test
    fun evenImmediateRefusalsReturnThroughMainWhenCalledOffThread() = queuedHome {
        val actions = edits
        val caller = Thread {
            actions.removeStackMember(view, 77, results::add)
            actions.reorderStack(view, listOf(1, 2), results::add)
        }
        caller.start()
        caller.join()
        assertThat(results).isEmpty()
        drainMain()
        assertThat(results).containsExactly(StackEditResult.REFUSED, StackEditResult.REFUSED)
    }

    @Test
    fun failedTakeOutRollsBackAllLinksAndReportsRefusal() = queuedHome {
        val before = rows()
        db.execSQL(
            """CREATE TRIGGER fail_edit BEFORE UPDATE ON $TABLE_NAME
            WHEN OLD.$_ID = 3 BEGIN SELECT RAISE(ABORT,'late'); END"""
        )
        val queue = ArrayDeque<Runnable>()
        delayed = queue
        take(1)
        queue.removeFirst().run()
        assertThat(model.stackEditPending).isTrue()
        drainMain()
        assertThat(model.stackEditPending).isFalse()
        assertThat(results).containsExactly(StackEditResult.REFUSED)
        assertThat(rows()).isEqualTo(before)
        assertThat(view.members).hasSize(4)
        assertThat(item(2).container).isEqualTo(1)
        verifyNoInteractions(binding, releases)
    }

    @Test
    fun lateBindReconcilesBothDeletedMemberAndPromotedAnchor() = queuedHome {
        view.showMember(2)
        writer.deleteItemFromDatabase(item(3), "member")
        writer.deleteItemFromDatabase(item(1), "anchor")
        assertThat(view.members.map { it.id }).containsExactly(1, 2, 3, 4)
        main.clear()
        bindSnapshot()
        assertThat(view.members.map { it.id }).containsExactly(2, 4).inOrder()
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertThat(view.shownHost?.tag).isSameInstanceAs(item(4))
    }

    @Test
    fun lateBindWithoutSurvivorsRemovesTheStack() = queuedHome {
        writer.deleteItemsFromDatabase(view.members, "all")
        main.clear()
        bindSnapshot()
        verify(workspace).removeWorkspaceItem(view)
        assertThat(view.parent).isNull()
    }

    @Test
    fun ownerNotifierRefreshesStackAndDeliversRemovalToOtherCallbacks() = queuedHome {
        val other = mock<BgDataModel.Callbacks>()
        whenever(model.callbacks).thenReturn(arrayOf(callbacks, other))
        val ui = DefaultLauncherUiStateNotifier(Executor { main.add(it::run) }, data, true, model)
        val ownerWriter =
            ModelWriter(
                this@WidgetStackWriterTest.app,
                model,
                data,
                CellPosMapper.DEFAULT,
                ModelTask,
                ui,
                callbacks,
                direct,
            )
        val old = item(1)
        ownerWriter.deleteItemFromDatabase(old, "anchor")
        assertThat(view.tag).isSameInstanceAs(old)
        dispatch()
        assertThat(view.tag).isSameInstanceAs(item(2))
        verify(other).bindWorkspaceComponentsRemoved(argThat { test(old) && !test(item(2)) })
    }

    @Test
    fun lateMoveAndResizeDoNotCancelDragButProviderChangeDoes() = queuedHome {
        dragging = true
        val anchor = item(1)
        writer.moveItemInDatabase(anchor, CONTAINER_DESKTOP, 2, 1, 2)
        resize(to = target.copy(page = 2))
        dispatch()
        dispatch()
        verify(drag, never()).cancelDrag()
        val old = view.shownHost
        WidgetFeaturesUpdateTask(101, mock()).execute(mock(), data, mock())
        callbacks.refreshWidgetStacks(listOf(anchor))
        verify(drag).cancelDrag()
        assertThat(view.shownHost).isNotSameInstanceAs(old)
    }

    @Test
    fun promotionRebindKeepsAnchorCellsAfterTwoOtherRowsMove() = queuedHome {
        writer.deleteItemFromDatabase(item(1), "package")
        assertThat((view.tag as ItemInfo).id).isEqualTo(1)
        assertPromoted(2)
        assertOccupied()
        val destination = IntArray(2)
        assertThat(grid.findVacantCell(destination, 3, 4)).isTrue()
        assertThat(destination[0]).isAtLeast(4)
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 1, destination[0], destination[1])
        grid.markCells(item(7), true)
        assertOccupied()
        val y = IntArray(2)
        assertThat(grid.findVacantCell(y, 3, 4)).isTrue()
        writer.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 1, y[0], y[1])
        writer.moveItemInDatabase(item(5), CONTAINER_DESKTOP, 1, destination[0], destination[1])
        dispatch()
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertThat(view.id).isEqualTo(2)
        assertThat(container.getChildAt(0)).isSameInstanceAs(view)
        assertOccupied()
        val stored = rows()
        assertThat(stored.getValue(7).getAsInteger(CELLX)).isEqualTo(y[0])
        assertThat(stored.getValue(5).getAsInteger(CELLX)).isEqualTo(destination[0])
        assertThat(stored.getValue(2).getAsInteger(CELLX)).isEqualTo(1)
    }

    @Test
    fun pushedStackCanTakeTheIncomingWidgetsOldSlotBeforeItsDropIsWritten() = queuedHome {
        val old = item(1)
        writer.deleteItemFromDatabase(old, "package")
        // CellLayout commits displaced children first. X is still on page 7 in SQLite.
        writer.modifyItemInDatabase(old, CONTAINER_DESKTOP, 7, 7, 2, 3, 4)
        writer.modifyItemInDatabase(item(7), CONTAINER_DESKTOP, 1, 1, 2, 3, 4)
        dispatch()
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertThat(rows().getValue(2).getAsInteger(SCREEN)).isEqualTo(7)
        assertThat(rows().getValue(7).getAsInteger(SCREEN)).isEqualTo(1)
        assertThat(item(2).cellX).isEqualTo(7)
    }

    @Test
    fun removalDuringLoaderResetDoesNotAssumeTheStackIsGone() = queuedHome {
        writer.deleteItemFromDatabase(item(1), "package")
        data.clear(forReload = true)
        dispatch()
        verify(workspace, never()).removeWorkspaceItem(view)
        assertOccupied()
    }

    @Test
    fun twoPromotionsBeforeMainThenPlainWidgetKeepOneOccupiedSlot() = queuedHome {
        view.showMember(3)
        writer.deleteItemFromDatabase(item(1), "package")
        writer.deleteItemFromDatabase(item(2), "provider")
        assertPromoted(3)
        assertOccupied()
        dispatch()
        assertThat(view.tag).isSameInstanceAs(item(3))
        assertThat(view.id).isEqualTo(3)
        assertThat(view.members[view.shownIndex]).isSameInstanceAs(item(4))
        dispatch()
        writer.deleteItemFromDatabase(item(3), "id removed")
        assertOccupied()
        dispatch()
        val plain = container.getChildAt(0)
        assertThat(plain).isInstanceOf(LauncherAppWidgetHostView::class.java)
        assertThat(plain).isNotInstanceOf(WidgetStackView::class.java)
        assertThat(plain.tag).isSameInstanceAs(item(4))
        assertThat(plain.id).isEqualTo(4)
        assertThat(container.childCount).isEqualTo(1)
        verify(layout, never()).removeView(any())
        assertOccupied()
    }

    @Test
    fun lastRemovalBeforeFirstCallbackFreesSlotOnce() = queuedHome {
        for (id in 1..4) writer.deleteItemFromDatabase(item(id), "removed")
        assertOccupied()
        repeat(4) { dispatch() }
        verify(workspace).removeWorkspaceItem(view)
        assertThat(container.childCount).isEqualTo(0)
        assertThat(grid.isRegionVacant(1, 2, 3, 4)).isTrue()
    }

    @Test
    fun removeDuringDragCancelsAndReattachesBeforeRebind() = queuedHome {
        dragging = true
        val obj =
            mock<DropTarget.DragObject>().apply {
                dragInfo = item(1)
                dragView = mock()
            }
        whenever(obj.dragView.contentViewParent).thenReturn(children)
        whenever(children.parent).thenReturn(layout)
        whenever(launcher.workspaceSelection.isActive).thenReturn(true)
        whenever(launcher.isInState(com.android.launcher3.LauncherState.EDIT_MODE)).thenReturn(true)
        fun field(name: String, value: Any) {
            Workspace::class.java.getDeclaredField(name).apply {
                isAccessible = true
                set(workspace, value)
            }
        }
        field("mDragInfo", workspace.dragInfo)
        field("mPagesToCompact", android.util.ArraySet<CellLayout>())
        field(
            "mStatsLogManager",
            mock<com.android.launcher3.logging.StatsLogManager>(
                defaultAnswer = org.mockito.Mockito.RETURNS_DEEP_STUBS
            ),
        )
        doCallRealMethod().whenever(workspace).onDragStart(any(), any())
        val options =
            com.android.launcher3.dragndrop.DragOptions().apply { isAccessibleDrag = true }
        doAnswer { grid.markCells(1, 2, 3, 4, false) }
            .whenever(layout)
            .markCellsAsUnoccupiedForView(view)
        workspace.onDragStart(obj, options)
        // As for a plain widget, so that the preview can use the cells the stack leaves.
        verify(layout).markCellsAsUnoccupiedForView(view)
        writer.deleteItemFromDatabase(item(1), "package")
        dispatch()
        verify(drag).cancelDrag()
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertOccupied()
    }

    @Test
    fun preDragCancellationRestoresVisibilityAndTheOriginalParent() = queuedHome {
        val preDrag = mock<com.android.launcher3.dragndrop.DragView>()
        val parent = View::class.java.getDeclaredField("mParent").apply { isAccessible = true }
        whenever(drag.isInPreDrag).thenReturn(true)
        dragging = true
        view.visibility = View.INVISIBLE
        parent.set(view, preDrag)
        doAnswer { parent.set(view, container) }.whenever(preDrag).detachContentView(true)
        writer.deleteItemFromDatabase(item(1), "removed")
        dispatch()
        verify(preDrag).detachContentView(true)
        verify(drag).cancelDrag()
        assertThat(view.parent).isSameInstanceAs(container)
        assertThat(view.visibility).isEqualTo(View.VISIBLE)
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertOccupied()
    }

    @Test
    fun dropFinishingBeforeRebindMovesOnlyTheSurvivorEvenAfterTwoPromotions() = queuedHome {
        val old = item(1)
        writer.deleteItemFromDatabase(old, "package")
        writer.deleteItemFromDatabase(item(2), "package")
        writer.modifyItemInDatabase(old, CONTAINER_DESKTOP, 9, 5, 3, 3, 4)
        dispatch()
        assertThat(view.tag).isSameInstanceAs(item(3))
        assertThat(item(3).cellX).isEqualTo(5)
        val stored = rows()
        assertThat(stored.keys).containsExactly(3, 4, 5, 6, 7)
        assertThat(stored.getValue(3).getAsInteger(SCREEN)).isEqualTo(9)
        assertThat(stored.getValue(3).getAsInteger(APPWIDGET_ID)).isEqualTo(103)
        assertThat(stored.getValue(3).getAsInteger(OPTIONS)).isEqualTo(9)
    }

    @Test
    fun staleResizeCannotChangeTheSuccessorsFootprint() = queuedHome {
        val old = item(1)
        writer.deleteItemFromDatabase(old, "removed")
        val before = rows()
        writer.modifyItemInDatabase(old, CONTAINER_DESKTOP, 1, 1, 2, 4, 5)
        assertThat(rows()).isEqualTo(before)
        assertThat(loader).hasSize(1)
        dispatch()
        assertThat(view.tag).isSameInstanceAs(item(2))
        loader.removeFirst().invoke()
        assertThat(item(2).spanX).isEqualTo(3)
        assertOccupied()
    }

    @Test
    fun failedCommitQueuesRepairWithoutPublishingPromotion() = queuedHome {
        db.execSQL(
            """CREATE TABLE child (owner INTEGER REFERENCES $TABLE_NAME($_ID)
            DEFERRABLE INITIALLY DEFERRED)"""
        )
        db.execSQL("INSERT INTO child VALUES (1)")
        val old = item(1)
        writer.deleteItemFromDatabase(old, "removed")
        assertThat(main).isEmpty()
        assertThat(view.tag).isSameInstanceAs(old)
        assertThat(old.placementSuccessor).isNull()
        assertThat(item(2).container).isEqualTo(1)
        assertOccupied()
        loader.removeFirst().invoke()
        dispatch()
        assertThat(view.tag).isSameInstanceAs(item(1))
        assertThat(rows().keys).containsExactly(1, 2, 3, 4, 5, 6, 7)
        assertOccupied()
    }

    @Test
    fun addingAnAppBeforePromotionBindsUsesTheNewAnchorAndIgnoresUnrelatedOverlap() = queuedHome {
        // Make the first vacancy on page 1 the stack's exact slot if promotion ever drops it.
        db.execSQL(
            "UPDATE $TABLE_NAME SET $SCREEN=1,$CELLX=0,$CELLY=0,$SPANX=10,$SPANY=2 WHERE $_ID=7"
        )
        db.execSQL("UPDATE $TABLE_NAME SET $SCREEN=1,$CELLX=0,$CELLY=2,$SPANX=1 WHERE $_ID=5")
        load()
        writer.deleteItemFromDatabase(item(1), "package")
        assertPromoted(2)
        // A damaged, unrelated footprint already overlaps a second promoted widget.
        writer.deleteItemFromDatabase(item(5), "package")
        val collision =
            ContentValues(rows().getValue(6)).apply {
                put(_ID, 21)
                put(APPWIDGET_ID, 121)
            }
        db.insertOrThrow(TABLE_NAME, null, collision)
        val provider =
            ModelProxyProvider(this@WidgetStackWriterTest.app, model, controller, direct, mock())
        assertThat(provider.updateItems(ContentValues().apply { put(SCREEN, 1) }, "$_ID=7", null))
            .isEqualTo(1)
        val component = this@WidgetStackWriterTest.app.appComponent
        val state = mock<LauncherAppState>()
        val prefs = mock<LauncherPrefs>()
        whenever(component.launcherAppState).thenReturn(state)
        whenever(state.model).thenReturn(model)
        whenever(component.launcherPrefs).thenReturn(prefs)
        whenever(prefs.get(LauncherPrefs.HOME_PAGES)).thenReturn("")
        val idp =
            mock<InvariantDeviceProfile>(defaultAnswer = org.mockito.Mockito.RETURNS_DEEP_STUBS)
        idp.numColumns = 10
        idp.numRows = 8
        val ctx = this@WidgetStackWriterTest.app
        val finder = WorkspaceItemSpaceFinder(ctx, data, idp, model)
        val task = mock<ModelTaskController>()
        whenever(task.getModelWriter()).thenReturn(writer)
        whenever(task.context).thenReturn(ctx)
        whenever(controller.insert(any())).thenAnswer {
            db.insertOrThrow(TABLE_NAME, null, it.getArgument(0)).toInt()
        }
        val added =
            WorkspaceItemInfo().apply {
                id = 20
                title = "New"
                intent = Intent().setComponent(ComponentName("new.app", "Home"))
            }
        AddWorkspaceItemsTask(listOf(java.util.function.Supplier<ItemInfo> { added }), finder)
            .execute(task, data, mock())
        assertThat(added.screenId).isEqualTo(1)
        assertThat(added.cellX).isEqualTo(4)
        assertThat(added.cellY).isEqualTo(2)
        assertThat(rows().getValue(20).getAsInteger(CELLX)).isEqualTo(4)
        assertThat(data.itemsIdMap[20]).isSameInstanceAs(added)
        dispatch()
        assertOccupied()
    }

    @Test
    fun promotionClosesOnlyTheStacksPopupAndFrame() = queuedHome {
        val (popup, frame) = openControls(view)
        writer.deleteItemFromDatabase(item(1), "removed")
        dispatch()
        verify(frame).close(false)
        verify(popup).close(false)
        assertThat(view.tag).isSameInstanceAs(item(2))
        assertOccupied()
    }

    @Test
    fun profileChangesKeepSelectionAndLeavePlainWidgetsAlone() = queuedHome {
        val initializer = mock<ModelInitializer>()
        doCallRealMethod().whenever(initializer).handleUserEvent(any(), any())
        val profile =
            com.android.launcher3.util.UserIconInfo(
                item(1).user,
                com.android.users.UserType.WORK,
                10,
            )
        val active = com.android.launcher3.pm.UserCache.CachedUserInfo(profile, true, false)
        val locked = active.copy(isUnlocked = false)
        val paused = active.copy(isQuietModeEnabled = true)
        val task = mock<ModelTaskController>()
        doAnswer {
                val updates = it.getArgument<List<ItemInfo>>(0)
                assertThat(updates.map { row -> row.id }).containsExactly(1, 2, 3, 4, 5, 6)
                main.add { callbacks.refreshWidgetStacks(updates) }
                Unit
            }
            .whenever(task)
            .bindUpdatedWorkspaceItems(any())
        doAnswer {
                val update = it.getArgument<LauncherModel.ModelUpdateTask>(0)
                if (
                    update !is com.android.launcher3.model.tasks.UserLockStateChangedTask &&
                        update !is com.android.launcher3.model.tasks.UserAvailabilityChangedTask
                )
                    update.execute(task, data, mock())
                Unit
            }
            .whenever(model)
            .enqueueModelUpdateTask(any())
        view.showMember(2)
        for ((from, to) in listOf(active, locked, active, paused, active).zipWithNext()) {
            initializer.handleUserEvent(
                model,
                com.android.launcher3.pm.UserCache.UserChangeEvent(from, to),
            )
            dispatch()
            assertThat(item(3).deferWidgetRestore).isEqualTo(to != active)
            assertThat(item(7).deferWidgetRestore).isFalse()
            assertThat(view.shownIndex).isEqualTo(2)
        }

        val row = item(3)
        row.restoreStatus =
            LauncherAppWidgetInfo.FLAG_PROVIDER_NOT_READY or LauncherAppWidgetInfo.FLAG_ID_NOT_VALID
        val state = mock<LauncherAppState>()
        LauncherAppState.INSTANCE = mock()
        whenever(LauncherAppState.INSTANCE[any()]).thenReturn(state)
        val available = mock<LauncherAppWidgetProviderInfo>()
        available.provider = row.providerName
        val allocator = mock<LauncherWidgetHolder>()
        whenever(allocator.allocateAppWidgetId()).thenReturn(203)
        org.mockito.Mockito.mockStatic(LauncherWidgetHolder::class.java).use { factory ->
            factory
                .`when`<LauncherWidgetHolder> { LauncherWidgetHolder.newInstance(any()) }
                .thenReturn(allocator)
            org.mockito.Mockito.mockConstruction(WidgetManagerHelper::class.java) { helper, _ ->
                    whenever(helper.findProvider(any(), any())).thenReturn(available)
                    whenever(helper.bindAppWidgetIdIfAllowed(eq(203), eq(available), anyOrNull()))
                        .thenReturn(true)
                }
                .use {
                    restoring = WidgetInflater(container.context, false)
                    initializer.handleUserEvent(
                        model,
                        com.android.launcher3.pm.UserCache.UserChangeEvent(active, locked),
                    )
                    dispatch()
                    val pending = view.shownHost
                    assertThat(pending).isInstanceOf(PendingAppWidgetHostView::class.java)
                    initializer.handleUserEvent(
                        model,
                        com.android.launcher3.pm.UserCache.UserChangeEvent(locked, active),
                    )
                    dispatch()
                    assertThat(view.shownHost).isNotSameInstanceAs(pending)
                    assertThat(view.shownHost).isNotInstanceOf(PendingAppWidgetHostView::class.java)
                    assertThat(view.shownHost?.appWidgetId).isEqualTo(203)
                    assertThat(view.shownHost?.tag).isSameInstanceAs(row)
                }
        }
    }

    @Test
    fun providerUpdateRebindsOnlyChangedPage() = queuedHome {
        view.showMember(1)
        val old = view.viewForId(102)
        val other = view.viewForId(101)
        val task = mock<ModelTaskController>()
        doAnswer {
                val updates = it.getArgument<List<ItemInfo>>(0)
                main.add { callbacks.refreshWidgetStacks(updates) }
                Unit
            }
            .whenever(task)
            .bindUpdatedWorkspaceItems(any())
        WidgetFeaturesUpdateTask(102, mock()).execute(task, data, mock())
        dispatch()
        assertThat(view.shownIndex).isEqualTo(1)
        assertThat(view.viewForId(102)).isNotSameInstanceAs(old)
        assertThat(view.viewForId(101)).isSameInstanceAs(other)
        WidgetFeaturesUpdateTask(107, mock()).execute(task, data, mock())
        assertThat(main).isEmpty()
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
    fun externalLoadDuringPromotingCommitDrainsInstallQueueOnlyOnce() {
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
        // Simulate an independent loader that skipped the first install task.
        load("external")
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
        useWidgetStores()
        val holder = mock<LauncherWidgetHolder>()
        whenever(model.widgetStackMembers(any())).thenAnswer {
            val anchor = it.getArgument<LauncherAppWidgetInfo>(0)
            data.itemsIdMap.widgetStacks[anchor.id].orEmpty().map(::item)
        }
        val before = rows()
        repeat(2) { attempt ->
            val items =
                WorkspaceSelectionActions.withStackMembers(listOf(item(1), item(7)), model)!!
            val token = WorkspaceSelectionActions.prepareRemoval(undo, items, holder)
            verifyNoInteractions(holder)
            assertThat(rows()).isEqualTo(before)
            if (attempt == 0) undo.abort(token) else undo.commit(token)
        }
        for (id in listOf(101, 102, 103, 104, 107)) verify(holder).deleteAppWidgetId(id)
        verifyNoMoreInteractions(holder)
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
    fun explicitAnchorOnlyBatchPromotesWithoutReload() {
        val token =
            WorkspaceSelectionActions.prepareRemoval(undo, listOf(item(1), item(5), item(7)))
        assertThat(reloads).isEmpty()
        undo.commit(token)
        assertThat(reloads).isEmpty()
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
        // The write asks before the undo does, and both share one reload.
        assertThat(reloads).containsExactly("Undo", "Write after reload").inOrder()
        assertThat(rows()).doesNotContainKey(7)
        assertThat(data.itemsIdMap[7]).isNull()
        assertThat(item(2).container).isEqualTo(1)
    }

    @Test
    fun removalOfARowThatIsAlreadyGoneDoesNotRebind() {
        undo.begin()
        undo.deleteItem(item(7), "launcher")
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID = 7")
        load("external")
        undo.commit()
        assertThat(rows()).doesNotContainKey(7)
        assertThat(reloads).isEmpty()
    }

    @Test
    fun removalThatFailsBeforeItsFirstWriteIsRepaired() {
        val before = rows()
        val items = listOf(item(7))
        val write = ModelWriter.PendingRemovals(items) { throw SQLiteException("disk I/O error") }
        writer.suspendWrites()
        writer.resumeWrites(write, false)
        assertThat(rows()).isEqualTo(before)
        assertThat(reloads).containsExactly(WriteReloads.REPAIR)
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
    fun appRemovalThenTimeoutDrainsQueuedWritesWithoutReload() {
        val token = WorkspaceSelectionActions.prepareRemoval(undo, listOf(item(5), item(7)))
        writer.updateItemInDatabase(item(3).apply { options = 13 })
        writer().deleteItemsFromDatabase(Predicate { it?.id == 1 }, "package")
        assertThat(reloads).isEmpty()
        undo.commit(token)
        assertThat(reloads).isEmpty()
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
        assertThat(reloads).isEmpty()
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
        assertThat(reloads).isEmpty()
        writer().deleteItemFromDatabase(item(1), "later")
        assertThat(reloads).isEmpty()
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
        assertThat(reloads).containsExactly("Undo")
        assertPromoted(2)
    }

    private val target = Cells(1, 1, 2, 4, 3)

    private fun resize(
        anchor: LauncherAppWidgetInfo = item(1),
        to: Cells = target,
        moved: Map<ItemInfo, Cells> = emptyMap(),
        store: String = "home.db",
        narrow: Int = -1,
        free: Point? = null,
    ) {
        val providers = mock<WidgetManagerHelper>()
        configureProviders(providers, narrow)
        val guard = writer.resizeGuard()
        val positions = guard.capture(moved.keys + anchor)
        writer.scheduleTransaction {
            (it as ModelWriter.TransactionContextImpl).resizeWidgetStack(
                anchor,
                store,
                3,
                4,
                to,
                moved,
                guard,
                positions,
                providers,
                free,
            )
        }
    }

    private fun configureProviders(providers: WidgetManagerHelper, narrow: Int) {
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
    }

    private val pushed = Cells(1, 6, 2, 3, 4)

    private fun queuedResize(
        narrow: Int = -1,
        block: QueuedHome.(ModelWriter, ArrayDeque<Runnable>) -> Unit,
    ) {
        db.execSQL("UPDATE $TABLE_NAME SET $SCREEN=1,$CELLX=4 WHERE $_ID=7")
        db.execSQL(
            "UPDATE $TABLE_NAME SET $CONTAINER=$CONTAINER_DESKTOP,$SPANX=1,$SPANY=1 " +
                "WHERE $_ID=6"
        )
        load()
        queuedHome {
            val queue = ArrayDeque<Runnable>()
            val queued =
                ModelWriter(
                    app,
                    model,
                    data,
                    CellPosMapper.DEFAULT,
                    ModelTask,
                    notifier,
                    null,
                    Executor { queue.add(it) },
                )
            org.mockito.Mockito.mockConstruction(WidgetManagerHelper::class.java) { helper, _ ->
                    configureProviders(helper, narrow)
                }
                .use {
                    block(queued, queue)
                    assertThat(queue).isEmpty()
                }
        }
    }

    private fun assertReload(expected: Map<Int, ContentValues>, vararg places: Pair<Int, Cells>) {
        val columns = listOf(SCREEN, CELLX, CELLY, SPANX, SPANY)
        fun placement(info: ItemInfo) =
            listOf(info.screenId, info.cellX, info.cellY, info.spanX, info.spanY)
        val stored = rows()
        val destinations = places.toMap()
        assertThat(stored.keys).isEqualTo(expected.keys)
        for ((id, row) in expected) {
            val actual = stored.getValue(id)
            val place = destinations[id]
            val cells =
                if (place == null) columns.map { row.getAsInteger(it) }
                else with(place) { listOf(page, x, y, spanX, spanY) }
            assertThat(placement(item(id))).isEqualTo(cells)
            assertThat(columns.map { actual.getAsInteger(it) }).isEqualTo(cells)
            for (key in row.keySet() - columns) assertThat(actual[key]).isEqualTo(row[key])
        }
        load()
        assertThat(rows()).isEqualTo(stored)
        for ((id, row) in stored) {
            assertThat(placement(item(id))).isEqualTo(columns.map { row.getAsInteger(it) })
            assertThat(item(id).container).isEqualTo(row.getAsInteger(CONTAINER))
            assertThat(item(id).options).isEqualTo(row.getAsInteger(OPTIONS))
            assertThat(item(id).appWidgetId).isEqualTo(row.getAsInteger(APPWIDGET_ID))
        }
    }

    @Test
    fun displacedRowMovesAgainBeforeResizeRuns() = queuedResize { queued, queue ->
        val before = rows()
        val session = view.beginResize(model, StackSize(3, 4, emptyList()))
        session.commit(queued, target, mapOf(item(7) to pushed))
        queued.moveItemInDatabase(item(7), CONTAINER_DESKTOP, 2, 2, 1)
        queue.removeFirst().run()
        assertThat(rows().getValue(7).getAsInteger(CELLX)).isEqualTo(pushed.x)
        assertThat(item(7).screenId).isEqualTo(2)
        queue.removeFirst().run()
        assertReload(before, 1 to target, 7 to Cells(2, 2, 1, 3, 4))
    }

    @Test
    fun anchorMovesAgainBeforeResizeRuns() = queuedResize { queued, queue ->
        val before = rows()
        val session = view.beginResize(model, StackSize(3, 4, emptyList()))
        session.commit(queued, target, mapOf(item(7) to pushed))
        queued.moveItemInDatabase(item(1), CONTAINER_DESKTOP, 2, 2, 1)
        queue.removeFirst().run()
        assertThat(rows().getValue(1).getAsInteger(SCREEN)).isEqualTo(1)
        assertThat(item(1).screenId).isEqualTo(2)
        assertThat(item(1).spanX).isEqualTo(target.spanX)
        queue.removeFirst().run()
        assertReload(before, 1 to Cells(2, 2, 1, 4, 3), 7 to pushed)
    }

    @Test
    fun refusedResizeCannotLeavePlainDropOverTheOriginalRow() =
        queuedResize(101) { queued, queue ->
            val before = rows()
            val session = view.beginResize(model, StackSize(3, 4, emptyList()))
            session.commit(queued, target, mapOf(item(7) to pushed))
            // Column 5 is free in the preview, but still occupied if the provider refuses width 4.
            queued.moveItemInDatabase(item(6), CONTAINER_DESKTOP, 1, 5, 2)
            queue.removeFirst().run()
            queue.removeFirst().run()
            assertThat(rows()).isEqualTo(before)
            assertThat(loader).isNotEmpty()
            while (loader.isNotEmpty()) loader.removeFirst().invoke()
            assertReload(before)
        }

    @Test
    fun twoQueuedResizesPublishBothFinalDestinations() = queuedResize { queued, queue ->
        val before = rows()
        val session = view.beginResize(model, StackSize(3, 4, emptyList()))
        val next = Cells(1, 0, 1, 5, 3)
        val other = pushed.copy(x = 7)
        session.commit(queued, target.copy(x = 2), mapOf(item(7) to pushed))
        session.commit(queued, next, mapOf(item(7) to other))
        queue.removeFirst().run()
        assertThat(item(1).cellX).isEqualTo(2)
        assertThat(item(7).cellX).isEqualTo(6)
        queue.removeFirst().run()
        assertReload(before, 1 to next, 7 to other)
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
    fun resizeStoresTheFreePlaceWithTheSize() {
        resize(free = Point(1234, 567))
        load()
        assertThat(item(1).spanX).isEqualTo(4)
        assertThat(item(1).freeX).isEqualTo(1234)
        assertThat(item(1).freeY).isEqualTo(567)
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
