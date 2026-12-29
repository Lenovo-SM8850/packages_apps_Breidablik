// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.content.Context
import android.graphics.Canvas
import android.util.Log
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherModel
import com.android.launcher3.celllayout.CellLayoutLayoutParams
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
    private val inflate:
        (LauncherAppWidgetInfo, LauncherAppWidgetInfo, Boolean) -> LauncherAppWidgetHostView?,
) : LauncherAppWidgetHostView(context) {
    // Keep the real anchor and its placement until the undo batch reaches the model.
    var storedMembers = rows
        private set

    internal var hidden: LauncherAppWidgetInfo? = null
    internal var takingOut: Int? = null

    private var placement = rows.first().makeShallowCopy()

    internal fun occupies(row: LauncherAppWidgetInfo) =
        placement.screenId == row.screenId &&
            placement.cellX == row.cellX &&
            placement.cellY == row.cellY

    var members = rows
        private set

    var shownIndex = pages.selected(rows)
        private set

    private var bound = false
    private var drawn = false
    private var trimmed = false
    private var pageVisible = false
    private val anchor
        get() = storedMembers.first()

    private val shown
        get() = members[shownIndex]

    private val providers by lazy { WidgetManagerHelper(context) }

    private class Binding(row: LauncherAppWidgetInfo) {
        private val widgetId = row.appWidgetId
        private val provider = row.providerName
        private val version = row.stackProviderVersion
        private val status = row.restoreStatus
        private val deferred = row.deferWidgetRestore

        fun sameWidget(row: LauncherAppWidgetInfo) =
            widgetId == row.appWidgetId &&
                provider == row.providerName &&
                deferred == row.deferWidgetRestore

        fun matches(row: LauncherAppWidgetInfo) =
            sameWidget(row) && version == row.stackProviderVersion && status == row.restoreStatus
    }

    private val bindings = rows.associateWithTo(mutableMapOf(), ::Binding)

    internal fun bindingChanged(rows: List<LauncherAppWidgetInfo>?) =
        rows != storedMembers || storedMembers.any { bindings[it]?.matches(it) != true }

    var resize: WidgetStackResize? = null
        private set

    val swipe = WidgetStackSwipe(this, mActivityContext as? Launcher)

    @JvmOverloads
    fun beginResize(model: LauncherModel, limits: StackSize = sizeLimits()): WidgetStackResize {
        // A drop can open another frame before its destination is published to the model.
        (layoutParams as? CellLayoutLayoutParams)?.apply {
            tmpCellX = cellX
            tmpCellY = cellY
        }
        resize
            ?.takeIf { it.awaitingCommit(members.first()) }
            ?.let {
                return it
            }
        return WidgetStackResize(this, model.modelDbController.openStoreName, limits).also {
            resize = it
        }
    }

    // Resolving off-screen providers is only needed when offering a resize, not on attach.
    fun sizeLimits(): StackSize {
        val infos =
            members.map { row ->
                val host = childFor(row)
                when {
                    row.deferWidgetRestore ||
                        row.restoreStatus != LauncherAppWidgetInfo.RESTORE_COMPLETED ||
                        row.appWidgetId <= 0 ||
                        host is PendingAppWidgetHostView -> null
                    host != null ->
                        (host.appWidgetInfo as? LauncherAppWidgetProviderInfo)?.takeIf {
                            it.provider == row.providerName
                        }
                    else ->
                        try {
                            providers
                                .getLauncherAppWidgetInfo(row.appWidgetId, row.providerName)
                                ?.takeIf { it.provider == row.providerName }
                        } catch (e: RuntimeException) {
                            Log.w("WidgetStackView", "Unable to read widget " + row.appWidgetId, e)
                            null
                        }
                }
            }
        return StackSize(anchor.spanX, anchor.spanY, infos).apply { provider = anchor.providerName }
    }

    val shownHost: LauncherAppWidgetHostView?
        get() = childFor(shown)

    override fun hasEnforcedCornerRadius() = shownHost?.hasEnforcedCornerRadius() == true

    override fun getEnforcedCornerRadius() = shownHost?.enforcedCornerRadius ?: 0f

    init {
        tag = anchor
        showMember(shownIndex)
    }

    override fun getAppWidgetInfo(): LauncherAppWidgetProviderInfo =
        StackSize(anchor.spanX, anchor.spanY, emptyList()).apply { provider = anchor.providerName }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (rotation != 0f) {
            pivotX = w / 2f
            pivotY = h / 2f
        }
    }

    override fun setUpdatesDeferred(isDeferred: Boolean) {
        childFor(shown)?.setUpdatesDeferred(isDeferred)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bind()
        holder.mVisibilityTracker?.attach(this)
    }

    override fun dispatchTouchEvent(ev: MotionEvent) =
        swipe.dispatchTouchEvent(ev) { super.dispatchTouchEvent(it) }

    override fun onGenericMotionEvent(event: MotionEvent) =
        swipe.onGenericMotionEvent(event) || super.onGenericMotionEvent(event)

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        swipe.onLayout()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) swipe.finish()
    }

    override fun onDetachedFromWindow() {
        swipe.leave()
        holder.mVisibilityTracker?.detach(this)
        drawn = false
        super.onDetachedFromWindow()
        // Drag may temporarily reparent the entire stack. Keep the children for reattachment.
        bound = false
        for (i in 0 until childCount) holder.dropView(getChildAt(i) as LauncherAppWidgetHostView)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) resumeInflation() else drawn = false
    }

    private fun resumeInflation() {
        trimmed = false
        if (!drawn) invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!drawn && bound && !trimmed) {
            drawn = true
            holder.mVisibilityTracker?.scheduleInflation()
        }
    }

    fun isLive(host: LauncherAppWidgetHostView) = pageVisible && host.tag === shown

    internal fun setPageVisible(visible: Boolean) {
        if (visible && !pageVisible) resumeInflation()
        pageVisible = visible
        for (i in 0 until childCount) {
            val host = getChildAt(i) as LauncherAppWidgetHostView
            if (isLive(host)) host.startVisibilityTracking() else host.stopVisibilityTracking()
            host.checkIfAutoAdvance()
        }
    }

    /** Direction is in reading order. The gesture owns drawing, showMember owns selection. */
    fun neighbour(direction: Int): LauncherAppWidgetHostView? {
        require(direction == 1 || direction == -1)
        return members.getOrNull(shownIndex + direction)?.let { obtain(it) }
    }

    private fun missing(index: Int) = index in members.indices && childFor(members[index]) == null

    internal fun needsNeighbour(): Boolean {
        if (!bound || !drawn || !pageVisible || !isShown || windowVisibility != VISIBLE)
            return false
        // A swipe can expose both hosts until the gesture settles.
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.tag !== shown && child.visibility == VISIBLE) return false
        }
        return missing(shownIndex + 1) || missing(shownIndex - 1)
    }

    internal fun inflateNextNeighbour() {
        neighbour(if (missing(shownIndex + 1)) 1 else -1)
    }

    internal fun trimNeighbours() {
        // The widgets of a movement are both on screen.
        if (swipe.isMoving) return
        trimmed = true
        drawn = false
        dropOutside(0)
    }

    private fun dropOutside(distance: Int) {
        for (i in childCount - 1 downTo 0) {
            val host = getChildAt(i) as LauncherAppWidgetHostView
            if (kotlin.math.abs(members.indexOf(host.tag) - shownIndex) > distance) drop(host)
        }
    }

    fun memberForId(id: Int) = members.firstOrNull { it.appWidgetId == id }

    fun viewForId(id: Int) = memberForId(id)?.let { obtain(it) }

    private fun childFor(row: LauncherAppWidgetInfo) =
        (0 until childCount)
            .firstOrNull { getChildAt(it).tag === row }
            ?.let { getChildAt(it) as LauncherAppWidgetHostView }

    private fun addHost(host: LauncherAppWidgetHostView, row: LauncherAppWidgetInfo) {
        bindings[row] = Binding(row)
        host.tag = row
        host.isFocusable = false
        host.onFocusChangeListener = null
        host.accessibilityDelegate = null
        host.customActionsListener = null
        host.visibility = if (row === shown) VISIBLE else GONE
        addView(host, MATCH_PARENT, MATCH_PARENT)
        if (row !== shown) {
            host.stopVisibilityTracking()
            host.finishStackAnimations()
        }
    }

    private fun drop(host: LauncherAppWidgetHostView) {
        host.stopVisibilityTracking()
        removeView(host)
        holder.dropView(host)
    }

    fun release() {
        swipe.reset()
        swipe.leave()
        holder.mVisibilityTracker?.detach(this)
        bound = false
        for (i in childCount - 1 downTo 0) drop(getChildAt(i) as LauncherAppWidgetHostView)
    }

    internal fun asPlainWidget(row: LauncherAppWidgetInfo): LauncherAppWidgetHostView? {
        // The end of a movement could inflate the widget again, and take its id from the plain
        // host.
        swipe.finish()
        pages.forget(members)
        val place = if (hidden == null) row else anchor
        val plain = withPendingFallback(row) { inflate(row, place, false) ?: return null }
        plain.tag = row
        val attached = holder.attachViewToHostAndGetAttachedView(plain) as LauncherAppWidgetHostView
        // Workspace adds the plain host before removing the stack. Retire its old timer first.
        memberForId(row.appWidgetId)?.let { childFor(it) }?.let { drop(it) }
        holder.mVisibilityTracker?.onWidgetAdded()
        return attached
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
                val child = checkNotNull(inflate(row, anchor, true))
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
        swipe.reset()
        shownIndex = index
        trimmed = false
        drawn = false
        if (isAttachedToWindow) dropOutside(1)
        val host = obtain(shown)
        for (i in 0 until childCount) {
            val child = getChildAt(i) as LauncherAppWidgetHostView
            if (child !== host && child.visibility != GONE) child.finishStackAnimations()
            child.visibility = if (child === host) VISIBLE else GONE
        }
        updateScrollability()
        requestLayout()
        contentDescription = shown.contentDescription
        if (bound) {
            pages.remember(members, index)
            holder.mVisibilityTracker?.onStackChanged(this)
        }
    }

    fun reinflate(host: LauncherAppWidgetHostView) {
        swipe.finish()
        val row = host.tag as LauncherAppWidgetInfo
        if (childFor(row) !== host) return
        drop(host)
        obtain(row)
        if (row === shown) updateScrollability()
        if (bound) holder.mVisibilityTracker?.onStackChanged(this)
    }

    internal fun rebind(stored: List<LauncherAppWidgetInfo>, changed: Collection<ItemInfo>) {
        // Finishing a swipe remembers the old order. Preserve a newly selected addition.
        val added = stored.getOrNull(pages.selected(stored))?.takeIf { it !in storedMembers }
        swipe.leave()
        if (hidden !in stored) hidden = null
        val rows = if (hidden == null) stored else stored.filterNot { it === hidden }
        if (rows != members) {
            swipe.dropDots()
            // The finger came down on what was here before.
            cancelLongPress()
        }
        val index =
            if (added != null && added in rows) rows.indexOf(added) else pages.selected(rows)
        for (i in childCount - 1 downTo 0) {
            val host = getChildAt(i) as LauncherAppWidgetHostView
            val row = host.tag as LauncherAppWidgetInfo
            val previous = bindings[row]
            if (row !in rows || previous?.sameWidget(row) != true) {
                drop(host)
            } else if (
                host is PendingAppWidgetHostView &&
                    changed.any { it.id == row.id } &&
                    !host.isDeferredWidget &&
                    host.isAttachedToWindow &&
                    (previous.matches(row) ||
                        (host.appWidgetInfo == null && host.isReinflateIfNeeded))
            ) {
                // Package delivery can precede AppWidgetService's provider registration.
                host.applyState()
                host.postProviderAvailabilityCheck()
            } else if (!previous.matches(row)) drop(host)
        }
        if (stored.none { it.id == takingOut }) takingOut = null
        storedMembers = stored
        members = rows
        placement = anchor.makeShallowCopy()
        bindings.keys.retainAll(stored)
        for (row in stored) bindings[row] = Binding(row)
        tag = anchor
        id = anchor.viewId
        showMember(index)
    }
}
