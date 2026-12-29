/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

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
