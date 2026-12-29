/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.appwidget.AppWidgetProviderInfo.RESIZE_HORIZONTAL
import android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.util.Size
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.logging.FileLog
import com.android.launcher3.pm.UserCache
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.PackageUserKey
import com.android.launcher3.util.SQLiteTable
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.WidgetManagerHelper
import com.android.launcher3.widget.custom.CustomWidgetManager
import com.google.common.util.concurrent.Uninterruptibles

/** One provider lookup per component and user for both layout stores. */
class GridChangePlanner internal constructor(
    private val grid: GridFit.Grid,
    private val hotseat: Int,
    private val lookup: (ComponentName, Long, Int) -> ProviderMinimum?,
) {
    internal constructor(
        context: Context, target: InvariantDeviceProfile, grid: GridFit.Grid, hotseat: Int,
    ) : this(grid, hotseat, Providers(context, target)::lookup)

    internal class ProviderMinimum(val minimum: GridFit.Minimum, val resizeMode: Int)

    private val minimums = mutableMapOf<Pair<ComponentName, Long>, ProviderMinimum?>()

    internal class Source(val rows: Map<Int, ContentValues>, table: SQLiteTable) {
        val members =
            if (rows.values.any {
                it.getAsInteger(ITEM_TYPE) == ITEM_TYPE_APPWIDGET &&
                    (it.getAsInteger(CONTAINER) ?: 0) > 0
            }) {
                WidgetStackRows.read(table).members
            } else emptyMap()
    }

    data class Pending(val file: String, val columns: Int, val rows: Int) {
        constructor(target: InvariantDeviceProfile) :
            this(target.dbFile, target.numColumns, target.numRows)
    }

    data class Store(
        val items: List<GridFit.Item>,
        val minimums: Map<Int, GridFit.Minimum>,
        val fit: GridFit.Plan,
        val dockMoves: Int,
    ) {
        val changes = fit.changes.isNotEmpty() || dockMoves > 0
    }

    data class Review(
        val source: String,
        val active: String,
        val grid: GridFit.Grid,
        val stores: Map<String, Store>,
    ) {
        private val shown = stores.getValue(active)
        val moved = shown.fit.moved + shown.dockMoves
        val shrunk = shown.fit.shrunk
        val grown = shown.fit.grown
        val blocked = buildMap<Int, GridFit.Minimum> {
            for (store in stores.values) putAll(store.fit.blocked)
        }.values.toList()

        /** Only the visible layout needs confirmation. Both stores need protection. */
        fun prepare(interactive: Boolean, approved: Review?, backUp: () -> Unit): Boolean {
            if (blocked.isNotEmpty()) return false
            if (interactive && shown.changes && approved != this) return false
            if (stores.values.any { it.changes }) backUp()
            return true
        }
    }

    internal fun store(
        source: Source,
        free: Boolean,
        lastKept: Int,
        useMinimums: Boolean = true,
        loading: Boolean = false,
    ): Store {
        val items = mutableListOf<GridFit.Item>()
        val limits = mutableMapOf<Int, GridFit.Minimum>()
        val slots = mutableSetOf<Int>()
        var dockMoves = 0
        for ((id, row) in source.rows) {
            val page = row.getAsInteger(SCREEN) ?: 0
            val container = row.getAsInteger(CONTAINER)
            if (container == CONTAINER_HOTSEAT &&
                (page !in 0 until hotseat || !slots.add(page))
            ) dockMoves++
            if (container != CONTAINER_DESKTOP) continue
            val type = row.getAsInteger(ITEM_TYPE) ?: 0
            val item = GridFit.Item(
                id, page, row.getAsInteger(CELLX) ?: 0, row.getAsInteger(CELLY) ?: 0,
                row.getAsInteger(SPANX) ?: 0, row.getAsInteger(SPANY) ?: 0,
                HomeIconSpan.isIconType(type),
            )
            items.add(item)
            if (!useMinimums || type != ITEM_TYPE_APPWIDGET && type != ITEM_TYPE_CUSTOM_APPWIDGET) {
                continue
            }
            val members = source.members[id]
            val minimum =
                if (members == null) {
                    minimum(row, type, loading)?.minimum
                } else {
                    val providers = (sequenceOf(id) + members.asSequence()).mapNotNull {
                        minimum(source.rows.getValue(it), ITEM_TYPE_APPWIDGET, loading)
                    }
                    stackMinimum(item, providers, loading)
                } ?: continue
            // A different display or provider at startup must never prevent loading.
            if (!loading || minimum.fits()) limits[id] = minimum
        }
        val fit = GridFit.plan(items, grid, free, lastKept, limits, source.members.keys)
        return Store(items, limits, fit, dockMoves)
    }

    private fun GridFit.Minimum.fits() = width <= grid.columns && height <= grid.rows

    private fun stackMinimum(
        anchor: GridFit.Item,
        providers: Sequence<ProviderMinimum>,
        loading: Boolean,
    ): GridFit.Minimum? {
        var result: GridFit.Minimum? = null
        for (provider in providers) {
            val (x, y, label) = provider.minimum
            val fixedX = provider.resizeMode and RESIZE_HORIZONTAL == 0
            val fixedY = provider.resizeMode and RESIZE_VERTICAL == 0
            val member = GridFit.Minimum(
                if (fixedX) anchor.width.coerceAtLeast(1) else x,
                if (fixedY) anchor.height.coerceAtLeast(1) else y,
                label,
            )
            if (loading && !member.fits()) continue
            val previous = result
            result = if (previous == null) member else GridFit.Minimum(
                maxOf(previous.width, member.width),
                maxOf(previous.height, member.height),
                if (previous.fits() && !member.fits()) label else previous.label,
            )
        }
        return result
    }

    private fun minimum(row: ContentValues, type: Int, loading: Boolean): ProviderMinimum? {
        try {
            val name = row.getAsString(APPWIDGET_PROVIDER) ?: return null
            val component = ComponentName.unflattenFromString(name) ?: return null
            val serial = row.getAsLong(PROFILE_ID) ?: return null
            val key = component to serial
            if (key !in minimums) minimums[key] = lookup(component, serial, type)
            return minimums[key]
        } catch (e: Exception) {
            if (!loading) throw e
            FileLog.e(TAG, "Widget unavailable during migration", e)
            return null
        }
    }

    private class Providers(
        private val context: Context,
        private val target: InvariantDeviceProfile,
    ) {
        private val users by lazy { UserCache.INSTANCE.get(context).userManagerState }
        private val widgets by lazy { WidgetManagerHelper(context) }

        fun lookup(component: ComponentName, serial: Long, type: Int): ProviderMinimum? {
            val user = users.getUser(serial)
            if (users.getUserInfo(user).userSerial != serial || users.isUserQuiet(user) ||
                !users.isUserUnlocked(user)
            ) return null
            val info =
                if (type == ITEM_TYPE_CUSTOM_APPWIDGET) {
                    // Custom providers already specify their minimums in cells.
                    CustomWidgetManager.INSTANCE.get(context).stream()
                        .filter { it.provider == component }.findFirst().orElse(null) ?: return null
                } else {
                    val raw = widgets.getAllProviders(PackageUserKey(component.packageName, user))
                        .find { it.provider == component } ?: return null
                    LauncherAppWidgetProviderInfo.forGrid(context, raw, target)
                }
            return ProviderMinimum(
                GridFit.Minimum(
                    info.minSpanX.coerceAtLeast(1),
                    info.minSpanY.coerceAtLeast(1),
                    info.getLabel()?.toString()?.takeIf { it.isNotBlank() }
                        ?: component.shortClassName,
                ),
                info.resizeMode,
            )
        }
    }

    companion object {
        private const val TAG = "GridChangePlanner"

        private fun matchesPublished(
            state: DeviceGridState, target: InvariantDeviceProfile, ignoreDock: Boolean = false,
        ) =
            state.dbFile == target.dbFile && state.columns == target.numColumns &&
                state.rows == target.numRows &&
                (ignoreDock || state.numHotseat == target.numDatabaseHotseatIcons)

        /** A size can have been saved just before the launcher process stopped. */
        @JvmStatic
        fun pendingAfterRestart(
            prefs: LauncherPrefs, target: InvariantDeviceProfile, savedName: String?,
        ): Pending? {
            val published = DeviceGridState(prefs)
            if (savedName == null || savedName != prefs.get(LauncherPrefs.GRID_NAME) ||
                target.dbFile == null || published.dbFile.isEmpty() ||
                published.deviceType != target.deviceType ||
                target.isFixedLandscape || RestoreDbTask.isPending(prefs) ||
                matchesPublished(published, target, ignoreDock = true)
            ) return null
            // A display override alone does not turn a compatible store into a user resize.
            val wasCustom =
                prefs.backedUpPrefs.getString(ModelDbController.CUSTOM_GRID_DB, null) ==
                    published.dbFile
            if (target.dbFile == published.dbFile && !target.hasCustomGridSize && !wasCustom) return null
            return Pending(target)
        }

        @JvmStatic
        fun applyNamedGrid(context: Context, idp: InvariantDeviceProfile, name: String): Boolean =
            try {
                // A caller interrupted while waiting must not report failure and then save later.
                Uninterruptibles.getUninterruptibly(
                    MODEL_EXECUTOR.submit<Boolean> {
                        val refused = change(context, idp, null, name = name)
                        if (refused != null) {
                            FileLog.e(TAG, "Grid refused: ${refused.blocked.size} widgets")
                        }
                        refused == null
                    }
                )
            } catch (e: Exception) {
                FileLog.e(TAG, "Failed to apply grid", e)
                false
            }

        /** On the model executor. A non-null result needs a decision before anything is saved. */
        fun change(
            context: Context,
            idp: InvariantDeviceProfile,
            size: Size?,
            approved: Review? = null,
            name: String? = null,
            db: ModelDbController = LauncherAppState.getInstance(context).model.modelDbController,
            backups: LayoutBackupManager? = null,
            isCurrent: () -> Boolean = { true },
        ): Review? {
            val prefs = LauncherPrefs.get(context)
            val columns = size?.width ?: 0
            val rows = size?.height ?: 0
            fun target() =
                idp.forGridChange(
                    name ?: checkNotNull(prefs.get(LauncherPrefs.GRID_NAME)),
                    columns,
                    rows,
                )

            val namedChoice = name?.let { Triple(it, 0, 0) }
            fun choice() = Triple(
                prefs.get(LauncherPrefs.GRID_NAME),
                prefs.get(LauncherPrefs.GRID_COLUMNS),
                prefs.get(LauncherPrefs.GRID_ROWS),
            )

            fun review(target: InvariantDeviceProfile): Review? {
                check(!LayoutBackupManager.isRestoring() && !RestoreDbTask.isPending(prefs))
                val published = DeviceGridState(prefs)
                // Going back to the published size cancels a selection that never loaded.
                val unchanged = namedChoice != null && namedChoice == choice()
                if (matchesPublished(published, target, ignoreDock = unchanged)) return null
                if (published.dbFile.isEmpty()) synchronized(idp) {
                    if (idp.pendingGridChange == null && matchesPublished(DeviceGridState(idp), target))
                        return null
                }
                return db.previewGridChange(target)
            }

            val manager by lazy { backups ?: LayoutBackupManager(context) }
            var backup: LayoutBackup? = null
            var saved = false
            try {
                repeat(3) {
                    if (!isCurrent()) return null
                    val profiles = synchronized(idp) { idp.supportedProfiles }
                    val next = target()
                    val plan = synchronized(db) { review(next) }
                    if (synchronized(idp) { profiles !== idp.supportedProfiles }) return@repeat
                    var needsBackup = false
                    if (plan != null) {
                        val ready = plan.prepare(interactive = name == null, approved = approved) {
                            if (isCurrent()) {
                                needsBackup = true
                                backup = manager.beforeGridChange(next, backup)
                            }
                        }
                        if (!ready) return plan
                    }
                    if (!isCurrent()) return null
                    val current = target()
                    synchronized(db) {
                        if (next.displayInfo !== current.displayInfo ||
                            next.numDatabaseHotseatIcons != current.numDatabaseHotseatIcons ||
                            review(current) != plan
                        ) {
                            return@repeat
                        }
                        // initGrid owns the same monitor. Keep provider and database work outside it.
                        synchronized(idp) {
                            if (profiles !== idp.supportedProfiles) return@repeat
                            if (!isCurrent()) return null
                            val before = choice()
                            // A saved choice that never loaded still needs its backup and mark.
                            if (plan == null && before == namedChoice) return null
                            try {
                                if (name == null) check(idp.setGridSize(columns, rows))
                                else idp.setCurrentGrid(name, 0, 0)
                                saved = needsBackup
                            } catch (e: Exception) {
                                // Posting the profile update can fail after writing the preferences.
                                saved = needsBackup && choice() != before
                                throw e
                            }
                            idp.pendingGridChange = if (plan == null) null else Pending(current)
                            return null
                        }
                    }
                }
                error("Layout changed while saving grid")
            } finally {
                backup?.let {
                    try {
                        if (saved) manager.finishGridChange(it) else manager.delete(it.id)
                    } catch (e: Exception) {
                        FileLog.e(TAG, "Failed to clean up grid backups", e)
                    }
                }
            }
        }
    }
}
