/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_ID
import com.android.launcher3.WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_SECOND_ID
import com.android.launcher3.celllayout.CellInfo
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.celllayout.CellPosMapper.TwoPanelCellPosMapper
import com.android.launcher3.dragndrop.LauncherDragView
import com.android.launcher3.integration.util.LauncherActivityScenarioRule
import com.android.launcher3.model.HomePages
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.testutil.rule.TestRules.overrideApplicationInActivity
import com.android.launcher3.util.IntArray
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.SandboxApplication
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.junit.MockitoJUnit

@LargeTest
@RunWith(AndroidJUnit4::class)
class WorkspacePageOrderTest {
    @get:Rule val mockito = MockitoJUnit.rule()
    @get:Rule val app = SandboxApplication().withModelDependency()
    @get:Rule val appOverride = overrideApplicationInActivity(app, mockito)
    @get:Rule val activity = LauncherActivityScenarioRule<Launcher>()

    private fun start(pinned: Boolean = false) {
        LauncherPrefs.get(app).putSync(LauncherPrefs.SHOW_AT_A_GLANCE.to(pinned))
        activity.initializeActivity()
        activity.waitUntil("Workspace is still binding") { !it.isWorkspaceLoading }
    }

    private fun Launcher.store(entry: String) {
        val db = model.modelDbController.openStoreName
        assertThat(HomePages(this).restore("""{"$db":$entry}""")).isTrue()
    }

    private fun Launcher.bind(vararg ids: Int) {
        val ordered = modelCallbacks.orderedScreenIds(IntArray.wrap(*ids))
        workspace.removeAllWorkspaceScreens()
        modelCallbacks.bindScreens(ordered, IntSet.wrap(0))
        workspace.pageIndicator.setPauseScroll(false, deviceProfile.deviceProperties.isTwoPanels)
    }

    private fun Workspace<*>.checkOrder(vararg ids: Int) {
        assertThat(screenOrder.toArray()).isEqualTo(ids)
        assertThat(childCount).isEqualTo(ids.size)
        assertThat(mWorkspaceScreens.size()).isEqualTo(ids.size)
        ids.forEachIndexed { index, id ->
            assertThat(getChildAt(index)).isSameInstanceAs(getScreenWithId(id))
            assertThat(getPageIndexForScreenId(id)).isEqualTo(index)
        }
    }

    @Test
    fun pinnedRowStaysOnZeroAndIsReused() {
        start(pinned = true)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            val workspace = launcher.workspace
            launcher.store("""{"order":[2,0,1]}""")
            launcher.bind(0, 1, 2)
            workspace.checkOrder(2, 0, 1)
            val row = workspace.getScreenWithId(0).shortcutsAndWidgets.getChildAt(0)
            assertThat(row).isNotNull()
            launcher.store("""{"order":[2,1,0]}""")
            launcher.bind(1, 2)
            workspace.checkOrder(2, 1, 0)
            assertThat(workspace.getScreenWithId(0).shortcutsAndWidgets.getChildAt(0))
                .isSameInstanceAs(row)
            assertThat(workspace.currentPage).isEqualTo(2)
        }
    }

    @Test
    fun pinnedRowCanBeRemovedTwiceBeforeBinding() {
        start(pinned = true)
        activity.executeOnLauncher { launcher ->
            launcher.bind(0)
            val workspace = launcher.workspace
            val row = workspace.getScreenWithId(0).shortcutsAndWidgets.getChildAt(0)
            assertThat(row).isNotNull()
            workspace.removeAllWorkspaceScreens()
            assertThat(row.parent).isNull()
            launcher.bind(0)
            assertThat(workspace.getScreenWithId(0).shortcutsAndWidgets.getChildAt(0))
                .isSameInstanceAs(row)
        }
    }

    @Test
    fun emptyMainStartsAtItsStoredPositionAndSurvivesRemovingBothNeighbours() {
        start()
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.store("""{"order":[2,1,0,3],"main":0,"keep":[2]}""")
            val callbacks = launcher.modelCallbacks
            val workspace = launcher.workspace
            callbacks.workspaceLoading = true
            try {
                callbacks.synchronouslyBoundPages = IntSet()
                val ordered = callbacks.orderedScreenIds(IntArray.wrap(1, 2, 3))
                val first = callbacks.getPagesToBindSynchronously(ordered)
                workspace.removeAllWorkspaceScreens()
                callbacks.bindScreens(ordered, first)
            } finally {
                callbacks.workspaceLoading = false
                workspace.pageIndicator.setPauseScroll(false, false)
            }
            workspace.checkOrder(2, 1, 0, 3)
            assertThat(workspace.currentPage).isEqualTo(2)
            workspace.stripEmptyScreens()
            workspace.checkOrder(2, 0)
            assertThat(workspace.currentPage).isEqualTo(1)
        }
    }

    @Test
    fun incrementalPagesRecoverTheirPlaceBeforeThePlusPage() {
        start()
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            val workspace = launcher.workspace
            launcher.store("""{"order":[2,99,0,1],"main":0}""")
            launcher.bind(1)
            workspace.checkOrder(0, 1)
            assertThat(workspace.getScreenWithId(0).shortcutsAndWidgets.childCount).isEqualTo(0)
            workspace.insertExtraEmptyScreens()
            val items = listOf(7, 2, 1, 2).map { id ->
                ItemInfo().apply {
                    container = CONTAINER_DESKTOP
                    screenId = id
                }
            }
            launcher.modelCallbacks.bindAddScreens(items)
            workspace.checkOrder(2, 0, 1, 7, EXTRA_EMPTY_SCREEN_ID)
            assertThat(workspace.currentPage).isEqualTo(1)
        }
    }

    @Test fun refusedDropRestoresIcon() = checkRefusedDrop(merged = false)

    @Test fun refusedDropRestoresWidgetFromOddHalf() = checkRefusedDrop(merged = true)

    private fun checkRefusedDrop(merged: Boolean) {
        start()
        activity.executeOnLauncher { launcher ->
            assumeTrue((launcher.cellPosMapper is TwoPanelCellPosMapper) == merged)
            launcher.bind(3)
            val workspace = launcher.workspace
            val item = if (merged) LauncherAppWidgetInfo() else ItemInfo()
            item.id = 42
            item.container = CONTAINER_DESKTOP
            item.screenId = 3
            item.cellX = 0
            item.cellY = 1
            item.spanX = 1
            item.spanY = 1
            val pos = launcher.cellPosMapper.mapModelToPresenter(item)
            val page = workspace.getScreenWithId(pos.screenId)
            val cell = if (merged) LauncherAppWidgetHostView(launcher) else View(launcher)
            cell.tag = item
            val lp = CellLayoutLayoutParams(pos.cellX, pos.cellY, 1, 1)
            page.shortcutsAndWidgets.addView(cell, lp)
            cell.layout(0, 0, 100, 100)
            cell.visibility = View.INVISIBLE
            workspace.mDragInfo = CellInfo(cell, 3, CONTAINER_DESKTOP, pos.cellX, pos.cellY, 1, 1)
            val drag = DropTarget.DragObject(launcher).apply {
                dragSource = workspace
                originalDragInfo = item
                dragInfo = item
                if (merged) {
                    dragView = LauncherDragView(launcher, cell, 100, 100, 0, 0, 1f, 1f, 0f, false)
                    assertThat(cell.parent).isSameInstanceAs(dragView)
                }
            }
            page.markCellsAsUnoccupiedForView(cell)
            assertThat(page.isOccupied(pos.cellX, pos.cellY)).isFalse()
            workspace.onDropCompleted(workspace, drag, false)
            assertThat(cell.parent).isSameInstanceAs(page.shortcutsAndWidgets)
            assertThat(cell.visibility).isEqualTo(View.VISIBLE)
            assertThat(cell.layoutParams).isSameInstanceAs(lp)
            assertThat(page.isOccupied(pos.cellX, pos.cellY)).isTrue()
            assertThat(item.screenId).isEqualTo(3)
        }
    }

    private fun startWithPages(vararg ids: Int) {
        start()
        activity.executeOnLauncher { launcher ->
            launcher.store("{}")
            launcher.bind(*ids)
        }
        activity.waitUntil("Workspace has not laid out the pages") {
            it.workspace.isPageScrollsInitialized && !it.workspace.isLayoutRequested
        }
    }

    private fun Workspace<*>.layoutPages() {
        measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
        layout(left, top, right, bottom)
    }

    private fun Workspace<*>.touch(action: Int) {
        val event = MotionEvent.obtain(0, 0, action, width / 2f, height / 2f, 0)
        try {
            onTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun Workspace<*>.checkShown(id: Int) {
        assertThat(getScreenIdForPageIndex(currentPage)).isEqualTo(id)
        assertThat(nextPage).isEqualTo(currentPage)
        assertThat(isPageScrollsInitialized).isTrue()
        assertThat(scrollX).isEqualTo(getScrollForPage(currentPage))
    }

    @Test
    fun idleInsertionSortsBeforeLayoutAndKeepsTheShownPage() {
        startWithPages(1, 2)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.store("""{"order":[3,0,1,2]}""")
            with(launcher.workspace) {
                setCurrentPage(1)
                insertNewWorkspaceScreens(IntSet.wrap(3))
                checkOrder(3, 0, 1, 2)
                assertThat(currentPage).isEqualTo(2)
                layoutPages()
                checkShown(1)
            }
        }
    }

    @Test
    fun insertionDuringSnapSortsOnlyAfterArrival() {
        startWithPages(1, 2)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.store("""{"order":[4,3,0,1,2]}""")
            with(launcher.workspace) {
                setCurrentPage(1)
                assertThat(snapToPage(2, 1000)).isTrue()
                val destination = mScroller.finalX
                val scroll = scrollX
                insertNewWorkspaceScreens(IntSet.wrap(3, 4))
                checkOrder(0, 1, 2, 4, 3)
                assertThat(currentPage).isEqualTo(1)
                assertThat(nextPage).isEqualTo(2)
                assertThat(scrollX).isEqualTo(scroll)
                assertThat(mScroller.finalX).isEqualTo(destination)
                layoutPages()
                assertThat(isPageInTransition).isTrue()
                checkOrder(0, 1, 2, 4, 3)
            }
        }
        activity.waitUntil("Workspace did not settle") { !it.workspace.isPageInTransition }
        activity.executeOnLauncher { launcher ->
            launcher.workspace.checkOrder(4, 3, 0, 1, 2)
            launcher.workspace.checkShown(2)
        }
    }

    @Test
    fun insertionWaitsForReleaseWhenFingerCatchesSnap() {
        startWithPages(1, 2)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.store("""{"order":[3,0,1,2]}""")
            with(launcher.workspace) {
                setCurrentPage(1)
                assertThat(snapToPage(2, 1000)).isTrue()
                touch(MotionEvent.ACTION_DOWN)
                assertThat(isHandlingTouch).isTrue()
                insertNewWorkspaceScreens(IntSet.wrap(3))
                assertThat(currentPage).isEqualTo(1)
                assertThat(nextPage).isEqualTo(2)
                layoutPages()
                checkOrder(0, 1, 2, 3)
                touch(MotionEvent.ACTION_CANCEL)
            }
        }
        activity.waitUntil("Workspace did not settle") { !it.workspace.isPageInTransition }
        activity.executeOnLauncher { launcher ->
            launcher.workspace.checkOrder(3, 0, 1, 2)
            launcher.workspace.checkShown(2)
        }
    }

    @Test
    fun stripAndAppendBeforeOneLayoutRestoresScrollEvenWithoutReordering() {
        startWithPages(1, 2)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.store("""{"order":[0,2,3],"keep":[2]}""")
            with(launcher.workspace) {
                disableLayoutTransitions()
                try {
                    setCurrentPage(2)
                    stripEmptyScreens()
                    checkOrder(0, 2)
                    insertNewWorkspaceScreens(IntSet.wrap(3))
                    checkOrder(0, 2, 3)
                    layoutPages()
                    checkShown(2)
                } finally {
                    enableLayoutTransitions()
                }
            }
        }
    }

    @Test
    fun insertionDoesNotReviveCancelledLoopSnap() {
        startWithPages(1, 2)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            LauncherPrefs.get(launcher).putSync(LauncherPrefs.LOOP_PAGES.to(true))
            launcher.store("""{"order":[3,0,1,2]}""")
            with(launcher.workspace) {
                setCurrentPage(2)
                touch(MotionEvent.ACTION_DOWN)
                val stride = getScrollForPage(1) - getScrollForPage(0)
                scrollBy(stride / 2, 0)
                val first = getChildAt(0)
                assertThat(first.translationX).isNotEqualTo(0f)
                assertThat(snapToPageWithVelocity(3, 0)).isTrue()
                resetTouchState()
                assertThat(nextPage).isEqualTo(0)
                insertNewWorkspaceScreens(IntSet.wrap(3))
                layoutPages()
                computeScroll()
                assertThat(first.translationX).isEqualTo(0f)
                assertThat(isPageInTransition).isFalse()
            }
        }
        // The waiting sort is posted.
        activity.executeOnLauncher { launcher ->
            launcher.workspace.checkOrder(3, 0, 1, 2)
            launcher.workspace.checkShown(2)
        }
    }

    @Test
    fun insertionKeepsThePlusPageInSight() {
        startWithPages(1, 2)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.store("""{"order":[3,0,1,2]}""")
            with(launcher.workspace) {
                insertExtraEmptyScreens()
                layoutPages()
                setCurrentPage(3)
                insertNewWorkspaceScreens(IntSet.wrap(3, 4))
                checkOrder(3, 0, 1, 2, 4, EXTRA_EMPTY_SCREEN_ID)
                layoutPages()
                checkShown(EXTRA_EMPTY_SCREEN_ID)
            }
        }
    }

    @Test
    fun insertionKeepsPairsWholeBeforeBothExtraPages() {
        startWithPages(3)
        activity.executeOnLauncher { launcher ->
            assumeTrue(launcher.workspace.panelCount == 2)
            launcher.store("""{"order":[5,0,3]}""")
            with(launcher.workspace) {
                setCurrentPage(2)
                insertExtraEmptyScreens()
                insertNewWorkspaceScreens(IntSet.wrap(5))
                checkOrder(4, 5, 0, 1, 2, 3, EXTRA_EMPTY_SCREEN_ID, EXTRA_EMPTY_SCREEN_SECOND_ID)
                layoutPages()
                checkShown(2)
            }
        }
    }

    @Test
    fun rebindWithoutTheShownPageStartsAtZeroOutsideHomeEdit() {
        startWithPages(1, 2, 3, 4)
        activity.executeOnLauncher { launcher ->
            val workspace = launcher.workspace
            assertThat(launcher.homeEditController.isActive).isFalse()
            workspace.setCurrentPage(workspace.pageCount - workspace.panelCount)
            val callbacks = launcher.modelCallbacks
            val ordered = callbacks.orderedScreenIds(IntArray.wrap(2))
            val first = callbacks.getPagesToBindSynchronously(ordered)
            assertThat(first.isEmpty).isTrue()
            workspace.removeAllWorkspaceScreens()
            callbacks.bindScreens(ordered, first)
            val pairs = launcher.deviceProfile.deviceProperties.isTwoPanels
            workspace.pageIndicator.setPauseScroll(false, pairs)
            assertThat(workspace.currentPage).isEqualTo(0)
            workspace.layoutPages()
            workspace.checkShown(0)
        }
    }

    @Test fun sortKeepsWidgetAndCurrentPage() = checkSort(rtl = false)

    @Test fun sortKeepsWidgetAndCurrentPageRtl() = checkSort(rtl = true)

    private fun checkSort(rtl: Boolean) {
        start()
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.workspace.mIsRtl = rtl
            launcher.store("{}")
            launcher.bind(2, 1)
            launcher.workspace.checkOrder(0, 1, 2)
            launcher.workspace.insertExtraEmptyScreens()
        }
        activity.waitUntil("Workspace has not laid out the pages") {
            it.workspace.isPageScrollsInitialized && !it.workspace.isLayoutRequested
        }
        activity.executeOnLauncher { launcher ->
            val workspace = launcher.workspace
            val pages = workspace.screenOrder.associateWith { workspace.getScreenWithId(it) }
            val widget = LauncherAppWidgetHostView(launcher)
            widget.tag = LauncherAppWidgetInfo().apply {
                container = CONTAINER_DESKTOP
                screenId = 0
            }
            val parent = workspace.getScreenWithId(0).shortcutsAndWidgets
            parent.addView(widget, CellLayoutLayoutParams(0, 0, 1, 1))
            assertThat(widget.isAttachedToWindow).isTrue()
            var detached = false
            widget.addOnAttachStateChangeListener(
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) = Unit
                    override fun onViewDetachedFromWindow(v: View) {
                        detached = true
                    }
                }
            )
            workspace.setCurrentPage(0)
            assertThat(workspace.sortPages()).isTrue()
            workspace.checkOrder(0, 1, 2, EXTRA_EMPTY_SCREEN_ID)
            launcher.store("""{"order":[2,1,0]}""")
            val before = HomePages(launcher).snapshot()
            assertThat(workspace.sortPages()).isTrue()
            workspace.checkOrder(2, 1, 0, EXTRA_EMPTY_SCREEN_ID)
            assertThat(workspace.currentPage).isEqualTo(2)
            assertThat(workspace.scrollX).isEqualTo(workspace.getScrollForPage(2))
            assertThat(workspace.isPageInTransition).isFalse()
            assertThat(workspace.mapOverVisibleItems { _, _ -> true }).isSameInstanceAs(widget)
            pages.forEach { (id, page) ->
                assertThat(workspace.getScreenWithId(id)).isSameInstanceAs(page)
            }
            assertThat(widget.parent).isSameInstanceAs(parent)
            assertThat(detached).isFalse()
            assertThat(HomePages(launcher).snapshot()).isEqualTo(before)
        }
    }

    @Test
    fun sortRefusesBindingDragAndTransition() {
        start()
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.store("{}")
            launcher.bind(1)
            val workspace = launcher.workspace
            launcher.store("""{"order":[1,0]}""")
            try {
                launcher.modelCallbacks.workspaceLoading = true
                assertThat(workspace.sortPages()).isFalse()
                launcher.modelCallbacks.workspaceLoading = false
                workspace.mIsPageInTransition = true
                assertThat(workspace.sortPages()).isFalse()
                workspace.mIsPageInTransition = false
                workspace.mDragInfo = CellInfo(View(launcher), 0, CONTAINER_DESKTOP, 0, 0, 1, 1)
                assertThat(workspace.sortPages()).isFalse()
                workspace.checkOrder(0, 1)
            } finally {
                workspace.mDragInfo = null
                workspace.mIsPageInTransition = false
                launcher.modelCallbacks.workspaceLoading = false
            }
        }
    }

    @Test
    fun sortRefusedForADragIsDoneLater() {
        startWithPages(1)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            val workspace = launcher.workspace
            launcher.store("""{"order":[1,0]}""")
            try {
                workspace.mDragInfo = CellInfo(View(launcher), 0, CONTAINER_DESKTOP, 0, 0, 1, 1)
                workspace.sortPagesWhenPossible()
                workspace.checkOrder(0, 1)
            } finally {
                workspace.mDragInfo = null
            }
            // As the end of a drag does.
            workspace.sortPagesIfPending()
        }
        activity.waitUntil("The waiting sort was lost") { it.workspace.screenOrder.get(0) == 1 }
        activity.executeOnLauncher { it.workspace.checkOrder(1, 0) }
    }

    @Test
    fun sortRefusesPartialAndFullFeed() {
        startWithPages(1)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            val workspace = launcher.workspace
            launcher.store("""{"order":[1,0]}""")
            val scroll = workspace.scrollX
            try {
                for (progress in listOf(0.5f, 1f, 0.5f)) {
                    workspace.onOverlayScrollChanged(progress)
                    assertThat(workspace.sortPages()).isFalse()
                    workspace.checkOrder(0, 1)
                    assertThat(workspace.scrollX).isEqualTo(scroll)
                }
            } finally {
                workspace.onOverlayScrollChanged(0f)
            }
            assertThat(workspace.sortPages()).isTrue()
            workspace.checkOrder(1, 0)
        }
    }

    @Test
    fun sortRefusesPartlyVisibleSidePage() {
        startWithPages(1)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            val workspace = launcher.workspace
            launcher.store("""{"order":[1,0]}""")
            launcher.homeEditController.hasSidePage = true
            try {
                val scroll = workspace.getScrollForPage(0) + if (workspace.mIsRtl) 1 else -1
                workspace.scrollTo(scroll, 0)
                assertThat(workspace.isPartlyOnSidePage).isTrue()
                assertThat(workspace.sortPages()).isFalse()
                workspace.checkOrder(0, 1)
                assertThat(workspace.scrollX).isEqualTo(scroll)
            } finally {
                workspace.setCurrentPage(0)
                launcher.homeEditController.hasSidePage = false
            }
        }
    }

    @Test
    fun sortKeepsBothPanelsInSight() {
        startWithPages(3, 4)
        activity.executeOnLauncher { launcher ->
            val workspace = launcher.workspace
            assumeTrue(workspace.panelCount == 2)
            workspace.checkOrder(0, 1, 2, 3, 4, 5)
            workspace.setCurrentPage(2)
            val left = workspace.getScreenWithId(2)
            val right = workspace.getScreenWithId(3)
            launcher.store("""{"order":[5,0,3]}""")
            assertThat(workspace.sortPages()).isTrue()
            workspace.checkOrder(4, 5, 0, 1, 2, 3)
            assertThat(workspace.currentPage).isEqualTo(4)
            assertThat(workspace.getChildAt(4)).isSameInstanceAs(left)
            assertThat(workspace.getChildAt(5)).isSameInstanceAs(right)
            assertThat(workspace.scrollX).isEqualTo(workspace.getScrollForPage(4))
            assertThat(workspace.isPageInTransition).isFalse()
        }
    }

    @Test
    fun sortKeepsCurrentPlusPageLast() {
        startWithPages(1)
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.workspace.insertExtraEmptyScreens()
        }
        activity.waitUntil("Plus page has not been laid out") {
            it.workspace.isPageScrollsInitialized && !it.workspace.isLayoutRequested
        }
        activity.executeOnLauncher { launcher ->
            val workspace = launcher.workspace
            workspace.setCurrentPage(2)
            val plus = workspace.getChildAt(2)
            val scroll = workspace.scrollX
            launcher.store("""{"order":[1,0]}""")
            assertThat(workspace.sortPages()).isTrue()
            workspace.checkOrder(1, 0, EXTRA_EMPTY_SCREEN_ID)
            assertThat(workspace.currentPage).isEqualTo(2)
            assertThat(workspace.getChildAt(2)).isSameInstanceAs(plus)
            assertThat(workspace.scrollX).isEqualTo(scroll)
        }
    }

    @Test
    fun plusPageIsNotCountedInTheDescription() {
        startWithPages(2, 4)
        activity.executeOnLauncher { launcher ->
            val workspace = launcher.workspace
            val panels = workspace.panelCount
            val total = workspace.childCount / panels
            fun checkPages() {
                for (page in 0 until total) {
                    assertThat(workspace.getPageDescription(page * panels))
                        .isEqualTo(
                            launcher.getString(R.string.workspace_scroll_format, page + 1, total)
                        )
                }
            }
            checkPages()
            workspace.insertExtraEmptyScreens()
            assertThat(workspace.childCount).isEqualTo((total + 1) * panels)
            checkPages()
            for (index in total * panels until workspace.childCount) {
                assertThat(workspace.getPageDescription(index))
                    .isEqualTo(launcher.getString(R.string.workspace_new_page))
            }
        }
    }

    @Test
    fun mergedPageSurvivesWithOddKeepButNotMainAlone() {
        start()
        activity.executeOnLauncher { launcher ->
            assumeTrue(launcher.cellPosMapper is TwoPanelCellPosMapper)
            launcher.store("""{"order":[5,0],"keep":[5]}""")
            launcher.bind(5)
            val workspace = launcher.workspace
            workspace.stripEmptyScreens()
            workspace.checkOrder(4, 0)
            assertThat(workspace.getPageIndexForModelScreenId(5)).isEqualTo(0)
            launcher.store("""{"order":[0,5],"main":5}""")
            assertThat(workspace.sortPages()).isTrue()
            workspace.checkOrder(0, 4)
            assertThat(workspace.getPageIndexForModelScreenId(5)).isEqualTo(1)
            assertThat(HomePages(launcher).kept().isEmpty).isTrue()
            workspace.stripEmptyScreens()
            workspace.checkOrder(0)
        }
    }

    @Test
    fun newPairStartsEvenAboveReservedIds() {
        start()
        activity.executeOnLauncher { launcher ->
            assumeTrue(launcher.deviceProfile.deviceProperties.isTwoPanels)
            launcher.store("""{"order":[8,3,0]}""")
            launcher.bind(3)
            val workspace = launcher.workspace
            workspace.insertExtraEmptyScreens()
            val ids = workspace.commitExtraEmptyScreens()
            if (workspace.panelCount == 2) {
                assertThat(ids).isEqualTo(IntSet.wrap(10, 11))
                workspace.checkOrder(2, 3, 0, 1, 10, 11)
            } else {
                assertThat(ids).isEqualTo(IntSet.wrap(10))
                workspace.checkOrder(2, 0, 10)
            }
        }
    }
}
