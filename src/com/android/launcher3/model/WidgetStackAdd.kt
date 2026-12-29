// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.model

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.UserHandle
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.model.WidgetStackRows.POSITION_MASK
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.provider.LauncherDbUtils.itemIdMatch
import com.android.launcher3.util.ContentWriter
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.SpanLimits
import com.android.launcher3.widget.WidgetManagerHelper
import kotlin.math.abs

sealed interface StackAddResult {
    data object Allowed : StackAddResult

    data object Done : StackAddResult

    data object Cancelled : StackAddResult

    data object Off : StackAddResult

    data object Full : StackAddResult

    data object OtherProfile : StackAddResult

    data object NotRestored : StackAddResult

    data object Pending : StackAddResult

    data object Disabled : StackAddResult

    data object UnknownProvider : StackAddResult

    data object Custom : StackAddResult

    data object NoCommonSize : StackAddResult

    data class WrongSize(val spanX: Int, val spanY: Int) : StackAddResult

    data object IdLimit : StackAddResult

    data object Locked : StackAddResult

    data object TargetChanged : StackAddResult

    data object StoreChanged : StackAddResult

    data object UndoPending : StackAddResult

    data object Busy : StackAddResult

    data object Failed : StackAddResult
}

internal data class StackAllocation(val id: Int = -1, val refusal: StackAddResult? = null)

internal const val STACK_LIMIT = 5

/** Always measure fresh provider info. A bound host can have the current spans as its defaults. */
internal class StackProviders(
    val helper: WidgetManagerHelper,
    private val paused: (UserHandle) -> Boolean,
) {
    /** Whether [rows] fit together in the place of [anchor], which can be hidden itself. */
    fun check(
        rows: List<LauncherAppWidgetInfo>,
        picked: LauncherAppWidgetProviderInfo? = null,
        listCache: MutableMap<Int, LauncherAppWidgetProviderInfo>? = null,
        anchor: LauncherAppWidgetInfo = rows.first(),
    ): StackAddResult {
        val infos = mutableListOf<LauncherAppWidgetProviderInfo>()
        try {
            if (paused(anchor.user)) return StackAddResult.Disabled
            for (row in rows) {
                if (row.isCustomWidget || row.itemType == ITEM_TYPE_CUSTOM_APPWIDGET)
                    return StackAddResult.Custom
                if (row.user != anchor.user) return StackAddResult.OtherProfile
                if (row.isDisabled) return StackAddResult.Disabled
                if (
                    row.deferWidgetRestore ||
                        row.hasRestoreFlag(LauncherAppWidgetInfo.FLAG_UI_NOT_READY)
                )
                    return StackAddResult.Pending
                if (
                    row.restoreStatus != LauncherAppWidgetInfo.RESTORE_COMPLETED ||
                        row.appWidgetId <= 0
                )
                    return StackAddResult.NotRestored
                val name = row.providerName ?: return StackAddResult.UnknownProvider
                val info =
                    listCache?.get(row.appWidgetId)
                        ?: helper.getLauncherAppWidgetInfo(row.appWidgetId, name)
                if (info == null || info.provider != name) return StackAddResult.UnknownProvider
                listCache?.put(row.appWidgetId, info)
                infos.add(info)
            }
            if (picked != null) infos.add(picked)
            for (info in infos) {
                if (info.isCustomWidget) return StackAddResult.Custom
                if (info.profile != anchor.user) return StackAddResult.OtherProfile
                val receiver = info.providerInfo ?: return StackAddResult.UnknownProvider
                val app = receiver.applicationInfo ?: return StackAddResult.UnknownProvider
                if (
                    !receiver.enabled ||
                        !app.enabled ||
                        app.flags and ApplicationInfo.FLAG_SUSPENDED != 0
                )
                    return StackAddResult.Disabled
            }
        } catch (_: RuntimeException) {
            return StackAddResult.UnknownProvider
        }
        val x = nearest(anchor.spanX, infos.map { SpanLimits.horizontal(it) })
        val y = nearest(anchor.spanY, infos.map { SpanLimits.vertical(it) })
        if (x == null || y == null) return StackAddResult.NoCommonSize
        if (x != anchor.spanX || y != anchor.spanY) return StackAddResult.WrongSize(x, y)
        return StackAddResult.Allowed
    }

    // The closest point is either a default or the current span clamped to the common interval.
    private fun nearest(current: Int, axes: List<SpanLimits>): Int? {
        val candidates = axes.map { it.default }.toMutableList()
        val low = axes.maxOf { maxOf(1, it.min) }
        val high = axes.minOf { it.max }
        if (low <= high) candidates.add(current.coerceIn(low, high))
        return candidates
            .filter { span -> span > 0 && axes.all { it.allows(span) } }
            .minWithOrNull(compareBy({ abs(current - it) }, { it }))
    }
}

internal fun LauncherAppWidgetInfo.stackPlace() =
    listOf(
        screenId,
        cellX,
        cellY,
        spanX,
        spanY,
        freeX,
        freeY,
        freeScale.toBits(),
        freeRotation.toBits(),
        rank,
    )

/** A single append. The only mutable objects before commit are private, newly picked rows. */
internal class StackAddition(
    val rows: List<LauncherAppWidgetInfo>,
    val added: LauncherAppWidgetInfo,
    val store: String,
    private val providers: StackProviders,
    private val prefs: LauncherPrefs,
    private val guard: ResizeGuard,
) {
    val picked = added.id == LauncherAppWidgetInfo.NO_ID
    private val anchor = rows.first()
    private val user = anchor.user
    private val existing = if (picked) rows else rows + added
    private val widgets = existing.map { StackWidget(it, store) }
    private val desktop = if (picked) listOf(anchor) else listOf(anchor, added)
    private val places = desktop.associateWith { it.stackPlace() }
    private val positions = guard.capture(desktop)
    private val options = mutableMapOf<LauncherAppWidgetInfo, Int>()

    fun write(context: Context, db: ModelDbController, data: BgDataModel): StackAddResult {
        val changed = StackAddResult.TargetChanged
        if (!prefs.get(LauncherPrefs.WIDGET_STACKS)) return StackAddResult.Off
        if (db.openStoreName != store) return StackAddResult.StoreChanged
        if (picked && prefs.get(LauncherPrefs.PENDING_WIDGET_ID) != added.appWidgetId)
            return changed
        val table = db.writerTable()
        val groups = WidgetStackRows.read(table)
        val members = groups.members[anchor.id].orEmpty()
        if (members.size + 1 >= STACK_LIMIT) return StackAddResult.Full
        if (members != rows.drop(1).map { it.id } || (!picked && added.id in groups)) return changed
        val ids = widgets.map { it.id }
        if (ids.distinct().size != ids.size || ids.any { it <= 0 }) return changed
        if (
            groups.brokenLinks.isNotEmpty() &&
                table.query(
                    arrayOf(_ID),
                    "$CONTAINER IN (${ids.joinToString()}) AND $_ID IN (${groups.brokenLinks.joinToString()})",
                ) {
                    moveToFirst()
                }
        )
            return changed
        val hostIds = (rows + added).map { it.appWidgetId }
        if (
            hostIds.toSet().size != hostIds.size ||
                table.query(
                    arrayOf(_ID),
                    "$ITEM_TYPE = $ITEM_TYPE_APPWIDGET AND $APPWIDGET_ID IN (${hostIds.joinToString()})",
                ) {
                    count
                } != existing.size
        )
            return changed
        val serial = db.getSerialNumberForUser(user)
        val columns =
            arrayOf(ITEM_TYPE, APPWIDGET_ID, APPWIDGET_PROVIDER, PROFILE_ID, RESTORED, OPTIONS)
        for (widget in widgets) {
            val row = widget.row
            if (
                data.itemsIdMap[widget.id] !== row ||
                    row.id != widget.id ||
                    row.appWidgetId != widget.widgetId ||
                    row.providerName != widget.provider
            )
                return changed
            if (row.user != user) return StackAddResult.OtherProfile
            val result =
                table.query(columns, itemIdMatch(widget.id)) {
                    when {
                        !moveToFirst() ||
                            getInt(0) != ITEM_TYPE_APPWIDGET ||
                            getInt(1) != widget.widgetId ||
                            getString(2)?.let(ComponentName::unflattenFromString) !=
                                widget.provider -> changed
                        serial < 0 || isNull(3) || getLong(3) != serial ->
                            StackAddResult.OtherProfile
                        getInt(4) and LauncherAppWidgetInfo.FLAG_UI_NOT_READY != 0 ->
                            StackAddResult.Pending
                        getInt(4) != LauncherAppWidgetInfo.RESTORE_COMPLETED ->
                            StackAddResult.NotRestored
                        else -> {
                            options[row] = getInt(5)
                            StackAddResult.Allowed
                        }
                    }
                }
            if (result != StackAddResult.Allowed) return result
            if (row in desktop) {
                val stored = ModelWriter.widgetRow(db, row.id) ?: return changed
                if (
                    stored.getAsInteger(CONTAINER) != CONTAINER_DESKTOP ||
                        WidgetStackRows.position(options.getValue(row)) != 0 ||
                        ModelWriter.widgetPlacement.any { !stored.containsKey(it) }
                )
                    return changed
                val copy = LauncherAppWidgetInfo()
                copy.readFromValues(stored)
                if (copy.stackPlace() != places[row]) return changed
            }
        }
        val status = providers.check(rows + added)
        if (status != StackAddResult.Allowed) return status
        if (!prefs.get(LauncherPrefs.WIDGET_STACKS)) return StackAddResult.Off
        if (prefs.get(LauncherPrefs.WORKSPACE_LOCK)) return StackAddResult.Locked
        // A later drop or resize still needs both of its desktop owners. Leave it the last word.
        synchronized(guard) {
            for (row in desktop) {
                val position = positions.getValue(row)
                if (
                    !position.matches(row) ||
                        position.planned != null ||
                        row.stackPlace() != places[row]
                )
                    return changed
            }
        }
        // Deletions may have left holes, even a last member already at position seven.
        for ((index, row) in (rows + added).withIndex()) {
            if (index == 0) continue
            val old = options[row] ?: row.options
            val next =
                (old and POSITION_MASK.inv()) or (index shl POSITION_MASK.countTrailingZeroBits())
            options[row] = next
            if (row === added && picked) {
                row.id = db.generateNewItemId()
                row.options = next
                row.container = anchor.id
                val writer = ContentWriter(context)
                row.onAddToDatabase(writer)
                writer.put(_ID, row.id)
                check(db.insert(writer.getValues(context)) == row.id)
            } else if (old != next || row === added) {
                val values =
                    ContentValues().apply {
                        put(OPTIONS, next)
                        put(CONTAINER, anchor.id)
                    }
                check(table.update(values, itemIdMatch(row.id)) == 1)
            }
        }
        check(WidgetStackRows.read(table).members[anchor.id] == members + added.id)
        return StackAddResult.Done
    }

    fun publish(model: LauncherModel) {
        options.forEach { (row, value) -> row.options = value }
        added.container = anchor.id
        model.widgetStackPages.remember(rows + added, rows.size)
    }
}
