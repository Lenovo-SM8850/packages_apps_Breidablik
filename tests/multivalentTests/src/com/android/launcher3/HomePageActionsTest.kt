/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import android.content.ComponentName
import android.database.sqlite.SQLiteDatabase
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherPrefs.Companion.HOME_PAGES
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.celllayout.CellPosMapper
import com.android.launcher3.celllayout.CellPosMapper.TwoPanelCellPosMapper
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.homeedit.HomeEditController
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.model.AbstractWorkspaceModelTest
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.HomePages
import com.android.launcher3.model.HomePages.MoveResult
import com.android.launcher3.model.HomePages.MoveResult.FAILED
import com.android.launcher3.model.HomePages.MoveResult.REFUSED
import com.android.launcher3.model.HomePages.MoveResult.STORED
import com.android.launcher3.model.HomePages.MoveResult.UNCHANGED
import com.android.launcher3.model.HomePagesTest
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.ModelWriter
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.CollectionInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.ui.LauncherUiStateNotifier
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.ModelTestExtensions.setModelLayout
import com.android.launcher3.widget.LauncherWidgetHolder
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(AndroidJUnit4::class)
class HomePageActionsTest : AbstractWorkspaceModelTest() {

    private val directExecutor = MoreExecutors.directExecutor()
    private val launcher: Launcher = mock()
    private val workspace: Workspace<*> = mock()
    private val holder: LauncherWidgetHolder = mock()
    private val dismissed = mutableListOf<Runnable>()
    private val undone = mutableListOf<Runnable>()
    private val moves = mutableListOf<MoveResult>()
    private var reloads = 0
    private var onReload = {}

    private lateinit var spiedModel: LauncherModel
    private lateinit var homePages: HomePages
    private lateinit var actions: HomePageActions

    @Before
    override fun setup() {
        super.setup()
        mTargetContext.setModelLayout(mLayoutBuilder)

        spiedModel = spy(model)
        doReturn(true).whenever(spiedModel).isModelLoaded()
        doReturn(CompletableFuture.completedFuture(Unit)).whenever(spiedModel).forceReload(any())
        doReturn(CompletableFuture.completedFuture(Unit)).whenever(spiedModel).reloadIfActive(any())

        // An empty layout is replaced by the default one of the device.
        createWriter().scheduleTransaction { it.deleteAllItems() }

        val undo =
            UndoDeleteController(launcher) {
                reloads++
                onReload()
            }
        doReturn(mTargetContext).whenever(launcher).applicationContext
        doReturn(spiedModel).whenever(launcher).model
        doReturn(createWriter()).whenever(launcher).modelWriter
        doReturn(undo).whenever(launcher).undoDeleteController
        doReturn(workspace).whenever(launcher).workspace
        doReturn(mock<HomeEditController>()).whenever(launcher).homeEditController
        doReturn(mock<WorkspaceSelectionActions>()).whenever(launcher).workspaceSelection
        doAnswer { (it.arguments[0] as Runnable).run() }
            .whenever(workspace)
            .runOnPageScrollsInitialized(any())
        doReturn(CellPosMapper.DEFAULT).whenever(launcher).cellPosMapper
        doReturn(holder).whenever(launcher).appWidgetHolder
        doReturn(mock<DragLayer>()).whenever(launcher).dragLayer
        doReturn(mock<LauncherDragController>()).whenever(launcher).dragController
        doReturn(mock<StatsLogManager>(defaultAnswer = RETURNS_DEEP_STUBS))
            .whenever(launcher)
            .statsLogManager
        doReturn(1).whenever(workspace).panelCount
        doReturn(4).whenever(workspace).pageCount
        whenever(workspace.getLeftmostVisiblePageForIndex(any())).thenCallRealMethod()
        for (index in 0..2) {
            doReturn(index).whenever(workspace).getPageIndexForScreenId(index)
            doReturn(index).whenever(workspace).getScreenIdForPageIndex(index)
        }
        doReturn(Workspace.EXTRA_EMPTY_SCREEN_ID).whenever(workspace).getScreenIdForPageIndex(3)

        setPairs(false)

        LauncherPrefs.get(mTargetContext).removeSync(HOME_PAGES, LauncherPrefs.WORKSPACE_LOCK)
        homePages =
            HomePages(LauncherPrefs.get(mTargetContext)) { model.modelDbController.openStoreName }
        homePages.allowMoves()
        actions = createActions()
    }

    private fun createActions(
        modelTasks: Executor = directExecutor,
        mainTasks: Executor = directExecutor,
        prefs: LauncherPrefs = LauncherPrefs.get(mTargetContext),
    ) =
        HomePageActions(launcher, modelTasks, mainTasks, { prefs }) { onDismissed, onUndo ->
            dismissed.add(onDismissed)
            undone.add(onUndo)
        }

    /** Holds the tasks until they are run, to act while a page operation still runs. */
    private class QueuedExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            tasks.add(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private fun setPairs(pairs: Boolean) {
        val profile: DeviceProfile = mock()
        val properties = mIdp.supportedProfiles.first().deviceProperties
        doReturn(properties.copy(isTwoPanels = pairs)).whenever(profile).deviceProperties
        doReturn(profile).whenever(launcher).deviceProfile
    }

    /** Shows the pages [ids] and the extra empty one. */
    private fun showPages(vararg ids: Int, panels: Int = 1) {
        val extra =
            listOf(Workspace.EXTRA_EMPTY_SCREEN_ID, Workspace.EXTRA_EMPTY_SCREEN_SECOND_ID)
                .take(panels)
        doReturn(panels).whenever(workspace).panelCount
        doReturn(ids.size + panels).whenever(workspace).pageCount
        (ids.toList() + extra).forEachIndexed { index, id ->
            doReturn(id).whenever(workspace).getScreenIdForPageIndex(index)
            doReturn(index).whenever(workspace).getPageIndexForScreenId(id)
        }
        whenever(workspace.getScreenPair(any<Int>())).thenCallRealMethod()
    }

    private fun move(pageIndex: Int, toIndex: Int) = actions.move(pageIndex, toIndex, moves::add)

    private fun storedOrder(vararg ids: Int, pairs: Boolean = false) =
        homePages.sorted(IntSet.wrap(*ids), pairs)

    private fun storeEntry(entry: String) {
        val db = model.modelDbController.openStoreName
        assertThat(homePages.restore("""{"$db":$entry}""")).isTrue()
    }

    private fun assertNoMove(pageIndex: Int, toIndex: Int, result: MoveResult = REFUSED) {
        val before = homePages.snapshot()
        moves.clear()

        move(pageIndex, toIndex)

        assertThat(moves).containsExactly(result)
        assertThat(homePages.snapshot()).isEqualTo(before)
        verify(workspace, never()).sortPagesWhenPossible()
    }

    private fun storedPlaces(): List<List<Int>> =
        model.modelDbController
            .query(
                arrayOf(Favorites._ID, Favorites.SCREEN, Favorites.CELLX, Favorites.CELLY),
                null,
                null,
                Favorites._ID,
            )
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(List(cursor.columnCount, cursor::getInt))
                }
            }

    private fun modelPlaces() =
        mTargetContext.appComponent.testableModelState.dataModel.itemsIdMap
            .map { listOf(it.id, it.screenId, it.cellX, it.cellY) }
            .sortedBy { it.first() }

    @Test
    fun movePutsThePageAtTheChosenPlaceAndSorts() {
        showPages(0, 2, 5, 8)
        store(app(0), app(2), app(8))
        val stored = storedPlaces()
        val loaded = modelPlaces()
        assertThat(actions.canMove(1)).isTrue()

        move(1, 3)

        assertThat(moves).containsExactly(STORED)
        assertThat(storedOrder(0, 2, 5, 8)).containsExactly(0, 5, 8, 2).inOrder()
        assertThat(homePages.main()).isEqualTo(-1)
        verify(workspace).sortPagesWhenPossible()
        verify(launcher.homeEditController).onPagesChanged()
        assertThat(storedPlaces()).isEqualTo(stored)
        assertThat(modelPlaces()).isEqualTo(loaded)
        assertThat(actions.canMove(1)).isTrue()
    }

    @Test
    fun moveBackKeepsAPageWithRowsThatIsNotShown() {
        showPages(0, 2, 5, 8)
        store(app(7))
        storeEntry("""{"order":[0,2,7,5,8]}""")

        move(3, 1)

        assertThat(moves).containsExactly(STORED)
        assertThat(storedOrder(0, 2, 5, 7, 8)).containsExactly(0, 8, 2, 7, 5).inOrder()
    }

    @Test
    fun moveToTheFirstPlaceStoresTheMainMark() {
        showPages(0, 2, 5)

        move(2, 0)

        assertThat(moves).containsExactly(STORED)
        assertThat(storedOrder(0, 2, 5)).containsExactly(5, 0, 2).inOrder()
        assertThat(homePages.main()).isEqualTo(0)
    }

    @Test
    fun samePlaceAndExtraOrMissingPageMoveNothing() {
        showPages(0, 2, 5)
        // Not rewritten, though a move would drop the page that has no rows.
        storeEntry("""{"order":[0,9,2,5]}""")

        assertNoMove(1, 1, UNCHANGED)
        assertNoMove(1, 3)
        assertNoMove(3, 1)
        assertNoMove(1, 9)
        assertNoMove(9, 1)
        assertThat(actions.canMove(3)).isFalse()
    }

    @Test
    fun onePageIsNotMoved() {
        showPages(0)

        assertThat(actions.canMove(0)).isFalse()
        assertNoMove(0, 0)
    }

    @Test
    fun twoPanelsMoveAsOnePage() {
        setPairs(true)
        showPages(0, 1, 2, 3, panels = 2)

        assertNoMove(0, 1, UNCHANGED)
        assertNoMove(2, 4)
        moves.clear()
        move(3, 0)

        assertThat(moves).containsExactly(STORED)
        assertThat(storedOrder(0, 1, 2, 3, pairs = true)).containsExactly(2, 3, 0, 1).inOrder()
        assertThat(homePages.main()).isEqualTo(0)
    }

    @Test
    fun onePairIsNotMoved() {
        setPairs(true)
        showPages(0, 1, panels = 2)

        assertThat(actions.canMove(0)).isFalse()
        assertNoMove(0, 1)
    }

    @Test
    fun mergedPanelsMoveBothStoredPages() {
        setPairs(true)
        doReturn(TwoPanelCellPosMapper(4)).whenever(launcher).cellPosMapper
        showPages(0, 2, 4)

        move(2, 0)

        assertThat(moves).containsExactly(STORED)
        assertThat(storedOrder(0, 1, 2, 3, 4, 5)).containsExactly(4, 5, 0, 1, 2, 3).inOrder()
    }

    @Test
    fun aNewLoadOrAnotherStoreRefusesAPlannedMove() {
        showPages(0, 2, 5)
        val tasks = QueuedExecutor()
        actions = createActions(modelTasks = tasks)
        val loadId = spiedModel.lastLoadId
        move(1, 2)
        doReturn(loadId + 1).whenever(spiedModel).lastLoadId
        tasks.runAll()

        doReturn(loadId).whenever(spiedModel).lastLoadId
        move(1, 2)
        val controller: ModelDbController = mock()
        doReturn("other.db").whenever(controller).openStoreName
        doReturn(controller).whenever(spiedModel).modelDbController
        tasks.runAll()

        assertThat(moves).containsExactly(REFUSED, REFUSED)
        assertThat(LauncherPrefs.get(mTargetContext).get(HOME_PAGES)).isEmpty()
        verify(workspace, never()).sortPagesWhenPossible()
    }

    @Test
    fun aFailedCommitSortsByTheOldOrder() {
        showPages(0, 2, 5)
        @Suppress("DEPRECATION")
        val storage = HomePagesTest.FailingStorage(LauncherPrefs.get(mTargetContext).backedUpPrefs)
        val failing = ProxyPrefs(mTargetContext, storage)
        // The first use commits a copy of the preferences.
        failing.get(HOME_PAGES)
        storage.failures = 1
        actions = createActions(prefs = failing)

        val before = homePages.snapshot()
        move(1, 2)

        assertThat(moves).containsExactly(FAILED)
        assertThat(homePages.snapshot()).isEqualTo(before)
        verify(workspace).sortPagesWhenPossible()
    }

    @Test
    fun anExceptionReportsAFailedMove() {
        showPages(0, 2, 5)
        val controller: ModelDbController = mock {
            on { openStoreName } doReturn model.modelDbController.openStoreName
            on { query(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()) } doThrow
                IllegalStateException("No store")
        }
        val tasks = QueuedExecutor()
        actions = createActions(modelTasks = tasks)
        doReturn(controller).whenever(spiedModel).modelDbController
        move(1, 2)
        tasks.runAll()

        assertThat(moves).containsExactly(FAILED)
        assertThat(actions.canMove(1)).isTrue()
    }

    @Test
    fun aDestroyedLauncherIsNotToldOfTheMove() {
        showPages(0, 2, 5)
        val tasks = QueuedExecutor()
        actions = createActions(modelTasks = tasks)
        move(1, 2)
        doReturn(true).whenever(launcher).isDestroyed
        tasks.runAll()

        assertThat(moves).isEmpty()
        verify(workspace, never()).sortPagesWhenPossible()
    }

    @Test
    fun aWaitingUndoRefusesAMove() {
        val item = app(1)
        store(item)
        show(1, item)
        actions.remove(1)

        assertThat(actions.canMove(2)).isFalse()
        assertNoMove(2, 0)

        dismissed.single().run()
        assertThat(actions.canMove(2)).isTrue()
    }

    @Test
    fun whileASortWaitsNoPageMovesAndTheFirstPageGetsAMark() {
        showPages(2, 0, 5)
        storeEntry("""{"order":[0,2,5]}""")
        doReturn(true).whenever(workspace).isPageSortPending

        assertNoMove(1, 2)
        actions.setMain(0)
        assertThat(homePages.main()).isEqualTo(2)

        doReturn(false).whenever(workspace).isPageSortPending
        actions.setMain(0)
        assertThat(homePages.main()).isEqualTo(-1)
        assertThat(actions.canMove(1)).isTrue()
    }

    @Test
    fun aRemovalRefusesAMoveUntilItsPageIsGone() {
        show(1)
        val tasks = QueuedExecutor()
        actions = createActions(modelTasks = tasks)
        actions.remove(1)

        assertThat(actions.canMove(2)).isFalse()
        assertNoMove(2, 0)

        tasks.runAll()
        verify(workspace).removePage(IntSet.wrap(1))
        verify(launcher.homeEditController).onPagesChanged()
        assertThat(actions.canMove(2)).isTrue()
    }

    @Test
    fun aRemovalRefusesAMoveWhileItsRowsAreWritten() {
        val item = app(1)
        store(item)
        show(1, item)
        val tasks = QueuedExecutor()
        actions = createActions(mainTasks = tasks)
        actions.remove(1)
        tasks.runAll()
        dismissed.single().run()

        // The rows are gone, and nothing waits for Undo, but the removal is not through.
        assertThat(launcher.undoDeleteController.hasPending()).isFalse()
        assertThat(actions.canMove(2)).isFalse()

        tasks.runAll()
        assertThat(actions.canMove(2)).isTrue()
    }

    @Test
    fun noOtherPageOperationRunsDuringAMove() {
        val item = app(1)
        store(item)
        show(1, item)
        doReturn(true).whenever(workspace).hasExtraEmptyScreens()
        val tasks = QueuedExecutor()
        actions = createActions(modelTasks = tasks)
        move(1, 2)

        actions.setMain(2)
        actions.add()
        actions.remove(1)

        assertThat(actions.canMove(1)).isFalse()
        move(1, 0)
        assertThat(moves).containsExactly(REFUSED)
        assertThat(homePages.main()).isEqualTo(-1)
        verify(workspace, never()).commitExtraEmptyScreens()
        tasks.runAll()
        assertThat(moves).containsExactly(REFUSED, STORED).inOrder()
        assertThat(dismissed).isEmpty()
        actions.setMain(2)
        assertThat(homePages.main()).isEqualTo(2)
    }

    @Test
    fun removalForgetsAPageThatIsOnlyInTheOrder() {
        val item = app(1)
        store(item)
        show(1, item)
        storeEntry("""{"order":[2,1,0]}""")
        actions.remove(1)
        assertThat(homePages.reserved()).isEqualTo(IntSet.wrap(0, 1, 2))

        dismissed.single().run()

        assertThat(homePages.reserved()).isEqualTo(IntSet.wrap(0, 2))
    }

    private fun createWriter() =
        ModelWriter(
            context = mTargetContext,
            model = spiedModel,
            bgDataModel = mTargetContext.appComponent.testableModelState.dataModel,
            cellPosMapper = CellPosMapper.DEFAULT,
            modificationSource = BgDataModel.ModificationSource.ModelTask,
            launcherStateNotifier = mock<LauncherUiStateNotifier>(),
            owner = mock<BgDataModel.Callbacks>(),
            modelExecutor = directExecutor,
        )

    /** Writes past a waiting deletion, as a model task does. */
    private fun store(vararg items: ItemInfo) {
        createWriter().scheduleTransaction { it.addItemsToDatabase(items.toList()) }
    }

    private fun app(screen: Int) =
        WorkspaceItemInfo().apply {
            container = Favorites.CONTAINER_DESKTOP
            screenId = screen
        }

    private fun <T : CollectionInfo> collection(screen: Int, collection: T): T {
        collection.container = Favorites.CONTAINER_DESKTOP
        collection.screenId = screen
        store(collection)
        repeat(2) {
            val child = WorkspaceItemInfo().apply { container = collection.id }
            store(child)
            if (child !in collection.getContents()) collection.add(child)
        }
        return collection
    }

    private fun widget(screen: Int) =
        LauncherAppWidgetInfo(WIDGET_ID, ComponentName("test.package", "TestWidget")).apply {
            container = Favorites.CONTAINER_DESKTOP
            screenId = screen
        }

    private fun show(screen: Int, vararg items: ItemInfo) {
        val container: ShortcutAndWidgetContainer = mock()
        doReturn(items.size).whenever(container).childCount
        items.forEachIndexed { index, item ->
            val view = View(mTargetContext).apply { tag = item }
            doReturn(view).whenever(container).getChildAt(index)
        }
        val page: CellLayout = mock()
        doReturn(container).whenever(page).shortcutsAndWidgets
        doReturn(page).whenever(workspace).getScreenWithId(screen)
    }

    private fun rows(): Set<Int> =
        model.modelDbController.query(arrayOf(Favorites._ID), null, null, null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getInt(0)) }
        }

    private fun assertNotRemoved(pageIndex: Int) {
        val before = rows()
        actions.remove(pageIndex)

        assertThat(dismissed).isEmpty()
        assertThat(rows()).isEqualTo(before)
        verify(workspace, never()).removePage(any())
    }

    @Test
    fun mainFollowsItsIdAndSurvivesAMissingPage() {
        doReturn(8).whenever(workspace).getScreenIdForPageIndex(2)
        doReturn(2).whenever(workspace).getPageIndexForScreenId(8)
        actions.setMain(2)
        assertThat(homePages.main()).isEqualTo(8)
        assertThat(actions.mainPageIndex()).isEqualTo(2)

        doReturn(-1).whenever(workspace).getPageIndexForScreenId(8)
        assertThat(actions.mainPageIndex()).isEqualTo(0)
        assertThat(homePages.main()).isEqualTo(8)
        actions.setMain(3)
        assertThat(homePages.main()).isEqualTo(8)
        actions.setMain(0)
        assertThat(homePages.main()).isEqualTo(-1)
    }

    @Test
    fun mainAndAddedPageOnlyChangeTheOpenStore() {
        val other =
            HomePages(LauncherPrefs.get(mTargetContext)) {
                WorkspaceFreeMode.otherDbName(model.modelDbController.openStoreName)
            }
        other.setMain(9)
        doReturn(true).whenever(workspace).hasExtraEmptyScreens()
        doReturn(IntSet.wrap(8)).whenever(workspace).commitExtraEmptyScreens()
        doReturn(3).whenever(workspace).getPageIndexForScreenId(8)
        actions.setMain(2)
        actions.add()

        assertThat(actions.mainPageIndex()).isEqualTo(2)
        assertThat(homePages.kept()).isEqualTo(IntSet.wrap(8))
        assertThat(other.main()).isEqualTo(9)
        assertThat(other.kept().isEmpty).isTrue()
    }

    @Test
    fun mainUsesLeftPanelOfPair() {
        doReturn(2).whenever(workspace).panelCount
        doReturn(6).whenever(workspace).getScreenIdForPageIndex(2)
        doReturn(7).whenever(workspace).getScreenIdForPageIndex(3)
        doReturn(3).whenever(workspace).getPageIndexForScreenId(7)
        homePages.setMain(7)
        assertThat(actions.mainPageIndex()).isEqualTo(2)
        actions.setMain(3)
        assertThat(homePages.main()).isEqualTo(6)
        actions.setMain(1)
        assertThat(homePages.main()).isEqualTo(-1)
    }

    @Test
    fun addKeepsBothPanelsAndSnapsToTheNewPage() {
        doReturn(2).whenever(workspace).panelCount
        doReturn(40).whenever(workspace).pageCount
        doReturn(true).whenever(workspace).hasExtraEmptyScreens()
        doReturn(IntSet.wrap(50, 51)).whenever(workspace).commitExtraEmptyScreens()
        doReturn(38).whenever(workspace).getPageIndexForScreenId(50)

        actions.add()

        assertThat(homePages.kept()).isEqualTo(IntSet.wrap(50, 51))
        verify(workspace).addExtraEmptyScreens()
        verify(workspace).snapToPage(38)
    }

    @Test
    fun addRequiresAnExtraPageAndFewerThanTwentyRealPages() {
        actions.add()
        doReturn(true).whenever(workspace).hasExtraEmptyScreens()
        doReturn(21).whenever(workspace).pageCount
        actions.add()
        verify(workspace, never()).commitExtraEmptyScreens()
    }

    @Test
    fun addWaitsForLoadingPageMotionAndDragToFinish() {
        doReturn(true).whenever(workspace).hasExtraEmptyScreens()
        doReturn(true).whenever(launcher).isWorkspaceLocked
        actions.add()
        doReturn(false).whenever(launcher).isWorkspaceLocked
        doReturn(true).whenever(workspace).isPageInTransition
        actions.add()
        doReturn(false).whenever(workspace).isPageInTransition
        val dragController = launcher.dragController
        doReturn(true).whenever(dragController).isDragging
        actions.add()
        verify(workspace, never()).commitExtraEmptyScreens()
    }

    @Test
    fun emptyCommitDoesNotAddOrMove() {
        doReturn(true).whenever(workspace).hasExtraEmptyScreens()
        doReturn(IntSet()).whenever(workspace).commitExtraEmptyScreens()
        actions.add()
        assertThat(homePages.kept().isEmpty).isTrue()
        verify(workspace, never()).addExtraEmptyScreens()
        verify(workspace, never()).snapToPage(any())
    }

    @Test
    fun firstPageAndExtraPageAreNotRemoved() {
        show(0)
        show(Workspace.EXTRA_EMPTY_SCREEN_ID)

        assertThat(actions.canRemove(0)).isFalse()
        assertThat(actions.canRemove(3)).isFalse()
        assertNotRemoved(0)
        assertNotRemoved(3)
    }

    @Test
    fun lockedLayoutIsNotEdited() {
        val item = app(1)
        store(item)
        show(1, item)
        LauncherPrefs.get(mTargetContext).putSync(LauncherPrefs.WORKSPACE_LOCK.to(true))

        assertThat(actions.canEdit()).isFalse()
        doReturn(true).whenever(workspace).hasExtraEmptyScreens()
        actions.add()
        actions.setMain(1)
        assertThat(homePages.main()).isEqualTo(-1)
        verify(workspace, never()).commitExtraEmptyScreens()
        assertNotRemoved(1)
        LauncherPrefs.get(mTargetContext).putSync(LauncherPrefs.WORKSPACE_LOCK.to(false))
    }

    @Test
    fun pageWithUnboundRowsIsNotRemoved() {
        val shown = app(1)
        store(shown, app(1))
        show(1, shown)

        assertNotRemoved(1)
    }

    private fun showStack(): Pair<LauncherAppWidgetInfo, LauncherAppWidgetInfo> {
        val anchor = widget(1)
        store(anchor)
        val member =
            widget(99).apply {
                container = anchor.id
                appWidgetId = WIDGET_ID + 1
                options = 1 shl 20
            }
        store(member)
        show(1, anchor)
        return anchor to member
    }

    @Test
    fun pageIncludesStackAndUndoKeepsBothIds() {
        val (anchor, member) = showStack()
        actions.remove(1)
        assertThat(rows()).containsExactly(anchor.id, member.id)
        undone.single().run()
        dismissed.single().run()
        assertThat(rows()).containsExactly(anchor.id, member.id)
        verify(holder, never()).deleteAppWidgetId(any())

        actions.remove(1)
        dismissed.last().run()
        assertThat(rows()).isEmpty()
        verify(holder).deleteAppWidgetId(WIDGET_ID)
        verify(holder).deleteAppWidgetId(WIDGET_ID + 1)
    }

    @Test
    fun pageRemovalDoesNotFinishPendingWidgetReplacement() {
        showStack()
        val controller = model.modelDbController
        controller.setPendingWidgetId(WIDGET_ID + 1)
        try {
            actions.remove(1)
            dismissed.single().run()
            assertThat(rows()).isEmpty()
            verify(holder).deleteAppWidgetId(WIDGET_ID)
            verify(holder, never()).deleteAppWidgetId(WIDGET_ID + 1)
            assertThat(LauncherPrefs.get(mTargetContext).get(LauncherPrefs.PENDING_WIDGET_ID))
                .isEqualTo(WIDGET_ID + 1)
        } finally {
            controller.setPendingWidgetId(-1)
        }
    }

    @Test
    fun stackDoesNotHideAnUnknownPageRow() {
        showStack()
        store(app(1))
        assertNotRemoved(1)
    }

    @Test
    fun folderAndAppPairContentsGoOnceAndWidgetsAfterTheCommit() {
        val folder = collection(1, FolderInfo())
        val pair = collection(1, AppPairInfo())
        val widget = widget(1)
        store(widget)
        show(1, folder, pair, widget)
        val ids = rows()
        assertThat(ids).hasSize(7)
        assertThat(
                WorkspaceSelectionActions.removalBatch(listOf(folder, pair, widget)).map { it.id }
            )
            .containsExactlyElementsIn(ids)

        actions.remove(1)

        assertThat(rows()).isEqualTo(ids)
        verify(holder, never()).deleteAppWidgetId(any())

        dismissed.single().run()

        assertThat(rows()).isEmpty()
        verify(holder).deleteAppWidgetId(WIDGET_ID)
    }

    @Test
    fun unreadableOtherStoreKeepsWidgetIds() {
        val other = WorkspaceFreeMode.otherDbName(model.modelDbController.openStoreName)
        val file = mTargetContext.getDatabasePath(other)
        file.parentFile?.mkdirs()
        // A store without the table of the items.
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.execSQL("CREATE TABLE a(b)") }
        try {
            assertThat(WorkspaceFreeMode.widgetIdsInStore(mTargetContext, other)).isNull()
            val widget = widget(1)
            store(widget)
            show(1, widget)

            actions.remove(1)
            dismissed.single().run()

            assertThat(rows()).isEmpty()
            verify(holder, never()).deleteAppWidgetId(any())
        } finally {
            mTargetContext.deleteDatabase(other)
        }
    }

    private fun removeStoredPage(): ItemInfo {
        val item = app(1)
        store(item)
        show(1, item)
        homePages.keep(IntSet.wrap(1))
        homePages.setMain(1)
        actions.remove(1)
        return item
    }

    private fun assertPageStored() {
        assertThat(homePages.kept()).isEqualTo(IntSet.wrap(1))
        assertThat(homePages.main()).isEqualTo(1)
    }

    @Test
    fun storedPagesAreUnchangedUntilTheCommit() {
        removeStoredPage()
        assertPageStored()

        dismissed.single().run()

        assertThat(rows()).isEmpty()
        assertThat(homePages.kept()).isEqualTo(IntSet())
        assertThat(homePages.main()).isEqualTo(-1)
    }

    @Test
    fun undoReloadsWithTheStoredPages() {
        val item = removeStoredPage()

        undone.single().run()

        assertThat(actions.mainPageIndex()).isEqualTo(1)
        assertThat(reloads).isEqualTo(1)
        assertPageStored()
        assertThat(rows()).containsExactly(item.id)
    }

    @Test
    fun emptyPageIsForgottenAtOnce() {
        show(1)
        homePages.keep(IntSet.wrap(1))
        homePages.setMain(1)

        actions.remove(1)

        assertThat(dismissed).isEmpty()
        assertThat(homePages.kept()).isEqualTo(IntSet())
        assertThat(homePages.main()).isEqualTo(-1)
        verify(workspace).removePage(IntSet.wrap(1))
    }

    private fun removeTwoPages(): Pair<ItemInfo, ItemInfo> {
        val first = app(1)
        val second = app(2)
        store(first, second)
        show(1, first)
        show(2, second)
        actions.remove(1)
        actions.remove(2)
        assertThat(rows()).containsExactly(second.id)
        // The first snackbar closes late.
        dismissed[0].run()
        assertThat(rows()).containsExactly(second.id)
        return first to second
    }

    @Test
    fun twoQuickRemovalsWriteBoth() {
        removeTwoPages()

        dismissed[1].run()

        assertThat(rows()).isEmpty()
    }

    @Test
    fun undoAfterTwoQuickRemovalsRestoresOnlyTheSecond() {
        val (_, second) = removeTwoPages()

        // The first Undo is old.
        undone[0].run()
        assertThat(reloads).isEqualTo(0)
        undone[1].run()

        assertThat(reloads).isEqualTo(1)
        assertThat(rows()).containsExactly(second.id)
    }

    @Test
    fun changedRowsChangeNothing() {
        val item = widget(1)
        store(item)
        show(1, item)
        homePages.keep(IntSet.wrap(1))
        homePages.setMain(1)
        actions.remove(1)
        store(app(1))
        val before = rows()

        dismissed.single().run()

        assertThat(rows()).isEqualTo(before)
        assertPageStored()
        verify(holder, never()).deleteAppWidgetId(any())
        verify(spiedModel).reloadIfActive("HomePageRemoval")
    }

    @Test
    fun newLoadChangesNothing() {
        val item = app(1)
        store(item)
        show(1, item)
        actions.remove(1)
        doReturn(spiedModel.lastLoadId + 1).whenever(spiedModel).lastLoadId

        dismissed.single().run()

        assertThat(rows()).containsExactly(item.id)
        verify(spiedModel).reloadIfActive("HomePageRemoval")
    }

    private companion object {
        const val WIDGET_ID = 42
    }
}
