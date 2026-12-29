// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.app.Activity.RESULT_CANCELED
import android.app.Activity.RESULT_OK
import android.appwidget.AppWidgetProviderInfo.*
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.SparseArray
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.CellLayout
import com.android.launcher3.InMemoryLauncherPrefs
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherApplication
import com.android.launcher3.LauncherConstants.ActivityCodes.*
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.LauncherState
import com.android.launcher3.UndoDeleteController
import com.android.launcher3.Workspace
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.celllayout.CellPosMapper
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.BgDataModel.ModificationSource.ModelTask
import com.android.launcher3.model.DatabaseHelper
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.ModelWriter
import com.android.launcher3.model.StackAddResult
import com.android.launcher3.model.StackAddResult.*
import com.android.launcher3.model.WidgetStackRows
import com.android.launcher3.model.WidgetSwap
import com.android.launcher3.model.WriteReloads
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.repository.HomeScreenRepository
import com.android.launcher3.util.LauncherBindableItemsContainer.ItemOperator
import com.android.launcher3.widget.custom.CustomWidgetManager
import com.android.launcher3.widgetpicker.WidgetPickerConfig
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.*

@RunWith(AndroidJUnit4::class)
class WidgetStackAddControllerTest {
    @get:Rule val folder = TemporaryFolder()
    private val app = mock<LauncherApplication>()
    private val prefs = InMemoryLauncherPrefs(app)
    private val model = mock<LauncherModel>()
    private val repo = HomeScreenRepository()
    private val data = BgDataModel(mock(), { repo }, mock(), mock())
    private val pages = WidgetStackPages()
    private val helper = mock<DatabaseHelper>()
    private val stores = ModelDbController(app, mock(), prefs, mock(), mock(), mock())
    private val launcher = mock<Launcher>()
    private val workspace = mock<Workspace<*>>()
    private val holder = mock<LauncherWidgetHolder>()
    private val host = mock<WidgetReplaceController.Host>()
    private var replacement = WidgetReplaceController(host)
    private var undoReplacement: () -> Unit = { error("No offer") }
    private val manager = mock<WidgetManagerHelper>()
    private val queue = ArrayDeque<Runnable>()
    private val main = ArrayDeque<Runnable>()
    private val executor = Executor { queue.add(it) }
    private val writer =
        ModelWriter(app, model, data, CellPosMapper.DEFAULT, ModelTask, mock(), null, executor)
    private val results = mutableListOf<StackAddResult>()
    private val places = mutableListOf<StackSheetState>()
    private var onEnded: () -> Unit = {}
    private val sheets = mock<WidgetStackRestore>()
    private val views = mutableMapOf<Int, LauncherAppWidgetHostView>()
    private val next = provider(8)
    private val providers =
        (1..7).associate { 100 + it to provider(it) }.toMutableMap().apply { put(108, next) }
    private lateinit var db: SQLiteDatabase
    private lateinit var controller: WidgetStackAddController
    private lateinit var undo: UndoDeleteController
    private val pending
        get() = prefs.get(LauncherPrefs.PENDING_WIDGET_ID)

    private val other
        get() = app.getDatabasePath(WorkspaceFreeMode.otherDbName("home.db"))

    private val anchor
        get() = row(1)

    private val source
        get() = row(7)

    private fun provider(id: Int) =
        object : LauncherAppWidgetProviderInfo() {
            init {
                provider = ComponentName("pkg", "W$id")
                providerInfo =
                    ActivityInfo().apply {
                        applicationInfo = ApplicationInfo().apply { uid = Process.myUid() }
                    }
                spanX = 3
                spanY = 4
                minSpanX = 1
                minSpanY = 2
                maxSpanX = 6
                maxSpanY = 6
                resizeMode = RESIZE_BOTH
            }
        }

    private fun newController(ui: Executor = Executor { main.add(it) }) =
        WidgetStackAddController(launcher, executor, ui, { prefs }, { true }, host, { manager })

    @Before
    fun setup() {
        db = SQLiteDatabase.openOrCreateDatabase(folder.root.resolve("writer.db"), null)
        addTableToDb(db, 0, false)
        val component = mock<LauncherAppComponent>()
        val users = mock<com.android.launcher3.pm.UserCache>()
        whenever(app.applicationContext).thenReturn(app)
        whenever(app.appComponent).thenReturn(component)
        whenever(component.userCache).thenReturn(users)
        whenever(app.getDatabasePath(any())).thenAnswer {
            folder.root.resolve(it.getArgument<String>(0))
        }
        assertThat(prefs.get(LauncherPrefs.WIDGET_STACKS)).isFalse()
        prefs.putSync(LauncherPrefs.DB_FILE.to("home.db"), LauncherPrefs.WIDGET_STACKS.to(true))
        whenever(helper.databaseName).thenReturn("home.db")
        whenever(helper.writableDatabase).thenReturn(db)
        whenever(helper.readableDatabase).thenReturn(db)
        whenever(helper.generateNewItemId()).thenReturn(8)
        whenever(helper.insertAndCheck(any(), any())).thenAnswer {
            check(db.inTransaction())
            db.insertOrThrow(TABLE_NAME, null, it.getArgument(1)).toInt()
        }
        whenever(helper.newLauncherWidgetHolder()).thenReturn(holder)
        doCallRealMethod().whenever(helper).removeGhostWidgets(any(), any())
        ModelDbController::class.java.getDeclaredField("openHelper").apply {
            isAccessible = true
            set(stores, helper)
        }
        whenever(model.modelDbController).thenReturn(stores)
        whenever(model.isModelLoaded()).thenReturn(true)
        whenever(model.widgetStackPages).thenReturn(pages)
        val reloads = WriteReloads(model, data, { 0L }, executor)
        whenever(model.writeReloads).thenReturn(reloads)
        whenever(model.reloadIfActive(any())).thenReturn(CompletableFuture.completedFuture(Unit))
        LauncherModel::class.java.getDeclaredField("mBgDataModel").apply {
            isAccessible = true
            set(model, data)
        }
        doCallRealMethod().whenever(model).stackRows(any())
        doCallRealMethod().whenever(model).widgetStackMembers(any())
        whenever(launcher.model).thenReturn(model)
        whenever(launcher.widgetStackRestore).thenReturn(sheets)
        doAnswer {
                onEnded()
                places.add(it.getArgument(0))
                results.add(it.getArgument(1))
            }
            .whenever(sheets)
            .onAdditionEnded(any(), any())
        whenever(launcher.modelWriter).thenReturn(writer)
        whenever(launcher.appWidgetHolder).thenReturn(holder)
        whenever(launcher.workspace).thenReturn(workspace)
        whenever(launcher.packageName).thenReturn("test")
        val userManager = mock<UserManager>()
        whenever(userManager.userProfiles)
            .thenReturn(listOf(Process.myUserHandle(), UserHandle.of(10)))
        whenever(launcher.getSystemService(UserManager::class.java)).thenReturn(userManager)
        undo = UndoDeleteController(launcher) {}
        whenever(launcher.undoDeleteController).thenReturn(undo)
        whenever(workspace.getViewByItemId(any())).thenAnswer { views[it.getArgument<Int>(0)] }
        whenever(workspace.mapOverItems(any())).thenAnswer {
            val op = it.getArgument<ItemOperator>(0)
            views.values.forEach { view -> op.evaluate(view.tag as ItemInfo, view) }
            null
        }
        whenever(launcher.widgetReplaceController).thenAnswer { replacement }
        whenever(host.pendingId).thenAnswer { stores.activePendingWidgetId }
        whenever(host.store).thenAnswer { stores.openStoreName }
        whenever(host.isEditAllowed).thenReturn(true)
        whenever(host.findWidget(any())).thenAnswer { data.itemsIdMap[it.getArgument<Int>(0)] }
        doAnswer { it.getArgument<() -> Unit>(0).invoke() }.whenever(host).runWhenBackHome(any())
        whenever(host.bind(any(), any(), any(), any())).thenReturn(true)
        whenever(host.boundProvider(any(), any())).thenAnswer { providers[it.getArgument<Int>(0)] }
        whenever(manager.findProvider(any(), any())).thenReturn(next)
        whenever(manager.getLauncherAppWidgetInfo(any(), any())).thenAnswer {
            providers[it.getArgument<Int>(0)]
        }
        whenever(holder.appWidgetIds).thenReturn(intArrayOf(101, 107))
        whenever(holder.allocateAppWidgetId()).thenReturn(108)
        doAnswer {
                check(!db.inTransaction())
                null
            }
            .whenever(holder)
            .deleteAppWidgetId(any())
        insert(1)
        insert(7)
        load()
        controller = newController()
    }

    @After fun close() = db.close()

    private fun insert(id: Int, parent: Int = CONTAINER_DESKTOP, index: Int = 0) {
        val options = (index shl WidgetStackRows.POSITION_MASK.countTrailingZeroBits()) or 9
        db.execSQL(
            """INSERT INTO $TABLE_NAME
            ($_ID,$CONTAINER,$ITEM_TYPE,$SCREEN,$CELLX,$CELLY,$SPANX,$SPANY,$RANK,
            $FREEX,$FREEY,$FREE_SCALE,$FREE_ROTATION,$APPWIDGET_ID,$APPWIDGET_PROVIDER,
            $OPTIONS,$INTENT,$RESTORED,$APPWIDGET_SOURCE) VALUES
            ($id,$parent,$ITEM_TYPE_APPWIDGET,$id,1,2,3,4,5,17,29,1.25,23.5,
            ${100+id},'pkg/W$id',$options,'setup',0,12)"""
        )
    }

    private fun rows() =
        stores.writerTable().query(null, sortOrder = _ID) {
            buildMap {
                while (moveToNext()) {
                    val values = ContentValues()
                    DatabaseUtils.cursorRowToContentValues(this@query, values)
                    put(values.getAsInteger(_ID), values)
                }
            }
        }

    private fun row(id: Int) = data.itemsIdMap[id] as LauncherAppWidgetInfo

    private fun load() {
        val items = SparseArray<ItemInfo>()
        for ((id, values) in rows()) {
            val row =
                LauncherAppWidgetInfo(
                    values.getAsInteger(APPWIDGET_ID),
                    ComponentName.unflattenFromString(values.getAsString(APPWIDGET_PROVIDER)),
                )
            row.id = id
            row.readFromValues(values)
            row.options = values.getAsInteger(OPTIONS)
            row.restoreStatus = values.getAsInteger(RESTORED)
            items.put(id, row)
        }
        data.dataLoadComplete(items, "reload")
        views.clear()
        for (item in data.itemsIdMap) {
            val group = model.stackRows(item.id) ?: continue
            val view =
                if (group.size == 1) mock<LauncherAppWidgetHostView>()
                else mock<WidgetStackView>().also { whenever(it.members).thenReturn(group) }
            whenever(view.tag).thenReturn(item)
            views[item.id] = view
        }
    }

    private fun drain() {
        while (queue.isNotEmpty() || main.isNotEmpty()) {
            while (queue.isNotEmpty()) queue.removeFirst().run()
            while (main.isNotEmpty()) main.removeFirst().run()
        }
    }

    private fun add() = controller.addFromPage(anchor, source)

    private fun pick() = controller.addFromPicker(anchor)

    private fun select() {
        controller.onActivityResult(
            REQUEST_STACK_PICK,
            RESULT_OK,
            Intent()
                .putExtra(Intent.EXTRA_COMPONENT_NAME, next.provider)
                .putExtra(Intent.EXTRA_USER, Process.myUserHandle()),
        )
    }

    private fun recreate() {
        assertThat(model.stackEditPending).isFalse()
        val state = Bundle()
        controller.save(state)
        controller.onDestroy()
        controller = newController()
        assertThat(controller.restore(state)).isTrue()
    }

    @Test
    fun additionLocksOtherLaunchersUntilCallbackReturns() {
        val before = rows()
        val other = newController()
        onEnded = { assertThat(model.stackEditPending).isTrue() }
        add()
        assertThat(model.stackEditPending).isTrue()
        assertThat(other.canAdd(anchor)).isEqualTo(Busy)
        assertThat(rows()).isEqualTo(before)
        queue.removeFirst().run()
        assertThat(model.stackEditPending).isTrue()
        assertThat(other.canAdd(anchor)).isEqualTo(Busy)
        main.removeFirst().run()
        assertThat(model.stackEditPending).isFalse()
        assertThat(results).containsExactly(Done)
        val stored = rows()
        load()
        assertThat(rows()).isEqualTo(stored)
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(7)
    }

    @Test
    fun destroyedOwnerReleasesAfterCommitAcrossReload() {
        add()
        controller.onDestroy()
        whenever(launcher.isDestroyed).thenReturn(true)
        val state = Bundle()
        controller.save(state)
        val replacement = newController()
        assertThat(replacement.restore(state)).isFalse()
        queue.removeFirst().run()
        load()
        assertThat(replacement.canAdd(anchor)).isEqualTo(Busy)
        main.removeFirst().run()
        assertThat(results).isEmpty()
        assertThat(model.stackEditPending).isFalse()
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(7)
    }

    @Test
    fun anotherEditWhileConfiguringKeepsItsLockAndGetsTheIdBack() {
        next.configure = ComponentName("pkg", "Setup")
        pick()
        select()
        assertThat(pending).isEqualTo(108)
        assertThat(model.stackEditPending).isFalse()
        model.stackEditPending = true
        controller.onActivityResult(REQUEST_STACK_CONFIGURE, RESULT_OK, null)
        drain()
        assertThat(results).containsExactly(Busy)
        assertThat(pending).isEqualTo(-1)
        verify(holder).deleteAppWidgetId(108)
        assertThat(model.stackEditPending).isTrue()
        model.stackEditPending = false
    }

    @Test
    fun pendingDropAtSubmitReturnsAllocatedId() {
        val before = rows()
        pick()
        val layout = mock<CellLayout>()
        whenever(workspace.childCount).thenReturn(1)
        whenever(workspace.getChildAt(0)).thenReturn(layout)
        whenever(layout.isDropPending).thenReturn(true)
        select()
        assertThat(model.stackEditPending).isFalse()
        drain()
        assertThat(results).containsExactly(Busy)
        assertThat(pending).isEqualTo(-1)
        verify(holder).deleteAppWidgetId(108)
        load()
        assertThat(rows()).isEqualTo(before)
    }

    @Test
    fun activeDragAndHomeEditModeRefusePageAddition() {
        val drag = mock<LauncherDragController>()
        whenever(launcher.dragController).thenReturn(drag)
        whenever(drag.isDragging).thenReturn(true)
        add()
        whenever(drag.isDragging).thenReturn(false)
        whenever(launcher.isInState(LauncherState.EDIT_MODE)).thenReturn(true)
        add()
        assertThat(results).containsExactly(Busy, Busy)
        assertThat(model.stackEditPending).isFalse()
        assertThat(queue).isEmpty()
    }

    @Test
    fun rejectedUiSchedulingStillFinishesRefusalAndReturnsId() {
        controller = newController { throw java.util.concurrent.RejectedExecutionException() }
        pick()
        select()
        providers.remove(108)
        assertThat(model.stackEditPending).isTrue()
        drain()
        assertThat(results).containsExactly(UnknownProvider)
        assertThat(model.stackEditPending).isFalse()
        assertThat(controller.isOpen).isFalse()
        assertThat(pending).isEqualTo(-1)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun rejectedSchedulingReleasesLockAndPickedId() {
        val rejecting =
            ModelWriter(
                app,
                model,
                data,
                CellPosMapper.DEFAULT,
                ModelTask,
                mock(),
                null,
                Executor { throw java.util.concurrent.RejectedExecutionException() },
            )
        whenever(launcher.modelWriter).thenReturn(rejecting)
        pick()
        select()
        drain()
        assertThat(results).containsExactly(Failed)
        assertThat(model.stackEditPending).isFalse()
        assertThat(controller.isOpen).isFalse()
        assertThat(pending).isEqualTo(-1)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun pageKeepsRowsAndSetupAndFreesOldCells() {
        whenever(host.isTwoPanels).thenReturn(true)
        val before = rows()
        assertThat(controller.pageWidgets(anchor)).containsExactly(StackCandidate(source, Allowed))
        add()
        assertThat(results).isEmpty()
        assertThat(rows()).isEqualTo(before)
        verify(host, never()).removeEmptyPages()
        drain()
        assertThat(results).containsExactly(Done)
        verify(host).removeEmptyPages()
        val expected = before.getValue(7)
        // cursorRowToContentValues reads non-blob columns with getString.
        expected.put(CONTAINER, "1")
        expected.put(
            OPTIONS,
            (9 or (1 shl WidgetStackRows.POSITION_MASK.countTrailingZeroBits())).toString(),
        )
        assertThat(rows()).isEqualTo(before)
        assertThat(undo.hasPending()).isFalse()
        assertThat(pages.selected(model.stackRows(1)!!)).isEqualTo(1)
        load()
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(7)
        assertThat(source.appWidgetId).isEqualTo(107)
        assertThat(data.itemsIdMap.filter { it.container == CONTAINER_DESKTOP })
            .containsExactly(anchor)
        verifyNoInteractions(holder)
    }

    @Test
    fun appendsAfterGapsAndSelectsLast() {
        insert(2, 1, 7)
        load()
        add()
        drain()
        assertThat(results).containsExactly(Done)
        load()
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(2, 7).inOrder()
        assertThat(pages.selected(model.stackRows(1)!!)).isEqualTo(2)
    }

    @Test
    fun checksTargetAndEveryCandidate() {
        prefs.putSync(LauncherPrefs.WIDGET_STACKS.to(false))
        assertThat(controller.canAdd(anchor)).isEqualTo(Off)
        pick()
        prefs.putSync(LauncherPrefs.WIDGET_STACKS.to(true))
        source.user = UserHandle.of(10)
        assertThat(controller.pageWidgets(anchor).single().result).isEqualTo(OtherProfile)
        add()
        source.user = anchor.user
        source.restoreStatus = LauncherAppWidgetInfo.FLAG_ID_NOT_VALID
        add()
        source.restoreStatus = 0
        source.deferWidgetRestore = true
        add()
        source.deferWidgetRestore = false
        source.appWidgetId = LauncherAppWidgetInfo.CUSTOM_WIDGET_ID
        add()
        source.appWidgetId = 107
        val info = providers.getValue(107)
        info.providerInfo.enabled = false
        add()
        info.providerInfo.enabled = true
        providers.remove(107)
        add()
        source.container = CONTAINER_HOTSEAT
        add()
        source.container = 5
        add()
        assertThat(results)
            .containsExactly(
                Off,
                OtherProfile,
                NotRestored,
                Pending,
                Custom,
                Disabled,
                UnknownProvider,
                TargetChanged,
                TargetChanged,
            )
            .inOrder()
        verifyNoInteractions(holder)
    }

    @Test
    fun noStackAsSourceAndNoSixth() {
        insert(2, 1, 1)
        insert(3, 1, 2)
        insert(4, 1, 3)
        insert(5, 1, 4)
        load()
        assertThat(controller.canAdd(anchor)).isEqualTo(Full)
        controller.addFromPage(source, anchor)
        assertThat(results).containsExactly(TargetChanged)
        assertThat(controller.pageWidgets(source)).isEmpty()
    }

    @Test
    fun nearestCanBeDefaultOutsideInterval() {
        val before = rows()
        val info = providers.getValue(107)
        info.minSpanX = 5
        info.spanX = 2
        info.spanY = 3
        info.resizeMode = RESIZE_HORIZONTAL
        add()
        providers.getValue(101).resizeMode = RESIZE_NONE
        add()
        assertThat(results).containsExactly(WrongSize(2, 3), NoCommonSize).inOrder()
        assertThat(rows()).isEqualTo(before)
    }

    @Test
    fun staleStoreAndDeletedOrReplacedTarget() {
        add()
        whenever(helper.databaseName).thenReturn("other.db")
        drain()
        whenever(helper.databaseName).thenReturn("home.db")
        add()
        db.execSQL("UPDATE $TABLE_NAME SET $APPWIDGET_ID=999 WHERE $_ID=1")
        drain()
        add()
        db.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID=1")
        drain()
        assertThat(results).containsExactly(StoreChanged, TargetChanged, TargetChanged).inOrder()
        assertThat(source.container).isEqualTo(CONTAINER_DESKTOP)
    }

    @Test
    fun changedProfileRestoreAndMembershipInStore() {
        add()
        db.execSQL("UPDATE $TABLE_NAME SET $PROFILE_ID=31 WHERE $_ID=7")
        drain()
        db.execSQL("UPDATE $TABLE_NAME SET $PROFILE_ID=0 WHERE $_ID=7")
        add()
        db.execSQL("UPDATE $TABLE_NAME SET $RESTORED=1 WHERE $_ID=7")
        drain()
        db.execSQL("UPDATE $TABLE_NAME SET $RESTORED=0 WHERE $_ID=7")
        add()
        insert(2, 1, 1)
        drain()
        assertThat(results).containsExactly(OtherProfile, NotRestored, TargetChanged).inOrder()
    }

    @Test
    fun appendAfterQueuedMovesUsesLatestDesktopRows() {
        writer.moveItemInDatabase(anchor, CONTAINER_DESKTOP, 9, 2, 2)
        writer.moveItemInDatabase(source, CONTAINER_DESKTOP, 10, 3, 1)
        add()
        assertThat(queue).hasSize(3)
        queue.removeFirst().run()
        queue.removeFirst().run()
        assertThat(rows().getValue(1).getAsInteger(SCREEN)).isEqualTo(9)
        assertThat(rows().getValue(7).getAsInteger(SCREEN)).isEqualTo(10)
        drain()
        assertThat(results).containsExactly(Done)
        load()
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(7)
        assertThat(anchor.screenId).isEqualTo(9)
        assertThat(anchor.cellX).isEqualTo(2)
        assertThat(source.appWidgetId).isEqualTo(107)
    }

    @Test
    fun movementOrResizeAfterSubmittingWins() {
        for (id in listOf(1, 7)) {
            for (width in listOf(3, 4)) {
                add()
                writer.modifyItemInDatabase(row(id), CONTAINER_DESKTOP, 10 + width, 2, 1, width, 4)
                drain()
                load()
                assertThat(row(id).screenId).isEqualTo(10 + width)
                assertThat(row(id).spanX).isEqualTo(width)
                assertThat(data.itemsIdMap.widgetStacks).isEmpty()
            }
        }
        assertThat(results)
            .containsExactly(TargetChanged, TargetChanged, TargetChanged, TargetChanged)
    }

    @Test
    fun commitsUndoBeforeSubmittingAndRefusesAnotherUndo() {
        undo.begin()
        assertThat(controller.canAdd(anchor)).isEqualTo(UndoPending)
        add()
        assertThat(undo.hasPending()).isFalse()
        undo.begin()
        drain()
        add()
        drain()
        assertThat(results).containsExactly(UndoPending, Done).inOrder()
    }

    @Test
    fun rollbackPreservesBothRowsAndSelection() {
        insert(2, 1, 7)
        load()
        val before = rows()
        db.execSQL(
            """CREATE TRIGGER fail_add BEFORE UPDATE ON $TABLE_NAME
            WHEN OLD.$_ID=7 BEGIN SELECT RAISE(ABORT,'append'); END"""
        )
        add()
        drain()
        assertThat(model.stackEditPending).isFalse()
        assertThat(results).containsExactly(Failed)
        assertThat(rows()).isEqualTo(before)
        assertThat(source.container).isEqualTo(CONTAINER_DESKTOP)
        assertThat(pages.selected(model.stackRows(1)!!)).isEqualTo(0)
    }

    @Test
    fun pickerCancelBeforeAllocation() {
        pick()
        val intent = argumentCaptor<Intent>()
        verify(launcher).startActivityForResult(intent.capture(), eq(REQUEST_STACK_PICK))
        assertThat(intent.firstValue.getIntExtra(WidgetPickerConfig.EXTRA_REPLACE_ITEM_ID, 0))
            .isEqualTo(WidgetPickerConfig.STACK_PICK)
        assertThat(intent.firstValue.getIntegerArrayListExtra("filtered_user_ids"))
            .containsExactly(10)
        controller.onActivityResult(REQUEST_STACK_PICK, RESULT_CANCELED, null)
        assertThat(results).containsExactly(Cancelled)
        verifyNoInteractions(holder)
    }

    @Test
    fun cancelPermissionReleasesOnce() {
        whenever(host.bind(any(), any(), any(), any())).thenReturn(false)
        pick()
        select()
        verify(holder).startBindFlow(launcher, 108, next, REQUEST_STACK_BIND)
        repeat(2) { controller.onActivityResult(REQUEST_STACK_BIND, RESULT_CANCELED, null) }
        drain()
        assertThat(results).containsExactly(Cancelled)
        verify(holder).deleteAppWidgetId(108)
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun cancelConfigurationAfterPermission() {
        val before = rows()
        next.configure = ComponentName("pkg", "Setup")
        whenever(host.bind(any(), any(), any(), any())).thenReturn(false)
        pick()
        select()
        controller.onActivityResult(REQUEST_STACK_BIND, RESULT_OK, null)
        verify(host).updateSize(108, 3, 4)
        verify(holder).startConfigActivity(launcher, 108, REQUEST_STACK_CONFIGURE)
        controller.onActivityResult(REQUEST_STACK_CONFIGURE, RESULT_CANCELED, null)
        drain()
        assertThat(results).containsExactly(Cancelled)
        assertThat(rows()).isEqualTo(before)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun setupResultWaitsForBindingAcrossTwoRecreations() {
        next.configure = ComponentName("pkg", "Setup")
        pick()
        select()
        whenever(launcher.isWorkspaceLoading).thenReturn(true)
        views.clear()
        controller.onActivityResult(REQUEST_STACK_CONFIGURE, RESULT_OK, null)
        recreate()
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        looper.idleFor(java.time.Duration.ofMillis(200))
        assertThat(controller.isOpen).isTrue()
        whenever(model.isModelLoaded()).thenReturn(false)
        whenever(launcher.isWorkspaceLoading).thenReturn(false)
        recreate()
        looper.idleFor(java.time.Duration.ofMillis(200))
        assertThat(controller.isOpen).isTrue()
        assertThat(pending).isEqualTo(108)
        load()
        whenever(model.isModelLoaded()).thenReturn(true)
        looper.idleFor(java.time.Duration.ofMillis(200))
        drain()
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(8)
        assertThat(pending).isEqualTo(-1)
        verify(holder, never()).deleteAppWidgetId(any())
        verify(host, never()).removeEmptyPages()
    }

    @Test
    fun missingBindingEventuallyReleasesConfiguredId() {
        next.configure = ComponentName("pkg", "Setup")
        pick()
        select()
        whenever(model.isModelLoaded()).thenReturn(false)
        controller.onActivityResult(REQUEST_STACK_CONFIGURE, RESULT_OK, null)
        recreate()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofSeconds(15))
        drain()
        assertThat(controller.isOpen).isFalse()
        assertThat(pending).isEqualTo(-1)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun recreatedAtEachExternalStep() {
        next.configure = ComponentName("pkg", "Setup")
        whenever(host.bind(any(), any(), any(), any())).thenReturn(false)
        pick()
        recreate()
        select()
        assertThat(pending).isEqualTo(108)
        recreate()
        controller.onActivityResult(REQUEST_STACK_BIND, RESULT_OK, null)
        recreate()
        controller.onActivityResult(REQUEST_STACK_CONFIGURE, RESULT_OK, null)
        drain()
        load()
        assertThat(data.itemsIdMap.widgetStacks[1]).containsExactly(8)
        assertThat(pages.selected(model.stackRows(1)!!)).isEqualTo(1)
        assertThat(pending).isEqualTo(-1)
        assertThat(results).containsExactly(Done)
        verify(holder, never()).deleteAppWidgetId(any())
    }

    @Test
    fun refusalIsToldAfterRecreationAtEachStep() {
        next.configure = ComponentName("pkg", "Setup")
        whenever(host.bind(any(), any(), any(), any())).thenReturn(false)
        pick()
        recreate()
        controller.onActivityResult(
            REQUEST_STACK_PICK,
            RESULT_OK,
            Intent()
                .putExtra(Intent.EXTRA_COMPONENT_NAME, next.provider)
                .putExtra(Intent.EXTRA_USER, UserHandle.of(10)),
        )
        assertThat(results).containsExactly(OtherProfile)

        fun bindStep() {
            pick()
            select()
        }
        fun setupStep() {
            bindStep()
            controller.onActivityResult(REQUEST_STACK_BIND, RESULT_OK, null)
        }
        for ((code, start) in
            listOf(REQUEST_STACK_BIND to ::bindStep, REQUEST_STACK_CONFIGURE to ::setupStep)) {
            results.clear()
            places.clear()
            start()
            recreate()
            anchor.screenId++
            controller.onActivityResult(code, RESULT_OK, null)
            drain()
            anchor.screenId--
            assertThat(results).containsExactly(TargetChanged)
            assertThat(places.single().store).isEqualTo("home.db")
            assertThat(places.single().ids).containsExactly(1)
            assertThat(pending).isEqualTo(-1)
        }
    }

    @Test
    fun refusalAfterDestroyIsToldByTheNextLauncher() {
        val home = mock<Launcher>()
        val homeSheets = mock<WidgetStackRestore>()
        whenever(home.model).thenReturn(model)
        whenever(home.widgetStackRestore).thenReturn(homeSheets)
        // The write runs, or the write is over and the id of the widget is given back.
        for (isWritten in listOf(false, true)) {
            pick()
            select()
            providers.remove(108)
            if (isWritten) {
                queue.removeFirst().run()
                main.removeFirst().run()
                assertThat(controller.isOpen).isFalse()
            }
            controller.onDestroy()
            whenever(launcher.isDestroyed).thenReturn(true)
            Launcher.ACTIVITY_TRACKER.handleCreate(home)
            drain()
            Launcher.ACTIVITY_TRACKER.onContextDestroyed(home)
            val order = inOrder(homeSheets)
            order.verify(homeSheets).onAdditionEnded(any(), eq(UnknownProvider))
            order.verify(homeSheets).onEditEnded()
            order.verifyNoMoreInteractions()
            clearInvocations(homeSheets)
            assertThat(results).isEmpty()
            assertThat(model.stackEditPending).isFalse()
            providers[108] = next
            whenever(launcher.isDestroyed).thenReturn(false)
            controller = newController()
        }
    }

    @Test
    fun refusalIsToldByTheNextLauncherWhileTheOldOneIsThere() {
        val home = mock<Launcher>()
        val homeSheets = mock<WidgetStackRestore>()
        whenever(home.model).thenReturn(model)
        whenever(home.widgetStackRestore).thenReturn(homeSheets)
        pick()
        select()
        providers.remove(108)
        Launcher.ACTIVITY_TRACKER.handleCreate(home)
        drain()
        Launcher.ACTIVITY_TRACKER.onContextDestroyed(home)
        verify(homeSheets).onAdditionEnded(any(), eq(UnknownProvider))
        verify(homeSheets).onEditEnded()
        assertThat(results).isEmpty()
    }

    @Test
    fun exceptionAtTheStartEndsTheAddition() {
        val before = rows()
        whenever(launcher.modelWriter).thenThrow(IllegalStateException())
        add()
        whenever(launcher.startActivityForResult(any(), any())).thenThrow(IllegalStateException())
        pick()
        assertThat(results).containsExactly(Failed, Failed)
        assertThat(controller.isOpen).isFalse()
        assertThat(model.stackEditPending).isFalse()
        assertThat(queue).isEmpty()
        assertThat(rows()).isEqualTo(before)
        doReturn(writer).whenever(launcher).modelWriter
        add()
        drain()
        assertThat(results).containsExactly(Failed, Failed, Done).inOrder()
    }

    @Test
    fun exceptionAtTheEndDoesNotHideTheResult() {
        whenever(host.bind(any(), any(), any(), any())).thenReturn(false)
        pick()
        select()
        whenever(launcher.appWidgetHolder).thenReturn(null)
        assertThrows(IllegalStateException::class.java) {
            controller.onActivityResult(REQUEST_STACK_BIND, RESULT_CANCELED, null)
        }
        assertThat(results).containsExactly(Cancelled)
        assertThat(controller.isOpen).isFalse()
    }

    @Test
    fun recreationBetweenPermissionResultAndResumeStartsSetupOnce() {
        next.configure = ComponentName("pkg", "Setup")
        whenever(host.bind(any(), any(), any(), any())).thenReturn(false)
        pick()
        select()
        doAnswer { main.add(Runnable(it.getArgument<() -> Unit>(0))) }
            .whenever(host)
            .runWhenBackHome(any())
        controller.onActivityResult(REQUEST_STACK_BIND, RESULT_OK, null)
        recreate()
        drain()
        verify(holder).startConfigActivity(launcher, 108, REQUEST_STACK_CONFIGURE)
        controller.onActivityResult(REQUEST_STACK_CONFIGURE, RESULT_CANCELED, null)
        drain()
        verify(holder).deleteAppWidgetId(108)
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun optionalSetupCommitsWithoutLaunchingConfiguration() {
        next.configure = ComponentName("pkg", "Setup")
        next.widgetFeatures = WIDGET_FEATURE_CONFIGURATION_OPTIONAL or WIDGET_FEATURE_RECONFIGURABLE
        pick()
        select()
        assertThat(pending).isEqualTo(108)
        drain()
        verify(holder, never()).startConfigActivity(any(), any(), any())
        verify(holder, never()).deleteAppWidgetId(any())
        assertThat(results).containsExactly(Done)
        assertThat(row(8).container).isEqualTo(1)
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun removedBetweenSelectionAndWrite() {
        pick()
        select()
        providers.remove(108)
        drain()
        assertThat(model.stackEditPending).isFalse()
        assertThat(results).containsExactly(UnknownProvider)
        assertThat(rows().keys).containsExactly(1, 7)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun switchedOffBeforeWrite() {
        pick()
        select()
        prefs.putSync(LauncherPrefs.WIDGET_STACKS.to(false))
        drain()
        assertThat(results).containsExactly(Off)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun lockedBeforeWrite() {
        pick()
        select()
        prefs.putSync(LauncherPrefs.WORKSPACE_LOCK.to(true))
        drain()
        prefs.putSync(LauncherPrefs.WORKSPACE_LOCK.to(false))
        assertThat(results).containsExactly(Locked)
        assertThat(rows().keys).containsExactly(1, 7)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun lockedDuringSetup() {
        pick()
        whenever(host.isEditAllowed).thenReturn(false)
        select()
        drain()
        assertThat(results).containsExactly(Locked)
        assertThat(rows().keys).containsExactly(1, 7)
    }

    @Test
    fun failureDuringInsertReleasesAfterRollback() {
        db.execSQL(
            """CREATE TRIGGER fail_insert BEFORE INSERT ON $TABLE_NAME
            BEGIN SELECT RAISE(ABORT,'insert'); END"""
        )
        pick()
        select()
        queue.removeFirst().run()
        main.removeFirst().run()
        assertThat(model.stackEditPending).isTrue()
        queue.removeFirst().run()
        assertThat(model.stackEditPending).isTrue()
        main.removeFirst().run()
        assertThat(model.stackEditPending).isFalse()
        assertThat(results).containsExactly(Failed)
        assertThat(data.itemsIdMap[8]).isNull()
        assertThat(rows().keys).containsExactly(1, 7)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun pendingSlotBlocksReplacementAndAnotherAddAtBoundary() {
        whenever(holder.appWidgetIds).thenReturn(IntArray(190), IntArray(189))
        pick()
        select()
        verify(holder, never()).allocateAppWidgetId()
        pick()
        pick()
        select()
        assertThat(stores.allocatePendingWidgetId { error("replacement overwrote pending id") })
            .isEqualTo(android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID)
        assertThat(stores.allocateStackWidgetId(holder).refusal).isEqualTo(Busy)
        assertThat(pending).isEqualTo(108)
        drain()
        verify(holder).allocateAppWidgetId()
        assertThat(results).containsExactly(IdLimit, Busy, Done).inOrder()
    }

    @Test
    fun hostCountFailureAndReplacementInProgressNeverAllocate() {
        whenever(holder.appWidgetIds).thenThrow(IllegalStateException("unavailable"))
        pick()
        select()
        stores.setPendingWidgetId(109)
        pick()
        assertThat(results).containsExactly(Failed, Busy).inOrder()
        assertThat(pending).isEqualTo(109)
        verify(holder, never()).allocateAppWidgetId()
    }

    @Test
    fun pickerRechecksTargetAndSizeBeforeAllocation() {
        pick()
        anchor.screenId++
        select()
        anchor.screenId--
        pick()
        next.spanX = 4
        next.resizeMode = RESIZE_NONE
        select()
        assertThat(results).containsExactly(TargetChanged, WrongSize(4, 4)).inOrder()
        verifyNoInteractions(holder)
    }

    @Test
    fun rechecksProviderLimitsAndCountInTransaction() {
        add()
        val info = providers.getValue(107)
        info.resizeMode = RESIZE_NONE
        info.spanX = 5
        drain()
        info.spanX = 3
        add()
        for (id in 2..5) insert(id, 1, id - 1)
        drain()
        assertThat(results).containsExactly(WrongSize(5, 4), Full).inOrder()
        assertThat(source.container).isEqualTo(CONTAINER_DESKTOP)
    }

    @Test
    fun configurationCannotCommitToChangedStore() {
        next.configure = ComponentName("pkg", "Setup")
        pick()
        select()
        whenever(host.store).thenReturn("other.db")
        controller.onActivityResult(REQUEST_STACK_CONFIGURE, RESULT_OK, null)
        drain()
        assertThat(results).containsExactly(StoreChanged)
        verify(holder).deleteAppWidgetId(108)
    }

    @Test
    fun pickerCannotUseAnotherProfileOrCustomWidget() {
        pick()
        controller.onActivityResult(
            REQUEST_STACK_PICK,
            RESULT_OK,
            Intent()
                .putExtra(Intent.EXTRA_COMPONENT_NAME, next.provider)
                .putExtra(Intent.EXTRA_USER, UserHandle.of(10)),
        )
        pick()
        next.provider = ComponentName(LauncherAppWidgetProviderInfo.CUSTOM_WIDGET_PACKAGE, "widget")
        select()
        assertThat(results).containsExactly(OtherProfile, Custom).inOrder()
        verifyNoInteractions(holder)
    }

    // Real replacement on the same store. Keep its release behind the next main-thread action.
    private fun replaceAnchor() {
        val info = provider(9)
        providers[109] = info
        whenever(helper.generateNewItemId()).thenReturn(9, 8)
        whenever(host.canStart()).thenAnswer { !controller.isOpen }
        whenever(host.placement(any())).thenReturn(WidgetReplacePlacement(10, 8, false, false))
        whenever(host.shownPages).thenReturn(setOf(1, 7))
        whenever(host.allocateId(any())).thenAnswer { stores.allocatePendingWidgetId { 109 } }
        doAnswer { stores.setPendingWidgetId(it.getArgument(0)) }.whenever(host).setPendingId(any())
        doAnswer { stores.retirePendingWidgetId(it.getArgument(0)) }.whenever(host).retire(any())
        doAnswer {
                val id = it.getArgument<Int>(0)
                if (id > 0)
                    executor.execute { stores.releaseWidgetId(id) { holder.deleteAppWidgetId(id) } }
            }
            .whenever(host)
            .release(any())
        doAnswer {
                val swap = it.getArgument<WidgetSwap>(0)
                val callback = it.getArgument<(WidgetSwap.Result) -> Unit>(1)
                executor.execute {
                    check(stores.swapWidget(swap))
                    callback(WidgetSwap.Result.DONE)
                }
            }
            .whenever(host)
            .swap(any(), any())
        doAnswer { main.add(Runnable(it.getArgument<() -> Unit>(0))) }
            .whenever(host)
            .runOnMain(any())
        whenever(host.show(any(), any())).thenAnswer {
            load()
            true
        }
        doAnswer { undoReplacement = it.getArgument(2) }
            .whenever(host)
            .showUndo(any(), any(), any())
        val pendingInfo = PendingAddWidgetInfo(info, CONTAINER_WIDGETS_TRAY)
        check(replacement.start(1, pendingInfo, CONTAINER_WIDGETS_TRAY))
        drain()
        assertThat(pending).isEqualTo(101)
        assertThat(row(9).appWidgetId).isEqualTo(109)
        assertThat(controller.canAdd(row(9))).isEqualTo(Allowed)
    }

    private fun recreateBoth() {
        val state = Bundle()
        replacement.save(state)
        controller.save(state)
        replacement.onDestroy()
        controller.onDestroy()
        replacement = WidgetReplaceController(host)
        controller = newController()
        if (!controller.restore(state)) replacement.restore(state)
    }

    @Test
    fun busyPageAndPickerKeepReplacementUndo() {
        replaceAnchor()
        val layout = mock<CellLayout>()
        whenever(workspace.childCount).thenReturn(1)
        whenever(workspace.getChildAt(0)).thenReturn(layout)
        whenever(layout.isDropPending).thenReturn(true)
        controller.addFromPage(row(9), source)
        controller.addFromPicker(row(9))
        drain()
        assertThat(results).containsExactly(Busy, Busy)
        assertThat(stores.activePendingWidgetId).isEqualTo(101)
        verify(holder, never()).deleteAppWidgetId(101)
        whenever(layout.isDropPending).thenReturn(false)
        undoReplacement()
        drain()
        load()
        assertThat(row(1).appWidgetId).isEqualTo(101)
    }

    @Test
    fun pickerTakesSlotBeforeOfferReleaseAndStaleUndoIsIgnored() {
        replaceAnchor()
        controller.addFromPicker(row(9))
        undoReplacement()
        select()
        assertThat(pending).isEqualTo(108)
        queue.removeFirst().run()
        verify(holder).deleteAppWidgetId(101)
        assertThat(pending).isEqualTo(108)
        drain()
        assertThat(results).containsExactly(Done)
        assertThat(data.itemsIdMap.widgetStacks[9]).containsExactly(8)
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun pageAdditionEndsOfferAndKeepsBothCurrentIds() {
        replaceAnchor()
        controller.addFromPage(row(9), source)
        undoReplacement()
        drain()
        assertThat(results).containsExactly(Done)
        assertThat(data.itemsIdMap.widgetStacks[9]).containsExactly(7)
        verify(holder).deleteAppWidgetId(101)
        verify(holder, times(1)).deleteAppWidgetId(any())
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun recreatedPickerContinuesBeforeOfferRelease() {
        replaceAnchor()
        controller.addFromPicker(row(9))
        recreateBoth()
        assertThat(controller.isOpen).isTrue()
        select()
        undoReplacement()
        drain()
        load()
        assertThat(data.itemsIdMap.widgetStacks[9]).containsExactly(8)
        verify(holder).deleteAppWidgetId(101)
        verify(holder, never()).deleteAppWidgetId(108)
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun recreatedLauncherCanAddFromPageBeforeOfferRelease() {
        replaceAnchor()
        recreateBoth()
        controller.addFromPage(row(9), source)
        undoReplacement()
        drain()
        assertThat(results).containsExactly(Done)
        assertThat(data.itemsIdMap.widgetStacks[9]).containsExactly(7)
        verify(holder).deleteAppWidgetId(101)
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun undoThatStartedFirstBlocksAdditionUntilItsWriteCompletes() {
        replaceAnchor()
        undoReplacement()
        controller.addFromPicker(row(9))
        controller.addFromPage(row(9), source)
        assertThat(results).containsExactly(Busy, Busy)
        recreateBoth()
        controller.addFromPicker(row(9))
        assertThat(results).containsExactly(Busy, Busy, Busy)
        drain()
        load()
        assertThat(anchor.appWidgetId).isEqualTo(101)
        assertThat(controller.canAdd(anchor)).isEqualTo(Allowed)
        verify(holder, never()).deleteAppWidgetId(101)
        verify(holder).deleteAppWidgetId(109)
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun customReplacementCanTakeDismissedSlot() {
        replaceAnchor()
        val custom = provider(10)
        custom.provider =
            ComponentName(LauncherAppWidgetProviderInfo.CUSTOM_WIDGET_PACKAGE, "Custom")
        val widgets = mock<CustomWidgetManager>()
        whenever(launcher.applicationContext).thenReturn(app)
        whenever(app.appComponent.customWidgetManager).thenReturn(widgets)
        whenever(widgets.allocateCustomAppWidgetId(custom.provider))
            .thenReturn(LauncherAppWidgetInfo.CUSTOM_WIDGET_ID)
        val actual = LauncherWidgetReplaceHost(launcher)
        doAnswer { actual.allocateId(it.getArgument(0)) }.whenever(host).allocateId(any())
        val staleUndo = undoReplacement
        val info = PendingAddWidgetInfo(custom, CONTAINER_WIDGETS_TRAY)
        assertThat(replacement.start(9, info, CONTAINER_WIDGETS_TRAY)).isTrue()
        staleUndo()
        drain()
        verify(holder).deleteAppWidgetId(101)
        assertThat(row(8).appWidgetId).isEqualTo(LauncherAppWidgetInfo.CUSTOM_WIDGET_ID)
        assertThat(pending).isEqualTo(109)
    }

    @Test
    fun retiredIdIsSweptOnceBothStoresAreReadable() {
        replaceAnchor()
        SQLiteDatabase.openOrCreateDatabase(other, null).use {
            it.execSQL("CREATE TABLE other (a)")
        }
        replacement.onDestroy()
        drain()
        verify(holder, never()).deleteAppWidgetId(101)
        assertThat(pending).isEqualTo(101)
        assertThat(stores.activePendingWidgetId).isEqualTo(-1)
        SQLiteDatabase.openOrCreateDatabase(other, null).use { addTableToDb(it, 0, false) }
        whenever(holder.appWidgetIds).thenReturn(intArrayOf(101, 107, 109))
        stores.removeGhostWidgets()
        verify(holder).deleteAppWidgetId(101)
        verify(holder, never()).deleteAppWidgetId(109)
        assertThat(pending).isEqualTo(-1)
    }

    @Test
    fun unreadableOtherStoreDefersOrphanReleaseWithoutBlockingNextRequest() {
        SQLiteDatabase.openOrCreateDatabase(other, null).use {
            it.execSQL("CREATE TABLE other (a)")
        }
        stores.setPendingWidgetId(108)
        doAnswer {
                val id = it.getArgument<Int>(0)
                executor.execute { stores.releaseWidgetId(id) { holder.deleteAppWidgetId(id) } }
            }
            .whenever(host)
            .release(any())
        replacement.restore(null)
        verify(host).release(108)
        drain()
        assertThat(stores.activePendingWidgetId).isEqualTo(-1)
        verify(holder, never()).deleteAppWidgetId(108)
        assertThat(controller.canAdd(anchor)).isEqualTo(Allowed)
        assertThat(stores.allocatePendingWidgetId { 120 }).isEqualTo(120)
    }

    @Test
    fun orphanRestoreAndGhostSweepRespectBothStoresAndPendingId() {
        whenever(holder.appWidgetIds).thenReturn(intArrayOf(101, 107, 108, 109))
        SQLiteDatabase.openOrCreateDatabase(other, null).use {
            addTableToDb(it, 0, false)
            it.execSQL(
                "INSERT INTO $TABLE_NAME ($_ID,$CONTAINER,$ITEM_TYPE,$APPWIDGET_ID) VALUES (1,$CONTAINER_DESKTOP,$ITEM_TYPE_APPWIDGET,101)"
            )
        }
        stores.setPendingWidgetId(101)
        stores.releaseWidgetId(101) { holder.deleteAppWidgetId(101) }
        verify(holder, never()).deleteAppWidgetId(101)
        whenever(host.bind(any(), any(), any(), any())).thenReturn(false)
        pick()
        select()
        controller.onDestroy()
        stores.removeGhostWidgets()
        verify(holder).deleteAppWidgetId(109)
        verify(holder, never()).deleteAppWidgetId(108)
        assertThat(newController().restore(null)).isFalse()
        doAnswer {
                val id = it.getArgument<Int>(0)
                stores.releaseWidgetId(id) { holder.deleteAppWidgetId(id) }
            }
            .whenever(host)
            .release(any())
        WidgetReplaceController(host).restore(null)
        // A second explicit cleanup also checks both stores even after the slot has changed.
        stores.releaseWidgetId(108) { holder.deleteAppWidgetId(108) }
        verify(holder, times(2)).deleteAppWidgetId(108)
        assertThat(pending).isEqualTo(-1)
    }
}
