/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Looper
import android.os.UserHandle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.core.view.children
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.HomePageActions
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.accessibility.LauncherAccessibilityDelegate
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.endStackAddition
import com.android.launcher3.logging.StatsLogManager.LauncherEvent
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.StackAddResult
import com.android.launcher3.model.StackAddResult.*
import com.android.launcher3.model.StackEditResult
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.popup.AppWidgetSystemShortcuts
import com.android.launcher3.releaseStackEdit
import com.android.launcher3.util.PendingRequestArgs
import com.android.launcher3.views.OptionsPopupView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

@RunWith(AndroidJUnit4::class)
class WidgetStackSheetTest : StackSheetHost() {

    private var edited: ((StackEditResult) -> Unit)? = null
    /** The place of the addition that was started. */
    private var added: StackSheetState? = null
    private val orders = mutableListOf<List<Int>>()

    @Before
    fun setUpActions() {
        doAnswer {
                orders += it.getArgument<List<Int>>(1)
                edited = it.getArgument(2)
            }
            .whenever(actions)
            .reorderStack(any(), any(), any())
        doAnswer { edited = it.getArgument(2) }
            .whenever(actions)
            .takeOutStackMember(any(), any(), any())
        doAnswer { edited = it.getArgument(2) }
            .whenever(actions)
            .removeStackMember(any(), any(), any())
        doAnswer { added = place(it.getArgument(0)) }.whenever(stackAdd).addFromPicker(any())
        doAnswer { added = place(it.getArgument(0)) }.whenever(stackAdd).addFromPage(any(), any())
    }

    private fun finishEdit(result: StackEditResult) {
        checkNotNull(edited).invoke(result)
        edited = null
        idle()
    }

    private fun place(vararg rows: LauncherAppWidgetInfo) =
        StackSheetState(STORE, rows.map { it.id })

    private fun finishAddition(result: StackAddResult) {
        launcher.endStackAddition(checkNotNull(added), result)
        added = null
        idle()
    }

    /** Whether nothing waits, not even for a later time, once the scroll bar is hidden. */
    private val isQuiet: Boolean
        get() {
            val looper = shadowOf(Looper.getMainLooper())
            looper.idleFor(Duration.ofSeconds(3))
            return looper.nextScheduledTaskTime == Duration.ZERO
        }

    /** The message without a sheet, which must not come again. */
    private fun takeToast(): String? {
        val text = ShadowToast.getTextOfLatestToast()
        ShadowToast.reset()
        assertThat(takeMessage()).isNull()
        assertThat(ShadowToast.getLatestToast()).isNull()
        return text
    }

    /** The message, which must not come again. */
    private fun takeMessage(): String? {
        val text = snackbar()
        repeat(2) {
            AbstractFloatingView.closeOpenViews(launcher, false, AbstractFloatingView.TYPE_SNACKBAR)
            restore.onWorkspaceBound()
            comeHome()
            assertThat(snackbar()).isNull()
        }
        return text
    }

    private fun WidgetStackSheet.names() =
        memberViews.map { it.view<TextView>(R.id.widget_stack_row_name).text.toString() }

    private fun WidgetStackSheet.handle(place: Int): View =
        memberViews[place].requireViewById(R.id.widget_stack_row_handle)

    private fun WidgetStackSheet.isVisible(id: Int) = view<View>(id).visibility == View.VISIBLE

    /** Where the middle of the row at [place] is on the screen. */
    private fun WidgetStackSheet.middle(place: Int): Float =
        IntArray(2).let {
            memberViews[place].getLocationOnScreen(it)
            it[1] + memberViews[place].height / 2f
        }

    /** Sends [action] of the fingers at [places]. */
    private fun View.touch(action: Int, vararg places: Float) {
        val fingers = Array(places.size) { i -> MotionEvent.PointerProperties().apply { id = i } }
        val coords = Array(places.size) { i -> MotionEvent.PointerCoords().apply { y = places[i] } }
        val event =
            MotionEvent.obtain(0, 0, action, places.size, fingers, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    /** Lets a finger take the row at [from] to the middle of that at [to]. */
    private fun WidgetStackSheet.dragRow(from: Int, to: Int, end: Int = MotionEvent.ACTION_UP) {
        val start = middle(from)
        val stop = middle(to)
        val handle = handle(from)
        handle.touch(MotionEvent.ACTION_DOWN, start)
        handle.touch(MotionEvent.ACTION_MOVE, stop)
        handle.touch(end, stop)
    }

    private fun WidgetStackSheet.shifts() = memberViews.map { it.translationY }

    private fun threeRows() = listOf(row(1), row(2), row(3))

    @Test
    fun rowsAreTheMembers() {
        val rows = threeRows()
        stack(rows, shown = 1)
        val sheet = open(rows[0])
        assertThat(sheet.memberViews.map { it.texts() })
            .containsExactly(
                listOf("Widget 1", "App 1"),
                listOf("Widget 2", "App 2", "Shown now"),
                listOf("Widget 3", "App 3"),
            )
            .inOrder()
    }

    @Test
    fun rowsFollowTheModel() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        // The first row can leave and another one becomes the anchor.
        stack(listOf(rows[2], rows[1]))
        views.remove(1)
        sheet.refresh()
        assertThat(sheet.names()).containsExactly("Widget 3", "Widget 2").inOrder()
        stack(listOf(rows[2]) + row(4))
        views.remove(2)
        sheet.refresh()
        assertThat(sheet.names()).containsExactly("Widget 3", "Widget 4").inOrder()
    }

    @Test
    fun hiddenRowIsNotListed() {
        val rows = threeRows()
        stack(rows.drop(1), stored = rows)
        assertThat(open(rows[1]).names()).containsExactly("Widget 2", "Widget 3").inOrder()
    }

    /** What the home screen shows of a stack of two until the undo for [removed] ends. */
    private fun hideRemoved(removed: LauncherAppWidgetInfo, survivor: LauncherAppWidgetInfo) {
        views.clear()
        // Still a row of the old stack.
        plain(survivor)
        whenever(undo.singleSurvivor).thenReturn(survivor)
        whenever(undo.hasPending()).thenReturn(true)
        addition = UndoPending
        assertThat(removed.id).isNotEqualTo(survivor.id)
    }

    @Test
    fun lastRemovalLeavesTheOneWidget() {
        for (removed in 0..1) {
            val rows = listOf(row(1, setup = true), row(2, setup = true))
            val view = stack(rows)
            val left = rows[1 - removed]
            val sheet = open(rows[0])
            assertThat(sheet.isVisible(R.id.widget_stack_row_handle)).isTrue()
            sheet.options(removed).getChildAt(0).performClick()
            idle()
            verify(actions).removeStackMember(eq(view), eq(rows[removed].id), any())
            hideRemoved(rows[removed], left)
            finishEdit(StackEditResult.DONE)
            assertThat(sheet.isOpen).isTrue()
            assertThat(sheet.names()).containsExactly("Widget ${left.id}")
            assertThat(sheet.handle(0).visibility).isEqualTo(View.GONE)
            assertThat(sheet.memberViews[0].texts()).doesNotContain("Shown now")
            // The setup is all that is left of the options.
            val options = sheet.memberViews[0].view<View>(R.id.widget_stack_row_options)
            assertThat(options.contentDescription).isEqualTo("Settings, Widget ${left.id}")

            // The undo loads the home screen again.
            doReturn(true).whenever(launcher).isWorkspaceLoading
            whenever(undo.singleSurvivor).thenReturn(null)
            whenever(undo.hasPending()).thenReturn(false)
            addition = Allowed
            views.clear()
            sheet.refresh()
            stack(rows)
            doReturn(false).whenever(launcher).isWorkspaceLoading
            restore.onWorkspaceBound()
            idle()
            assertThat(sheet.isOpen).isTrue()
            assertThat(sheet.names()).containsExactly("Widget 1", "Widget 2").inOrder()
            sheet.close(false)
        }
    }

    @Test
    fun closesWithTheStack() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        views.clear()
        sheet.refresh()
        assertThat(sheet.isOpen).isFalse()
    }

    @Test
    fun waitsWhileTheHomeScreenIsLoaded() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        views.clear()
        doReturn(true).whenever(launcher).isWorkspaceLoading
        sheet.refresh()
        assertThat(sheet.isOpen).isTrue()
        doReturn(false).whenever(launcher).isWorkspaceLoading
        stack(rows.drop(1))
        restore.onWorkspaceBound()
        assertThat(sheet.names()).containsExactly("Widget 2", "Widget 3").inOrder()
    }

    @Test
    fun otherStoreHasNoSheet() {
        val rows = threeRows()
        stack(rows)
        whenever(model.modelDbController.openStoreName).thenReturn("other.db")
        WidgetStackSheet.show(launcher, StackSheetState(STORE, listOf(1)), animate = false, ::look)
        assertThat(sheet).isNull()
    }

    @Test
    fun fullStackSaysSo() {
        addition = Full
        val rows = (1..5).map { row(it) }
        stack(rows)
        val sheet = open(rows[0])
        assertThat(sheet.view<TextView>(R.id.widget_stack_no_room).text.toString())
            .isEqualTo("Stack is full")
        assertThat(sheet.isVisible(R.id.widget_stack_no_room)).isTrue()
        assertThat(sheet.isVisible(R.id.widget_stack_picker)).isFalse()
        assertThat(sheet.isVisible(R.id.widget_stack_home_header)).isFalse()
    }

    @Test
    fun switchedOffStackHasNoAddition() {
        addition = Off
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        assertThat(sheet.isVisible(R.id.widget_stack_add_header)).isFalse()
        assertThat(sheet.isVisible(R.id.widget_stack_no_room)).isFalse()
        assertThat(sheet.isVisible(R.id.widget_stack_picker)).isFalse()
        assertThat(sheet.handle(0).visibility).isEqualTo(View.VISIBLE)
    }

    @Test
    fun candidatesThatFitComeFirst() {
        candidates =
            listOf(
                StackCandidate(row(7), WrongSize(4, 2)),
                StackCandidate(row(8), Allowed),
                StackCandidate(row(9), OtherProfile),
            )
        val target = row(1).also(::plain)
        val sheet = open(target)
        val list = sheet.view<ViewGroup>(R.id.widget_stack_candidates).children.toList()
        assertThat(list.map { it.texts() })
            .containsExactly(
                listOf("Widget 8", "App 8"),
                listOf("Widget 7", "App 7", "Needs size 4 × 2"),
                listOf("Widget 9", "App 9", "Different profile"),
            )
            .inOrder()
        assertThat(list.map { it.isEnabled }).containsExactly(true, false, false).inOrder()
        list[1].performClick()
        verify(stackAdd, never()).addFromPage(any(), any())
        list[0].performClick()
        verify(stackAdd).addFromPage(target, candidates[1].widget)
    }

    @Test
    fun everyResultHasItsText() {
        val again = "Something went wrong. Try again."
        val texts =
            mapOf(
                Allowed to null,
                Done to null,
                Cancelled to null,
                Off to again,
                Full to "Stack is full",
                OtherProfile to "Different profile",
                NotRestored to "Not ready yet",
                Pending to "Not ready yet",
                Disabled to "Not available",
                UnknownProvider to "Not available",
                Custom to "Cannot be in a stack",
                NoCommonSize to "No size in common",
                WrongSize(3, 2) to "Needs size 3 × 2",
                IdLimit to "Too many widgets",
                TargetChanged to again,
                StoreChanged to again,
                UndoPending to again,
                Busy to again,
                Failed to again,
            )
        for ((result, text) in texts) {
            assertWithMessage("$result").that(result.message(base)).isEqualTo(text)
        }
        assertThat(WrongSize(3, 2).message(base, spoken = true)).contains("3 wide by 2 high")
        assertThat(StackEditResult.DONE.message(base)).isNull()
        assertThat(StackEditResult.NO_ROOM.message(base)).isEqualTo("Not enough space on this page")
        assertThat(StackEditResult.REFUSED.message(base)).isEqualTo(again)
    }

    @Test
    fun dragIsWrittenWhenItEnds() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        val handle = sheet.handle(0)
        val stop = sheet.middle(2)
        handle.touch(MotionEvent.ACTION_DOWN, sheet.middle(0))
        handle.touch(MotionEvent.ACTION_MOVE, stop)
        idle()
        assertThat(sheet.shifts()[0]).isGreaterThan(0f)
        assertThat(orders).isEmpty()
        handle.touch(MotionEvent.ACTION_UP, stop)
        assertThat(orders).containsExactly(listOf(2, 3, 1))
        stack(listOf(rows[1], rows[2], rows[0]))
        finishEdit(StackEditResult.DONE)
        assertThat(sheet.names()).containsExactly("Widget 2", "Widget 3", "Widget 1").inOrder()
        assertThat(sheet.memberViews.map { it.translationY }).containsExactly(0f, 0f, 0f)
        assertThat(snackbar()).isNull()
    }

    @Test
    fun refusedDragPutsTheRowBack() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        sheet.dragRow(0, 1)
        assertThat(orders).containsExactly(listOf(2, 1, 3))
        finishEdit(StackEditResult.REFUSED)
        assertThat(sheet.names()).containsExactly("Widget 1", "Widget 2", "Widget 3").inOrder()
        assertThat(sheet.memberViews.map { it.translationY }).containsExactly(0f, 0f, 0f)
        assertThat(snackbar()).isEqualTo("Something went wrong. Try again.")
    }

    @Test
    fun cancelledDragWritesNothing() {
        val rows = threeRows()
        stack(rows)
        open(rows[0]).dragRow(0, 2, MotionEvent.ACTION_CANCEL)
        assertThat(orders).isEmpty()
    }

    @Test
    fun closingEndsTheDrag() {
        val rows = threeRows()
        for (isAnimated in listOf(true, false)) {
            stack(rows)
            val sheet = open(rows[0])
            val handle = sheet.handle(0)
            handle.touch(MotionEvent.ACTION_DOWN, sheet.middle(0))
            val stop = sheet.middle(2)
            handle.touch(MotionEvent.ACTION_MOVE, stop)
            sheet.close(isAnimated)
            handle.touch(MotionEvent.ACTION_UP, stop)
            idle()
            assertThat(orders).isEmpty()
        }
    }

    @Test
    fun secondFingerCancelsTheDrag() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        val handle = sheet.handle(0)
        val (start, stop) = sheet.middle(0) to sheet.middle(2)
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        handle.touch(MotionEvent.ACTION_DOWN, start)
        handle.touch(MotionEvent.ACTION_MOVE, sheet.middle(1))
        handle.touch(MotionEvent.ACTION_POINTER_DOWN or second, start, stop)
        // The first one leaves.
        handle.touch(MotionEvent.ACTION_POINTER_UP, start, stop)
        handle.touch(MotionEvent.ACTION_MOVE, stop)
        handle.touch(MotionEvent.ACTION_UP, stop)
        idle()
        assertThat(orders).isEmpty()
        assertThat(sheet.shifts()).containsExactly(0f, 0f, 0f)
        sheet.dragRow(0, 2)
        assertThat(orders).hasSize(1)
    }

    @Test
    fun changedListCancelsTheDrag() {
        val rows = threeRows()
        val changed = listOf(rows[0], rows[2], rows[1])
        for (isRead in listOf(true, false)) {
            stack(rows)
            val sheet = open(rows[0])
            val handle = sheet.handle(0)
            val stop = sheet.middle(2)
            handle.touch(MotionEvent.ACTION_DOWN, sheet.middle(0))
            handle.touch(MotionEvent.ACTION_MOVE, stop)
            // Nothing that matters to the order.
            sheet.refresh()
            assertThat(sheet.memberViews[0].isActivated).isTrue()
            stack(changed)
            if (isRead) {
                sheet.refresh()
                assertThat(sheet.memberViews[0].isActivated).isFalse()
            }
            handle.touch(MotionEvent.ACTION_UP, stop)
            idle()
            assertThat(orders).isEmpty()
            assertThat(sheet.names()).containsExactly("Widget 1", "Widget 3", "Widget 2").inOrder()
            assertThat(sheet.shifts()).containsExactly(0f, 0f, 0f)
            sheet.close(false)
        }
    }

    @Test
    fun oneEditAtATime() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        sheet.dragRow(0, 2)
        sheet.dragRow(1, 0)
        sheet.view<View>(R.id.widget_stack_picker).performClick()
        assertThat(orders).hasSize(1)
        verify(stackAdd, never()).addFromPicker(any())
        finishEdit(StackEditResult.REFUSED)
        // Something else can edit the stack too.
        doReturn(true).whenever(launcher).isStackEditing
        sheet.dragRow(1, 0)
        assertThat(orders).hasSize(1)
        doReturn(false).whenever(launcher).isStackEditing
        sheet.dragRow(1, 0)
        assertThat(orders).hasSize(2)
    }

    @Test
    fun screenReaderAndKeysMoveRows() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        val texts = sheet.memberViews.map { it.view<View>(R.id.widget_stack_row_texts) }
        fun moves(place: Int) =
            AccessibilityNodeInfo().let { info ->
                texts[place].onInitializeAccessibilityNodeInfo(info)
                info.actionList.mapNotNull { it.label?.toString() }
            }
        assertThat(moves(0)).containsExactly("Move down")
        assertThat(moves(1)).containsExactly("Move up", "Move down")
        assertThat(moves(2)).containsExactly("Move up")
        texts[2].performAccessibilityAction(R.id.action_move_up, null)
        assertThat(orders).containsExactly(listOf(1, 3, 2))
        finishEdit(StackEditResult.REFUSED)

        sheet.handle(0).requestFocus()
        val down = KeyEvent.KEYCODE_DPAD_DOWN
        val key = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, down, 0, KeyEvent.META_CTRL_ON)
        assertThat(sheet.dispatchKeyEvent(key)).isTrue()
        assertThat(orders.last()).containsExactly(2, 1, 3).inOrder()
        stack(listOf(rows[1], rows[0], rows[2]))
        finishEdit(StackEditResult.DONE)
        assertThat(sheet.handle(1).isFocused).isTrue()
    }

    @Test
    fun controlsAreNamedWithTheirWidget() {
        val rows = threeRows()
        stack(rows)
        val row = open(rows[0]).memberViews[0]
        fun name(id: Int) = row.view<View>(id).contentDescription.toString()
        assertThat(name(R.id.widget_stack_row_texts)).isEqualTo("Widget 1, App 1, Shown now")
        assertThat(name(R.id.widget_stack_row_options)).isEqualTo("More options, Widget 1")
        assertThat(name(R.id.widget_stack_row_handle)).isEqualTo("Move item, Widget 1")
    }

    private fun WidgetStackSheet.options(place: Int): ViewGroup {
        memberViews[place].view<View>(R.id.widget_stack_row_options).performClick()
        idle()
        return checkNotNull(optionsPopup())
    }

    @Test
    fun optionsOfARow() {
        val rows = listOf(row(1), row(2, setup = true))
        val view = stack(rows)
        val sheet = open(rows[0])
        assertThat(sheet.options(0).texts()).containsExactly("Remove", "Move to home screen")
        optionsPopup()!!.close(false)
        val menu = sheet.options(1)
        assertThat(menu.texts())
            .containsExactly("Remove", "Move to home screen", "Settings")
            .inOrder()
        menu.getChildAt(1).performClick()
        idle()
        verify(actions).takeOutStackMember(eq(view), eq(2), any())
        finishEdit(StackEditResult.NO_ROOM)
        assertThat(snackbar()).isEqualTo("Not enough space on this page")
        assertThat(sheet.isOpen).isTrue()
        sheet.options(0).getChildAt(0).performClick()
        idle()
        verify(actions).removeStackMember(eq(view), eq(1), any())
    }

    @Test
    fun optionsCloseWithTheSheet() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        sheet.options(0)
        views.clear()
        sheet.refresh()
        assertThat(optionsPopup()).isNull()
    }

    @Test
    fun optionsCloseWithTheirRow() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        sheet.options(1)
        stack(listOf(rows[2], rows[1]))
        sheet.refresh()
        assertThat(optionsPopup()).isNotNull()
        // The same row for another widget.
        rows[1].appWidgetId = 300
        sheet.refresh()
        assertThat(optionsPopup()).isNull()

        sheet.options(1)
        stack(listOf(rows[2], row(4)))
        sheet.refresh()
        assertThat(optionsPopup()).isNull()
    }

    @Test
    fun setupIsOnlyForTheShownWidget() {
        val rows = listOf(row(1), row(2, setup = true))
        stack(rows)
        val sheet = open(rows[0])
        val menu = sheet.options(1)
        rows[1].appWidgetId = 300
        menu.getChildAt(2).performClick()
        idle()
        verify(launcher, never()).setWaitingForResult(any())
        sheet.options(1).getChildAt(2).performClick()
        val request = argumentCaptor<PendingRequestArgs>()
        verify(launcher).setWaitingForResult(request.capture())
        assertThat(request.firstValue.widgetId).isEqualTo(300)
    }

    @Test
    fun takenOutWidgetIsNotFollowed() {
        for (taken in 0..1) for (order in listOf(listOf(0, 1), listOf(1, 0))) {
            for (isEarly in listOf(true, false)) {
                val rows = listOf(row(1), row(2))
                views.clear()
                stack(rows)
                val sheet = open(rows[0])
                sheet.options(taken).getChildAt(1).performClick()
                idle()
                views.clear()
                rows.forEach { it.container = CONTAINER_DESKTOP }
                val left = "Widget ${rows[1 - taken].id}"
                if (isEarly) {
                    // Even if the other one is not there yet.
                    plain(rows[taken])
                    sheet.refresh()
                    assertThat(sheet.isOpen).isTrue()
                }
                views.clear()
                order.forEach { plain(rows[it]) }
                if (isEarly) {
                    sheet.refresh()
                    assertThat(sheet.names()).containsExactly(left)
                }
                finishEdit(StackEditResult.DONE)
                assertThat(sheet.names()).containsExactly(left)
                sheet.close(false)
            }
        }
    }

    @Test
    fun takenOutWidgetIsNotFollowedAfterRecreation() {
        for (order in listOf(listOf(0, 1), listOf(1, 0))) {
            val rows = listOf(row(1), row(2))
            views.clear()
            stack(rows)
            open(rows[0]).options(0).getChildAt(1).performClick()
            idle()
            recreate {
                views.clear()
                rows.forEach { it.container = CONTAINER_DESKTOP }
                order.forEach { plain(rows[it]) }
            }
            assertThat(sheet!!.names()).containsExactly("Widget 2")
            sheet!!.close(false)
        }
    }

    @Test
    fun refusedTakeOutKeepsThePlace() {
        val rows = listOf(row(1), row(2))
        stack(rows)
        open(rows[0]).options(1).getChildAt(1).performClick()
        idle()
        // It is refused after the new screen is there.
        doReturn(true).whenever(launcher).isStackEditing
        recreate {}
        assertThat(isQuiet).isTrue()
        doReturn(false).whenever(launcher).isStackEditing
        launcher.releaseStackEdit()
        idle()
        assertThat(sheet!!.names()).containsExactly("Widget 1", "Widget 2").inOrder()
        views.clear()
        rows[1].container = CONTAINER_DESKTOP
        plain(rows[1])
        sheet!!.refresh()
        assertThat(sheet!!.names()).containsExactly("Widget 2")
    }

    /** Closes the screen and binds a new one after [change]. */
    private fun recreate(change: () -> Unit) {
        val saved = Bundle()
        restore.save(saved)
        restore = newRestore()
        doReturn(restore).whenever(launcher).widgetStackRestore
        restore.restore(saved)
        change()
        restore.onWorkspaceBound()
        idle()
    }

    private fun waitForUndo(onStored: () -> Unit = {}) {
        whenever(undo.hasPending()).thenReturn(true)
        doAnswer {
                whenever(undo.hasPending()).thenReturn(false)
                onStored()
            }
            .whenever(undo)
            .commit()
    }

    @Test
    fun undoIsStoredBeforeAnEdit() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        waitForUndo()
        sheet.dragRow(0, 1)
        verify(undo).commit()
        assertThat(orders).isEmpty()
        idle()
        assertThat(orders).containsExactly(listOf(2, 1, 3))
    }

    @Test
    fun undoThatStaysRefusesTheEdit() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        whenever(undo.hasPending()).thenReturn(true)
        sheet.dragRow(0, 1)
        idle()
        assertThat(orders).isEmpty()
        assertThat(snackbar()).isEqualTo("Something went wrong. Try again.")
        assertThat(sheet.shifts()).containsExactly(0f, 0f, 0f)
        whenever(undo.hasPending()).thenReturn(false)
        sheet.dragRow(0, 1)
        assertThat(orders).hasSize(1)
    }

    @Test
    fun orderIsCheckedAgainAfterTheUndo() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        waitForUndo { stack(listOf(rows[0], rows[2], rows[1])) }
        sheet.dragRow(0, 1)
        idle()
        assertThat(orders).isEmpty()
        assertThat(sheet.names()).containsExactly("Widget 1", "Widget 3", "Widget 2").inOrder()
    }

    @Test
    fun closedSheetStartsNothing() {
        val rows = threeRows()
        stack(rows)
        waitForUndo()
        val sheet = open(rows[0])
        sheet.dragRow(0, 1)
        sheet.close(false)
        idle()
        assertThat(orders).isEmpty()

        waitForUndo()
        open(rows[0]).run {
            view<View>(R.id.widget_stack_picker).performClick()
            close(false)
        }
        idle()
        verify(stackAdd, never()).addFromPicker(any())
        assertThat(snackbar()).isNull()
        // The next one is not held up.
        open(rows[0]).dragRow(0, 1)
        assertThat(orders).hasSize(1)
    }

    @Test
    fun resultIsNotShownInAnotherSheet() {
        val rows = threeRows()
        stack(rows)
        val other = row(9).also(::plain)
        open(rows[0]).run {
            dragRow(0, 1)
            close(false)
        }
        open(other)
        finishEdit(StackEditResult.REFUSED)
        assertThat(snackbar()).isNull()
        assertThat(sheet!!.names()).containsExactly("Widget 9")
        sheet!!.close(false)

        // On the home screen it is.
        open(rows[0]).run {
            dragRow(0, 1)
            close(false)
        }
        finishEdit(StackEditResult.REFUSED)
        assertThat(snackbar()).isEqualTo("Something went wrong. Try again.")
    }

    @Test
    fun exceptionEndsTheEdit() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        doThrow(IllegalStateException()).whenever(actions).reorderStack(any(), any(), any())
        sheet.dragRow(0, 1)
        idle()
        assertThat(snackbar()).isEqualTo("Something went wrong. Try again.")
        assertThat(sheet.shifts()).containsExactly(0f, 0f, 0f)
        setUpActions()
        sheet.dragRow(0, 1)
        assertThat(orders).hasSize(1)
    }

    @Test
    fun exceptionUnlocksTheHomeScreen() {
        val rows = threeRows()
        val view = stack(rows)
        doReturn(mock<LauncherDragController>()).whenever(launcher).dragController
        whenever(model.isModelLoaded()).thenReturn(true)
        whenever(model.writeReloads).thenReturn(mock())
        val writer = mock<IModelWriter>()
        whenever(writer.scheduleTransaction<StackEditResult>(anyOrNull(), any()))
            .thenThrow(IllegalStateException())
        doReturn(writer).whenever(launcher).modelWriter
        val results = mutableListOf<StackEditResult>()
        HomePageActions(launcher).reorderStack(view, listOf(2, 1, 3), results::add)
        verify(writer).scheduleTransaction<StackEditResult>(anyOrNull(), any())
        assertThat(results).containsExactly(StackEditResult.REFUSED)
        assertThat(model.stackEditPending).isFalse()
    }

    @Test
    fun recreatedScreenOpensTheSheetAgain() {
        val rows = threeRows()
        stack(rows)
        val old = open(rows[0])
        val saved = Bundle()
        restore.save(saved)
        assertThat(old.isOpen).isFalse()
        assertThat(sheet).isNull()

        restore = newRestore()
        restore.restore(saved)
        assertThat(sheet).isNull()
        views.clear()
        stack(rows.drop(1))
        restore.onWorkspaceBound()
        val new = checkNotNull(sheet)
        assertThat(new).isNotSameInstanceAs(old)
        assertThat(new.names()).containsExactly("Widget 2", "Widget 3").inOrder()
    }

    @Test
    fun recreatedScreenWithoutTheStackHasNoSheet() {
        val rows = threeRows()
        stack(rows)
        open(rows[0])
        val saved = Bundle()
        restore.save(saved)
        restore = newRestore()
        restore.restore(saved)
        views.clear()
        restore.onWorkspaceBound()
        assertThat(sheet).isNull()
    }

    @Test
    fun comesBackFromThePicker() {
        val rows = listOf(row(1), row(2))
        stack(rows)
        open(rows[0]).view<View>(R.id.widget_stack_picker).performClick()
        isHome = false
        // The launcher is stopped behind the picker.
        restore.save(Bundle())
        idle()
        assertThat(sheet).isNull()
        stack(rows + row(3))
        finishAddition(Done)
        assertThat(sheet).isNull()
        comeHome()
        assertThat(sheet!!.names()).containsExactly("Widget 1", "Widget 2", "Widget 3").inOrder()
        assertThat(snackbar()).isNull()
    }

    @Test
    fun tellsWhyAnAdditionFailed() {
        val target = row(1).also(::plain)
        val sheet = open(target)
        sheet.view<View>(R.id.widget_stack_picker).performClick()
        finishAddition(NoCommonSize)
        assertThat(snackbar()).isEqualTo("No size in common")
        assertThat(sheet.isOpen).isTrue()
    }

    @Test
    fun additionFromBeforeTheRecreationIsAwaited() {
        for (step in listOf(false, true)) {
            val rows = listOf(install(row(1)), install(row(2)))
            views.clear()
            stack(rows)
            addition = Busy
            whenever(stackAdd.isOpen).thenReturn(true)
            open(rows[0])
            recreate {}
            val sheet = checkNotNull(sheet)
            assertThat(sheet.isVisible(R.id.widget_stack_no_room)).isFalse()
            sheet.dragRow(0, 1)
            sheet.view<View>(R.id.widget_stack_picker).performClick()
            assertThat(orders).isEmpty()
            verify(stackAdd, never()).addFromPicker(any())
            if (step) {
                // Its setup covers the home screen.
                isHome = false
                restore.save(Bundle())
                idle()
                assertThat(sheet.isOpen).isFalse()
                comeHome()
            }
            assertThat(isQuiet).isTrue()
            // It ends without a change of the home screen.
            whenever(stackAdd.isOpen).thenReturn(false)
            addition = Full
            launcher.endStackAddition(place(rows[0]), Cancelled)
            idle()
            assertThat(this.sheet!!.isVisible(R.id.widget_stack_no_room)).isTrue()
            this.sheet!!.close(false)
        }
    }

    @Test
    fun refusalFromBeforeTheRecreationIsToldOnce() {
        val rows = threeRows()
        // The new screen is bound before the addition ends, after it, or behind the setup.
        for (order in 0..2) {
            stack(rows)
            open(rows[0]).view<View>(R.id.widget_stack_picker).performClick()
            isHome = false
            val stopped = Bundle()
            restore.save(stopped)
            restore = newRestore()
            doReturn(restore).whenever(launcher).widgetStackRestore
            restore.restore(stopped)
            whenever(stackAdd.isOpen).thenReturn(true)
            if (order != 1) restore.onWorkspaceBound()
            if (order == 2) {
                comeHome()
                assertThat(sheet).isNotNull()
                isHome = false
                restore.save(Bundle())
                idle()
                assertThat(sheet).isNull()
            }
            assertThat(snackbar()).isNull()
            whenever(stackAdd.isOpen).thenReturn(false)
            finishAddition(NoCommonSize)
            assertThat(snackbar()).isNull()
            comeHome()
            if (order == 1) {
                assertThat(snackbar()).isNull()
                restore.onWorkspaceBound()
                idle()
            }
            assertThat(sheet!!.names()).hasSize(3)
            assertThat(takeMessage()).isEqualTo("No size in common")
            sheet!!.close(false)
        }
    }

    @Test
    fun refusalThatWaitsOutlivesTheRecreation() {
        val rows = threeRows()
        stack(rows)
        open(rows[0]).view<View>(R.id.widget_stack_picker).performClick()
        isHome = false
        finishAddition(NoCommonSize)
        assertThat(snackbar()).isNull()
        val saved = Bundle()
        restore.save(saved)
        idle()
        forgetBackHome()
        restore = newRestore()
        doReturn(restore).whenever(launcher).widgetStackRestore
        restore.restore(saved)
        restore.onWorkspaceBound()
        comeHome()
        assertThat(sheet).isNotNull()
        assertThat(takeMessage()).isEqualTo("No size in common")
    }

    /** Like a new grid or a rotation that the launcher handles itself. */
    private fun changeConfiguration() {
        val sheets = Bundle()
        restore.save(sheets)
        restore.save(Bundle())
        restore.restore(sheets)
    }

    @Test
    fun refusalAfterAConfigurationChangeIsToldOnce() {
        val rows = threeRows()
        for (isBound in listOf(true, false)) {
            stack(rows)
            val old = open(rows[0])
            old.view<View>(R.id.widget_stack_picker).performClick()
            whenever(stackAdd.isOpen).thenReturn(true)
            changeConfiguration()
            if (isBound) restore.onWorkspaceBound()
            idle()
            assertThat(isQuiet).isTrue()
            addition = Full
            whenever(stackAdd.isOpen).thenReturn(false)
            finishAddition(NoCommonSize)
            if (!isBound) {
                assertThat(snackbar()).isNull()
                restore.onWorkspaceBound()
                idle()
            }
            assertThat(sheet).isNotSameInstanceAs(old)
            assertThat(sheet!!.isVisible(R.id.widget_stack_no_room)).isTrue()
            assertThat(takeMessage()).isEqualTo("No size in common")
            sheet!!.close(false)
            addition = Allowed
        }
    }

    @Test
    fun refusalWithoutTheSheetIsToldOnlyAtHome() {
        val rows = threeRows()
        stack(rows)
        val other = row(9).withoutLook().also(::plain)
        fun startAndClose() {
            open(rows[0]).run {
                view<View>(R.id.widget_stack_picker).performClick()
                close(false)
            }
        }
        startAndClose()
        finishAddition(NoCommonSize)
        assertThat(takeToast()).isEqualTo("No size in common")

        // Not on the home screen, but in the launcher.
        startAndClose()
        doReturn(false).whenever(launcher).isInState(LauncherState.NORMAL)
        finishAddition(NoCommonSize)
        assertThat(takeToast()).isEqualTo("No size in common")
        doReturn(true).whenever(launcher).isInState(LauncherState.NORMAL)

        startAndClose()
        WidgetStackSheet.show(launcher, other)
        finishAddition(NoCommonSize)
        assertThat(sheet!!.names()).hasSize(1)
        assertThat(takeToast()).isEqualTo("No size in common")
        sheet!!.close(false)

        // The home screen is bound only after the user has left.
        startAndClose()
        restore.restore(null)
        finishAddition(NoCommonSize)
        assertThat(takeToast()).isEqualTo("No size in common")

        startAndClose()
        isHome = false
        finishAddition(NoCommonSize)
        comeHome()
        assertThat(takeToast()).isNull()
        assertThat(sheet).isNull()
    }

    @Test
    fun refusalIsAToastIfTheBindOrTheReturnBringsNoSheet() {
        val rows = threeRows()
        stack(rows)
        val place = StackSheetState(STORE, listOf(rows[0].id))
        // The result comes just before the end of the bind.
        restore.restore(null)
        restore.onAdditionEnded(place, NoCommonSize)
        restore.onWorkspaceBound()
        idle()
        assertThat(takeToast()).isEqualTo("No size in common")

        // The sheet that waits cannot open any more.
        open(rows[0]).view<View>(R.id.widget_stack_picker).performClick()
        isHome = false
        whenever(stackAdd.isOpen).thenReturn(true)
        restore.save(Bundle())
        whenever(stackAdd.isOpen).thenReturn(false)
        finishAddition(NoCommonSize)
        assertThat(sheet).isNull()
        doReturn(false).whenever(launcher).isInState(LauncherState.NORMAL)
        comeHome()
        assertThat(sheet).isNull()
        assertThat(takeToast()).isEqualTo("No size in common")
    }

    @Test
    fun refusalForAnotherStoreIsNotTold() {
        val rows = threeRows()
        for (isLate in listOf(false, true)) {
            whenever(model.modelDbController.openStoreName).thenReturn(STORE)
            stack(rows)
            open(rows[0]).view<View>(R.id.widget_stack_picker).performClick()
            isHome = !isLate
            if (!isLate) whenever(model.modelDbController.openStoreName).thenReturn("other.db")
            finishAddition(StoreChanged)
            whenever(model.modelDbController.openStoreName).thenReturn("other.db")
            comeHome()
            assertThat(snackbar()).isNull()
            sheet?.close(false)
        }
    }

    @Test
    fun hearsOfTheEndOfAnotherEdit() {
        val rows = listOf(row(1), row(2))
        stack(rows)
        doReturn(true).whenever(launcher).isStackEditing
        val sheet = open(rows[0])
        assertThat(isQuiet).isTrue()
        addition = Full
        doReturn(false).whenever(launcher).isStackEditing
        launcher.releaseStackEdit()
        idle()
        assertThat(sheet.isVisible(R.id.widget_stack_no_room)).isTrue()
        assertThat(isQuiet).isTrue()
    }

    /** For a sheet that the launcher opens itself, which would ask the package manager. */
    private fun LauncherAppWidgetInfo.withoutLook() = apply { providerName = null }

    @Test
    fun sheetSavedBeforeThePickerStartsOpensAgain() {
        val rows = threeRows()
        stack(rows)
        waitForUndo()
        open(rows[0]).view<View>(R.id.widget_stack_picker).performClick()
        isHome = false
        restore.save(Bundle())
        idle()
        assertThat(sheet).isNull()
        verify(stackAdd).addFromPicker(any())
        finishAddition(Cancelled)
        comeHome()
        assertThat(sheet).isNotNull()
    }

    @Test
    fun waitingSheetOpensOnlyAtHome() {
        val rows = threeRows()
        stack(rows)
        fun waitForPicker() {
            isHome = true
            open(rows[0]).view<View>(R.id.widget_stack_picker).performClick()
            isHome = false
            restore.save(Bundle())
            idle()
        }
        waitForPicker()
        restore.onWorkspaceBound()
        finishAddition(Cancelled)
        assertThat(sheet).isNull()
        doReturn(false).whenever(launcher).isInState(LauncherState.NORMAL)
        comeHome()
        doReturn(true).whenever(launcher).isInState(LauncherState.NORMAL)
        restore.onWorkspaceBound()
        assertThat(sheet).isNull()

        // Another sheet that was opened by hand.
        waitForPicker()
        val other = row(9).withoutLook().also(::plain)
        WidgetStackSheet.show(launcher, other)
        finishAddition(Cancelled)
        comeHome()
        assertThat(sheet!!.names()).hasSize(1)
        sheet!!.close(false)
        idle()
        restore.onWorkspaceBound()
        idle()
        assertThat(sheet).isNull()
    }

    @Test
    fun homeForgetsTheSheet() {
        val rows = threeRows()
        stack(rows)
        open(rows[0]).view<View>(R.id.widget_stack_picker).performClick()
        isHome = false
        restore.save(Bundle())
        restore.clear()
        finishAddition(Cancelled)
        comeHome()
        assertThat(sheet).isNull()
    }

    @Test
    fun removalGivesTheFocusToAControl() {
        val rows = threeRows()
        stack(rows)
        val sheet = open(rows[0])
        sheet.handle(1).requestFocus()
        stack(listOf(rows[0], rows[2]))
        sheet.refresh()
        assertThat(sheet.focused()).isEqualTo("More options, Widget 3")
        sheet.handle(1).requestFocus()
        stack(listOf(rows[0], row(4)))
        views.clear()
        // Nothing is left to do with the only row.
        plain(rows[0])
        sheet.refresh()
        assertThat(sheet.view<View>(R.id.widget_stack_picker).isFocused).isTrue()
    }

    @Test
    fun removalGivesTheReaderToAControl() {
        val delegate = mock<LauncherAccessibilityDelegate>()
        doReturn(delegate).whenever(launcher).accessibilityDelegate
        val reader = shadowOf(launcher.getSystemService(AccessibilityManager::class.java))
        reader.setEnabled(true)
        reader.setTouchExplorationEnabled(true)
        try {
            val rows = threeRows()
            stack(rows)
            val sheet = open(rows[0])
            val item = sheet.options(1).getChildAt(0)
            // The menu opens with the reader at its first item.
            assertThat(item.isAccessibilityFocused).isTrue()
            stack(listOf(rows[0], rows[2]))
            sheet.refresh()
            idle()
            assertThat(optionsPopup()).isNull()
            val options = sheet.memberViews[1].view<View>(R.id.widget_stack_row_options)
            assertThat(options.contentDescription).isEqualTo("More options, Widget 3")
            assertThat(options.isAccessibilityFocused).isTrue()
        } finally {
            reader.setTouchExplorationEnabled(false)
            reader.setEnabled(false)
        }
    }

    private fun WidgetStackSheet.focused() = findFocus()?.contentDescription?.toString()

    @Test
    fun focusStaysWhereItWent() {
        val rows = threeRows()
        val home = stack(rows)
        val sheet = open(rows[0])
        sheet.memberViews[0].view<View>(R.id.widget_stack_row_options).requestFocus()
        val menu = sheet.options(0)
        assertThat(menu.hasFocus()).isTrue()
        optionsPopup()!!.close(true)
        assertThat(sheet.focused()).isNull()
        idle()
        assertThat(sheet.focused()).isEqualTo("More options, Widget 1")

        sheet.options(0)
        optionsPopup()!!.close(true)
        sheet.handle(2).requestFocus()
        idle()
        assertThat(sheet.focused()).isEqualTo("Move item, Widget 3")

        // The home screen gets it back only from the sheet.
        val other = View(launcher).apply { isFocusable = true }
        dragLayer.addView(other, 10, 10)
        idle()
        sheet.close(true)
        assertThat(other.requestFocus()).isTrue()
        idle()
        assertThat(sheet.isAttachedToWindow).isFalse()
        verify(home, never()).requestFocus()
        dragLayer.removeView(other)

        open(rows[0]).close(false)
        verify(home).requestFocus()
    }

    @Test
    fun lockedScreenDoesNotHideWhyAWidgetDoesNotFit() {
        val target = install(row(1)).also(::plain)
        val widgets =
            listOf(
                install(row(6)),
                install(row(7), canResize = false),
                install(row(8)).apply { user = UserHandle.of(10) },
                install(row(9)).apply {
                    restoreStatus = LauncherAppWidgetInfo.FLAG_PROVIDER_NOT_READY
                },
            )
        for (lock in listOf(UndoPending, Busy, TargetChanged)) {
            addition = lock
            candidates = widgets.map { StackCandidate(it, lock) }
            val sheet = open(target)
            val list = sheet.view<ViewGroup>(R.id.widget_stack_candidates).children.toList()
            assertWithMessage("$lock")
                .that(list.map { it.texts().last() })
                .containsExactly("App 6", "Needs size 1 × 1", "Different profile", "Not ready yet")
                .inOrder()
            assertThat(list.map { it.isEnabled })
                .containsExactly(true, false, false, false)
                .inOrder()
            sheet.close(false)
        }
    }

    @Test
    fun sizeIsTheOneOfTheHiddenAnchor() {
        val rows = threeRows().onEach { install(it) }
        // The members keep the size they had alone.
        rows[1].spanX = 1
        rows[1].spanY = 1
        stack(rows.drop(1), stored = rows)
        addition = UndoPending
        candidates = listOf(StackCandidate(install(row(7), canResize = false), UndoPending))
        val candidate = open(rows[0]).view<ViewGroup>(R.id.widget_stack_candidates).getChildAt(0)
        assertThat(candidate.texts().last()).isEqualTo("Needs size 1 × 1")
        assertThat(candidate.isEnabled).isFalse()
    }

    private fun menuEntry(info: LauncherAppWidgetInfo, view: View) =
        AppWidgetSystemShortcuts.getStackPopupData(launcher, info, view)?.labelResId

    @Test
    fun menuEntries() {
        val prefs = LauncherPrefs.get(app)
        val info = row(1)
        val plain = plain(info)
        val stack = stack(listOf(row(2), row(3)))
        assertThat(menuEntry(info, plain)).isEqualTo(R.string.widget_stack_create)
        assertThat(menuEntry(stack.tag as LauncherAppWidgetInfo, stack))
            .isEqualTo(R.string.widget_stack_edit)

        // Off, and widgets that can never be a stack. A stack that exists can still be edited.
        for (result in listOf(Off, Custom, NotRestored, Pending, Disabled, NoCommonSize)) {
            addition = result
            assertWithMessage("$result").that(menuEntry(info, plain)).isNull()
            assertThat(menuEntry(stack.tag as LauncherAppWidgetInfo, stack))
                .isEqualTo(R.string.widget_stack_edit)
        }
        // Nothing is known at the moment, so the widget itself decides.
        for (result in listOf(Busy, UndoPending, TargetChanged)) {
            addition = result
            assertWithMessage("$result").that(menuEntry(row(8), plain)).isNull()
            assertWithMessage("$result")
                .that(menuEntry(install(row(9)), plain))
                .isEqualTo(R.string.widget_stack_create)
        }

        prefs.put(LauncherPrefs.WORKSPACE_LOCK, true)
        assertThat(menuEntry(info, plain)).isNull()
        assertThat(menuEntry(stack.tag as LauncherAppWidgetInfo, stack)).isNull()
        prefs.put(LauncherPrefs.WORKSPACE_LOCK, false)
    }

    @Test
    fun menuIsGoneBeforeTheSheetOpens() {
        val rows = threeRows().onEach { it.withoutLook() }
        val view = stack(rows)
        OptionsPopupView.showInAppDrawer<Launcher>(
            launcher,
            RectF(0f, 300f, 100f, 400f),
            listOf(
                OptionsPopupView.OptionItem("Item", ColorDrawable(), LauncherEvent.IGNORE) { true }
            ),
        )
        assertThat(optionsPopup()).isNotNull()
        val entry =
            checkNotNull(AppWidgetSystemShortcuts.getStackPopupData(launcher, rows[0], view))
        entry.popupAction(launcher, rows[0], view)
        assertThat(
                AbstractFloatingView.getAnyView<AbstractFloatingView>(
                    launcher,
                    AbstractFloatingView.TYPE_OPTIONS_POPUP,
                )
            )
            .isNull()
        assertThat(sheet).isNotNull()
        idle()
    }
}
