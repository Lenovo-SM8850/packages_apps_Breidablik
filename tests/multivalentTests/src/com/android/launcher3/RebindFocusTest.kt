// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3

import android.util.Pair
import android.util.SparseArray
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS
import android.view.inspector.WindowInspector
import android.widget.FrameLayout
import androidx.core.view.children
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.AbstractFloatingView.TYPE_SNACKBAR
import com.android.launcher3.AbstractFloatingView.TYPE_WIDGETS_BOTTOM_SHEET
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.dagger.ActivityContextComponent
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.folder.Folder
import com.android.launcher3.logging.StatsLogManager.StatsLogManagerFactory
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceData.MutableWorkspaceData
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pageindicators.PageIndicatorDots
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.ItemInflater
import com.android.launcher3.util.LauncherBindableItemsContainer.ItemOperator
import com.android.launcher3.widget.WidgetStackHosts
import com.android.launcher3.widget.WidgetStackView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

/** The focus of the keyboard and of a screen reader when all items are bound again. */
@RunWith(AndroidJUnit4::class)
class RebindFocusTest : WidgetStackHosts() {
    private val launcher = mock<Launcher>()
    private val workspace = mock<Workspace<*>>()
    private val hotseat = mock<Hotseat>()
    private val root = Window()
    /** Comes first in the window, where lost focus goes. */
    private val first = control()
    private val shownPage = FrameLayout(context)
    private val otherPage = FrameLayout(context)
    private val dock = FrameLayout(context)
    private val containers = listOf(shownPage, otherPage, dock)
    private val layouts = listOf(mock<CellLayout>(), mock<CellLayout>(), hotseat)
    private val items = mutableListOf<ItemInfo>()
    private val stacks = mutableMapOf<Int, List<LauncherAppWidgetInfo>>()
    private lateinit var callbacks: ModelCallbacks

    /** Holds the thread that inflates the items out of sight. */
    private var gate = CountDownLatch(0)

    /** Runs after the old items are gone and before the new ones are there. */
    private var inBetween = {}

    private data class Event(val view: View, val type: Int)

    private inner class Window : FrameLayout(context) {
        val events = mutableListOf<Event>()

        override fun onRequestSendAccessibilityEvent(
            child: View,
            event: AccessibilityEvent,
        ): Boolean {
            val type = event.eventType
            if (
                type == TYPE_VIEW_FOCUSED ||
                    type == TYPE_VIEW_ACCESSIBILITY_FOCUSED ||
                    type == TYPE_ANNOUNCEMENT
            ) {
                // On its way up, the event only names the last child it came through.
                val source =
                    when (type) {
                        TYPE_VIEW_FOCUSED -> findFocus()
                        TYPE_VIEW_ACCESSIBILITY_FOCUSED -> viewRootImpl.accessibilityFocusedHost
                        else -> child
                    }
                events += Event(source!!, type)
            }
            return super.onRequestSendAccessibilityEvent(child, event)
        }
    }

    /** A sheet, or with [TYPE_SNACKBAR] the message that offers an undo. */
    private inner class Floating(private val type: Int) : AbstractFloatingView(context, null) {
        val button = control()

        init {
            mIsOpen = true
            addView(button, 50, 50)
        }

        // It stays until its animation ends.
        override fun handleClose(animate: Boolean) {
            mIsOpen = false
        }

        override fun isOfType(type: Int) = type and this.type != 0

        override fun onControllerInterceptTouchEvent(ev: MotionEvent) = false
    }

    private fun control() = View(context).apply { isFocusable = true }

    private fun layout() {
        root.forceLayout()
        root.measure(makeMeasureSpec(1000, EXACTLY), makeMeasureSpec(1000, EXACTLY))
        root.layout(0, 0, 1000, 1000)
    }

    @Before
    fun setUp() {
        whenever(prefs.get(LauncherPrefs.HOME_PAGES)).thenReturn("")
        whenever(prefs.get(LauncherPrefs.SHOW_AT_A_GLANCE)).thenReturn(false)
        val state = mock<LauncherAppState>(defaultAnswer = RETURNS_DEEP_STUBS)
        whenever(state.model.modelDbController.openStoreName).thenReturn("home.db")
        val application = context.applicationContext as LauncherApplication
        whenever(application.appComponent.launcherAppState).thenReturn(state)
        whenever(application.appComponent.itemInstallQueue).thenReturn(mock())
        whenever(application.applicationContext).thenReturn(application)
        val stats = mock<StatsLogManagerFactory>()
        whenever(stats.create(any())).thenReturn(mock())
        whenever(application.appComponent.statsLogManagerFactory).thenReturn(stats)
        whenever(launcher.applicationContext).thenReturn(application)
        val component = mock<ActivityContextComponent>(defaultAnswer = RETURNS_DEEP_STUBS)
        whenever(launcher.activityComponent).thenReturn(component)
        val profile = mock<DeviceProfile>(defaultAnswer = RETURNS_DEEP_STUBS)
        whenever(launcher.deviceProfile).thenReturn(profile)
        whenever(launcher.homePageActions).thenReturn(mock())
        whenever(launcher.viewCache).thenReturn(mock())
        whenever(launcher.dragController).thenReturn(mock())
        whenever(launcher.model).thenReturn(mock())
        whenever(launcher.modelWriter).thenReturn(mock())
        whenever(launcher.workspace).thenReturn(workspace)
        whenever(launcher.hotseat).thenReturn(hotseat)

        root.addView(first, 50, 50)
        for (container in containers) root.addView(container, 500, 500)
        val dragLayer = mock<DragLayer>()
        whenever(dragLayer.childCount).thenAnswer { root.childCount }
        whenever(dragLayer.getChildAt(any())).thenAnswer { root.getChildAt(it.getArgument(0)) }
        whenever(launcher.dragLayer).thenReturn(dragLayer)

        whenever(workspace.pageIndicator).thenReturn(mock<PageIndicatorDots>())
        whenever(workspace.currentPageScreenIds).thenReturn(IntSet.wrap(0))
        whenever(workspace.hasWindowFocus()).thenAnswer { root.hasWindowFocus() }
        whenever(workspace.isInTouchMode).thenAnswer { root.isInTouchMode }
        whenever(workspace.rootView).thenReturn(root)
        whenever(workspace.viewRootImpl).thenAnswer { root.viewRootImpl }
        whenever(workspace.isVisible(any<View>())).thenAnswer {
            it.getArgument<View>(0) === layouts[0]
        }
        whenever(workspace.removeAllWorkspaceScreens()).thenAnswer {
            shownPage.removeAllViews()
            otherPage.removeAllViews()
        }
        whenever(workspace.unlockWallpaperFromDefaultPageOnNextLayout()).thenAnswer { inBetween() }
        whenever(hotseat.resetLayout(any())).thenAnswer { dock.removeAllViews() }
        whenever(workspace.mapOverItems(any())).thenAnswer {
            val op = it.getArgument<ItemOperator>(0)
            containers
                .flatMap { container -> container.children.toList() }
                .firstOrNull { view -> op.evaluate(view.tag as ItemInfo, view) }
        }
        whenever(workspace.getParentCellLayoutForView(any())).thenAnswer {
            val container = containers.indexOf(it.getArgument<View>(0).parent)
            layouts.getOrNull(container)
        }
        val inflater = mock<ItemInflater<Launcher>>()
        whenever(inflater.inflateItem(any(), anyOrNull(), any(), anyOrNull())).thenAnswer {
            inflate(it.getArgument(0))
        }
        whenever(launcher.itemInflater).thenReturn(inflater)
        whenever(launcher.bindInflatedItems(any(), anyOrNull())).thenAnswer { call ->
            for (item in call.getArgument<List<Pair<ItemInfo, View>>>(0)) {
                val container =
                    if (item.first.container == CONTAINER_HOTSEAT) dock
                    else if (item.first.screenId == 0) shownPage else otherPage
                container.addView(item.second, 100, 100)
            }
        }
        callbacks = ModelCallbacks(launcher)
        Launcher::class.java.getDeclaredField("modelCallbacks").run {
            isAccessible = true
            set(launcher, callbacks)
        }
        show(root)
        setWindow(root, "mHasWindowFocus", true)
        setWindow(root, "mInTouchMode", true)
        root.findFocus()?.clearFocus()
        setWindow(root, "mInTouchMode", false)
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).run {
            setEnabled(true)
            setTouchExplorationEnabled(true)
        }
    }

    @After
    fun restore() {
        gate.countDown()
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).run {
            setEnabled(false)
            setTouchExplorationEnabled(false)
        }
    }

    private fun inflate(info: ItemInfo): View {
        val rows = stacks[info.id]
        val view =
            when {
                rows != null -> stack(rows)
                info is LauncherAppWidgetInfo ->
                    FrameLayout(context).apply { repeat(2) { addView(control(), 20, 20) } }
                else -> View(context)
            }
        view.isFocusable = true
        view.tag = info
        return view
    }

    private fun <T : ItemInfo> T.at(row: Int, screen: Int = 0, place: Int = CONTAINER_DESKTOP): T {
        id = row
        screenId = screen
        container = place
        items += this
        return this
    }

    private fun icon(row: Int, screen: Int = 0, place: Int = CONTAINER_DESKTOP) =
        WorkspaceItemInfo().at(row, screen, place)

    private fun widget(row: Int) = LauncherAppWidgetInfo(100 + row, provider.provider).at(row)

    /** Everything up to the page in sight, whose items are bound before all others. */
    private fun bindShownPage() {
        val open = CountDownLatch(1)
        gate = open
        MODEL_EXECUTOR.execute { open.await() }
        startRebind()
        idleMain()
    }

    private fun startRebind() {
        val rows = SparseArray<ItemInfo>()
        for (item in items) rows.put(item.id, item)
        val data = MutableWorkspaceData().apply { replaceDataMap(rows) }
        // The model does not run in the main thread.
        thread { callbacks.bindCompleteModelAsync(data, false) }.join()
    }

    private fun bindTheRest() {
        gate.countDown()
        MODEL_EXECUTOR.submit {}.get()
        idleMain()
        assertThat(callbacks.workspaceLoading).isFalse()
        layout()
    }

    private fun idleMain() {
        val looper = shadowOf(context.mainLooper)
        do {
            // A frame that is due holds back everything behind it.
            for (window in WindowInspector.getGlobalWindowViews()) {
                window.parent.javaClass.getDeclaredMethod("unscheduleTraversals").run {
                    isAccessible = true
                    invoke(window.parent)
                }
            }
            looper.idle()
        } while (!looper.isIdle)
    }

    private fun bind() {
        bindShownPage()
        bindTheRest()
    }

    private fun viewOf(row: Int) =
        containers.flatMap { it.children.toList() }.first { (it.tag as ItemInfo).id == row }

    private fun type(view: View) {
        assertThat(view.requestFocus()).isTrue()
        root.events.clear()
    }

    private fun read(view: View) {
        view.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
        assertThat(view.isAccessibilityFocused).isTrue()
        root.events.clear()
    }

    private fun typeAndRead(view: View) {
        type(view)
        read(view)
    }

    private fun reader(): View? = root.viewRootImpl.accessibilityFocusedHost

    /** [kept] has the input focus all the time. */
    private fun checkGivenOnce(input: View?, reader: View?, kept: View? = null) {
        assertThat(root.findFocus()).isSameInstanceAs(input ?: kept)
        assertThat(reader()).isSameInstanceAs(reader)
        assertThat(root.events)
            .containsExactlyElementsIn(
                listOfNotNull(
                    input?.let { Event(it, TYPE_VIEW_FOCUSED) },
                    reader?.let { Event(it, TYPE_VIEW_ACCESSIBILITY_FOCUSED) },
                )
            )
        root.events.clear()
    }

    @Test
    fun inputAndReader_goBackToTheirItems_beforeTheOtherPagesAreBound() {
        icon(1)
        icon(2)
        icon(3, screen = 1)
        icon(4, place = CONTAINER_HOTSEAT)
        bind()
        for ((input, reader) in listOf(1 to 2, 2 to 1, 4 to 1, 2 to 4, 4 to 4)) {
            type(viewOf(input))
            read(viewOf(reader))
            bindShownPage()
            assertThat(otherPage.childCount).isEqualTo(0)
            checkGivenOnce(viewOf(input), viewOf(reader))
            bindTheRest()
            assertThat(otherPage.childCount).isEqualTo(1)
            assertThat(root.events).isEmpty()
            assertThat(viewOf(input).isFocused).isTrue()
            assertThat(viewOf(reader).isAccessibilityFocused).isTrue()
        }
        type(viewOf(2))
        reader()!!.performAccessibilityAction(ACTION_CLEAR_ACCESSIBILITY_FOCUS, null)
        bind()
        checkGivenOnce(viewOf(2), null)
        type(first)
        read(viewOf(1))
        bind()
        checkGivenOnce(null, viewOf(1), kept = first)
    }

    @Test
    fun focusOnAControlOfAWidget_goesToTheWidget() {
        widget(1)
        widget(2)
        bind()
        type((viewOf(2) as ViewGroup).getChildAt(1))
        read((viewOf(1) as ViewGroup).getChildAt(0))
        bind()
        checkGivenOnce(viewOf(2), viewOf(1))
    }

    @Test
    fun focusInAStack_goesToTheStack() {
        icon(9)
        val rows = rows(3)
        rows.forEach { it.at(it.id, place = it.container) }
        stacks[1] = rows
        // Only the anchor is on the page.
        whenever(launcher.model.hasWidgetStacks).thenReturn(true)
        items.removeAll(rows.drop(1))
        bind()
        val stack = viewOf(1) as WidgetStackView
        repeat(2) { stack.shownHost!!.addView(control(), 50, 50) }
        layout()
        stack.requestFocus()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(action, KeyEvent.KEYCODE_ENTER)
            // The activity does this.
            if (action == KeyEvent.ACTION_UP) stack.keyDispatcherState.handleUpEvent(event)
            stack.dispatchKeyEvent(event)
        }
        assertThat(stack.shownHost!!.hasFocus()).isTrue()
        read(root.findFocus())
        bind()
        assertThat(viewOf(1)).isNotSameInstanceAs(stack)
        checkGivenOnce(viewOf(1), viewOf(1))

        // Its first widget is gone, so another row names the stack.
        type(viewOf(1))
        items.remove(rows[0])
        rows[1].container = CONTAINER_DESKTOP
        items += rows[1]
        stacks[2] = listOf(rows[1], rows[0])
        bind()
        assertThat(viewOf(2).isFocused).isTrue()

        // Only the widget behind that one is left.
        items.remove(rows[1])
        rows[0].container = CONTAINER_DESKTOP
        items += rows[0]
        stacks.clear()
        bind()
        assertThat(viewOf(1).isFocused).isTrue()
    }

    @Test
    fun focusInAnOpenFolder_goesToItsIcon() {
        icon(1)
        val info = FolderInfo().at(2)
        info.getContents().add(WorkspaceItemInfo().apply { id = 5 })
        bind()
        val folder =
            object : Folder(context, null) {
                override fun handleClose(animate: Boolean) {}

                // Only its place in the window counts here, not the views of its layout.
                override fun onAttachedToWindow() {}

                override fun onDetachedFromWindow() {}

                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    measureChildren(widthMeasureSpec, heightMeasureSpec)
                    setMeasuredDimension(200, 200)
                }
            }
        folder.mInfo = info
        val inside = control()
        folder.addView(inside, 50, 50)
        root.addView(folder, 200, 200)
        layout()
        typeAndRead(inside)
        bind()
        // The folder is still fading.
        assertThat(folder.parent).isNotNull()
        checkGivenOnce(viewOf(2), viewOf(2))
        root.removeView(folder)
        assertThat(root.events).isEmpty()
        assertThat(viewOf(2).isFocused).isTrue()
    }

    @Test
    fun focusOnAFolder_staysWithItWhenAnAppLeavesIt() {
        val folder = FolderInfo().at(2)
        folder.getContents().addAll(listOf(1, 5, 6).map { WorkspaceItemInfo().apply { id = it } })
        bind()
        typeAndRead(viewOf(2))
        // By its row, the app is bound before the folder.
        items.clear()
        icon(1)
        val rest = FolderInfo().at(2)
        rest.getContents().addAll(folder.getContents().drop(1))
        bind()
        checkGivenOnce(viewOf(2), viewOf(2))
    }

    @Test
    fun itemThatIsGone_leavesTheInputFocusToTheFirstItem() {
        icon(1)
        val gone = icon(2)
        bind()
        typeAndRead(viewOf(2))
        items.remove(gone)
        bindShownPage()
        assertThat(root.findFocus()).isNull()
        bindTheRest()
        checkGivenOnce(first, null)
        assertThat(root.descendantFocusability).isNotEqualTo(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
    }

    @Test
    fun itemOnAPageOutOfSight_getsNoFocus() {
        val moved = icon(1)
        icon(2)
        bind()
        typeAndRead(viewOf(1))
        moved.screenId = 1
        bind()
        checkGivenOnce(first, null)
        verify(workspace, never()).snapToPage(any())
    }

    @Test
    fun userWhoWentOn_keepsTheNewFocus() {
        icon(1)
        icon(2)
        fun check(name: String, goOn: () -> Unit, verify: () -> Unit) {
            bind()
            typeAndRead(viewOf(1))
            inBetween = goOn
            bind()
            inBetween = {}
            assertWithMessage(name).that(viewOf(1).isFocused).isFalse()
            assertWithMessage(name).that(viewOf(1).isAccessibilityFocused).isFalse()
            verify()
        }
        check("another view", { typeAndRead(first) }) {
            assertThat(first.isFocused).isTrue()
            assertThat(first.isAccessibilityFocused).isTrue()
            assertThat(root.events).isEmpty()
        }
        val sheet = Floating(TYPE_WIDGETS_BOTTOM_SHEET)
        check("a sheet", { root.addView(sheet, 100, 100) }) {
            assertThat(reader()).isNull()
            assertThat(root.findFocus()).isNull()
            root.removeView(sheet)
        }
        check("a window with focus", { setWindow(root, "mHasWindowFocus", false) }) {
            assertThat(reader()).isNull()
            assertThat(root.findFocus()).isNull()
            setWindow(root, "mHasWindowFocus", true)
        }
    }

    @Test
    fun readerInAnotherWindowWithoutFocus_isLeftThere() {
        icon(1)
        bind()
        val taskbar = FrameLayout(context)
        val button = control()
        taskbar.addView(button, 50, 50)
        show(taskbar)
        typeAndRead(viewOf(1))
        inBetween = { button.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null) }
        bind()
        assertThat(button.isAccessibilityFocused).isTrue()
        checkGivenOnce(viewOf(1), null)
        app.getSystemService(WindowManager::class.java).removeViewImmediate(taskbar)
    }

    @Test
    fun secondRebind_keepsWhatWaits() {
        icon(1)
        icon(2)
        bind()
        type(viewOf(1))
        read(viewOf(2))
        // The first one gets no further than the removal of the pages.
        var again = true
        inBetween = {
            if (again) {
                again = false
                startRebind()
            }
        }
        bind()
        assertThat(again).isFalse()
        checkGivenOnce(viewOf(1), viewOf(2))
        // Nothing is left for the next one.
        typeAndRead(first)
        bind()
        assertThat(first.isFocused).isTrue()
        assertThat(first.isAccessibilityFocused).isTrue()
    }

    @Test
    fun nothingHadTheFocus_nothingGetsIt() {
        icon(1)
        bind()
        bind()
        assertThat(root.findFocus()).isNull()
        assertThat(reader()).isNull()
        assertThat(root.events).isEmpty()

        // The user touches the screen before the items are there.
        type(viewOf(1))
        inBetween = { setWindow(root, "mInTouchMode", true) }
        bind()
        assertThat(root.findFocus()).isNull()
        // A screen reader is used by touch.
        read(viewOf(1))
        bind()
        checkGivenOnce(null, viewOf(1))
    }

    @Test
    fun launcherInTheBackground_doesNothing() {
        icon(1)
        bind()
        read(viewOf(1))
        setWindow(root, "mHasWindowFocus", false)
        bind()
        setWindow(root, "mHasWindowFocus", true)
        bind()
        assertThat(reader()).isNull()
        assertThat(root.events).isEmpty()
    }

    /**
     * Runs the undo as a click on the button of its message does. The message fades out [before]
     * the items are back or after that.
     */
    private fun undo(before: Boolean = true, goOn: () -> Unit = {}, prepare: (View) -> Unit) {
        val message = Floating(TYPE_SNACKBAR)
        root.addView(message, 200, 100)
        layout()
        prepare(message.button)
        var reloads = 0
        UndoDeleteController(launcher) { reloads++ }.abort()
        assertThat(reloads).isEqualTo(1)
        message.close(true)
        if (before) root.removeView(message)
        goOn()
        bind()
        root.removeView(message)
    }

    @Test
    fun undo_givesTheFocusOfItsButtonToTheItemThatComesBack() {
        icon(1)
        val removed = icon(2)
        icon(3, place = CONTAINER_HOTSEAT)
        fun remove() {
            items.remove(removed)
            bind()
            items.add(removed)
        }
        for (before in listOf(true, false)) {
            remove()
            undo(before, prepare = ::typeAndRead)
            checkGivenOnce(viewOf(2), viewOf(2))
        }
        remove()
        undo {
            type(viewOf(3))
            read(it)
        }
        checkGivenOnce(viewOf(3), viewOf(2))
        // The user has gone on before the reload.
        remove()
        undo(goOn = { typeAndRead(viewOf(1)) }, prepare = ::typeAndRead)
        checkGivenOnce(viewOf(1), viewOf(1))
    }

    @Test
    fun undoWithAFinger_givesNoFocus() {
        icon(1)
        val removed = icon(2)
        items.remove(removed)
        bind()
        items.add(removed)
        setWindow(root, "mInTouchMode", true)
        undo {}
        assertThat(root.findFocus()).isNull()
        assertThat(reader()).isNull()
        assertThat(root.events).isEmpty()

        // From the keyboard to a text field that is touched before the reload.
        setWindow(root, "mInTouchMode", false)
        items.remove(removed)
        bind()
        items.add(removed)
        first.isFocusableInTouchMode = true
        val touch = {
            setWindow(root, "mInTouchMode", true)
            type(first)
        }
        undo(goOn = touch, prepare = ::type)
        checkGivenOnce(null, null, kept = first)
    }

    @Test
    fun undoOfARemovalFromAFolderOrAStack_givesTheFocusToTheFolderOrTheStack() {
        icon(1)
        val folder = FolderInfo().at(2)
        val apps = (5..7).map { WorkspaceItemInfo().apply { id = it } }
        folder.getContents().addAll(apps.take(2))
        bind()
        inBetween = { folder.getContents().add(apps[2]) }
        undo(prepare = ::typeAndRead)
        checkGivenOnce(viewOf(2), viewOf(2))
        inBetween = {}

        items.clear()
        icon(9)
        val rows = rows(3)
        rows[0].at(1)
        stacks[1] = rows
        bind()
        val stack = viewOf(1) as WidgetStackView
        stack.hidden = rows[1]
        stack.rebind(rows, emptyList())
        undo(prepare = ::typeAndRead)
        checkGivenOnce(viewOf(1), viewOf(1))
    }
}
