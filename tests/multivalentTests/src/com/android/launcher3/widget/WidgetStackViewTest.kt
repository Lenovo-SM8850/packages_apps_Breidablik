// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.drawable.GradientDrawable
import android.os.Parcel
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherApplication
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.ModelCallbacks
import com.android.launcher3.R
import com.android.launcher3.WidgetResizeTarget
import com.android.launcher3.Workspace
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceData
import com.android.launcher3.util.ItemInflater
import com.android.launcher3.util.LauncherBindableItemsContainer.ItemOperator
import com.android.launcher3.util.PendingRequestArgs
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.util.WidgetSizeHandler
import com.android.launcher3.widget.util.WidgetSizeHandler.Companion.updateSizeRanges
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*

open class WidgetStackHosts {
    protected val originalState = LauncherAppState.INSTANCE
    internal val pages = WidgetStackPages()
    protected val app = InstrumentationRegistry.getInstrumentation().targetContext
    protected val sizes = mock<WidgetSizeHandler>()
    protected val prefs = mock<LauncherPrefs>()
    private val component =
        mock<LauncherAppComponent>().also {
            whenever(it.widgetSizeHandler).thenReturn(sizes)
            whenever(it.launcherPrefs).thenReturn(prefs)
        }
    private val application =
        mock<LauncherApplication>().also { whenever(it.appComponent).thenReturn(component) }
    protected val context: ContextWrapper =
        object :
            ContextWrapper(app),
            ActivityContext by mock(defaultAnswer = org.mockito.Mockito.RETURNS_DEEP_STUBS) {
            override fun getApplicationContext(): Context = application

            override fun closeOnDestroy(closeable: SafeCloseable) {}

            // The standalone runner has framework resources only.
            private val res =
                object :
                    Resources(
                        app.assets,
                        app.resources.displayMetrics,
                        app.resources.configuration,
                    ) {
                    override fun getDrawable(id: Int, theme: Theme?) = GradientDrawable()

                    override fun getDimensionPixelSize(id: Int) =
                        when {
                            id ushr 24 == 1 -> super.getDimensionPixelSize(id)
                            id == R.dimen.page_indicator_dot_size -> 6
                            id == R.dimen.page_indicator_gap_width -> 4
                            else -> 0
                        }

                    override fun getText(id: Int): CharSequence =
                        when (id) {
                            R.string.widget_stack_description ->
                                "%1\$s, widget stack, %2\$d of %3\$d"
                            R.string.widget_stack_position -> "Widget stack, %1\$d of %2\$d"
                            else -> super.getText(id)
                        }
                }

            override fun getResources(): Resources = res
        }
    internal val platform = mock<LauncherAppWidgetHost>()
    protected var inflations = 0
    protected val provider =
        object : LauncherAppWidgetProviderInfo() {
            init {
                provider = ComponentName("test", "Widget")
            }
        }
    protected val holder =
        object : LauncherWidgetHolder(context, platform) {
            override fun createViewInternal(
                widgetId: Int,
                info: LauncherAppWidgetProviderInfo,
            ): LauncherAppWidgetHostView {
                inflations++
                return object : LauncherAppWidgetHostView(context) {
                    override fun getAppWidgetId() = widgetId

                    override fun getAppWidgetInfo() = info
                }
            }

            override fun recycleExistingView(view: LauncherAppWidgetHostView) = view
        }

    @After
    fun tearDown() {
        LauncherAppState.INSTANCE = originalState
        holder.destroy()
    }

    /** Opens a window with [view]. */
    protected fun show(view: ViewGroup) {
        val windows = app.getSystemService(WindowManager::class.java)
        windows.addView(
            view,
            WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY),
        )
        // The first frame attaches it, but frames do not come in every runner.
        view.parent.javaClass
            .getDeclaredMethod("doTraversal", Long::class.javaPrimitiveType!!)
            .run {
                isAccessible = true
                invoke(view.parent, System.nanoTime())
            }
        setWindow(view, "mWindowVisibility", View.VISIBLE)
    }

    /** Sets what the window of [view] knows about itself. */
    protected fun setWindow(view: View, name: String, value: Any) {
        val window =
            View::class.java.getDeclaredField("mAttachInfo").run {
                isAccessible = true
                get(view)!!
            }
        window.javaClass.getDeclaredField(name).run {
            isAccessible = true
            set(window, value)
        }
    }

    protected fun rows(count: Int) =
        (1..count).map { row ->
            LauncherAppWidgetInfo(100 + row, provider.provider).apply {
                id = row
                container = if (row == 1) CONTAINER_DESKTOP else 1
                spanX = if (row == 1) 3 else 1
                spanY = 2
            }
        }

    protected fun stack(rows: List<LauncherAppWidgetInfo>) =
        WidgetStackView(context, rows, pages, holder) { row, _, _ ->
                holder.createView(row.appWidgetId, provider) as LauncherAppWidgetHostView
            }
            .apply { bind() }
}

@RunWith(AndroidJUnit4::class)
class WidgetStackViewTest : WidgetStackHosts() {
    @Test
    fun twoPages_onlyShownInflated_andChildHasNoWorkspaceActions() {
        val rows = rows(2)
        val stack = stack(rows)
        assertThat(stack.tag).isSameInstanceAs(rows.first())
        assertThat(stack.childCount).isEqualTo(1)
        assertThat(inflations).isEqualTo(1)
        stack.showMember(1)
        val host = stack.viewForId(102)!!
        assertThat(host.tag).isSameInstanceAs(rows.last())
        assertThat(host.accessibilityDelegate).isNull()
        assertThat(host.customActionsListener).isNull()
        assertThat(host.isLongClickable).isFalse()
        assertThat(stack.viewForId(101)!!.visibility).isEqualTo(View.GONE)
        assertThat(stack.tag).isSameInstanceAs(rows.first())
        assertThat(stack.appWidgetInfo.minSpanX).isEqualTo(3)
    }

    @Test
    fun containerOwnsTransformAndUsesOnlyShownBackground() {
        val rows = rows(2)
        val stack = stack(rows)
        stack.showMember(1)
        val hosts = rows.map { stack.viewForId(it.appWidgetId)!! }
        val backgrounds =
            hosts.map { host ->
                View(context).apply {
                    id = android.R.id.background
                    host.addView(this)
                }
            }
        assertThat(RoundedCornerEnforcement.findBackground(stack)).isSameInstanceAs(backgrounds[1])
        stack.showMember(0)
        assertThat(RoundedCornerEnforcement.findBackground(stack)).isSameInstanceAs(backgrounds[0])
        whenever(prefs.get(LauncherPrefs.WORKSPACE_FREE_MODE)).thenReturn(true)
        rows.first().freeRotation = 30f
        stack.layout(0, 0, 240, 180)
        stack.scaleToFit = 0.75f
        WorkspaceFreeMode.applyWidgetRotation(stack)
        assertThat(stack.rotation).isEqualTo(30f)
        assertThat(stack.scaleX).isEqualTo(0.75f)
        for (host in hosts) {
            assertThat(host.rotation).isEqualTo(0f)
            assertThat(host.scaleX).isEqualTo(1f)
        }
    }

    @Test
    fun moveAndResizeKeepHostsAndNotifyEachBoundChild() {
        val rows = rows(5)
        val stack = stack(rows)
        stack.showMember(1)
        stack.showMember(2)
        val first = stack.viewForId(101)
        val shown = stack.shownHost
        stack.rebind(rows, listOf(rows.first()))
        assertThat(stack.viewForId(101)).isSameInstanceAs(first)
        rows.first().screenId += 2
        stack.rebind(rows, listOf(rows.first()))
        stack.rebind(rows, listOf(rows.first()))
        rows.first().spanX++
        stack.rebind(rows, listOf(rows.first()))
        stack.updateSizeRanges(4, 2)
        for (id in 101..103) verify(sizes).updateSizeRangesAsync(eq(id), eq(4), eq(2), any())
        assertThat(stack.shownHost).isSameInstanceAs(shown)
        assertThat(stack.viewForId(101)).isSameInstanceAs(first)
        assertThat(inflations).isEqualTo(3)
    }

    @Test
    fun scrollabilityFollowsShownHostImmediatelyAndAfterLayout() {
        val group = rows(3)
        val stack = stack(group)
        val list = android.widget.ListView(context)
        stack.shownHost!!.addView(list)
        val dragLayer = (context as ActivityContext).dragLayer
        stack.layout(0, 0, 400, 400)
        stack.beforeDragStart()
        verify(dragLayer).requestDisallowInterceptTouchEvent(false)
        stack.showMember(1)
        stack.beforeDragStart()
        stack.layout(0, 0, 401, 400)
        stack.beforeDragStart()
        verify(dragLayer, times(1)).requestDisallowInterceptTouchEvent(false)
        stack.showMember(0)
        stack.beforeDragStart()
        verify(dragLayer, times(2)).requestDisallowInterceptTouchEvent(false)
        stack.hidden = group.first()
        stack.rebind(group, emptyList())
        stack.beforeDragStart()
        verify(dragLayer, times(2)).requestDisallowInterceptTouchEvent(false)
        assertThat(stack.shownHost?.tag).isSameInstanceAs(group[1])
    }

    @Test
    fun framePreviewsAndFailedWritesNeverSendSizes() {
        val rows = rows(2)
        val stack = stack(rows)
        stack.showMember(1)
        provider.resizeMode = android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH
        provider.minSpanX = 1
        provider.minSpanY = 1
        provider.maxSpanX = 5
        provider.maxSpanY = 5
        val limits = stack.sizeLimits()
        val frame = WidgetResizeTarget(stack, limits, mock()) {}
        frame.onResizeApplied(2, 2, false)
        frame.onResizeApplied(4, 2, false)
        frame.onResizeApplied(4, 2, true)
        verifyNoInteractions(sizes)
        val session = WidgetStackResize(stack, "home.db", limits)
        val writer = mock<IModelWriter>()
        val callback = argumentCaptor<(Boolean, Unit?) -> Unit>()
        session.commit(writer, Cells(1, 1, 2, 4, 2), emptyMap())
        assertThat(session.changes(4, 2)).isFalse()
        verify(writer).scheduleTransaction(callback.capture(), any())
        callback.firstValue(false, null)
        verifyNoInteractions(sizes)
        val successful = WidgetStackResize(stack, "home.db", limits)
        successful.commit(writer, Cells(1, 1, 2, 4, 2), emptyMap())
        verify(writer, times(2)).scheduleTransaction(callback.capture(), any())
        callback.lastValue(true, Unit)
        for (id in 101..102) verify(sizes).updateSizeRangesAsync(eq(id), eq(4), eq(2), any())
    }

    @Test
    fun fivePages_lookupAndDropOnlyTheOldBinding() {
        val stack = stack(rows(5))
        val workspace = mock<Workspace<*>>()
        whenever(workspace.mapOverItems(any())).thenAnswer {
            stack.takeIf { _ ->
                it.getArgument<ItemOperator>(0).evaluate(stack.tag as ItemInfo, stack)
            }
        }
        doCallRealMethod().whenever(workspace).getWidgetForAppWidgetId(any())
        assertThat(workspace.getWidgetForAppWidgetId(105)!!.tag)
            .isSameInstanceAs(stack.members.last())
        assertThat(workspace.getWidgetForAppWidgetId(999)).isNull()
        assertThat(stack.shownIndex).isEqualTo(0)
        for (index in 1..4) {
            stack.showMember(index)
            assertThat(stack.childCount).isAtMost(3)
            assertThat(holder.views.size()).isEqualTo(stack.childCount)
            assertThat(holder.views[101 + index]).isSameInstanceAs(stack.viewForId(101 + index))
        }
        assertThat(holder.views[101]).isNull()
        verify(platform).removeListener(101)
        val newer = stack(rows(5))
        stack.release()
        assertThat(holder.views[105]).isSameInstanceAs(newer.viewForId(105))
        newer.release()
        assertThat(holder.views.size()).isEqualTo(0)
        verify(platform, never()).deleteAppWidgetId(any())
    }

    @Test
    fun reorderRecreateRemoveAndPromote_followRowThenNextSurvivor() {
        val rows = rows(5)
        val first = stack(rows)
        first.showMember(2)
        first.release()
        val rebound = stack(rows(5))
        assertThat(rebound.shownIndex).isEqualTo(2)
        assertThat(rebound.childCount).isEqualTo(1)
        val reordered = listOf(rows[0], rows[2], rows[4], rows[1], rows[3])
        rebound.rebind(reordered, emptyList())
        assertThat(rebound.shownIndex).isEqualTo(1)
        rebound.rebind(reordered - rows[2], emptyList())
        assertThat(rebound.members[rebound.shownIndex].appWidgetId).isEqualTo(105)
        rows[1].container = CONTAINER_DESKTOP
        rebound.rebind(listOf(rows[1], rows[3], rows[4]), emptyList())
        assertThat(rebound.tag).isSameInstanceAs(rows[1])
        assertThat(rebound.shownIndex).isEqualTo(2)
        assertThat(rebound.viewForId(101)).isNull()
    }

    @Test
    fun pendingMember_reinflatesInsideStack() {
        val state = mock<LauncherAppState>()
        LauncherAppState.INSTANCE = mock()
        whenever(LauncherAppState.INSTANCE[any()]).thenReturn(state)
        var pending = true
        val stack =
            WidgetStackView(context, rows(2), pages, holder) { row, _, _ ->
                if (pending && row.id == 2)
                    PendingAppWidgetHostView(context, holder, row.appWidgetId, provider)
                else holder.createView(row.appWidgetId, provider) as LauncherAppWidgetHostView
            }
        stack.bind()
        stack.showMember(1)
        provider.resizeMode = android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH
        provider.minSpanX = 1
        provider.minSpanY = 1
        provider.maxSpanX = 5
        provider.maxSpanY = 5
        assertThat(stack.sizeLimits().resizeMode).isEqualTo(0)
        val old = stack.viewForId(102)!!
        assertThat(old).isInstanceOf(PendingAppWidgetHostView::class.java)
        pending = false
        stack.reinflate(old)
        assertThat(stack.sizeLimits().resizeMode).isEqualTo(provider.resizeMode)
        assertThat(stack.viewForId(102)).isNotSameInstanceAs(old)
        assertThat(stack.viewForId(102)!!.parent).isSameInstanceAs(stack)
        assertThat(stack.shownIndex).isEqualTo(1)
        assertThat(holder.views[102]).isSameInstanceAs(stack.viewForId(102))
    }

    @Test
    fun pendingRequest_afterRecreation_checksStoreRowIdAndProvider() {
        val member = rows(2).last()
        val request = PendingRequestArgs.forWidgetInfo(member.appWidgetId, null, member)
        request.rememberStack("home", member)
        val parcel = Parcel.obtain()
        try {
            request.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val restored = PendingRequestArgs.CREATOR.createFromParcel(parcel)
            member.container = CONTAINER_DESKTOP
            assertThat(restored.matchesStackMember("home", member)).isTrue()
            assertThat(restored.matchesStackMember("other", member)).isFalse()
            member.providerName = ComponentName("other", "Widget")
            assertThat(restored.matchesStackMember("home", member)).isFalse()
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun incrementalAddAndRemove_rebindOnlyAffectedStack() {
        val launcher = mock<Launcher>()
        val model = mock<LauncherModel>()
        val workspace = mock<Workspace<*>>()
        whenever(launcher.model).thenReturn(model)
        whenever(launcher.workspace).thenReturn(workspace)
        val rows = rows(3)
        val stack = stack(rows.take(2))
        stack.showMember(1)
        whenever(workspace.mapOverItems(any())).thenAnswer {
            it.getArgument<ItemOperator>(0).evaluate(stack.tag as ItemInfo, stack)
            null
        }
        val callbacks = ModelCallbacks(launcher).apply { hasBoundStacks = true }
        whenever(model.stackRows(1)).thenReturn(rows)
        callbacks.refreshWidgetStacks(listOf(rows.last()))
        assertThat(stack.members).hasSize(3)
        assertThat(stack.shownIndex).isEqualTo(1)
        assertThat(inflations).isEqualTo(2)
        whenever(model.stackRows(1)).thenReturn(rows - rows[1])
        callbacks.refreshWidgetStacks(emptyList()) { it === rows[1] }
        assertThat(stack.members[stack.shownIndex]).isSameInstanceAs(rows.last())
        assertThat(holder.views[102]).isNull()
        assertThat(inflations).isEqualTo(3)
    }

    @Test
    fun sameRows_plainHomeAndBothStackBindingPaths() {
        val launcher =
            mock<Launcher>(
                defaultAnswer =
                    org.mockito.stubbing.Answer { call ->
                        if (call.method.declaringClass == android.content.Context::class.java)
                            call.method.invoke(context, *call.arguments)
                        else org.mockito.Mockito.RETURNS_DEFAULTS.answer(call)
                    }
            )
        whenever(launcher.resources).thenReturn(context.resources)
        whenever(launcher.mainLooper).thenReturn(context.mainLooper)
        whenever(launcher.theme).thenReturn(context.theme)
        whenever(launcher.applicationInfo).thenReturn(context.applicationInfo)
        whenever(launcher.packageName).thenReturn(context.packageName)
        whenever(launcher.applicationContext).thenReturn(app)
        whenever(launcher.getSystemService(android.content.Context.LAYOUT_INFLATER_SERVICE))
            .thenReturn(android.view.LayoutInflater.from(context))
        val writer = mock<IModelWriter>()
        val model = mock<LauncherModel>()
        val state = mock<LauncherAppState>()
        LauncherAppState.INSTANCE = mock()
        whenever(LauncherAppState.INSTANCE[launcher]).thenReturn(state)
        whenever(launcher.modelWriter).thenReturn(writer)
        whenever(launcher.model).thenReturn(model)
        val inflater = ItemInflater(launcher, holder, mock(), mock(), mock())
        val widgets = mock<WidgetInflater>()
        whenever(widgets.inflateAppWidget(any()))
            .thenReturn(
                WidgetInflater.InflationResult(WidgetInflater.TYPE_REAL, widgetInfo = provider)
            )
        ItemInflater::class.java.getDeclaredField("widgetInflater").apply {
            isAccessible = true
            set(inflater, widgets)
        }
        val plain = rows(5).onEach { it.container = CONTAINER_DESKTOP }
        val data = WorkspaceData.MutableWorkspaceData()
        data.replaceDataMap(SparseArray<ItemInfo>().apply { plain.forEach { put(it.id, it) } })
        for (row in plain) {
            val host = inflater.inflateItem(row, workspace = data)
            assertThat(host).isSameInstanceAs(holder.views[row.appWidgetId])
            assertThat(host).isNotInstanceOf(WidgetStackView::class.java)
        }
        assertThat(inflations).isEqualTo(5)
        verifyNoInteractions(model)

        holder.clearViews()
        inflations = 0
        val grouped = rows(5)
        val anchor = grouped.first()
        data.replaceDataMap(SparseArray<ItemInfo>().apply { grouped.forEach { put(it.id, it) } })
        whenever(model.widgetStackPages).thenReturn(pages)
        whenever(widgets.inflateAppWidget(any(), eq(anchor)))
            .thenReturn(
                WidgetInflater.InflationResult(WidgetInflater.TYPE_REAL, widgetInfo = provider)
            )
        val full = inflater.inflateItem(anchor, workspace = data.copy()) as WidgetStackView
        full.bind()
        assertThat(inflations).isEqualTo(1)
        anchor.spanX = 4
        full.showMember(3)
        verify(sizes).updateSizeRangesAsync(eq(104), eq(4), eq(2), any())
        full.release()
        whenever(model.hasWidgetStacks).thenReturn(true)
        whenever(model.isWidgetStackAnchor(anchor)).thenReturn(true)
        whenever(model.stackRows(anchor.id)).thenReturn(grouped)
        val incremental = inflater.inflateItem(anchor) as WidgetStackView
        incremental.bind()
        assertThat(incremental.childCount).isEqualTo(1)
        assertThat(incremental.shownIndex).isEqualTo(3)
        assertThat(inflater.inflateItem(grouped.last())).isNull()
        assertThat(inflations).isEqualTo(3)
        verify(widgets, times(2)).inflateAppWidget(grouped[3], anchor)

        val workspace = mock<Workspace<*>>()
        whenever(launcher.workspace).thenReturn(workspace)
        whenever(model.stackRows(anchor.id)).thenReturn(listOf(anchor))
        whenever(widgets.inflateAppWidget(anchor, anchor))
            .thenReturn(WidgetInflater.InflationResult(WidgetInflater.TYPE_DELETE, "missing"))
        ModelCallbacks(launcher).refreshStack(incremental, emptyList(), true)
        verify(writer).deleteItemFromDatabase(anchor, "missing")
        verify(workspace).removeWorkspaceItem(incremental)
        verifyNoMoreInteractions(workspace)

        incremental.hidden = anchor
        val survivor = grouped[1]
        whenever(model.stackRows(anchor.id)).thenReturn(listOf(anchor, survivor))
        whenever(widgets.inflateAppWidget(survivor, anchor))
            .thenReturn(WidgetInflater.InflationResult(WidgetInflater.TYPE_DELETE, "retired"))
        ModelCallbacks(launcher).refreshStack(incremental, emptyList(), true)
        verify(writer).deleteItemFromDatabase(survivor, "retired")
        verify(workspace, times(2)).removeWorkspaceItem(incremental)
        verifyNoMoreInteractions(workspace)
    }
}
