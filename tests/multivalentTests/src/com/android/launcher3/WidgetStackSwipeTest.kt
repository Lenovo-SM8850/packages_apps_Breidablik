// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_POINTER_DOWN
import android.view.MotionEvent.ACTION_POINTER_INDEX_SHIFT
import android.view.MotionEvent.ACTION_POINTER_UP
import android.view.MotionEvent.ACTION_SCROLL
import android.view.MotionEvent.ACTION_UP
import android.view.MotionEvent.AXIS_HSCROLL
import android.view.MotionEvent.AXIS_VSCROLL
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import android.view.View
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.AbstractFloatingView.TYPE_ACTION_POPUP
import com.android.launcher3.AbstractFloatingView.TYPE_FOLDER
import com.android.launcher3.AbstractFloatingView.TYPE_SNACKBAR
import com.android.launcher3.AbstractFloatingView.TYPE_WIDGET_RESIZE_FRAME
import com.android.launcher3.LauncherState.ALL_APPS
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.homeedit.HomeEditController
import com.android.launcher3.touch.PagedOrientationHandler
import com.android.launcher3.util.EdgeEffectCompat
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.WidgetStackDots
import com.android.launcher3.widget.WidgetStackHosts
import com.android.launcher3.widget.WidgetStackView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import java.util.Locale
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

/** Swipes on a stack, with the rules of the real [Workspace] for the start of a page swipe. */
@RunWith(AndroidJUnit4::class)
class WidgetStackSwipeTest : WidgetStackHosts() {
    private val launcher = mock<Launcher>()
    private val edit = mock<HomeEditController>()
    private val selection = mock<WorkspaceSelectionActions>()
    private val drag = mock<DragController>()
    private val dragLayer = mock<DragLayer>()
    private val workspace = mock<Workspace<*>>()
    private val profile =
        mock<DeviceProfile>(defaultAnswer = org.mockito.Mockito.RETURNS_DEEP_STUBS)
    private val windows = app.getSystemService(WindowManager::class.java)
    private lateinit var layer: Layer
    private lateinit var page: Page
    private var isHandledByItem = false

    /** Stands for the drag layer, where another controller can take a gesture. */
    private inner class Layer : FrameLayout(context) {
        var intercepts: (MotionEvent) -> Boolean = { false }
        val actions = mutableListOf<Int>()

        init {
            isMotionEventSplittingEnabled = false
        }

        override fun onInterceptTouchEvent(ev: MotionEvent) = intercepts(ev)

        override fun onTouchEvent(event: MotionEvent): Boolean {
            actions += event.actionMasked
            return true
        }
    }

    /** Has the items of the workspace, which gets every event first and decides like in real. */
    private inner class Page : FrameLayout(context) {
        var wheels = 0

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            isHandledByItem = false
            return workspace.dispatchTouchEvent(ev) || isHandledByItem
        }

        fun dispatchToItems(ev: MotionEvent) = super.dispatchTouchEvent(ev)

        override fun onInterceptTouchEvent(ev: MotionEvent) = workspace.onInterceptTouchEvent(ev)

        override fun onTouchEvent(event: MotionEvent): Boolean {
            // The scrolling itself needs real pages.
            if (event.actionMasked == ACTION_UP || event.actionMasked == ACTION_CANCEL) {
                workspace.resetTouchState()
            } else if (!pageMoves && event.actionMasked == ACTION_MOVE) {
                workspace.determineScrollingStart(event)
            }
            return true
        }

        override fun onGenericMotionEvent(event: MotionEvent): Boolean {
            wheels++
            return true
        }
    }

    /** Content of a widget that wants every touch. */
    private inner class Content : View(context) {
        val actions = mutableListOf<Int>()

        override fun onTouchEvent(event: MotionEvent): Boolean {
            actions += event.actionMasked
            return true
        }
    }

    /** Another item of the page. */
    private inner class Neighbour : View(context) {
        val actions = mutableListOf<Int>()
        var clicks = 0
        var longClicks = 0

        init {
            setOnClickListener { clicks++ }
            setOnLongClickListener {
                longClicks++
                true
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            actions += event.actionMasked
            return super.onTouchEvent(event)
        }
    }

    private fun set(type: Class<*>, target: Any, name: String, value: Any?) =
        type.getDeclaredField(name).run {
            isAccessible = true
            set(target, value)
        }

    private fun get(type: Class<*>, target: Any, name: String): Any? =
        type.getDeclaredField(name).run {
            isAccessible = true
            get(target)
        }

    private fun call(target: Any, name: String, type: Class<*>? = null, value: Any? = null) =
        if (type == null) {
            target.javaClass.getDeclaredMethod(name).run {
                isAccessible = true
                invoke(target)
            }
        } else {
            target.javaClass.getDeclaredMethod(name, type).run {
                isAccessible = true
                invoke(target, value)
            }
        }

    @Before
    fun setUp() {
        whenever(launcher.isInState(NORMAL)).thenReturn(true)
        whenever(launcher.homeEditController).thenReturn(edit)
        whenever(launcher.workspaceSelection).thenReturn(selection)
        whenever(launcher.dragLayer).thenReturn(dragLayer)
        workspace.run {
            set(Workspace::class.java, this, "mLauncher", launcher)
            set(Workspace::class.java, this, "mDragController", drag)
            set(PagedView::class.java, this, "mTouchSlop", SLOP)
            set(PagedView::class.java, this, "mPageSlop", 2 * SLOP)
            set(PagedView::class.java, this, "mFlingThresholdVelocity", 500)
            set(PagedView::class.java, this, "mMinFlingVelocity", 250)
            set(PagedView::class.java, this, "mMinSnapVelocity", 1500)
            set(PagedView::class.java, this, "mPageSnapAnimationDuration", 750)
            set(PagedView::class.java, this, "mActivePointerId", PagedView.INVALID_POINTER)
            set(PagedView::class.java, this, "mOrientationHandler", PagedOrientationHandler.DEFAULT)
            val scroller = mock<OverScroller>()
            whenever(scroller.isFinished).thenReturn(true)
            set(PagedView::class.java, this, "mScroller", scroller)
            val glow = mock<EdgeEffectCompat>()
            whenever(glow.isFinished).thenReturn(true)
            set(PagedView::class.java, this, "mEdgeGlowLeft", glow)
            set(PagedView::class.java, this, "mEdgeGlowRight", glow)
            doReturn(1).whenever(this).childCount
            doCallRealMethod().whenever(this).dispatchTouchEvent(any())
            doCallRealMethod().whenever(this).onInterceptTouchEvent(any())
            doCallRealMethod().whenever(this).determineScrollingStart(any())
            doCallRealMethod().whenever(this).determineScrollingStart(any(), any())
            doCallRealMethod().whenever(this).isScrollTakenByChild(any())
            doCallRealMethod().whenever(this).setStackUnderFinger(any(), any(), any())
            doCallRealMethod().whenever(this).releaseStackUnderFinger(any())
            doCallRealMethod().whenever(this).canSwipeStacks()
            doCallRealMethod().whenever(this).isFinishedSwitchingState
            doCallRealMethod().whenever(this).isSwitchingState
            doCallRealMethod().whenever(this).isHandlingTouch
            doAnswer { page.windowId }.whenever(this).windowId
            doCallRealMethod().whenever(this).downMotionX
            doCallRealMethod().whenever(this).downMotionY
            doCallRealMethod().whenever(this).resetTouchState()
            doCallRealMethod().whenever(this).getReleaseDirection(any(), any(), any(), any())
            doCallRealMethod().whenever(this).isSignificantMove(any(), any())
            doCallRealMethod().whenever(this).shouldFlingForVelocity(any())
            doCallRealMethod().whenever(this).getSnapDuration(any(), any(), any())
            doCallRealMethod().whenever(this).snapAnimationDuration
            doCallRealMethod().whenever(this).getScrollDirection(any())
            doReturn(true).whenever(this).canScroll(any(), any())
            doCallRealMethod().whenever(this).updateIsBeingDraggedOnTouchDown(any())
            // The call that stands between the event and the items in ViewGroup.
            doAnswer {
                    isHandledByItem = page.dispatchToItems(it.getArgument(0))
                    false
                }
                .whenever(this)
                .onFilterTouchEventForSecurity(any())
            doAnswer { layer.requestDisallowInterceptTouchEvent(it.getArgument(0)) }
                .whenever(this)
                .requestDisallowInterceptTouchEvent(any())
        }
        whenever(launcher.deviceProfile).thenReturn(profile)
        page = Page()
        layer = Layer()
        layer.addView(page)
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        windows.addView(layer, params)
        // The first frame attaches it, but frames do not come in every runner.
        call(layer.parent, "doTraversal", Long::class.javaPrimitiveType!!, System.nanoTime())
        // Positions and requests go up through the workspace.
        set(View::class.java, page, "mParent", workspace)
    }

    @After
    fun restoreAnimations() {
        setAnimationScale(1f)
        setLocale(Locale.ENGLISH)
    }

    private fun setAnimationScale(scale: Float) =
        ValueAnimator::class
            .java
            .getMethod("setDurationScale", Float::class.javaPrimitiveType)
            .invoke(null, scale)

    private fun setLocale(locale: Locale) =
        context.resources.configuration.setLayoutDirection(locale)

    /**
     * A stack at [left], 100 with content in each widget. Another one on the page needs a [row] of
     * its own to start from.
     */
    private fun place(
        count: Int = 3,
        shown: Int = 0,
        left: Int = 100,
        width: Int = WIDTH,
        row: Int = 0,
    ): WidgetStackView {
        val rows = rows(count)
        for (info in rows) {
            info.id += row
            info.appWidgetId += row
        }
        val stack = stack(rows)
        stack.swipe.workspace = workspace
        for (index in 0 until minOf(count, 3)) {
            stack.viewForId(rows[index].appWidgetId)!!.addView(Content())
        }
        stack.showMember(shown)
        add(stack, left, width)
        return stack
    }

    private fun add(view: View, left: Int, width: Int) {
        val params = FrameLayout.LayoutParams(width, HEIGHT)
        params.leftMargin = left
        params.topMargin = 100
        params.gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT
        page.addView(view, params)
        layout()
    }

    private fun layout() {
        layer.forceLayout()
        layer.measure(makeMeasureSpec(1000, EXACTLY), makeMeasureSpec(1000, EXACTLY))
        layer.layout(0, 0, 1000, 1000)
    }

    private val WidgetStackView.content
        get() = contentOf(shownHost!!)

    private fun contentOf(host: LauncherAppWidgetHostView) =
        host.getChildAt(host.childCount - 1) as Content

    private var downTime = 0L
    private val fingers = sortedMapOf<Int, PointF>()

    private fun send(action: Int, finger: Int = fingers.firstKey()) {
        val ids = fingers.keys.toList()
        val properties = Array(ids.size) { index -> PointerProperties().apply { id = ids[index] } }
        val coords =
            Array(ids.size) { index ->
                PointerCoords().apply {
                    x = fingers[ids[index]]!!.x
                    y = fingers[ids[index]]!!.y
                }
            }
        val event =
            MotionEvent.obtain(
                downTime,
                time,
                action or (ids.indexOf(finger) shl ACTION_POINTER_INDEX_SHIFT),
                ids.size,
                properties,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
        layer.dispatchTouchEvent(event)
        event.recycle()
        if (action == ACTION_UP || action == ACTION_POINTER_UP) fingers.remove(finger)
        if (action == ACTION_CANCEL) fingers.clear()
    }

    private fun down(atX: Float = 300f, atY: Float = 200f) {
        layout()
        time = maxOf(time + 500, SystemClock.uptimeMillis())
        downTime = time
        fingers.clear()
        fingers[0] = PointF(atX, atY)
        send(ACTION_DOWN)
    }

    /** Puts another finger down, by default in the same input frame as the event before. */
    private fun fingerDown(id: Int, atX: Float, atY: Float, after: Long = 0) {
        time += after
        fingers[id] = PointF(atX, atY)
        send(ACTION_POINTER_DOWN, id)
    }

    private fun fingerUp(id: Int) {
        time += 10
        send(ACTION_POINTER_UP, id)
    }

    /** Moves all fingers in steps of 10 ms with [speed] pixels each. */
    private fun move(dx: Float, dy: Float = 0f, speed: Float = 5f) {
        val steps = maxOf(1, (kotlin.math.hypot(dx, dy) / speed).toInt())
        val from = fingers.mapValues { PointF(it.value.x, it.value.y) }
        for (step in 1..steps) {
            time += 10
            for ((id, start) in from) {
                fingers[id]!!.set(start.x + dx * step / steps, start.y + dy * step / steps)
            }
            send(ACTION_MOVE)
        }
    }

    private fun rest() =
        repeat(20) {
            time += 10
            send(ACTION_MOVE)
        }

    /** Lifts the last finger, which can have moved by [dx] since the last event. */
    private fun up(dx: Float = 0f) {
        time += 1
        fingers[fingers.firstKey()]!!.offset(dx, 0f)
        send(ACTION_UP)
    }

    private fun idle(millis: Long) {
        // A frame that never comes would hold back everything else.
        call(layer.parent, "unscheduleTraversals")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    }

    // Frames do not come in every runner, so the animations are moved by hand.
    private fun animatorOf(target: Any) =
        target.javaClass.getDeclaredField("animator").run {
            isAccessible = true
            get(target) as ValueAnimator?
        }

    private fun WidgetStackView.settle() = animatorOf(swipe)?.end()

    private fun WidgetStackView.settleFor(millis: Long) {
        animatorOf(swipe)!!.currentPlayTime = millis
    }

    private fun swipe(dx: Float, dy: Float = 0f) {
        down()
        move(dx, dy)
        rest()
        up()
    }

    private val pageMoves
        get() = workspace.isHandlingTouch

    private fun dotsOf(stack: WidgetStackView) =
        get(stack.swipe.javaClass, stack.swipe, "dots") as WidgetStackDots?

    private fun assertNoTouch() {
        assertThat(get(Workspace::class.java, workspace, "mStackUnderFinger")).isNull()
        assertThat(get(Workspace::class.java, workspace, "mStackTouch")).isEqualTo(0)
        assertThat(get(PagedView::class.java, workspace, "mVelocityTracker")).isNull()
        assertThat(get(PagedView::class.java, workspace, "mActivePointerId"))
            .isEqualTo(PagedView.INVALID_POINTER)
        assertThat(pageMoves).isFalse()
    }

    /** One widget in its place and nothing left of a movement, nor of a gesture without fingers. */
    private fun assertAtRest(stack: WidgetStackView, index: Int) {
        assertThat(stack.swipe.isMoving).isFalse()
        assertThat(stack.shownIndex).isEqualTo(index)
        val hosts = (0 until stack.childCount).map { stack.getChildAt(it) }
        assertThat(hosts.filter { it.visibility == View.VISIBLE }).containsExactly(stack.shownHost)
        for (host in hosts) assertThat(host.translationX).isEqualTo(0f)
        assertThat(pages.selected(stack.members)).isEqualTo(index)
        if (fingers.isEmpty()) assertNoTouch()
        if (!stack.isAttachedToWindow) return
        layout()
        val frame = get(stack.swipe.javaClass, stack.swipe, "frame")
        assertThat(stack.outlineProvider).isNotSameInstanceAs(frame)
        idle(ViewConfiguration.getScrollDefaultDelay() + 1L)
        dotsOf(stack)?.let {
            animatorOf(it)!!.end()
            assertThat(it.isShown).isFalse()
        }
    }

    @Test
    fun longSwipe_changesOneWidgetAndNeverThePage() {
        val stack = place()
        val content = stack.content
        down()
        move(-60f)
        assertThat(stack.swipe.isMoving).isTrue()
        assertThat(pageMoves).isFalse()
        assertThat(content.actions.first()).isEqualTo(ACTION_DOWN)
        assertThat(content.actions.last()).isEqualTo(ACTION_CANCEL)
        val sent = content.actions.size
        assertThat(content.actions.count { it == ACTION_CANCEL }).isEqualTo(1)
        move(-3f * WIDTH)
        assertThat(pageMoves).isFalse()
        assertThat(content.actions).hasSize(sent)
        assertThat(stack.shownIndex).isEqualTo(0)
        rest()
        up()
        stack.settle()
        assertAtRest(stack, 1)
        assertThat(content.actions).hasSize(sent)
        // Back past the start: there is no way to the other side within one gesture.
        down()
        move(-60f)
        move(400f)
        assertThat(stack.shownHost!!.translationX).isEqualTo(0f)
        rest()
        up()
        stack.settle()
        assertAtRest(stack, 1)
        assertThat(pageMoves).isFalse()
    }

    @Test
    fun bothWidgetsMoveSideBySideInTheFrame_withoutLayout() {
        val stack = place()
        val outside = stack.outlineProvider
        down()
        move(-SLOP * 2f)
        layout()
        val start = stack.shownHost!!.translationX
        move(-80f)
        assertThat(stack.shownHost!!.translationX).isEqualTo(start - 80f)
        val next = stack.neighbour(1)!!
        assertThat(next.visibility).isEqualTo(View.VISIBLE)
        assertThat(next.translationX).isEqualTo(start - 80f + WIDTH)
        assertThat(next.width).isEqualTo(WIDTH)
        assertThat(stack.isLayoutRequested).isFalse()
        assertThat(page.isLayoutRequested).isFalse()
        assertThat(page.translationX).isEqualTo(0f)
        assertThat(stack.translationX).isEqualTo(0f)
        // A layout in between keeps the clip.
        stack.requestLayout()
        layout()
        assertThat(stack.clipToOutline).isTrue()
        assertThat(stack.outlineProvider).isNotSameInstanceAs(outside)
        val outline = Outline()
        stack.outlineProvider.getOutline(stack, outline)
        val bounds = Rect()
        assertThat(outline.getRect(bounds)).isTrue()
        assertThat(bounds).isEqualTo(Rect(0, 0, WIDTH, HEIGHT))
        val moving = stack.outlineProvider
        up()
        stack.settle()
        layout()
        assertThat(stack.outlineProvider).isNotSameInstanceAs(moving)
    }

    @Test
    fun ends_belongToThePageFromTheStart() {
        val stack = place()
        val content = stack.content
        down()
        move(60f)
        assertThat(pageMoves).isTrue()
        assertThat(stack.swipe.isMoving).isFalse()
        assertThat(content.actions.last()).isEqualTo(ACTION_CANCEL)
        assertThat(content.actions.count { it == ACTION_CANCEL }).isEqualTo(1)
        // The way back does not hand the gesture over.
        move(-200f)
        assertThat(pageMoves).isTrue()
        assertAtRest(stack, 0)
        up()

        stack.showMember(2)
        layout()
        down()
        move(-60f)
        assertThat(pageMoves).isTrue()
        assertAtRest(stack, 2)
        up()
        swipe(150f)
        stack.settle()
        assertAtRest(stack, 1)
        assertThat(inflations).isEqualTo(3)
    }

    @Test
    fun rightToLeft_isMirrored() {
        setLocale(Locale("ar"))
        val stack = place()
        down()
        move(-60f)
        assertThat(pageMoves).isTrue()
        up()
        down()
        move(80f)
        assertThat(pageMoves).isFalse()
        assertThat(stack.neighbour(1)!!.translationX)
            .isEqualTo(stack.shownHost!!.translationX - WIDTH)
        move(70f)
        rest()
        up()
        stack.settle()
        assertAtRest(stack, 1)
        stack.showMember(2)
        layout()
        down()
        move(60f)
        assertThat(pageMoves).isTrue()
        up()
        swipe(-150f)
        stack.settle()
        assertAtRest(stack, 1)
    }

    @Test
    fun diagonal_followsTheRulesOfThePage() {
        val stack = place()
        val content = stack.content
        // Steeper than 60 degrees is never a swipe.
        down()
        move(-50f, 100f)
        assertThat(stack.swipe.isMoving).isFalse()
        assertThat(pageMoves).isFalse()
        assertThat(content.actions).doesNotContain(ACTION_CANCEL)
        up()
        // At 45 degrees the slop is more than three times as long.
        down()
        move(-3f * SLOP, 3f * SLOP)
        assertThat(stack.swipe.isMoving).isFalse()
        move(-2f * SLOP, 2f * SLOP)
        assertThat(stack.swipe.isMoving).isTrue()
        assertThat(pageMoves).isFalse()
        send(ACTION_CANCEL)
        stack.settle()
        // Less than the slop is a tap.
        content.actions.clear()
        down()
        move(-SLOP + 2f)
        up()
        assertThat(content.actions).containsNoneOf(ACTION_CANCEL, ACTION_SCROLL)
        assertThat(content.actions.last()).isEqualTo(ACTION_UP)
        assertAtRest(stack, 0)
    }

    @Test
    fun secondFinger_endsAtTheNearestWidget_andTheGestureStaysWithTheStack() {
        // On the stack and next to it, before and after the middle.
        for (second in listOf(280f to 220f, 700f to 700f)) {
            for ((distance, end) in listOf(80f to 0, 180f to 1)) {
                val stack = place()
                val content = stack.content
                down()
                move(-distance)
                fingerDown(1, second.first, second.second, after = 10)
                stack.settle()
                assertAtRest(stack, end)
                move(-90f)
                fingerUp(1)
                move(-90f)
                assertThat(pageMoves).isFalse()
                assertAtRest(stack, end)
                up()
                assertAtRest(stack, end)
                assertThat(content.actions.count { it == ACTION_CANCEL }).isEqualTo(1)
                page.removeAllViews()
                stack.showMember(0)
            }
        }
    }

    @Test
    fun secondFinger_doesNotTouchOtherItemsDuringASwipe() {
        val stack = place()
        val other = place(left = 500, row = 10)
        val item = Neighbour()
        add(item, 850, 100)
        for ((x, firstLeavesFirst) in listOf(900f to true, 900f to false, 600f to true)) {
            other.content.actions.clear()
            down()
            move(-60f)
            assertThat(stack.swipe.isMoving).isTrue()
            fingerDown(1, x, 200f, after = 10)
            idle(2L * ViewConfiguration.getLongPressTimeout())
            move(-60f)
            assertThat(other.swipe.isMoving).isFalse()
            fingerUp(if (firstLeavesFirst) 0 else 1)
            // The same id again, and still the same gesture.
            fingerDown(if (firstLeavesFirst) 0 else 1, 600f, 200f, after = 10)
            move(-60f)
            fingerUp(if (firstLeavesFirst) 1 else 0)
            move(-60f)
            up()
            idle(1)
            stack.settle()
            assertAtRest(stack, 0)
            assertAtRest(other, 0)
            assertThat(item.actions).isEmpty()
            assertThat(other.content.actions).isEmpty()
            assertThat(layer.actions).isEmpty()
        }
        assertThat(item.clicks + item.longClicks).isEqualTo(0)
        // Neither of them misses the next touch.
        down(900f)
        up()
        idle(1)
        assertThat(item.clicks).isEqualTo(1)
        down(700f)
        move(-150f)
        rest()
        up()
        other.settle()
        assertAtRest(other, 1)
        assertAtRest(stack, 0)
    }

    @Test
    fun secondFingerBeforeTheSwipe_startsNoStack() {
        val stack = place()
        val other = place(left = 500, row = 10)
        val item = Neighbour()
        add(item, 850, 100)
        // The runner changes the time of split events, so ask with an event of the same frame.
        down()
        val properties = arrayOf(PointerProperties().apply { id = 1 })
        val coords = arrayOf(PointerCoords())
        val sameFrame =
            MotionEvent.obtain(
                downTime,
                time,
                ACTION_DOWN,
                1,
                properties,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
        assertThat(workspace.setStackUnderFinger(other, sameFrame, false)).isFalse()
        sameFrame.recycle()
        up()
        // In the same input frame as the first one, or later.
        for (after in listOf(0L, 10L)) {
            for (first in listOf(300f, 900f)) {
                down(first)
                fingerDown(1, 700f, 200f, after)
                move(-100f)
                assertThat(stack.swipe.isMoving).isFalse()
                assertThat(other.swipe.isMoving).isFalse()
                fingerUp(0)
                // An id that is free again does not make this the first finger.
                fingerDown(0, 700f, 200f, after = 10)
                move(-100f)
                assertThat(other.swipe.isMoving).isFalse()
                fingerUp(0)
                up()
                assertAtRest(stack, 0)
                assertAtRest(other, 0)
            }
        }
        // Without a swipe, the other finger has its item for itself.
        item.actions.clear()
        down()
        fingerDown(1, 900f, 200f)
        fingerUp(1)
        up()
        assertThat(item.actions).containsExactly(ACTION_DOWN, ACTION_UP).inOrder()
    }

    @Test
    fun secondFinger_doesNotCatchMovingWidgets() {
        val stack = place()
        val item = Neighbour()
        add(item, 850, 100)
        down()
        move(-150f)
        rest()
        up()
        stack.settleFor(30)
        assertThat(stack.swipe.isMoving).isTrue()
        down(900f)
        fingerDown(1, 300f, 200f)
        assertAtRest(stack, 1)
        assertThat(stack.content.actions).containsExactly(ACTION_DOWN)
        fingerUp(1)
        up()
        assertAtRest(stack, 1)
    }

    @Test
    fun cancel_endsAtTheNearestWidget() {
        val stack = place()
        down()
        move(-80f)
        send(ACTION_CANCEL)
        assertThat(stack.swipe.isMoving).isTrue()
        assertNoTouch()
        stack.settle()
        assertAtRest(stack, 0)
        down()
        move(-180f)
        send(ACTION_CANCEL)
        stack.settle()
        assertAtRest(stack, 1)
    }

    @Test
    fun rotatedAndScaled_followsTheFingerInItsOwnDirection() {
        val stack = place()
        stack.pivotX = WIDTH / 2f
        stack.pivotY = HEIGHT / 2f
        // Upside down, the next widget comes from the left.
        stack.rotation = 180f
        down(200f, 150f)
        move(-60f)
        assertThat(pageMoves).isTrue()
        up()
        down(200f, 150f)
        move(60f)
        assertThat(pageMoves).isFalse()
        assertThat(stack.swipe.isMoving).isTrue()
        send(ACTION_CANCEL)
        stack.settle()
        // On its side, no widget moves along the finger.
        stack.rotation = 90f
        down(200f, 150f)
        move(-60f)
        assertThat(pageMoves).isTrue()
        up()
        // Half the size and turned: the finger goes twice as far in the stack.
        stack.rotation = 30f
        stack.scaleX = 0.5f
        stack.scaleY = 0.5f
        down(200f, 150f)
        move(-40f)
        val before = stack.shownHost!!.translationX
        move(-20f)
        val expected = -20f * kotlin.math.cos(Math.PI / 6).toFloat() * 2
        assertThat(stack.shownHost!!.translationX - before).isWithin(0.1f).of(expected)
        send(ACTION_CANCEL)
    }

    @Test
    fun animationsOff_isInPlaceAtOnce() {
        setAnimationScale(0f)
        val stack = place()
        swipe(-150f)
        assertAtRest(stack, 1)
        swipe(-50f)
        assertAtRest(stack, 1)
    }

    @Test
    fun otherModes_leaveTheGestureToThePage() {
        val floating = mock<AbstractFloatingView>()
        var openType = 0
        whenever(floating.isOpen).thenReturn(true)
        whenever(floating.isOfType(any())).thenAnswer { it.getArgument<Int>(0) and openType != 0 }
        whenever(dragLayer.childCount).thenAnswer { if (openType == 0) 0 else 1 }
        whenever(dragLayer.getChildAt(0)).thenReturn(floating)
        fun check(name: String, moves: Boolean, on: () -> Unit, off: () -> Unit) {
            val stack = place()
            on()
            down()
            move(-60f)
            assertWithMessage(name).that(stack.swipe.isMoving).isEqualTo(moves)
            assertWithMessage(name).that(pageMoves).isEqualTo(!moves)
            send(ACTION_CANCEL)
            stack.settle()
            off()
            page.removeAllViews()
        }
        fun flag(name: String, set: (Boolean) -> Unit) =
            check(name, false, { set(true) }, { set(false) })
        flag("edit") { whenever(edit.isActive).thenReturn(it) }
        flag("selection") { whenever(selection.isActive).thenReturn(it) }
        flag("drag") { whenever(drag.isDragging).thenReturn(it) }
        flag("state") {
            whenever(launcher.isInState(NORMAL)).thenReturn(!it)
            whenever(launcher.isInState(ALL_APPS)).thenReturn(it)
        }
        for (type in listOf(TYPE_FOLDER, TYPE_ACTION_POPUP, TYPE_WIDGET_RESIZE_FRAME)) {
            check("type $type", false, { openType = type }, { openType = 0 })
        }
        check("undo message", true, { openType = TYPE_SNACKBAR }, { openType = 0 })
        check("home", true, {}, {})
    }

    @Test
    fun release_dependsOnDistanceAndSpeed() {
        val stack = place()
        // Slow: 40 percent of the width.
        swipe(-0.35f * WIDTH)
        stack.settle()
        assertAtRest(stack, 0)
        swipe(-0.45f * WIDTH)
        stack.settle()
        assertAtRest(stack, 1)
        // Fast: the direction at the end counts.
        down()
        move(-60f, speed = 20f)
        up()
        stack.settle()
        assertAtRest(stack, 2)
        down()
        move(250f)
        time += 300
        move(-60f, speed = 20f)
        up()
        stack.settle()
        assertAtRest(stack, 2)
    }

    @Test
    fun shortFling_countsTheWayToTheUp() {
        val stack = place()
        set(PagedView::class.java, workspace, "mPageSlop", 64)
        for ((last, end) in listOf(-1f to 0, -10f to 1)) {
            down()
            move(-60f, speed = 20f)
            up(last)
            stack.settle()
            assertAtRest(stack, end)
        }
    }

    @Test
    fun largeScreen_needsLessOfAWideStack() {
        val stack = place(left = 0, width = 900)
        fun slowSwipe(dx: Float, end: Int) {
            down(600f)
            move(dx)
            rest()
            up()
            stack.settle()
            assertAtRest(stack, end)
            stack.showMember(0)
        }
        slowSwipe(-170f, 0)
        slowSwipe(-370f, 1)
        // 15 percent of the screen, as for a page.
        whenever(profile.deviceProperties.isLargeScreen).thenReturn(true)
        whenever(profile.deviceProperties.availableWidthPx).thenReturn(1000)
        slowSwipe(-140f, 0)
        slowSwipe(-170f, 1)
        // A small stack still needs no more than a part of its own width.
        page.removeAllViews()
        val small = place(row = 10)
        swipe(-0.45f * WIDTH)
        small.settle()
        assertAtRest(small, 1)
    }

    @Test
    fun goneWindowOrStack_isNeverBetweenTwoWidgets() {
        val stack = place()
        assertThat(stack.isAttachedToWindow).isTrue()
        down()
        move(-150f)
        rest()
        up()
        stack.settleFor(50)
        assertThat(stack.swipe.isMoving).isTrue()
        layer.dispatchWindowVisibilityChanged(View.GONE)
        layer.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertAtRest(stack, 1)
        // The finger is still down, and neither the stack nor the page may move again.
        down()
        move(-50f)
        page.removeView(stack)
        assertThat(stack.isAttachedToWindow).isFalse()
        assertAtRest(stack, 1)
        assertThat(get(Workspace::class.java, workspace, "mStackUnderFinger")).isNull()
        val item = Neighbour()
        add(item, 850, 100)
        move(-100f)
        fingerDown(1, 900f, 200f, after = 10)
        move(-100f)
        fingerUp(1)
        assertAtRest(stack, 1)
        assertThat(pageMoves).isFalse()
        assertThat(item.actions).isEmpty()
        up()
        assertNoTouch()
        // It can come back, as a drag does it.
        add(stack, 100, WIDTH)
        swipe(-150f)
        stack.settle()
        assertAtRest(stack, 2)
    }

    @Test
    fun releasedStack_isNotInflatedAgain() {
        val stack = place(shown = 1)
        down()
        move(50f)
        val before = inflations
        stack.release()
        assertThat(stack.swipe.isMoving).isFalse()
        assertThat(get(Workspace::class.java, workspace, "mStackUnderFinger")).isNull()
        page.removeView(stack)
        assertThat(inflations).isEqualTo(before)
        up()
        assertNoTouch()
    }

    @Test
    fun touchedStackThatGoesOrChanges_isForgotten() {
        val changes =
            listOf<(WidgetStackView) -> Unit>(
                { page.removeView(it) },
                { it.rebind(it.members, emptyList()) },
                { it.release() },
            )
        for (change in changes) {
            val stack = place()
            down()
            assertThat(get(Workspace::class.java, workspace, "mStackUnderFinger"))
                .isSameInstanceAs(stack)
            change(stack)
            assertThat(get(Workspace::class.java, workspace, "mStackUnderFinger")).isNull()
            // The gesture had no owner, so the page can have it.
            move(-60f)
            assertThat(stack.swipe.isMoving).isFalse()
            assertThat(pageMoves).isTrue()
            up()
            assertNoTouch()
            page.removeAllViews()
        }
        // A tap leaves nothing behind either.
        val stack = place()
        down()
        up()
        assertThat(stack.content.actions).containsExactly(ACTION_DOWN, ACTION_UP).inOrder()
        assertAtRest(stack, 0)
    }

    @Test
    fun widgetInflatedAgainDuringASwipe_isInPlaceAtOnce() {
        for (replacesNeighbour in listOf(false, true)) {
            for ((distance, end) in listOf(80f to 0, 180f to 1)) {
                val stack = place()
                down()
                move(-distance)
                val old = if (replacesNeighbour) stack.neighbour(1)!! else stack.shownHost!!
                val before = inflations
                stack.reinflate(old)
                assertThat(inflations).isEqualTo(before + 1)
                assertThat(old.parent).isNull()
                assertAtRest(stack, end)
                move(-60f)
                assertThat(pageMoves).isFalse()
                up()
                assertAtRest(stack, end)
                page.removeAllViews()
                stack.showMember(0)
            }
        }
    }

    @Test
    fun newWidth_endsOnlyTheMovementItInterrupts() {
        val stack = place()
        down()
        move(-150f)
        rest()
        up()
        stack.settleFor(50)
        fun resize(width: Int) {
            stack.layoutParams.width = width
            stack.requestLayout()
            layout()
        }
        resize(200)
        idle(0)
        assertAtRest(stack, 1)

        down(250f)
        move(-150f)
        rest()
        up()
        stack.settleFor(50)
        resize(WIDTH)
        stack.swipe.finish()
        assertThat(stack.swipe.isMoving).isFalse()
        // The end that was waiting for the new width is not for this one.
        down()
        move(50f)
        val offset = stack.shownHost!!.translationX
        idle(0)
        assertThat(stack.swipe.isMoving).isTrue()
        assertThat(stack.shownHost!!.translationX).isEqualTo(offset)
        send(ACTION_CANCEL)
        stack.settle()
        assertAtRest(stack, 2)
    }

    @Test
    fun rebindDuringTheEnd_keepsTheWidgetThatWasSwipedTo() {
        val stack = place()
        down()
        move(-150f)
        rest()
        up()
        stack.settleFor(50)
        assertThat(stack.swipe.isMoving).isTrue()
        stack.rebind(stack.members, emptyList())
        assertAtRest(stack, 1)
        stack.settle()
        assertAtRest(stack, 1)
    }

    @Test
    fun movingWidgets_canBeCaught() {
        val stack = place()
        down()
        move(-150f)
        rest()
        up()
        stack.settleFor(30)
        val offset = stack.shownHost!!.translationX
        assertThat(offset).isLessThan(-SLOP.toFloat())
        assertThat(offset).isGreaterThan(-WIDTH + SLOP.toFloat())
        down()
        stack.settle()
        assertThat(stack.shownHost!!.translationX).isEqualTo(offset)
        move(5f)
        assertThat(stack.shownHost!!.translationX).isEqualTo(offset + 5f)
        // Neither does the page take over, also not beyond the slop.
        move(60f)
        assertThat(pageMoves).isFalse()
        move(100f)
        rest()
        up()
        stack.settle()
        assertAtRest(stack, 0)
    }

    @Test
    fun caughtWidgets_settleOnceIfAnotherControllerTakesTheGesture() {
        val stack = place()
        down()
        move(-150f)
        rest()
        up()
        stack.settleFor(30)
        down()
        move(3f)
        var asked = 0
        layer.intercepts = { it.actionMasked == ACTION_MOVE && ++asked > 2 }
        move(0f, 30f)
        val settling = animatorOf(stack.swipe)!!
        assertThat(stack.swipe.isMoving).isTrue()
        assertNoTouch()
        assertThat(layer.actions).isNotEmpty()
        val seen = layer.actions.size
        move(80f, 80f)
        assertThat(layer.actions.size).isGreaterThan(seen)
        assertThat(animatorOf(stack.swipe)).isSameInstanceAs(settling)
        settling.end()
        assertAtRest(stack, 1)
        move(-80f)
        up()
        assertThat(animatorOf(stack.swipe)).isNull()
        assertAtRest(stack, 1)
    }

    @Test
    fun movingWidgets_areNotCaughtInOtherModes() {
        val stack = place()
        swipe(-150f)
        stack.settleFor(30)
        assertThat(stack.swipe.isMoving).isTrue()
        whenever(edit.isActive).thenReturn(true)
        down()
        assertAtRest(stack, 1)
        assertThat(stack.content.actions).containsExactly(ACTION_DOWN)
        move(-60f)
        assertThat(stack.swipe.isMoving).isFalse()
        assertThat(pageMoves).isTrue()
        assertThat(stack.content.actions.count { it == ACTION_CANCEL }).isEqualTo(1)
        up()
        assertAtRest(stack, 1)
    }

    private fun turn(axis: Int, value: Float) {
        val properties = arrayOf(PointerProperties().apply { id = 0 })
        val coords =
            arrayOf(
                PointerCoords().apply {
                    x = 300f
                    y = 200f
                    setAxisValue(axis, value)
                }
            )
        val event =
            MotionEvent.obtain(
                0,
                time,
                ACTION_SCROLL,
                1,
                properties,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                // A mouse event needs a cursor, which the runner has at 0, 0.
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
        page.dispatchGenericMotionEvent(event)
        event.recycle()
    }

    @Test
    fun wheel_goesThroughTheStackBeforeThePage() {
        val stack = place(2)
        turn(AXIS_HSCROLL, -1f)
        assertThat(page.wheels).isEqualTo(1)
        turn(AXIS_HSCROLL, 1f)
        assertThat(stack.swipe.isMoving).isTrue()
        // More of the same turn does not go on to the page.
        turn(AXIS_HSCROLL, 1f)
        stack.settle()
        assertAtRest(stack, 1)
        assertThat(page.wheels).isEqualTo(1)
        turn(AXIS_HSCROLL, 1f)
        assertThat(page.wheels).isEqualTo(2)
        turn(AXIS_VSCROLL, 1f)
        stack.settle()
        assertAtRest(stack, 0)
        whenever(edit.isActive).thenReturn(true)
        turn(AXIS_HSCROLL, 1f)
        assertAtRest(stack, 0)
        assertThat(page.wheels).isEqualTo(3)
        // Pages move with a finger, but not with the wheel, once most of a change is done.
        whenever(edit.isActive).thenReturn(false)
        set(Workspace::class.java, workspace, "mIsSwitchingState", true)
        set(Workspace::class.java, workspace, "mTransitionProgress", 0.9f)
        assertThat(workspace.canSwipeStacks()).isTrue()
        turn(AXIS_HSCROLL, 1f)
        assertAtRest(stack, 0)
        assertThat(page.wheels).isEqualTo(4)
        set(Workspace::class.java, workspace, "mIsSwitchingState", false)
        // From right to left, the next widget is on the other side.
        page.removeAllViews()
        set(PagedView::class.java, workspace, "mIsRtl", true)
        setLocale(Locale("ar"))
        val mirrored = place(2, row = 10)
        turn(AXIS_HSCROLL, 1f)
        assertThat(page.wheels).isEqualTo(5)
        turn(AXIS_HSCROLL, -1f)
        mirrored.settle()
        assertAtRest(mirrored, 1)
    }

    @Test
    fun wheel_waitsForTheFinger() {
        val stack = place()
        down()
        turn(AXIS_HSCROLL, 1f)
        assertThat(stack.swipe.isMoving).isFalse()
        move(-50f)
        val offset = stack.shownHost!!.translationX
        turn(AXIS_HSCROLL, 1f)
        assertThat(animatorOf(stack.swipe)).isNull()
        assertThat(stack.shownHost!!.translationX).isEqualTo(offset)
        up()
        stack.settle()
        // Also if the widget has the gesture for itself.
        down()
        move(0f, 60f)
        turn(AXIS_HSCROLL, 1f)
        assertThat(stack.swipe.isMoving).isFalse()
        assertThat(page.wheels).isEqualTo(0)
        up()
        turn(AXIS_HSCROLL, 1f)
        assertThat(stack.swipe.isMoving).isTrue()
    }

    @Test
    fun homeWithoutStacks_asksNothing() {
        page.addView(Content(), FrameLayout.LayoutParams(WIDTH, HEIGHT))
        layout()
        down(50f, 50f)
        move(-60f)
        assertThat(pageMoves).isTrue()
        verify(workspace, never()).setStackUnderFinger(any(), any(), any())
        verify(workspace, never()).canSwipeStacks()
        up()
        assertNoTouch()
    }

    @Test
    fun dots_fadeAfterTheSwipe() {
        val stack = place()
        fun alphaAfter(millis: Long): Int {
            idle(millis)
            animatorOf(dotsOf(stack)!!)!!.end()
            return dotsOf(stack)!!.alpha
        }
        val delay = ViewConfiguration.getScrollDefaultDelay().toLong()
        swipe(-150f)
        val dots = dotsOf(stack)!!
        assertThat(alphaAfter(0)).isEqualTo(255)
        stack.settle()
        assertThat(alphaAfter(delay - 20)).isEqualTo(255)
        // The next swipe keeps them.
        down()
        move(-60f)
        assertThat(alphaAfter(delay * 2)).isEqualTo(255)
        send(ACTION_CANCEL)
        stack.settle()
        assertThat(dots.isShown).isTrue()
        assertThat(alphaAfter(delay + 1)).isEqualTo(0)
        assertThat(dots.isShown).isFalse()
    }

    /** Notes what the dots draw, in pixels of the stack. */
    private class Drawing : Canvas() {
        private val matrices = ArrayDeque<Triple<Float, Float, Float>>()
        private var x = 0f
        private var y = 0f
        private var scale = 1f

        /** The background, then the dots, and the marker as the last one. */
        val shapes = mutableListOf<RectF>()

        override fun save(): Int {
            matrices.addLast(Triple(x, y, scale))
            return matrices.size
        }

        override fun restore() {
            matrices.removeLast().let { (oldX, oldY, oldScale) ->
                x = oldX
                y = oldY
                scale = oldScale
            }
        }

        override fun translate(dx: Float, dy: Float) {
            x += dx * scale
            y += dy * scale
        }

        override fun scale(sx: Float, sy: Float) {
            assertThat(sx).isEqualTo(sy)
            scale *= sx
        }

        override fun drawRoundRect(
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            rx: Float,
            ry: Float,
            paint: Paint,
        ) {
            shapes +=
                RectF(x + left * scale, y + top * scale, x + right * scale, y + bottom * scale)
        }

        override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) =
            drawRoundRect(cx - radius, cy - radius, cx + radius, cy + radius, radius, radius, paint)
    }

    private fun drawingOf(dots: WidgetStackDots) = Drawing().also { dots.draw(it) }.shapes

    /** Whether a shape with round ends is inside a rectangle with round corners. */
    private fun assertInside(clip: Rect, radius: Float, shape: RectF) {
        val end = shape.height() / 2
        val corner = minOf(radius, clip.width() / 2f, clip.height() / 2f)
        for (x in listOf(shape.left + end, shape.right - end)) {
            val y = shape.centerY()
            val dx = maxOf(clip.left + corner - x, x - clip.right + corner, 0f)
            val dy = maxOf(clip.top + corner - y, y - clip.bottom + corner, 0f)
            assertWithMessage("$shape in $clip")
                .that(kotlin.math.hypot(dx, dy) + end)
                .isAtMost(corner + 0.01f)
        }
    }

    @Test
    fun dots_areInsideAnyWidget_andLegible() {
        val view = View(context)
        view.layout(0, 0, WIDTH, HEIGHT)
        val radius = 24f
        val clips =
            listOf(
                Rect(0, 0, WIDTH, HEIGHT),
                // The smallest cell without its padding.
                Rect(0, 0, 36, 36),
                Rect(100, 20, 180, 80),
                Rect(0, 0, WIDTH, 40),
                Rect(10, 0, 46, 180),
            )
        for (from in clips) for (to in clips) for (count in 2..8) {
            val dots = WidgetStackDots(view)
            dots.show(count)
            dots.place(from, to, radius, true)
            var last = 0f
            for (step in 0..100) {
                val progress = step / 100f
                dots.moveTo(count - 2 + progress, progress)
                val shapes = drawingOf(dots)
                val background = shapes.first()
                val marker = shapes.last()
                if (step == 0) assertInside(from, radius, background)
                if (step == 100) assertInside(to, radius, background)
                assertInside(Rect(0, 0, WIDTH, HEIGHT), radius, background)
                for (shape in shapes) assertThat(RectF(background).apply { union(shape) })
                    .isEqualTo(background)
                assertThat(marker.height()).isAtLeast(0.75f * DOT - 0.01f)
                // The size stays, so nothing jumps.
                if (step > 0) assertThat(background.width()).isWithin(0.01f).of(last)
                last = background.width()
                assertThat(shapes.size - 2).isAtLeast(minOf(count, 3))
            }
        }
    }

    @Test
    fun dots_ofATinyWidget_areTwoOrNone() {
        val view = View(context)
        view.layout(0, 0, WIDTH, HEIGHT)
        for ((size, expected) in listOf(24 to 2, 12 to 0)) for (count in listOf(2, 8)) {
            val dots = WidgetStackDots(view)
            val clip = Rect(0, 0, size, size)
            dots.show(count)
            dots.place(clip, clip, 24f, true)
            dots.moveTo(0f, 0f)
            val shapes = drawingOf(dots)
            if (expected == 0) {
                assertThat(shapes).isEmpty()
            } else {
                assertThat(shapes.size - 2).isEqualTo(expected)
                assertThat(shapes.last().height()).isAtLeast(0.75f * DOT - 0.01f)
                assertInside(clip, 24f, shapes.first())
            }
        }
    }

    @Test
    fun dots_doNotGrowAfterTheSwipeFromASmallerWidget() {
        val stack = place(count = 8)
        val first = stack.shownHost!!
        first.removeAllViews()
        val background = View(context)
        background.id = android.R.id.background
        first.addView(background, FrameLayout.LayoutParams(36, 36))
        down()
        move(-60f)
        // The neighbour has its place after the first frame.
        layout()
        val moving = drawingOf(dotsOf(stack)!!)
        move(-90f)
        rest()
        up()
        stack.settle()
        val settled = drawingOf(dotsOf(stack)!!)
        layout()
        val rested = drawingOf(dotsOf(stack)!!)
        assertThat(rested).isEqualTo(settled)
        assertThat(rested.first().width()).isWithin(0.01f).of(moving.first().width())
        assertThat(rested.first().width()).isLessThan(36f)
        assertThat(dotsOf(stack)!!.isShown).isTrue()
        assertAtRest(stack, 1)
    }

    @Test
    fun changedWidgets_takeTheDotsAway() {
        val stack = place()
        swipe(-150f)
        stack.settle()
        assertThat(dotsOf(stack)!!.isShown).isTrue()
        stack.rebind(stack.members, emptyList())
        assertThat(dotsOf(stack)!!.isShown).isTrue()
        stack.rebind(stack.members.drop(1), emptyList())
        assertThat(dotsOf(stack)!!.isShown).isFalse()
        assertAtRest(stack, 0)
        // They come back with the next movement.
        swipe(-150f)
        assertThat(dotsOf(stack)!!.isShown).isTrue()
        stack.settle()
        assertAtRest(stack, 1)
    }

    @Test
    fun stackThatBecomesOneWidgetDuringASwipe_doesNotInflateItAgain() {
        for (settles in listOf(false, true)) {
            val stack = place(count = 2)
            val survivor = stack.members[1]
            down()
            move(-150f)
            if (settles) {
                rest()
                up()
                stack.settleFor(50)
            }
            assertThat(stack.swipe.isMoving).isTrue()
            val plain = stack.asPlainWidget(survivor)!!
            assertThat(stack.swipe.isMoving).isFalse()
            val before = inflations
            // The order of Workspace.replaceStack.
            page.addView(plain)
            page.removeView(stack)
            stack.release()
            assertThat(inflations).isEqualTo(before)
            if (!settles) up()
            assertNoTouch()
            page.removeAllViews()
        }
    }

    @Test
    fun dots_stayInTheClipOfASmallerWidget() {
        val stack = place()
        val next = stack.viewForId(102)!!
        next.removeAllViews()
        val background = View(context)
        background.id = android.R.id.background
        next.addView(background, FrameLayout.LayoutParams(120, 80))
        down()
        move(-60f)
        layout()
        assertInside(Rect(0, 0, WIDTH, HEIGHT), RADIUS, drawingOf(dotsOf(stack)!!).first())
        move(-90f)
        rest()
        up()
        stack.settle()
        val settled = drawingOf(dotsOf(stack)!!)
        layout()
        val outline = Outline()
        stack.outlineProvider.getOutline(stack, outline)
        val clip = Rect()
        assertThat(outline.getRect(clip)).isTrue()
        assertThat(clip.width()).isEqualTo(120)
        assertInside(clip, outline.radius, settled.first())
        assertThat(drawingOf(dotsOf(stack)!!)).isEqualTo(settled)
        assertThat(dotsOf(stack)!!.isShown).isTrue()
        assertAtRest(stack, 1)
    }

    private companion object {
        // The velocity trackers of the runner keep the samples of earlier tests, so go on from
        // them.
        var time = 0L

        const val SLOP = 8
        const val WIDTH = 300
        const val HEIGHT = 200
        const val DOT = 6
        const val RADIUS = 24f
    }
}
