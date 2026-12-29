// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.content.Context
import android.graphics.Canvas
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewRootImpl
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherModel
import com.android.launcher3.R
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

/** What put a widget of a stack on screen, which decides what a screen reader says about it. */
internal enum class StackChange {
    /** Nobody asked for another widget, so nothing is said. */
    BIND,
    /** A finger, a wheel or a touchpad. A screen reader has its own rules for that. */
    SWIPE,
    /** An accessibility action or a key. The new widget is announced. */
    COMMAND,
}

/** Whether a screen reader is at [view] or at something inside it. */
private fun hasReaderFocus(view: View): Boolean {
    val focused = view.viewRootImpl?.accessibilityFocusedHost ?: return false
    return ViewRootImpl.isViewDescendantOf(focused, view)
}

/** What a change took from the widgets of a stack, for one receiver after the change. */
private class TakenFocus {
    var isInput = false
    var isReader = false
    var announces = false
}

/** Hands the focus of plain widgets over to the stack that takes their place. */
internal class WidgetStackHandover {
    private var root: ViewGroup? = null
    private var inputRow = 0
    private var readerRow: Int? = null

    /** Runs [detach] for the [plain] widget, whose focus then waits for [giveTo]. */
    fun take(plain: View, detach: () -> Unit) {
        val row = (plain.tag as ItemInfo).id
        if (hasReaderFocus(plain)) readerRow = row
        val root = if (plain.hasFocus()) plain.rootView as? ViewGroup else null
        if (root == null) return detach()
        this.root = root
        inputRow = row
        // Otherwise the first item on screen gets the focus until the stack is there.
        val focusability = root.descendantFocusability
        root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        try {
            detach()
        } finally {
            root.descendantFocusability = focusability
        }
    }

    /** Asks [find] for the view that has the widget of a row now. */
    fun giveTo(find: (Int) -> View?) {
        root?.let { if (find(inputRow)?.requestFocus() != true) it.requestFocus() }
        readerRow?.let(find)?.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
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

    /** Not null while the widgets change. */
    private var taken: TakenFocus? = null
    private var readerWaitsForPlain = false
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
        if (visibility != VISIBLE) {
            keepFocus {
                swipe.finish()
                // The stack can be on its way out of a window that stays visible.
                taken?.announces = false
            }
        }
    }

    override fun onDetachedFromWindow() {
        takeFocus { swipe.leave() }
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

    /** During a movement, this counts from where it is going. */
    fun hasNeighbour(direction: Int) = swipe.destination + direction in members.indices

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
        setShown(host, row === shown)
        addView(host, MATCH_PARENT, MATCH_PARENT)
        if (row !== shown) {
            host.stopVisibilityTracking()
            host.finishStackAnimations()
        }
    }

    private fun setShown(host: View, isShown: Boolean) {
        host.visibility = if (isShown) VISIBLE else GONE
        // The stack speaks for its widget, whose controls are still there one by one.
        host.importantForAccessibility =
            if (isShown) IMPORTANT_FOR_ACCESSIBILITY_NO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun drop(host: LauncherAppWidgetHostView) = keepFocus {
        takeFocusFrom(host)
        removeHost(host)
    }

    private fun removeHost(host: LauncherAppWidgetHostView) {
        host.stopVisibilityTracking()
        removeView(host)
        holder.dropView(host)
    }

    /**
     * Runs a [change] of the widgets. The stack gets the focus of a widget that goes away, which
     * otherwise goes to the first item on screen. A screen reader hears of it after the change.
     */
    private fun keepFocus(change: () -> Unit) {
        if (taken != null) return change()
        val focus = takeFocus(change)
        if (focus.isInput && isFocused) sendAccessibilityEvent(TYPE_VIEW_FOCUSED)
        val isRead =
            focus.isReader &&
                viewRootImpl?.accessibilityFocusedHost == null &&
                performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
        if (focus.announces && !isRead && windowVisibility == VISIBLE) {
            announceForAccessibility(contentDescription)
        }
    }

    private inline fun takeFocus(change: () -> Unit): TakenFocus {
        val focus = TakenFocus()
        val outer = taken
        taken = focus
        try {
            change()
        } finally {
            taken = outer
        }
        return focus
    }

    private fun takeFocusFrom(host: View) {
        val focus = taken ?: return
        if (host.hasFocus() && requestFocus()) focus.isInput = true
        if (hasReaderFocus(host)) focus.isReader = true
    }

    override fun sendAccessibilityEvent(eventType: Int) {
        // The description can still be the one of the old widget.
        if (taken == null || eventType != TYPE_VIEW_FOCUSED) super.sendAccessibilityEvent(eventType)
    }

    /** Whether a screen reader reads something inside [host]. */
    fun isRead(host: LauncherAppWidgetHostView) = hasReaderFocus(host)

    /**
     * Runs an [update] of the content of [host]. If the content is not [new][isNew], the old layout
     * was applied again, and [wasRead] tells whether a screen reader was inside before that.
     */
    fun updateContent(
        host: LauncherAppWidgetHostView,
        isNew: Boolean,
        wasRead: Boolean,
        update: Runnable,
    ) {
        if (host.tag !== shown) return update.run()
        keepFocus {
            if (isNew) takeFocusFrom(host)
            // Someone can read another window by the time an asynchronous update is there.
            if (wasRead && hasWindowFocus()) taken?.isReader = true
            update.run()
        }
    }

    /** For the [plain] widget that takes the place of this stack on the page. */
    fun giveFocusTo(plain: View) {
        val isRead = readerWaitsForPlain || hasReaderFocus(this)
        readerWaitsForPlain = false
        if (hasFocus()) plain.requestFocus()
        if (isRead) plain.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
    }

    /** For the end of the whole stack, which does not keep the focus of its widgets. */
    fun release() {
        takeFocus {
            swipe.reset()
            swipe.leave()
            holder.mVisibilityTracker?.detach(this)
            bound = false
            // The window looks for another item when the widget in focus goes away.
            val wasFocusable = isFocusable
            isFocusable = false
            for (i in childCount - 1 downTo 0) {
                removeHost(getChildAt(i) as LauncherAppWidgetHostView)
            }
            isFocusable = wasFocusable
        }
    }

    /** The focus waits for [giveFocusTo]. */
    internal fun asPlainWidget(row: LauncherAppWidgetInfo): LauncherAppWidgetHostView? {
        var plain: LauncherAppWidgetHostView? = null
        readerWaitsForPlain = takeFocus { plain = inflatePlainWidget(row) }.isReader
        return plain
    }

    private fun inflatePlainWidget(row: LauncherAppWidgetInfo): LauncherAppWidgetHostView? {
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

    fun showMember(index: Int) = showMember(index, StackChange.BIND)

    internal fun showMember(index: Int, change: StackChange) = keepFocus {
        require(index in members.indices)
        swipe.reset()
        if (change == StackChange.COMMAND && index != shownIndex) taken?.announces = true
        shownIndex = index
        trimmed = false
        drawn = false
        if (isAttachedToWindow) dropOutside(1)
        val host = obtain(shown)
        describe(host, change)
        for (i in 0 until childCount) {
            val child = getChildAt(i) as LauncherAppWidgetHostView
            if (child !== host && child.visibility != GONE) {
                takeFocusFrom(child)
                child.finishStackAnimations()
            }
            setShown(child, child === host)
        }
        updateScrollability()
        requestLayout()
        if (bound) {
            pages.remember(members, index)
            holder.mVisibilityTracker?.onStackChanged(this)
        }
    }

    private fun describe(host: LauncherAppWidgetHostView, change: StackChange) {
        // The same label as for a plain widget, which a widget that waits for its app has not.
        val label =
            sequenceOf(
                    host.contentDescription,
                    shown.contentDescription,
                    shown.pendingItemInfo?.title,
                )
                .firstOrNull { !it.isNullOrBlank() }
        val position = shownIndex + 1
        val description =
            if (label == null)
                resources.getString(R.string.widget_stack_position, position, members.size)
            else
                resources.getString(
                    R.string.widget_stack_description,
                    label,
                    position,
                    members.size,
                )
        if (description == contentDescription) return
        // TalkBack reads a new description of the item in focus by itself, but not always. With
        // this, the view reports a change of its content instead of its description.
        // A stack that is hidden while items are selected stays hidden.
        if (
            change != StackChange.SWIPE &&
                importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_YES
        ) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        contentDescription = description
    }

    fun reinflate(host: LauncherAppWidgetHostView) = keepFocus {
        swipe.finish()
        val row = host.tag as LauncherAppWidgetInfo
        if (childFor(row) !== host) return@keepFocus
        drop(host)
        val newHost = obtain(row)
        if (row === shown) {
            describe(newHost, StackChange.BIND)
            updateScrollability()
        }
        if (bound) holder.mVisibilityTracker?.onStackChanged(this)
    }

    internal fun rebind(stored: List<LauncherAppWidgetInfo>, changed: Collection<ItemInfo>) =
        keepFocus {
            bindRows(stored, changed)
        }

    private fun bindRows(stored: List<LauncherAppWidgetInfo>, changed: Collection<ItemInfo>) {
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
