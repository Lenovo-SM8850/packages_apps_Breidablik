// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3

import android.animation.ValueAnimator
import android.appwidget.AppWidgetHostView
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.MotionEvent
import android.view.View
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.core.view.children
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.AbstractFloatingView.TYPE_ACTION_POPUP
import com.android.launcher3.AbstractFloatingView.TYPE_FOLDER
import com.android.launcher3.AbstractFloatingView.TYPE_WIDGET_RESIZE_FRAME
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.accessibility.LauncherAccessibilityDelegate
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.homeedit.HomeEditController
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.util.ItemInflater
import com.android.launcher3.util.KeyboardShortcutsDelegate
import com.android.launcher3.util.LauncherBindableItemsContainer.ItemOperator
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.WidgetStackHosts
import com.android.launcher3.widget.WidgetStackView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.lang.reflect.Modifier
import java.util.Locale
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

/** Stacks without a finger: accessibility actions, keys, what a screen reader says, and focus. */
@RunWith(AndroidJUnit4::class)
class WidgetStackAccessTest : WidgetStackHosts() {
    private val launcher = mock<Launcher>()
    private val edit = mock<HomeEditController>()
    private val selection = mock<WorkspaceSelectionActions>()
    private val drag = mock<DragController>()
    private val dragLayer = mock<DragLayer>()
    private val workspace = mock<Workspace<*>>()
    private val windows = app.getSystemService(WindowManager::class.java)
    private val page = Page()
    private val root = FrameLayout(context)
    private lateinit var actions: LauncherAccessibilityDelegate
    private lateinit var keys: KeyboardShortcutsDelegate

    /** A focus event with what a screen reader would read. */
    private data class Focused(val view: View, val type: Int, val description: String?)

    /** Hears what goes up to the window. */
    private inner class Page : FrameLayout(context) {
        val announced = mutableListOf<String>()
        val changes = mutableListOf<Pair<View, Int>>()
        val focused = mutableListOf<Focused>()

        override fun onRequestSendAccessibilityEvent(
            child: View,
            event: AccessibilityEvent,
        ): Boolean {
            if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) {
                announced += event.text.joinToString()
            }
            if (
                event.eventType == TYPE_VIEW_FOCUSED ||
                    event.eventType == TYPE_VIEW_ACCESSIBILITY_FOCUSED
            ) {
                focused += Focused(child, event.eventType, event.contentDescription?.toString())
            }
            return super.onRequestSendAccessibilityEvent(child, event)
        }

        override fun notifySubtreeAccessibilityStateChanged(
            child: View,
            source: View,
            changeType: Int,
        ) {
            changes += source to changeType
            super.notifySubtreeAccessibilityStateChanged(child, source, changeType)
        }

        /** Whether a screen reader could read the new description of [view] by itself. */
        fun takeDescriptionChange(view: View) =
            changes
                .any { (source, type) ->
                    source === view && type and CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION != 0
                }
                .also { changes.clear() }
    }

    private fun setField(type: Class<*>, target: Any, name: String, value: Any?) =
        type.getDeclaredField(name).run {
            isAccessible = true
            set(target, value)
        }

    @Before
    fun setUp() {
        setAnimationScale(0f)
        whenever(launcher.applicationContext).thenReturn(context.applicationContext)
        whenever(prefs.get(LauncherPrefs.WORKSPACE_LOCK)).thenReturn(false)
        whenever(launcher.isInState(NORMAL)).thenReturn(true)
        whenever(launcher.homeEditController).thenReturn(edit)
        whenever(launcher.workspaceSelection).thenReturn(selection)
        whenever(launcher.dragLayer).thenReturn(dragLayer)
        whenever(launcher.workspace).thenReturn(workspace)
        val targets = mock<DropTargetBar>()
        whenever(targets.dropTargets).thenReturn(emptyArray())
        whenever(launcher.dropTargetBar).thenReturn(targets)
        val model = mock<LauncherModel>()
        whenever(model.isWidgetStackAnchor(any())).thenReturn(true)
        whenever(launcher.model).thenReturn(model)
        whenever(launcher.getString(R.string.next_widget)).thenReturn(NEXT)
        whenever(launcher.getString(R.string.previous_widget)).thenReturn(PREVIOUS)
        setField(Workspace::class.java, workspace, "mLauncher", launcher)
        setField(Workspace::class.java, workspace, "mDragController", drag)
        doCallRealMethod().whenever(workspace).canSwipeStacks()
        doCallRealMethod().whenever(workspace).isFinishedSwitchingState
        doCallRealMethod().whenever(workspace).isSwitchingState
        doReturn(200).whenever(workspace).getSnapDuration(any(), any(), any())
        actions = LauncherAccessibilityDelegate(launcher)
        whenever(launcher.accessibilityDelegate).thenReturn(actions)
        keys = KeyboardShortcutsDelegate(launcher)
        root.addView(page)
        windows.addView(
            root,
            WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY),
        )
        // The first frame attaches it, but frames do not come in every runner.
        root.parent.javaClass
            .getDeclaredMethod("doTraversal", Long::class.javaPrimitiveType!!)
            .run {
                isAccessible = true
                invoke(root.parent, System.nanoTime())
            }
        val window =
            View::class.java.getDeclaredField("mAttachInfo").run {
                isAccessible = true
                get(root)!!
            }
        setField(window.javaClass, window, "mWindowVisibility", View.VISIBLE)
        setWindowFocus(true)
    }

    private fun setWindowFocus(hasFocus: Boolean) {
        val window =
            View::class.java.getDeclaredField("mAttachInfo").run {
                isAccessible = true
                get(root)!!
            }
        setField(window.javaClass, window, "mHasWindowFocus", hasFocus)
    }

    @After
    fun restore() {
        setAnimationScale(1f)
        context.resources.configuration.setLayoutDirection(Locale.ENGLISH)
        setReader(false)
    }

    private fun setAnimationScale(scale: Float) =
        ValueAnimator::class
            .java
            .getMethod("setDurationScale", Float::class.javaPrimitiveType)
            .invoke(null, scale)

    private fun setReader(isOn: Boolean) =
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).run {
            setEnabled(isOn)
            setTouchExplorationEnabled(isOn)
        }

    private fun layout() {
        root.forceLayout()
        root.measure(makeMeasureSpec(1000, EXACTLY), makeMeasureSpec(1000, EXACTLY))
        root.layout(0, 0, 1000, 1000)
    }

    private fun place(count: Int = 3, shown: Int = 0): WidgetStackView {
        val rows = rows(count)
        for (row in rows) row.contentDescription = "Widget ${row.id}"
        return place(rows).also { it.showMember(shown) }
    }

    private fun place(rows: List<LauncherAppWidgetInfo>): WidgetStackView {
        // Another item comes first, where lost focus would go.
        page.addView(item(), 100, 100)
        val stack = stack(rows)
        stack.swipe.workspace = workspace
        stack.accessibilityDelegate = actions
        stack.isFocusable = true
        page.addView(stack, 300, 200)
        layout()
        return stack
    }

    private fun item() = View(context).apply { isFocusable = true }

    private fun offered(stack: View) =
        LauncherAccessibilityDelegate.getSupportedActions(launcher, stack).map {
            it.accessibilityAction.label
        }

    private fun perform(stack: View, id: Int) = stack.performAccessibilityAction(id, null)

    private fun next(stack: View) = perform(stack, R.id.action_next_widget)

    private fun previous(stack: View) = perform(stack, R.id.action_previous_widget)

    private fun animatorOf(stack: WidgetStackView) =
        stack.swipe.javaClass.getDeclaredField("animator").run {
            isAccessible = true
            get(stack.swipe) as ValueAnimator?
        }

    @Test
    fun lockedStackStillChangesPagesButCannotMove() {
        val stack = place(2)
        whenever(launcher.currentFocus).thenReturn(stack)
        val move =
            LauncherAccessibilityDelegate.getSupportedActions(launcher, stack).single {
                it.keyCode == KeyEvent.KEYCODE_M
            }
        whenever(prefs.get(LauncherPrefs.WORKSPACE_LOCK)).thenReturn(true)
        assertThat(offered(stack)).containsExactly(NEXT)
        assertThat(move.invokeFromKeyboard(stack)).isFalse()
        assertThat(press(KeyEvent.KEYCODE_N)).isTrue()
        assertThat(offered(stack)).containsExactly(PREVIOUS)
        assertThat(previous(stack)).isTrue()
        assertThat(stack.shownIndex).isEqualTo(0)
    }

    @Test
    fun actions_areOfferedOnlyTowardsAnotherWidget() {
        val stack = place()
        assertThat(offered(stack)).containsAtLeast(NEXT, null)
        assertThat(offered(stack)).doesNotContain(PREVIOUS)
        assertThat(previous(stack)).isFalse()
        assertThat(next(stack)).isTrue()
        assertThat(stack.shownIndex).isEqualTo(1)
        assertThat(offered(stack)).containsAtLeast(NEXT, PREVIOUS)
        assertThat(next(stack)).isTrue()
        assertThat(offered(stack)).contains(PREVIOUS)
        assertThat(offered(stack)).doesNotContain(NEXT)
        assertThat(next(stack)).isFalse()
        assertThat(stack.shownIndex).isEqualTo(2)
        assertThat(previous(stack)).isTrue()
        assertThat(stack.shownIndex).isEqualTo(1)
        assertThat(pages.selected(stack.members)).isEqualTo(1)
    }

    @Test
    fun actions_moveAsASwipe_inReadingOrder_alsoRotated() {
        setAnimationScale(1f)
        for (locale in listOf(Locale.ENGLISH, Locale("ar"))) {
            context.resources.configuration.setLayoutDirection(locale)
            page.removeAllViews()
            val stack = place()
            stack.rotation = 30f
            assertThat(next(stack)).isTrue()
            assertWithMessage("$locale").that(stack.swipe.isMoving).isTrue()
            assertThat(stack.shownIndex).isEqualTo(0)
            val from = stack.neighbour(1)!!.translationX
            assertThat(from).isEqualTo(if (locale.language == "ar") -300f else 300f)
            animatorOf(stack)!!.end()
            assertThat(stack.swipe.isMoving).isFalse()
            assertThat(stack.shownIndex).isEqualTo(1)
            // A second action does not wait for the first one.
            stack.showMember(0)
            next(stack)
            assertThat(next(stack)).isTrue()
            assertThat(stack.shownIndex).isEqualTo(1)
            animatorOf(stack)!!.end()
            assertThat(stack.shownIndex).isEqualTo(2)
            stack.release()
        }
    }

    @Test
    fun actionsAndKeys_doNothingInOtherModes() {
        val stack = place(shown = 1)
        whenever(launcher.currentFocus).thenReturn(stack)
        val floating = mock<AbstractFloatingView>()
        var openType = 0
        whenever(floating.isOpen).thenReturn(true)
        whenever(floating.isOfType(any())).thenAnswer { it.getArgument<Int>(0) and openType != 0 }
        whenever(dragLayer.childCount).thenAnswer { if (openType == 0) 0 else 1 }
        whenever(dragLayer.getChildAt(0)).thenReturn(floating)
        fun refused(name: String, set: (Boolean) -> Unit) {
            set(true)
            assertWithMessage(name).that(next(stack)).isFalse()
            assertWithMessage(name).that(previous(stack)).isFalse()
            if (openType != TYPE_ACTION_POPUP) {
                assertWithMessage(name).that(press(KeyEvent.KEYCODE_N)).isNotEqualTo(true)
            }
            assertWithMessage(name).that(stack.swipe.isMoving).isFalse()
            assertWithMessage(name).that(stack.shownIndex).isEqualTo(1)
            set(false)
        }
        refused("edit") { whenever(edit.isActive).thenReturn(it) }
        refused("selection") { whenever(selection.isActive).thenReturn(it) }
        refused("drag") { whenever(drag.isDragging).thenReturn(it) }
        refused("stack edit in flight") { whenever(launcher.isStackEditing).thenReturn(it) }
        refused("state") { whenever(launcher.isInState(NORMAL)).thenReturn(!it) }
        refused("change of the state") {
            setField(Workspace::class.java, workspace, "mIsSwitchingState", it)
            setField(Workspace::class.java, workspace, "mTransitionProgress", 0.9f)
        }
        for (type in listOf(TYPE_FOLDER, TYPE_ACTION_POPUP, TYPE_WIDGET_RESIZE_FRAME)) {
            refused("type $type") { openType = if (it) type else 0 }
        }
        refused("finger") {
            val action = if (it) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_CANCEL
            val event = MotionEvent.obtain(0, 0, action, 10f, 10f, 0)
            stack.dispatchTouchEvent(event)
            event.recycle()
        }
        assertThat(next(stack)).isTrue()
    }

    @Test
    fun description_namesTheWidgetTheStackAndThePlace() {
        val rows = rows(4)
        for (row in rows.drop(1)) row.contentDescription = "Widget ${row.id}"
        val stack = place(rows)
        assertThat(stack.contentDescription).isEqualTo("Widget stack, 1 of 4")
        stack.showMember(1)
        assertThat(stack.contentDescription).isEqualTo("Widget 2, widget stack, 2 of 4")
        // What the plain widget would say comes first.
        stack.viewForId(103)!!.contentDescription = "Clock"
        stack.showMember(2)
        assertThat(stack.contentDescription).isEqualTo("Clock, widget stack, 3 of 4")
        stack.rebind(rows - rows[1], emptyList())
        assertThat(stack.contentDescription).isEqualTo("Clock, widget stack, 2 of 3")
        stack.reinflate(stack.shownHost!!)
        assertThat(stack.contentDescription).isEqualTo("Widget 3, widget stack, 2 of 3")
        // An empty name does not hide the next one.
        for (empty in listOf("", " ")) {
            stack.shownHost!!.contentDescription = empty
            stack.showMember(1)
            assertThat(stack.contentDescription).isEqualTo("Widget 3, widget stack, 2 of 3")
        }
    }

    @Test
    fun announcement_onceForAnActionOrAKey_andForNothingElse() {
        setReader(true)
        val stack = place(4)
        assertThat(stack.importantForAccessibility).isEqualTo(IMPORTANT_FOR_ACCESSIBILITY_YES)
        page.changes.clear()
        next(stack)
        assertThat(page.announced).containsExactly("Widget 2, widget stack, 2 of 4")
        assertThat(page.takeDescriptionChange(stack)).isFalse()
        assertThat(stack.importantForAccessibility).isEqualTo(IMPORTANT_FOR_ACCESSIBILITY_YES)
        whenever(launcher.currentFocus).thenReturn(stack)
        press(KeyEvent.KEYCODE_N)
        assertThat(page.announced.last()).isEqualTo("Widget 3, widget stack, 3 of 4")
        assertThat(page.announced).hasSize(2)
        assertThat(page.takeDescriptionChange(stack)).isFalse()
        // Binding and updates.
        stack.showMember(1)
        stack.rebind(stack.members, stack.members)
        stack.rebind(stack.members.dropLast(1), emptyList())
        stack.reinflate(stack.shownHost!!)
        stack.shownHost!!.run {
            removeAllViews()
            addView(item())
        }
        assertThat(page.takeDescriptionChange(stack)).isFalse()
        // The end of the stack.
        stack.showMember(2)
        next(stack)
        assertThat(page.announced).hasSize(2)
        page.changes.clear()
        // After a swipe, only the screen reader itself speaks.
        whenever(workspace.getScrollDirection(any())).thenReturn(-1)
        val event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_SCROLL, 10f, 10f, 0)
        assertThat(stack.swipe.onGenericMotionEvent(event)).isTrue()
        event.recycle()
        assertThat(stack.shownIndex).isEqualTo(1)
        assertThat(page.announced).hasSize(2)
        assertThat(page.takeDescriptionChange(stack)).isTrue()
    }

    @Test
    fun stackHiddenByTheSelection_staysHidden() {
        val stack = place()
        stack.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        stack.rebind(stack.members.dropLast(1), emptyList())
        assertThat(stack.importantForAccessibility)
            .isEqualTo(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
    }

    /** Two controls in the shown widget, the first one with focus from the keyboard. */
    private fun enter(stack: WidgetStackView): View {
        repeat(2) { stack.shownHost!!.addView(item(), 50, 50) }
        layout()
        assertThat(stack.requestFocus()).isTrue()
        assertThat(stack.isFocused).isTrue()
        dispatchEnter(stack)
        assertThat(stack.shownHost!!.hasFocus()).isTrue()
        return stack.findFocus()
    }

    private fun dispatchEnter(view: View) = dispatch(view, KeyEvent.KEYCODE_ENTER)

    private fun dispatch(view: View, code: Int) {
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code), view.keyDispatcherState)
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code), view.keyDispatcherState)
    }

    private fun View.dispatchKeyEvent(event: KeyEvent, state: KeyEvent.DispatcherState?) {
        // The activity does this.
        if (event.action == KeyEvent.ACTION_UP) state?.handleUpEvent(event)
        dispatchKeyEvent(event)
    }

    @Test
    fun enterGoesIn_escapeComesOut_asForAPlainWidget() {
        val stack = place(shown = 1)
        val control = enter(stack)
        assertThat(control.parent).isSameInstanceAs(stack.shownHost)
        assertThat(stack.isSelected).isTrue()
        // Arrows stay inside.
        assertThat(stack.dispatchUnhandledMove(control, View.FOCUS_RIGHT)).isTrue()
        dispatch(stack, KeyEvent.KEYCODE_ESCAPE)
        assertThat(stack.isFocused).isTrue()
        assertThat(stack.isSelected).isFalse()
        assertThat(stack.dispatchUnhandledMove(stack, View.FOCUS_RIGHT)).isFalse()

        val plain = holder.createView(200, provider) as LauncherAppWidgetHostView
        plain.isFocusable = true
        repeat(2) { plain.addView(item(), 50, 50) }
        page.addView(plain, 300, 200)
        layout()
        plain.requestFocus()
        dispatchEnter(plain)
        assertThat(plain.findFocus().parent).isSameInstanceAs(plain)
        dispatch(plain, KeyEvent.KEYCODE_ESCAPE)
        assertThat(plain.isFocused).isTrue()
    }

    @Test
    fun focusInsideAWidgetThatGoesAway_goesBackToTheStack() {
        val stack = place(4)
        fun check(name: String, change: () -> Unit) {
            enter(stack)
            change()
            assertWithMessage(name).that(stack.isFocused).isTrue()
            assertWithMessage(name).that(stack.isSelected).isFalse()
        }
        check("change") { stack.showMember(1) }
        check("rebind") {
            stack.viewForId(102)!!.let { host ->
                stack.members[1].appWidgetId = 202
                stack.rebind(stack.members, listOf(stack.members[1]))
                assertThat(host.parent).isNull()
            }
        }
        check("inflated again") { stack.reinflate(stack.shownHost!!) }
        check("removal") { stack.rebind(stack.members - stack.members[1], emptyList()) }
        // The keyboard is on the stack itself.
        stack.showMember(0)
        assertThat(stack.isFocused).isTrue()
        next(stack)
        assertThat(stack.isFocused).isTrue()
    }

    private fun checkGivenOnce(name: String, view: View, description: String) {
        assertWithMessage(name).that(view.isFocused).isTrue()
        assertWithMessage(name).that(view.isAccessibilityFocused).isTrue()
        assertWithMessage(name)
            .that(page.focused)
            .containsExactly(
                Focused(view, TYPE_VIEW_FOCUSED, description),
                Focused(view, TYPE_VIEW_ACCESSIBILITY_FOCUSED, description),
            )
        page.focused.clear()
    }

    /** The keyboard and the screen reader are both in the shown widget. */
    private fun enterAndRead(stack: WidgetStackView): View {
        val control = enter(stack)
        assertThat(perform(control, ACTION_ACCESSIBILITY_FOCUS)).isTrue()
        page.focused.clear()
        return control
    }

    @Test
    fun focusOfAWidgetThatGoesAway_isGivenOnce_withTheNewDescription() {
        setReader(true)
        val stack = place(4)
        val rows = stack.members
        fun check(name: String, description: String, change: () -> Unit) {
            enterAndRead(stack)
            change()
            checkGivenOnce(name, stack, description)
        }
        check("change", "Widget 2, widget stack, 2 of 4") { stack.showMember(1) }
        check("change by two", "Widget 4, widget stack, 4 of 4") { stack.showMember(3) }
        stack.showMember(1)
        stack.shownHost!!.contentDescription = "Old"
        stack.contentDescription = "Old"
        check("rebind", "Widget 2, widget stack, 2 of 4") {
            rows[1].appWidgetId = 202
            stack.rebind(rows, listOf(rows[1]))
        }
        stack.shownHost!!.contentDescription = "Old"
        stack.contentDescription = "Old"
        check("inflated again", "Widget 2, widget stack, 2 of 4") {
            stack.reinflate(stack.shownHost!!)
        }
        check("removal", "Widget 3, widget stack, 2 of 3") {
            stack.rebind(rows - rows[1], emptyList())
        }
        setAnimationScale(1f)
        check("removal during a movement", "Widget 4, widget stack, 2 of 2") {
            next(stack)
            stack.rebind(listOf(rows[0], rows[3]), emptyList())
        }
        assertThat(page.announced).isEmpty()
    }

    @Test
    fun onlyTheFocusThatWasInTheWidget_isGiven() {
        setReader(true)
        val stack = place(4)
        val other = page.getChildAt(0)
        val control = item()
        stack.shownHost!!.addView(control, 50, 50)
        layout()
        other.requestFocus()
        perform(control, ACTION_ACCESSIBILITY_FOCUS)
        page.focused.clear()
        stack.showMember(1)
        assertThat(page.focused)
            .containsExactly(
                Focused(stack, TYPE_VIEW_ACCESSIBILITY_FOCUSED, "Widget 2, widget stack, 2 of 4")
            )
        assertThat(other.isFocused).isTrue()

        enter(stack)
        perform(other, ACTION_ACCESSIBILITY_FOCUS)
        page.focused.clear()
        stack.showMember(2)
        assertThat(page.focused)
            .containsExactly(Focused(stack, TYPE_VIEW_FOCUSED, "Widget 3, widget stack, 3 of 4"))
        assertThat(other.isAccessibilityFocused).isTrue()
    }

    @Test
    fun focusOfAnotherItem_isNeverTaken() {
        setReader(true)
        val stack = place(4)
        val rows = stack.members
        val other = page.getChildAt(0)
        other.requestFocus()
        perform(other, ACTION_ACCESSIBILITY_FOCUS)
        page.focused.clear()
        stack.showMember(1)
        next(stack)
        stack.rebind(rows - rows[2], emptyList())
        stack.reinflate(stack.shownHost!!)
        for (isNew in listOf(true, false)) {
            stack.updateContent(stack.shownHost!!, isNew, stack.isRead(stack.shownHost!!)) {
                stack.shownHost!!.removeAllViews()
            }
        }
        stack.rebind(rows.take(2), emptyList())
        replace(stack, stack.asPlainWidget(rows[0])!!)
        assertThat(page.focused).isEmpty()
        assertThat(other.isFocused).isTrue()
        assertThat(other.isAccessibilityFocused).isTrue()
    }

    @Test
    fun stackThatGoesAway_asksForNoFocus() {
        setReader(true)
        for (isReleased in listOf(true, false)) {
            page.removeAllViews()
            setAnimationScale(1f)
            val stack = place()
            val other = page.getChildAt(0)
            // The stack comes first, where the window looks for another focus.
            page.removeView(other)
            page.addView(other, 100, 100)
            layout()
            val first = enterAndRead(stack)
            val host = stack.shownHost!!
            assertThat(host.getChildAt(host.childCount - 1).requestFocus()).isTrue()
            assertThat(first.isFocused).isFalse()
            page.focused.clear()
            next(stack)
            assertThat(stack.swipe.isMoving).isTrue()
            var gotFocus = false
            first.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) gotFocus = true }
            stack.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) gotFocus = true }
            if (isReleased) stack.release()
            page.removeView(stack)
            assertThat(gotFocus).isFalse()
            assertThat(page.focused).containsExactly(Focused(other, TYPE_VIEW_FOCUSED, null))
            assertThat(other.isFocused).isTrue()
            assertThat(page.announced).isEmpty()
            page.focused.clear()
        }
    }

    /**
     * An update as the system sends it. The framework of the standalone runner keeps applyContent
     * to itself, so this is skipped there.
     */
    @Test
    fun newContentOfTheWidget_givesTheFocusBack() {
        val applyContent =
            AppWidgetHostView::class.java.declaredMethods.single { it.name == "applyContent" }
        assumeFalse(Modifier.isPrivate(applyContent.modifiers))
        setReader(true)
        val stack = place()
        val host = stack.shownHost!!
        val description = "Widget 1, widget stack, 1 of 3"
        fun content() = host.findViewById<View>(android.R.id.text1)
        // Robolectric replaces updateAppWidget, which only calls this one.
        val applyRemoteViews =
            LauncherAppWidgetHostView::class
                .java
                .getDeclaredMethod(
                    "applyRemoteViews",
                    RemoteViews::class.java,
                    Boolean::class.javaPrimitiveType,
                )
                .apply { isAccessible = true }
        fun update(layout: Int, visibility: Int = View.VISIBLE) {
            val views = RemoteViews(context.packageName, layout)
            views.setViewVisibility(android.R.id.text1, visibility)
            applyRemoteViews.invoke(host, views, false)
        }
        fun enterContent() {
            layout()
            content().isFocusable = true
            stack.requestFocus()
            // One control would be clicked instead.
            host.addView(item(), 50, 50)
            dispatchEnter(stack)
            content().requestFocus()
            perform(content(), ACTION_ACCESSIBILITY_FOCUS)
            page.focused.clear()
        }
        update(android.R.layout.activity_list_item)
        enterContent()
        val old = content()
        update(android.R.layout.activity_list_item)
        assertThat(content()).isSameInstanceAs(old)
        assertThat(old.isFocused).isTrue()
        assertThat(old.isAccessibilityFocused).isTrue()
        assertThat(page.focused).isEmpty()
        update(android.R.layout.simple_list_item_1)
        assertThat(content()).isNotSameInstanceAs(old)
        checkGivenOnce("another layout", stack, description)

        update(android.R.layout.activity_list_item)
        enterContent()
        page.getChildAt(0).requestFocus()
        page.focused.clear()
        update(android.R.layout.activity_list_item, View.GONE)
        assertThat(page.focused)
            .containsExactly(Focused(stack, TYPE_VIEW_ACCESSIBILITY_FOCUSED, description))
    }

    @Test
    fun newContentOfTheWidget_givesTheFocusBack_updateContentAlone() {
        setReader(true)
        val stack = place()
        val host = stack.shownHost!!
        val description = "Widget 1, widget stack, 1 of 3"
        enterAndRead(stack)
        stack.updateContent(host, true, false) { host.removeAllViews() }
        checkGivenOnce("another layout", stack, description)

        // The same layout, which keeps the control or not.
        page.getChildAt(0).requestFocus()
        val control = item()
        host.addView(control, 50, 50)
        layout()
        perform(control, ACTION_ACCESSIBILITY_FOCUS)
        page.focused.clear()
        assertThat(stack.isRead(host)).isTrue()
        stack.updateContent(host, false, true) {}
        assertThat(control.isAccessibilityFocused).isTrue()
        assertThat(page.focused).isEmpty()
        host.removeView(control)
        stack.updateContent(host, false, true) {}
        assertThat(page.focused)
            .containsExactly(Focused(stack, TYPE_VIEW_ACCESSIBILITY_FOCUSED, description))
        // The reader went on before the update was complete.
        perform(page.getChildAt(0), ACTION_ACCESSIBILITY_FOCUS)
        stack.updateContent(host, false, true) {}
        assertThat(page.getChildAt(0).isAccessibilityFocused).isTrue()
        // It went on to another window, which clears its place in this one.
        perform(page.getChildAt(0), ACTION_CLEAR_ACCESSIBILITY_FOCUS)
        setWindowFocus(false)
        page.focused.clear()
        stack.updateContent(host, false, true) {}
        assertThat(stack.isAccessibilityFocused).isFalse()
        assertThat(page.focused).isEmpty()
    }

    /** The order of Workspace.replaceStack. */
    private fun replace(stack: WidgetStackView, plain: LauncherAppWidgetHostView) {
        plain.isFocusable = true
        page.addView(plain, 300, 200)
        stack.giveFocusTo(plain)
        page.removeView(stack)
        stack.release()
    }

    @Test
    fun plainWidgetInPlaceOfTheStack_getsTheFocus() {
        setReader(true)
        for ((name, prepare) in
            listOf<Pair<String, (WidgetStackView) -> Unit>>(
                "stack" to
                    {
                        it.requestFocus()
                        perform(it, ACTION_ACCESSIBILITY_FOCUS)
                    },
                "widget that stays" to { enterAndRead(it) },
                "widget that goes" to
                    {
                        it.showMember(0)
                        enterAndRead(it)
                    },
            )) {
            page.removeAllViews()
            val stack = place(2, shown = 1)
            prepare(stack)
            page.focused.clear()
            val plain = stack.asPlainWidget(stack.members[1])!!
            plain.contentDescription = "Clock"
            assertWithMessage(name).that(page.focused).isEmpty()
            replace(stack, plain)
            checkGivenOnce(name, plain, "Clock")
        }
    }

    private fun plain(row: LauncherAppWidgetInfo) =
        (holder.createView(row.appWidgetId, provider) as LauncherAppWidgetHostView).also {
            it.tag = row
            it.isFocusable = true
            it.contentDescription = "Clock"
            page.addView(it, 300, 200)
        }

    /** Puts the page in place of the workspace, which gets [stack] when its anchor is bound. */
    private fun callbacks(rows: List<LauncherAppWidgetInfo>, stack: () -> View): ModelCallbacks {
        val model = launcher.model
        whenever(model.stackRows(any())).thenReturn(rows)
        val inflater = mock<ItemInflater<Launcher>>()
        whenever(inflater.inflateItem(any(), anyOrNull(), any(), anyOrNull())).thenAnswer {
            stack()
        }
        whenever(launcher.itemInflater).thenReturn(inflater)
        whenever(launcher.bindInflatedItems(any(), anyOrNull())).thenAnswer { call ->
            val items = call.getArgument<List<android.util.Pair<*, View>>>(0)
            for (item in items) page.addView(item.second, 300, 200)
        }
        whenever(workspace.detachWorkspaceItem(any())).thenAnswer {
            page.removeView(it.getArgument<View>(0))
        }
        whenever(workspace.mapOverItems(any())).thenAnswer {
            val op = it.getArgument<ItemOperator>(0)
            page.children.toList().firstOrNull { view -> op.evaluate(view.tag as? ItemInfo, view) }
        }
        return ModelCallbacks(launcher).apply { hasBoundStacks = true }
    }

    @Test
    fun stackInPlaceOfAPlainWidget_getsTheFocus() {
        setReader(true)
        for (hasFocus in listOf(true, false)) {
            for (joins in listOf(true, false)) {
                val name = "focus $hasFocus, joins a stack $joins"
                page.removeAllViews()
                val rows = rows(3)
                for (row in rows) row.contentDescription = "Widget ${row.id}"
                val other = item()
                page.addView(other, 100, 100)
                val old =
                    if (joins) stack(rows.take(2)).also { page.addView(it, 300, 200) } else null
                old?.isFocusable = true
                val plain = plain(if (joins) rows[2] else rows[0])
                var bound: WidgetStackView? = null
                val callbacks =
                    callbacks(rows) {
                        stack(rows).also { it.isFocusable = true }.also { bound = it }
                    }
                layout()
                val focused = if (hasFocus) plain else other
                assertThat(focused.requestFocus()).isTrue()
                assertThat(perform(focused, ACTION_ACCESSIBILITY_FOCUS)).isTrue()
                page.focused.clear()
                callbacks.refreshWidgetStacks(rows)
                assertWithMessage(name).that(plain.parent).isNull()
                val stack = old ?: bound!!
                assertWithMessage(name).that(stack.members).isEqualTo(rows)
                if (hasFocus) checkGivenOnce(name, stack, stack.contentDescription.toString())
                else {
                    assertWithMessage(name).that(page.focused).isEmpty()
                    assertWithMessage(name).that(other.isFocused).isTrue()
                }
                stack.release()
            }
        }
    }

    @Test
    fun plainWidgetThatIsRemoved_leavesTheFocusToTheFirstItem() {
        val row = rows(1).single()
        val other = item()
        page.addView(other, 100, 100)
        val plain = plain(row)
        val callbacks = callbacks(listOf(row)) { error("nothing to bind") }
        whenever(launcher.model.stackRows(any())).thenReturn(null)
        layout()
        plain.requestFocus()
        callbacks.refreshWidgetStacks(emptyList()) { it === row }
        assertThat(plain.parent).isNull()
        assertThat(other.isFocused).isTrue()
        assertThat((root.rootView as ViewGroup).descendantFocusability)
            .isNotEqualTo(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
    }

    @Test
    fun screenReaderInsideTheOldWidget_readsTheStackInsteadOfAnAnnouncement() {
        setReader(true)
        val stack = place()
        val control = item()
        stack.shownHost!!.addView(control, 50, 50)
        layout()
        assertThat(perform(control, ACTION_ACCESSIBILITY_FOCUS)).isTrue()
        next(stack)
        assertThat(stack.isAccessibilityFocused).isTrue()
        assertThat(page.announced).isEmpty()
        next(stack)
        assertThat(stack.isAccessibilityFocused).isTrue()
        assertThat(page.announced).containsExactly("Widget 3, widget stack, 3 of 3")
    }

    @Test
    fun hiddenWidgets_areOutOfReach_alsoDuringAMovement() {
        val stack = place()
        val controls =
            stack.members.map { row ->
                item().also { stack.viewForId(row.appWidgetId)!!.addView(it) }
            }
        fun check(shown: Int) {
            for ((index, row) in stack.members.withIndex()) {
                val host = stack.viewForId(row.appWidgetId)!!
                assertThat(host.importantForAccessibility)
                    .isEqualTo(
                        if (index == shown) IMPORTANT_FOR_ACCESSIBILITY_NO
                        else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    )
                assertThat(host.getFocusables(View.FOCUS_FORWARD).contains(controls[index]))
                    .isEqualTo(index == shown)
                assertThat(controls[index].isImportantForAccessibility).isEqualTo(index == shown)
                val children = arrayListOf<View>()
                stack.addChildrenForAccessibility(children)
                assertThat(children.contains(controls[index])).isEqualTo(index == shown)
            }
        }
        layout()
        check(0)
        stack.showMember(1)
        check(1)
        setAnimationScale(1f)
        next(stack)
        assertThat(stack.neighbour(1)!!.visibility).isEqualTo(View.VISIBLE)
        check(1)
        animatorOf(stack)!!.end()
        check(2)
    }

    private fun press(code: Int, meta: Int = KeyEvent.META_CTRL_ON): Boolean? =
        keys.onKeyShortcut(code, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))

    @Test
    fun keys_changeTheWidgetOfTheStackInFocus_andAreListed() {
        val stack = place(2)
        assertThat(press(KeyEvent.KEYCODE_N)).isNull()
        whenever(launcher.currentFocus).thenReturn(stack)
        assertThat(press(KeyEvent.KEYCODE_N, 0)).isNull()
        assertThat(press(KeyEvent.KEYCODE_N, KeyEvent.META_META_ON)).isNull()
        assertThat(press(KeyEvent.KEYCODE_P)).isNull()
        assertThat(shortcuts()).containsEntry(NEXT, KeyEvent.KEYCODE_N)
        assertThat(shortcuts()).doesNotContainKey(PREVIOUS)
        assertThat(press(KeyEvent.KEYCODE_N)).isTrue()
        assertThat(stack.shownIndex).isEqualTo(1)
        assertThat(press(KeyEvent.KEYCODE_N)).isNull()
        assertThat(shortcuts()).containsEntry(PREVIOUS, KeyEvent.KEYCODE_P)
        assertThat(press(KeyEvent.KEYCODE_P)).isTrue()
        assertThat(stack.shownIndex).isEqualTo(0)
        // Each key has one meaning on a stack.
        stack.showMember(1)
        val codes = LauncherAccessibilityDelegate.getSupportedActions(launcher, stack)
        assertThat(codes.map { it.keyCode }).containsNoDuplicates()
        for (code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) {
            assertThat(stack.onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code))).isFalse()
        }
        assertThat(stack.shownIndex).isEqualTo(1)
    }

    @Test
    fun keysForBothDirections_duringAMovement() {
        setAnimationScale(1f)
        val stack = place(2)
        whenever(launcher.currentFocus).thenReturn(stack)
        val there = KeyEvent.KEYCODE_N to NEXT
        val back = KeyEvent.KEYCODE_P to PREVIOUS
        for ((from, first, second) in listOf(Triple(0, there, back), Triple(1, back, there))) {
            stack.showMember(from)
            assertThat(press(first.first)).isTrue()
            assertThat(stack.swipe.isMoving).isTrue()
            assertThat(stack.shownIndex).isEqualTo(from)
            assertThat(offered(stack)).contains(second.second)
            assertThat(offered(stack)).doesNotContain(first.second)
            // There is nothing behind the widget that comes, so its movement goes on.
            assertThat(press(first.first)).isNull()
            assertThat(stack.swipe.step(if (from == 0) 1 else -1)).isFalse()
            assertThat(stack.shownIndex).isEqualTo(from)
            assertThat(press(second.first)).isTrue()
            assertThat(stack.shownIndex).isEqualTo(1 - from)
            assertThat(offered(stack)).contains(first.second)
            animatorOf(stack)!!.end()
            assertThat(stack.shownIndex).isEqualTo(from)
            assertThat(stack.swipe.isMoving).isFalse()
        }
        // A finger that catches the movement.
        doReturn(true).whenever(workspace).setStackUnderFinger(any(), any(), any())
        fun touch(action: Int) {
            val event = MotionEvent.obtain(0, 0, action, 10f, 10f, 0)
            stack.dispatchTouchEvent(event)
            event.recycle()
        }
        stack.showMember(0)
        press(there.first)
        touch(MotionEvent.ACTION_DOWN)
        assertThat(stack.swipe.isMoving).isTrue()
        assertThat(animatorOf(stack)).isNull()
        assertThat(press(there.first)).isNotEqualTo(true)
        assertThat(press(back.first)).isNotEqualTo(true)
        assertThat(stack.swipe.isMoving).isTrue()
        touch(MotionEvent.ACTION_CANCEL)
        animatorOf(stack)?.end()
        assertThat(stack.shownIndex).isEqualTo(0)
        assertThat(stack.swipe.isMoving).isFalse()
        assertThat(press(there.first)).isTrue()
    }

    private fun shortcuts(): Map<CharSequence?, Int> {
        val groups = mutableListOf<KeyboardShortcutGroup>()
        keys.onProvideKeyboardShortcuts(groups, null, 0)
        return groups.flatMap { it.items }.associate { it.label to it.keycode }
    }

    @Test
    fun plainWidget_hasNoneOfThis() {
        setReader(true)
        val plain = holder.createView(200, provider) as LauncherAppWidgetHostView
        val row = rows(1).single()
        plain.tag = row
        plain.contentDescription = "Clock"
        plain.accessibilityDelegate = actions
        page.addView(plain, 300, 200)
        layout()
        assertThat(offered(plain)).containsNoneOf(NEXT, PREVIOUS)
        assertThat(next(plain)).isFalse()
        assertThat(plain.contentDescription).isEqualTo("Clock")
        assertThat(plain.importantForAccessibility).isEqualTo(IMPORTANT_FOR_ACCESSIBILITY_YES)
        whenever(launcher.currentFocus).thenReturn(plain)
        assertThat(press(KeyEvent.KEYCODE_N)).isNull()
        assertThat(press(KeyEvent.KEYCODE_P)).isNull()
        assertThat(page.announced).isEmpty()
    }

    private companion object {
        const val NEXT = "Next widget"
        const val PREVIOUS = "Previous widget"
    }
}
