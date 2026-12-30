// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.appwidget.AppWidgetProviderInfo.RESIZE_HORIZONTAL
import android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL
import android.graphics.Point
import android.view.View
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.ModelWriter
import com.android.launcher3.model.ResizeGuard
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.widget.util.WidgetSizeHandler.Companion.updateSizeRanges

/** Only size metadata belongs to the container. Never configure or advance a second widget. */
class StackSize
internal constructor(width: Int, height: Int, providers: List<LauncherAppWidgetProviderInfo?>) :
    LauncherAppWidgetProviderInfo() {
    init {
        autoAdvanceViewId = View.NO_ID
        spanX = width
        spanY = height
        minSpanX = width
        maxSpanX = width
        minSpanY = height
        maxSpanY = height
        val known = providers.filterNotNull()
        if (known.size == providers.size && known.size > 1) {
            val x = common(width, known.map { SpanLimits.horizontal(it) })
            val y = common(height, known.map { SpanLimits.vertical(it) })
            // A changed provider may have invalidated the old placement. Still allow a move.
            if (x != null && y != null) {
                minSpanX = x.first
                maxSpanX = x.last
                minSpanY = y.first
                maxSpanY = y.last
                if (minSpanX < maxSpanX) resizeMode = resizeMode or RESIZE_HORIZONTAL
                if (minSpanY < maxSpanY) resizeMode = resizeMode or RESIZE_VERTICAL
            }
        }
    }

    private fun common(current: Int, axes: List<SpanLimits>): IntRange? {
        if (axes.any { !it.allows(current) }) return null
        if (axes.any { !it.isResizable }) return current..current
        val range = axes.maxOf { maxOf(1, it.min) }..axes.minOf { it.max }
        return range.takeIf { current in it }
    }

    fun allows(x: Int, y: Int) = x in minSpanX..maxSpanX && y in minSpanY..maxSpanY
}

/** The model can lag the layout while the previous gesture is being committed. */
class WidgetStackResize
internal constructor(
    private val view: WidgetStackView,
    private val store: String,
    val limits: StackSize,
) {
    private val anchor = view.members.first()
    private var width = limits.spanX
    private var height = limits.spanY
    private var pending = 0

    /** Moved in the free layout since the last commit. The model can lag behind that. */
    var moved = false

    internal fun awaitingCommit(item: ItemInfo) = item === anchor && pending > 0

    fun allows(x: Int, y: Int) = limits.allows(x, y)

    fun changes(x: Int, y: Int) = x != width || y != height

    fun commit(writer: IModelWriter, target: Cells, moved: Map<ItemInfo, Cells>) {
        val fromX = width
        val fromY = height
        width = target.spanX
        height = target.spanY
        pending++
        val guard = (writer as? ModelWriter)?.resizeGuard() ?: ResizeGuard()
        val free = Point(anchor.freeX, anchor.freeY).takeIf { WorkspaceFreeMode.isFreeDb(store) }
        val positions = guard.capture(moved.keys + anchor)
        val position = positions.getValue(anchor)
        synchronized(guard) { position.planned = target }
        writer.scheduleTransaction<Unit>({ success, _ ->
            synchronized(guard) { if (position.planned === target) position.planned = null }
            if (!success) guard.rejected.addAll(positions.keys.map { it.id })
            MAIN_EXECUTOR.execute {
                pending--
                if (success && view.members.first() === anchor)
                    view.updateSizeRanges(target.spanX, target.spanY)
            }
        }) {
            (it as ModelWriter.TransactionContextImpl).resizeWidgetStack(
                anchor,
                store,
                fromX,
                fromY,
                target,
                moved,
                guard,
                positions,
                free = free,
            )
        }
    }
}
