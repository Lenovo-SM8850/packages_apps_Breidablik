// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.content.Context
import android.util.Log
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo

/** Row ids in reading order starting at the shown page. Never retain a view or a model row. */
internal class WidgetStackPages {
    private val orders = mutableMapOf<Int, List<Int>>()

    @Synchronized
    fun selected(rows: List<LauncherAppWidgetInfo>): Int {
        val order = orders[rows.first().id] ?: return 0
        for (id in order) {
            val index = rows.indexOfFirst { it.id == id }
            if (index >= 0) return index
        }
        return 0
    }

    @Synchronized
    fun remember(rows: List<LauncherAppWidgetInfo>, index: Int) {
        forget(rows)
        val order = List(rows.size) { rows[(index + it) % rows.size].id }
        // A surviving member may be the anchor on the next bind.
        for (id in order) orders[id] = order
    }

    @Synchronized
    fun forget(rows: List<LauncherAppWidgetInfo>) {
        for (row in rows) orders.remove(row.id)?.forEach { orders.remove(it) }
    }
}

/** One workspace item. Only its children are registered with the widget host. */
class WidgetStackView
internal constructor(
    context: Context,
    rows: List<LauncherAppWidgetInfo>,
    private val pages: WidgetStackPages,
    private val holder: LauncherWidgetHolder,
    private val inflate: (LauncherAppWidgetInfo, LauncherAppWidgetInfo) -> LauncherAppWidgetHostView,
) : LauncherAppWidgetHostView(context) {
    var members = rows
        private set

    var shownIndex = pages.selected(rows)
        private set

    private var bound = false
    private val anchor
        get() = members.first()

    private val shown
        get() = members[shownIndex]

    // The frame needs constraints even for a pending page. It must never configure a child
    // using the anchor tag, or register a second auto-advance for the shown provider.
    private val frameInfo =
        object : LauncherAppWidgetProviderInfo() {
            init {
                autoAdvanceViewId = NO_ID
            }
        }

    init {
        tag = anchor
        showMember(shownIndex)
    }

    override fun getAppWidgetInfo(): LauncherAppWidgetProviderInfo {
        frameInfo.provider = anchor.providerName
        frameInfo.minSpanX = anchor.spanX
        frameInfo.maxSpanX = anchor.spanX
        frameInfo.minSpanY = anchor.spanY
        frameInfo.maxSpanY = anchor.spanY
        return frameInfo
    }

    override fun setUpdatesDeferred(isDeferred: Boolean) {
        childFor(shown)?.setUpdatesDeferred(isDeferred)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bind()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // Drag may temporarily reparent the entire stack. Keep the children for reattachment.
        bound = false
        for (i in 0 until childCount) holder.dropView(getChildAt(i) as LauncherAppWidgetHostView)
    }

    fun memberForId(id: Int) = members.firstOrNull { it.appWidgetId == id }

    fun viewForId(id: Int) = memberForId(id)?.let { obtain(it) }

    private fun childFor(row: LauncherAppWidgetInfo) =
        (0 until childCount)
            .firstOrNull { getChildAt(it).tag === row }
            ?.let { getChildAt(it) as LauncherAppWidgetHostView }

    private fun addHost(host: LauncherAppWidgetHostView, row: LauncherAppWidgetInfo) {
        host.tag = row
        host.isFocusable = false
        host.onFocusChangeListener = null
        host.accessibilityDelegate = null
        host.customActionsListener = null
        host.visibility = if (row === shown) VISIBLE else GONE
        addView(host, MATCH_PARENT, MATCH_PARENT)
    }

    private fun drop(host: LauncherAppWidgetHostView) {
        removeView(host)
        holder.dropView(host)
    }

    fun release() {
        bound = false
        for (i in childCount - 1 downTo 0) drop(getChildAt(i) as LauncherAppWidgetHostView)
    }

    private fun obtain(row: LauncherAppWidgetInfo): LauncherAppWidgetHostView {
        childFor(row)?.let {
            return it
        }
        if (childCount == 3) {
            val victim =
                (0 until childCount)
                    .map { getChildAt(it) as LauncherAppWidgetHostView }
                    .filter { it.tag !== shown }
                    .maxBy { kotlin.math.abs(members.indexOf(it.tag) - shownIndex) }
            drop(victim)
        }
        val host =
            withPendingFallback(row) {
                val child = inflate(row, anchor)
                if (bound) holder.attachStackChild(child) else child
            }
        addHost(host, row)
        return host
    }

    // The provider can disappear between the model check and attaching to AppWidgetHost.
    private inline fun withPendingFallback(
        row: LauncherAppWidgetInfo,
        create: () -> LauncherAppWidgetHostView,
    ): LauncherAppWidgetHostView =
        try {
            create()
        } catch (e: RuntimeException) {
            Log.w("WidgetStackView", "Unable to bind widget " + row.appWidgetId, e)
            val pending = PendingAppWidgetHostView(context, holder, row, null)
            pending.tag = row
            if (bound) holder.attachStackChild(pending) else pending
        }

    /** Complete a background inflation on the UI thread, including deferred host replacement. */
    fun bind() {
        if (bound) return
        bound = true
        for (i in childCount - 1 downTo 0) {
            val host = getChildAt(i) as LauncherAppWidgetHostView
            val row = host.tag as LauncherAppWidgetInfo
            val attached = withPendingFallback(row) { holder.attachStackChild(host) }
            if (attached !== host) {
                removeView(host)
                addHost(attached, row)
            }
        }
        showMember(pages.selected(members))
    }

    fun showMember(index: Int) {
        require(index in members.indices)
        shownIndex = index
        val host = obtain(shown)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.visibility = if (child === host) VISIBLE else GONE
        }
        contentDescription = shown.contentDescription
        if (bound) pages.remember(members, index)
    }

    fun reinflate(host: LauncherAppWidgetHostView) {
        val row = host.tag as LauncherAppWidgetInfo
        if (childFor(row) !== host) return
        drop(host)
        obtain(row)
    }

    internal fun rebind(rows: List<LauncherAppWidgetInfo>, changed: Collection<ItemInfo>) {
        val index = pages.selected(rows)
        for (i in childCount - 1 downTo 0) {
            val host = getChildAt(i) as LauncherAppWidgetHostView
            val row = host.tag as LauncherAppWidgetInfo
            if (rows.none { it === row }) {
                drop(host)
            } else if (changed.any { it.id == row.id }) {
                if (
                    host is PendingAppWidgetHostView &&
                        !host.isDeferredWidget &&
                        host.isAttachedToWindow &&
                        (!host.isReinflateIfNeeded || host.appWidgetInfo == null)
                ) {
                    host.applyState()
                    host.postProviderAvailabilityCheck()
                } else drop(host)
            }
        }
        members = rows
        tag = anchor
        id = anchor.viewId
        showMember(index)
    }
}
