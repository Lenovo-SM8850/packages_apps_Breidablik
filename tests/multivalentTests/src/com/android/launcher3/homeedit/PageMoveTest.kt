/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.graphics.PointF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherState.EDIT_MODE
import com.android.launcher3.R
import com.android.launcher3.homeedit.HomeEditController.Mode
import com.android.launcher3.integration.util.LauncherActivityScenarioRule
import com.android.launcher3.model.HomePages
import com.android.launcher3.testutil.rule.TestRules.overrideApplicationInActivity
import com.android.launcher3.util.IntArray
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.SandboxApplication
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.junit.MockitoJUnit

/** Moving a page with the strip of small pages. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class PageMoveTest {
    @get:Rule val mockito = MockitoJUnit.rule()
    @get:Rule val app = SandboxApplication().withModelDependency()
    @get:Rule val appOverride = overrideApplicationInActivity(app, mockito)
    @get:Rule val activity = LauncherActivityScenarioRule<Launcher>()

    private val Launcher.view
        get() = dragLayer.children.filterIsInstance<HomeEditView>().single()

    private val Launcher.row
        get() = view.children.filterIsInstance<HomeEditRow>().single()

    private val Launcher.tiles
        get() = row.buttons.filterIsInstance<PageStripTile>()

    /** The buttons above the pages, in the order in which the pages were first shown. */
    private val Launcher.moveButtons
        get() = view.children.mapNotNull { it.findViewById<View>(R.id.home_edit_move) }.toList()

    private fun Launcher.moveButton(number: Int) =
        moveButtons.single { it.contentDescription == getString(R.string.page_move, number) }

    private val Launcher.realPages
        get() = workspace.screenOrder.toArray().filter { it >= 0 }

    /** Shows the small view of the pages 0, 1 and 2. */
    private fun startEditing() {
        LauncherPrefs.get(app).putSync(LauncherPrefs.WORKSPACE_LOCK.to(false))
        activity.initializeActivity()
        activity.waitUntil("Workspace is still binding") { !it.isWorkspaceLoading }
        activity.executeOnLauncher { launcher ->
            assumeTrue(!launcher.deviceProfile.deviceProperties.isTwoPanels)
            val db = launcher.model.modelDbController.openStoreName
            val pages = HomePages(launcher)
            assertThat(pages.restore("""{"$db":{"keep":[1,2]}}""")).isTrue()
            launcher.workspace.removeAllWorkspaceScreens()
            launcher.modelCallbacks.bindScreens(IntArray.wrap(0, 1, 2), IntSet.wrap(0))
            launcher.workspace.pageIndicator.setPauseScroll(false, false)
        }
        waitForPages()
        activity.waitUntil("The small view does not open") { it.homeEditController.enter() }
        activity.waitUntil("The small view is not open") {
            it.stateManager.isInStableState(EDIT_MODE) && !it.stateManager.isInTransition
        }
        waitForPages()
    }

    private fun waitForPages() =
        activity.waitUntil("Workspace has not laid out the pages") {
            !it.workspace.isLayoutRequested && !it.workspace.isPageInTransition
        }

    private fun openStrip(number: Int) {
        activity.executeOnLauncher { launcher ->
            assertThat(launcher.moveButton(number).isEnabled).isTrue()
            assertThat(launcher.moveButton(number).performClick()).isTrue()
        }
        waitForPages()
    }

    private fun waitForOrder(vararg ids: Int) {
        activity.waitUntil("The pages are not shown as ${ids.toList()}") {
            it.realPages == ids.toList()
        }
        activity.waitUntil("The strip does not follow") { launcher ->
            launcher.tiles.map { it.screenIds.single() } == ids.toList()
        }
    }

    /** Checks the tiles, of which the one of the page [moving] is marked. */
    private fun Launcher.checkStrip(moving: Int, done: Boolean) {
        val number = realPages.indexOf(moving) + 1
        val tileTexts =
            (1..3).map {
                getString(if (it == number) R.string.page_moving else R.string.page_move_to, it)
            }
        val close = getString(if (done) R.string.home_edit_done else android.R.string.cancel)
        assertThat(row.buttons.map { it.contentDescription.toString() })
            .isEqualTo(listOf(close) + tileTexts)
        assertThat(tiles.filter { it.isSelected }.map { it.screenIds })
            .containsExactly(listOf(moving))
        assertThat(workspace.getScreenIdForPageIndex(workspace.nextPage)).isEqualTo(moving)
    }

    @Test
    fun tapMovesThePageAndASecondTapPutsItBack() {
        startEditing()
        openStrip(1)
        activity.executeOnLauncher { launcher ->
            launcher.checkStrip(moving = 0, done = false)
            // The page itself.
            launcher.tiles[0].performClick()
            launcher.checkStrip(moving = 0, done = false)
            launcher.tiles[2].performClick()
        }
        waitForOrder(1, 2, 0)
        activity.executeOnLauncher { launcher ->
            launcher.checkStrip(moving = 0, done = true)
            launcher.tiles[0].performClick()
        }
        waitForOrder(0, 1, 2)
        activity.executeOnLauncher { launcher ->
            launcher.checkStrip(moving = 0, done = true)
            launcher.row.buttons.first().performClick()
            assertThat(launcher.tiles).isEmpty()
            assertThat(launcher.homeEditController.mode).isEqualTo(Mode.PAGES)
        }
    }

    @Test
    fun backClosesOnlyTheStrip() {
        startEditing()
        openStrip(2)
        activity.executeOnLauncher { launcher ->
            launcher.checkStrip(moving = 1, done = false)
            launcher.homeEditController.onBackInvoked()
            assertThat(launcher.tiles).isEmpty()
            assertThat(launcher.homeEditController.mode).isEqualTo(Mode.PAGES)
            assertThat(launcher.realPages).containsExactly(0, 1, 2).inOrder()
        }
    }

    @Test
    fun selectingClosesTheStrip() {
        startEditing()
        openStrip(1)
        activity.executeOnLauncher { launcher ->
            launcher.homeEditController.startSelecting()
            assertThat(launcher.homeEditController.mode).isEqualTo(Mode.SELECTING)
            assertThat(launcher.tiles).isEmpty()
            launcher.homeEditController.stopSelecting()
            assertThat(launcher.tiles).isEmpty()
        }
    }

    @Test
    fun lockClosesTheStrip() {
        startEditing()
        openStrip(1)
        activity.executeOnLauncher { launcher ->
            LauncherPrefs.get(launcher).putSync(LauncherPrefs.WORKSPACE_LOCK.to(true))
            launcher.homeEditController.onPagesChanged()
            assertThat(launcher.tiles).isEmpty()
        }
    }

    @Test
    fun stripClosesWithoutItsPage() {
        startEditing()
        openStrip(3)
        activity.executeOnLauncher { it.homePageActions.remove(1) }
        waitForOrder(0, 2)
        waitForPages()
        activity.executeOnLauncher { it.homePageActions.remove(1) }
        activity.waitUntil("The strip is still there") { it.tiles.isEmpty() }
    }

    @Test
    fun buttonWaitsForTheEndOfAnUndo() {
        startEditing()
        activity.executeOnLauncher { launcher ->
            launcher.undoDeleteController.begin()
            launcher.homeEditController.onPagesChanged()
            val buttons = (1..3).map { launcher.moveButton(it) }
            assertThat(buttons.map { it.isVisible }).containsExactly(true, true, true)
            assertThat(buttons.map { it.isEnabled }).containsExactly(false, false, false)
            launcher.undoDeleteController.commit()
        }
        activity.waitUntil("The button stays off") { it.moveButton(1).isEnabled }
    }

    @Test
    fun screenReaderMovesByOnePlace() {
        startEditing()
        activity.executeOnLauncher { launcher ->
            assertThat(launcher.moveActions(1)).containsExactly(R.string.page_move_forward)
            assertThat(launcher.moveActions(2))
                .containsExactly(R.string.page_move_back, R.string.page_move_forward)
            assertThat(launcher.moveActions(3)).containsExactly(R.string.page_move_back)
            val tile = launcher.pageTile(1)
            val label = launcher.getString(R.string.page_move_forward)
            val action = tile.nodeActions().single { it.label == label }
            assertThat(tile.performAccessibilityAction(action.id, null)).isTrue()
        }
        activity.waitUntil("The page is not moved") { it.realPages == listOf(1, 0, 2) }
        activity.executeOnLauncher { launcher ->
            assertThat(launcher.moveActions(2))
                .containsExactly(R.string.page_move_back, R.string.page_move_forward)
                .inOrder()
            assertThat(launcher.moveActions(1)).containsExactly(R.string.page_move_forward)
        }
    }

    @Test
    fun anotherPageThatMovesLeavesTheStripAsItIs() {
        startEditing()
        openStrip(3)
        activity.executeOnLauncher { launcher ->
            val tile = launcher.pageTile(1)
            val label = launcher.getString(R.string.page_move_forward)
            val action = tile.nodeActions().single { it.label == label }
            assertThat(tile.performAccessibilityAction(action.id, null)).isTrue()
        }
        waitForOrder(1, 0, 2)
        activity.executeOnLauncher { launcher ->
            assertThat(launcher.row.buttons.first().contentDescription)
                .isEqualTo(launcher.getString(android.R.string.cancel))
            assertThat(launcher.tiles.single { it.isSelected }.screenIds).containsExactly(2)
        }
    }

    /** The middle of a tile in the small view. */
    private fun Launcher.middleOf(tile: View): PointF {
        val point = floatArrayOf(tile.width / 2f, tile.height / 2f)
        dragLayer.getDescendantCoordRelativeToSelf(tile, point)
        dragLayer.mapCoordInSelfToDescendant(view, point)
        return PointF(point[0], point[1])
    }

    private fun Launcher.touch(action: Int, vararg fingers: PointF) {
        val now = SystemClock.uptimeMillis()
        val ids = Array(fingers.size) { i -> MotionEvent.PointerProperties().apply { id = i } }
        val places =
            Array(fingers.size) { i ->
                MotionEvent.PointerCoords().apply {
                    x = fingers[i].x
                    y = fingers[i].y
                }
            }
        val event =
            MotionEvent.obtain(
                now,
                now,
                action,
                fingers.size,
                ids,
                places,
                0,
                0,
                1f,
                1f,
                0,
                0,
                0,
                0,
            )
        view.dispatchTouchEvent(event)
        event.recycle()
    }

    /** Lifts a tile, and moves it to the place of the tile [to]. */
    private fun Launcher.drag(from: Int, to: Int): PointF {
        val tile = tiles[from - 1]
        val target = middleOf(tiles[to - 1])
        assertThat(target).isNotEqualTo(PointF())
        touch(MotionEvent.ACTION_DOWN, middleOf(tile))
        assertThat(tile.performLongClick()).isTrue()
        assertThat(tile.isActivated).isTrue()
        touch(MotionEvent.ACTION_MOVE, target)
        return target
    }

    private fun List<PageStripTile>.areAtRest() = all {
        it.translationX == 0f && it.translationY == 0f && it.translationZ == 0f && !it.isActivated
    }

    private fun waitForTiles() =
        activity.waitUntil("The tiles are not at rest") {
            it.tiles.all(View::isLaidOut) && it.tiles.areAtRest()
        }

    @Test
    fun draggedPageIsMovedToWhereItIsDropped() {
        startEditing()
        openStrip(1)
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            val target = launcher.drag(from = 2, to = 3)
            // It is the page that is moved now.
            assertThat(launcher.tiles.single { it.isSelected }.screenIds).containsExactly(1)
            assertThat(launcher.tiles[1].contentDescription)
                .isEqualTo(launcher.getString(R.string.page_moving, 2))
            assertThat(launcher.realPages).containsExactly(0, 1, 2).inOrder()
            launcher.touch(MotionEvent.ACTION_UP, target)
        }
        waitForOrder(0, 2, 1)
        waitForTiles()
        activity.executeOnLauncher { it.checkStrip(moving = 1, done = true) }
        waitForPages()
        activity.executeOnLauncher { launcher ->
            launcher.touch(MotionEvent.ACTION_UP, launcher.drag(from = 3, to = 1))
        }
        waitForOrder(1, 0, 2)
        waitForTiles()
    }

    @Test
    fun pageDroppedOnItsOwnPlaceIsNotMoved() {
        startEditing()
        openStrip(1)
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            val own = launcher.middleOf(launcher.tiles[0])
            launcher.drag(from = 1, to = 2)
            launcher.touch(MotionEvent.ACTION_MOVE, own)
            launcher.touch(MotionEvent.ACTION_UP, own)
        }
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            assertThat(launcher.homePageActions.canMove(0)).isTrue()
            launcher.checkStrip(moving = 0, done = false)
            assertThat(launcher.realPages).containsExactly(0, 1, 2).inOrder()
        }
    }

    /** Checks that nothing is moved if [cancel] is run while a tile is held at another place. */
    private fun checkCancel(closes: Boolean, cancel: (Launcher, PointF) -> Unit) {
        startEditing()
        openStrip(1)
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            val tiles = launcher.tiles
            val target = launcher.drag(from = 1, to = 3)
            cancel(launcher, target)
            // The rest of the gesture does nothing.
            launcher.touch(MotionEvent.ACTION_MOVE, target)
            launcher.touch(MotionEvent.ACTION_UP, target)
            if (closes) {
                assertThat(launcher.tiles).isEmpty()
                assertThat(tiles.areAtRest()).isTrue()
            }
        }
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            assertThat(launcher.realPages).containsExactly(0, 1, 2).inOrder()
            if (!closes) launcher.checkStrip(moving = 0, done = false)
        }
    }

    @Test
    fun canceledTouchEndsTheDrag() =
        checkCancel(closes = false) { launcher, target ->
            launcher.touch(MotionEvent.ACTION_CANCEL, target)
        }

    @Test
    fun secondFingerEndsTheDrag() =
        checkCancel(closes = false) { launcher, target ->
            val action =
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            launcher.touch(action, target, PointF(1f, 1f))
        }

    @Test
    fun backEndsTheDrag() =
        checkCancel(closes = true) { launcher, _ -> launcher.homeEditController.onBackInvoked() }

    @Test
    fun selectingEndsTheDrag() =
        checkCancel(closes = true) { launcher, _ -> launcher.homeEditController.startSelecting() }

    @Test
    fun lockEndsTheDrag() =
        checkCancel(closes = true) { launcher, _ ->
            LauncherPrefs.get(launcher).putSync(LauncherPrefs.WORKSPACE_LOCK.to(true))
            launcher.homeEditController.onPagesChanged()
        }

    @Test
    fun removedStripEndsTheDrag() {
        startEditing()
        openStrip(1)
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            val row = launcher.row
            val tiles = launcher.tiles
            launcher.drag(from = 1, to = 3)
            launcher.view.removeView(row)
            assertThat(tiles.areAtRest()).isTrue()
        }
    }

    @Test
    fun removedPageEndsTheDrag() {
        startEditing()
        openStrip(1)
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            launcher.drag(from = 1, to = 3)
            launcher.homePageActions.remove(1)
        }
        waitForOrder(0, 2)
        waitForTiles()
    }

    @Test
    fun secondFingerBeforeTheLongPressPreventsTheDrag() {
        startEditing()
        openStrip(1)
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            val tile = launcher.tiles[0]
            val finger = launcher.middleOf(tile)
            val beside = PointF(1f, 1f)
            val index = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            launcher.touch(MotionEvent.ACTION_DOWN, finger)
            launcher.touch(MotionEvent.ACTION_POINTER_DOWN or index, finger, beside)
            launcher.touch(MotionEvent.ACTION_POINTER_UP or index, finger, beside)
            launcher.touch(MotionEvent.ACTION_MOVE, finger)
            assertThat(tile.performLongClick()).isFalse()
            assertThat(tile.isActivated).isFalse()
            launcher.touch(MotionEvent.ACTION_CANCEL, finger)
        }
    }

    @Test
    fun resultOfAnEarlierTapLeavesTheHeldPage() {
        startEditing()
        openStrip(1)
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            launcher.drag(from = 1, to = 3)
            launcher.row.onPageNotMoved()
            assertThat(launcher.tiles[0].isActivated).isTrue()
            launcher.touch(MotionEvent.ACTION_CANCEL, PointF())
        }
    }

    @Test
    fun longPressWithoutAFingerDoesNothing() {
        startEditing()
        openStrip(1)
        waitForTiles()
        activity.executeOnLauncher { launcher ->
            val tile = launcher.tiles[1]
            assertThat(tile.performLongClick()).isFalse()
            assertThat(launcher.tiles.areAtRest()).isTrue()
            assertThat(launcher.tiles.single { it.isSelected }.screenIds).containsExactly(0)
            assertThat(tile.nodeActions().map { it.id })
                .doesNotContain(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            assertThat(tile.nodeActions().map { it.id })
                .contains(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun Launcher.pageTile(number: Int) =
        view.children.single { it.contentDescription == getString(R.string.page_open, number) }

    private fun View.nodeActions(): List<AccessibilityNodeInfo.AccessibilityAction> =
        AccessibilityNodeInfo(this).also(::onInitializeAccessibilityNodeInfo).actionList

    private fun Launcher.moveActions(number: Int): List<Int> {
        val texts =
            listOf(R.string.page_move_back, R.string.page_move_forward).associateBy(::getString)
        return pageTile(number).nodeActions().mapNotNull { texts[it.label?.toString()] }
    }
}
