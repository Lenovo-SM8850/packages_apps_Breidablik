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
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.homeedit.HomeEditController
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.model.AbstractWorkspaceModelTest
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.HomePages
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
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

        LauncherPrefs.get(mTargetContext).removeSync(HOME_PAGES, LauncherPrefs.WORKSPACE_LOCK)
        homePages =
            HomePages(LauncherPrefs.get(mTargetContext)) { model.modelDbController.openStoreName }
        actions =
            HomePageActions(launcher, directExecutor, directExecutor) { onDismissed, onUndo ->
                dismissed.add(onDismissed)
                undone.add(onUndo)
            }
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
