// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.os.Looper
import android.view.View
import android.view.ViewParent
import android.view.ViewRootImpl
import android.view.animation.AlphaAnimation
import android.widget.Advanceable
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherState
import com.android.launcher3.Workspace
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.IntSet
import com.android.launcher3.views.ActivityContext
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

@RunWith(AndroidJUnit4::class)
class WidgetStackVisibilityTest : WidgetStackHosts() {
    private val workspace = mock<Workspace<*>>()
    private val states = mock<StateManager<LauncherState, Launcher>>()
    private val activity = mock<ActivityContext>()
    private val root = FrameLayout(context)
    private val visible = mutableSetOf<Int>()
    private val advanced = mutableListOf<Int>()
    private lateinit var tracker: WidgetVisibilityTracker

    private inner class Host(private val widgetId: Int) :
        LauncherAppWidgetHostView(this@WidgetStackVisibilityTest.context) {
        override fun getAppWidgetId() = widgetId

        override fun getAppWidgetInfo() = provider

        override fun startVisibilityTracking() {
            visible.add(widgetId)
        }

        override fun stopVisibilityTracking() {
            visible.remove(widgetId)
        }

        fun addTarget() {
            addView(
                object : View(context), Advanceable {
                    init {
                        id = provider.autoAdvanceViewId
                    }

                    override fun advance() {
                        advanced.add(widgetId)
                    }

                    override fun fyiWillBeAdvancedByHostKThx() {}
                }
            )
        }
    }

    @Before
    fun setup() {
        // Supply a real window handler without relying on the runner's display vsync.
        val display = app.getSystemService(DisplayManager::class.java)!!.getDisplay(0)
        val window = ViewRootImpl(app, display)
        val info = ReflectionHelpers.getField<Any>(window, "mAttachInfo")
        ReflectionHelpers.setField(info, "mRootView", root)
        ReflectionHelpers.setField(root, "mAttachInfo", info)
        ReflectionHelpers.setField(root, "mParent", mock<ViewParent>())
        whenever(states.currentStableState).thenReturn(LauncherState.NORMAL)
        whenever(workspace.visiblePageIndices).thenReturn(IntSet.wrap(0, 1))
        whenever(workspace.getPageIndexForModelScreenId(any())).thenAnswer {
            if (it.getArgument<Int>(0) == 20) 1 else 2
        }
        tracker = WidgetVisibilityTracker(activity, holder, workspace, states)
        assertThat(root.isAttachedToWindow).isTrue()
        assertThat(root.windowVisibility).isEqualTo(View.VISIBLE)
    }

    @After
    fun close() {
        root.removeAllViews()
        if (::tracker.isInitialized) tracker.destroy()
    }

    private fun attach(rows: List<LauncherAppWidgetInfo>): WidgetStackView {
        rows.first().screenId = 20
        return WidgetStackView(context, rows, pages, holder) { row, _, _ ->
                inflations++
                Host(row.appWidgetId).apply { if (provider.autoAdvanceViewId == 42) addTarget() }
            }
            .also {
                it.bind()
                root.addView(it, 240, 180)
                assertThat(it.isAttachedToWindow).isTrue()
            }
    }

    private fun draw(stack: WidgetStackView) {
        stack.measure(
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY),
        )
        stack.layout(0, 0, 240, 180)
        stack.draw(Canvas())
    }

    @Test
    fun anchorPageControlsTrackingAcrossSwipeRebindPromotionAndTwoPanels() {
        val rows = rows(4)
        val stack = attach(rows)
        val second = stack.neighbour(1)!!
        second.visibility = View.VISIBLE
        tracker.onPageSwitch()
        assertThat(visible).containsExactly(101)
        stack.showMember(1)
        assertThat(visible).containsExactly(102)
        stack.rebind(rows, listOf(rows[1]))
        assertThat(stack.shownHost).isSameInstanceAs(second)
        assertThat(visible).containsExactly(102)
        rows[1].stackProviderVersion++
        stack.rebind(rows, listOf(rows[1]))
        assertThat(stack.shownHost).isNotSameInstanceAs(second)
        assertThat(visible).containsExactly(102)
        rows[2].screenId = 20
        rows[2].container = CONTAINER_DESKTOP
        stack.rebind(listOf(rows[2], rows[1], rows[3]), emptyList())
        assertThat(stack.shownIndex).isEqualTo(1)
        assertThat(visible).containsExactly(102)
        whenever(workspace.visiblePageIndices).thenReturn(IntSet.wrap(2, 3))
        tracker.onPageSwitch()
        assertThat(visible).isEmpty()
        rows[2].screenId = 99
        stack.rebind(stack.members, listOf(rows[2]))
        assertThat(visible).containsExactly(102)
        root.removeView(stack)
        assertThat(visible).isEmpty()
    }

    @Test
    fun onlySettledMemberAdvancesAndOnlyOnShownPage() {
        provider.autoAdvanceViewId = 42
        val stack = attach(rows(2))
        stack.neighbour(1)!!.visibility = View.VISIBLE
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofSeconds(20))
        assertThat(advanced).containsExactly(101)
        advanced.clear()
        stack.showMember(1)
        main.idleFor(Duration.ofSeconds(20))
        assertThat(advanced).containsExactly(102)
        advanced.clear()
        whenever(workspace.visiblePageIndices).thenReturn(IntSet.wrap(2))
        tracker.onPageSwitch()
        main.idleFor(Duration.ofSeconds(20))
        assertThat(advanced).isEmpty()
    }

    @Test
    fun onePerIdleAfterDrawEvictsFarHostsAndTrimCancelsWork() {
        val stack = attach(rows(5))
        assertThat(stack.neighbour(-1)).isNull()
        stack.showMember(2)
        tracker.queueIdle()
        assertThat(stack.childCount).isEqualTo(1)
        draw(stack)
        verify(workspace).postOnAnimation(tracker)
        tracker.queueIdle()
        assertThat(stack.childCount).isEqualTo(2)
        val next = stack.neighbour(1)
        assertThat(next).isSameInstanceAs(holder.views[104])
        tracker.queueIdle()
        assertThat(stack.childCount).isEqualTo(3)
        assertThat(holder.views[102]).isNotNull()
        assertThat(inflations).isEqualTo(4)
        stack.showMember(3)
        assertThat(holder.views[102]).isNull()
        assertThat(stack.shownHost).isSameInstanceAs(next)
        draw(stack)
        tracker.queueIdle()
        assertThat(stack.childCount).isEqualTo(3)
        stack.showMember(4)
        assertThat(stack.neighbour(1)).isNull()
        stack.showMember(3)
        draw(stack)
        tracker.trimStacks()
        draw(stack)
        tracker.queueIdle()
        assertThat(holder.views.size()).isEqualTo(1)
        assertThat(stack.shownHost).isSameInstanceAs(next)
        verify(platform, never()).deleteAppWidgetId(any())
    }

    @Test
    fun dragScrollStateAndDetachBlockQueuedWork() {
        val drag = mock<DragController>()
        whenever(activity.dragController).thenReturn(drag)
        val stack = attach(rows(4))
        draw(stack)
        whenever(drag.isDragging).thenReturn(true)
        tracker.queueIdle()
        whenever(drag.isDragging).thenReturn(false)
        tracker.onPageSwitch()
        whenever(workspace.isPageInTransition).thenReturn(true)
        tracker.queueIdle()
        whenever(workspace.isPageInTransition).thenReturn(false)
        tracker.onPageSwitch()
        whenever(states.isInTransition).thenReturn(true)
        tracker.queueIdle()
        assertThat(inflations).isEqualTo(1)
        whenever(states.isInTransition).thenReturn(false)
        tracker.onStateTransitionComplete(LauncherState.NORMAL)
        root.removeView(stack)
        tracker.queueIdle()
        verify(workspace).removeCallbacks(tracker)
        assertThat(inflations).isEqualTo(1)
        assertThat(holder.views.size()).isEqualTo(0)
    }

    @Test
    fun hiddenUpdateChangesTextWithoutRequestingPageLayoutOrKeepingAnimation() {
        val stack = attach(rows(2))
        val hidden = stack.neighbour(1)!!
        hidden.setExecutor(null)
        fun update(value: String) {
            hidden.updateAppWidget(
                RemoteViews("android", android.R.layout.simple_list_item_1).apply {
                    setTextViewText(android.R.id.text1, value)
                }
            )
        }
        update("first")
        draw(stack)
        // The framework can replace the content on update, even for the same layout.
        fun text() = hidden.findViewById<TextView>(android.R.id.text1)!!.text.toString()
        assertThat(text()).isEqualTo("first")
        hidden.startAnimation(AlphaAnimation(0f, 1f))
        update("second")
        assertThat(text()).isEqualTo("second")
        assertThat(hidden.animation).isNull()
        assertThat(stack.isLayoutRequested).isFalse()
        stack.showMember(1)
        assertThat(stack.shownHost).isSameInstanceAs(hidden)
        assertThat(stack.isLayoutRequested).isTrue()
    }

    @Test
    fun retainedListKeepsItsPosition() {
        val stack = attach(rows(3))
        val list = ListView(context, null, 0)
        list.adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, (0..50).toList())
        stack.shownHost!!.addView(list)
        draw(stack)
        list.setSelectionFromTop(14, -5)
        draw(stack)
        assertThat(list.firstVisiblePosition).isEqualTo(14)
        val top = list.getChildAt(0).top
        stack.showMember(1)
        draw(stack)
        stack.showMember(0)
        draw(stack)
        assertThat(list.firstVisiblePosition).isEqualTo(14)
        assertThat(list.getChildAt(0).top).isEqualTo(top)
    }

    @Test
    fun promotionToPlainReplacesTimerAndKeepsTheSurvivorVisible() {
        provider.autoAdvanceViewId = 42
        val rows = rows(2)
        val stack = attach(rows)
        stack.showMember(1)
        rows[1].screenId = 20
        rows[1].container = CONTAINER_DESKTOP
        val plain = stack.asPlainWidget(rows[1])
        root.addView(plain)
        root.removeView(stack)
        stack.release()
        assertThat(visible).containsExactly(102)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        assertThat(advanced).containsExactly(102)
    }

    @Test
    fun plainHostUsesOwnPageAndKeepsExistingAutoAdvancePolicy() {
        provider.autoAdvanceViewId = 42
        val row = rows(1).single()
        val plain =
            Host(row.appWidgetId).apply {
                tag = row
                addTarget()
            }
        holder.attachViewToHostAndGetAttachedView(plain)
        root.addView(plain)
        tracker.onWidgetAdded()
        assertThat(visible).isEmpty()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        assertThat(advanced).containsExactly(101)
        row.screenId = 20
        tracker.onPageSwitch()
        assertThat(visible).containsExactly(101)
        verify(workspace, never()).postOnAnimation(any())
    }
}
