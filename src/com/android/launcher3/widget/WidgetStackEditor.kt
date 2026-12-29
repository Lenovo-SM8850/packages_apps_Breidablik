/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.UserHandle
import android.util.Log
import androidx.core.view.children
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.R
import com.android.launcher3.endStackAddition
import com.android.launcher3.icons.cache.CacheLookupFlag.Companion.DEFAULT_LOOKUP_FLAG
import com.android.launcher3.model.STACK_LIMIT
import com.android.launcher3.model.StackAddResult
import com.android.launcher3.model.StackEditResult
import com.android.launcher3.model.StackProviders
import com.android.launcher3.model.WidgetsModel
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.PackageItemInfo
import com.android.launcher3.popup.AppWidgetSystemShortcuts
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import java.util.concurrent.Executor

/** Whether the widget itself can be added to, if not at this moment. */
private val StackAddResult.canChange: Boolean
    get() =
        when (this) {
            StackAddResult.Off,
            StackAddResult.Custom,
            StackAddResult.NotRestored,
            StackAddResult.Pending,
            StackAddResult.Disabled,
            StackAddResult.UnknownProvider,
            StackAddResult.NoCommonSize -> false
            else -> true
        }

/** Whether it only tells what the launcher does now, and nothing about the widgets. */
private val StackAddResult.isTransient: Boolean
    get() =
        when (this) {
            StackAddResult.Locked,
            StackAddResult.TargetChanged,
            StackAddResult.StoreChanged,
            StackAddResult.UndoPending,
            StackAddResult.Busy,
            StackAddResult.Failed -> true
            else -> false
        }

/** Null if there is nothing to say. [spoken] is for screen readers. */
internal fun StackAddResult.message(context: Context, spoken: Boolean = false): String? =
    when (this) {
        StackAddResult.Allowed,
        StackAddResult.Done,
        StackAddResult.Cancelled -> null
        StackAddResult.Full -> context.getString(R.string.widget_stack_full)
        StackAddResult.OtherProfile -> context.getString(R.string.widget_stack_other_profile)
        StackAddResult.NotRestored,
        StackAddResult.Pending -> context.getString(R.string.widget_stack_not_ready)
        StackAddResult.Disabled,
        StackAddResult.UnknownProvider -> context.getString(R.string.widget_stack_unavailable)
        StackAddResult.Custom -> context.getString(R.string.widget_stack_unsupported)
        StackAddResult.NoCommonSize -> context.getString(R.string.widget_stack_no_common_size)
        is StackAddResult.WrongSize -> {
            val format =
                if (spoken) R.string.widget_accessible_dims_format else R.string.widget_dims_format
            context.getString(
                R.string.widget_stack_needs_size,
                context.getString(format, spanX, spanY),
            )
        }
        StackAddResult.Locked -> context.getString(R.string.lock_layout_is_on)
        StackAddResult.IdLimit -> context.getString(R.string.widget_stack_too_many)
        StackAddResult.Off,
        StackAddResult.TargetChanged,
        StackAddResult.StoreChanged,
        StackAddResult.UndoPending,
        StackAddResult.Busy,
        StackAddResult.Failed -> context.getString(R.string.layout_backup_error_failed)
    }

internal fun StackEditResult.message(context: Context): String? =
    when (this) {
        StackEditResult.DONE -> null
        StackEditResult.NO_ROOM -> context.getString(R.string.page_full)
        StackEditResult.REFUSED -> context.getString(R.string.layout_backup_error_failed)
    }

/** Checks widgets by themselves, for when the launcher is too busy to say more than that. */
internal class StackFit(private val launcher: Launcher) {
    private val providers =
        StackProviders(WidgetManagerHelper(launcher), LauncherWidgetReplaceHost(launcher)::isPaused)
    private val infos = mutableMapOf<Int, LauncherAppWidgetProviderInfo>()

    /** Whether [rows] can be in one stack at the place of [anchor]. */
    fun check(rows: List<LauncherAppWidgetInfo>, anchor: LauncherAppWidgetInfo): StackAddResult =
        if (rows.any(::isPending)) StackAddResult.Pending
        else providers.check(rows, listCache = infos, anchor = anchor)

    private fun isPending(row: LauncherAppWidgetInfo): Boolean {
        val view = launcher.workspace.getViewByItemId(row.id)
        return view is PendingAppWidgetHostView ||
            (view is WidgetStackView && view.children.any { it is PendingAppWidgetHostView })
    }
}

/** Whether the plain widget [item] can become a stack, if not at this moment. */
internal fun Launcher.canCreateStack(item: LauncherAppWidgetInfo): Boolean {
    val result = homePageActions.stackAdd.canAdd(item)
    return (if (result.isTransient) StackFit(this).check(listOf(item), item) else result).canChange
}

/** The widget in a row. The row can get another one later. */
internal data class StackRowKey(
    val id: Int,
    val widgetId: Int,
    val provider: ComponentName?,
    val user: UserHandle,
)

internal val LauncherAppWidgetInfo.stackKey
    get() = StackRowKey(id, appWidgetId, providerName, user)

private val LauncherAppWidgetHostView.stackRows: List<LauncherAppWidgetInfo>
    get() = (this as? WidgetStackView)?.members ?: listOfNotNull(tag as? LauncherAppWidgetInfo)

private val LauncherAppWidgetHostView.stackKeys
    get() = stackRows.map { it.stackKey }

/**
 * The place on the home screen that a sheet is for. [ids] are all its rows of [store], because the
 * first of them can leave the stack.
 */
class StackSheetState(val store: String, var ids: List<Int>) {

    /** A row that is taken out, from the request on. The sheet stays with the others. */
    internal var takenOut: Int? = null

    /** Whether an addition or the setup of a widget has yet to come back to the sheet. */
    internal var isAdding = false
    internal var isInSetup = false

    internal fun isAt(other: StackSheetState) = store == other.store && ids.any { it in other.ids }

    fun save() =
        Bundle().apply {
            putString(STORE, store)
            putIntArray(IDS, ids.toIntArray())
            takenOut?.let { putInt(TAKEN_OUT, it) }
        }

    companion object {
        private const val STORE = "store"
        private const val IDS = "ids"
        private const val TAKEN_OUT = "taken_out"

        fun restore(saved: Bundle) =
            StackSheetState(
                    saved.getString(STORE).orEmpty(),
                    saved.getIntArray(IDS)?.toList().orEmpty(),
                )
                .apply { if (saved.containsKey(TAKEN_OUT)) takenOut = saved.getInt(TAKEN_OUT) }
    }
}

/** What is at the place of a sheet now. */
internal class StackSheetContent(
    val isStack: Boolean,
    val rows: List<LauncherAppWidgetInfo>,
    /** The widget on the home screen, if there is more than one. */
    val shown: LauncherAppWidgetInfo?,
    /** Null if nothing can ever be added, and else why nothing can be added now. */
    val addition: StackAddResult?,
    /** Those that fit first. */
    val candidates: List<StackCandidate>,
)

/** What a row shows of the app and its widget, apart from the state of the stack. */
internal class WidgetLook(val name: CharSequence, val app: PackageItemInfo)

internal fun Context.loadWidgetLook(row: LauncherAppWidgetInfo): WidgetLook {
    val context = applicationContext
    val provider = row.providerName
    val app = WidgetsModel.newPendingItemInfo(context, provider, row.user)
    LauncherAppState.getInstance(context).iconCache.getTitleAndIconForApp(app, DEFAULT_LOOKUP_FLAG)
    val info = WidgetManagerHelper(context).getLauncherAppWidgetInfo(row.appWidgetId, provider)
    return WidgetLook(info?.label ?: row.contentDescription ?: app.title ?: "", app)
}

/**
 * Reads and changes the widgets at one place. All is on the main thread. The requests get the rows
 * that the user saw, and return false if the home screen has others by now or is locked.
 */
internal class WidgetStackEditor(
    private val launcher: Launcher,
    val state: StackSheetState,
    private val onEdited: (StackEditResult) -> Unit,
    /** Runs on the model thread. */
    val loadLook: (LauncherAppWidgetInfo) -> WidgetLook,
    private val modelExecutor: Executor = MODEL_EXECUTOR,
    private val mainExecutor: Executor = MAIN_EXECUTOR,
    /** Runs after the callback of an edit, which still holds the lock of the home screen. */
    private val post: (Runnable) -> Unit = { MAIN_EXECUTOR.handler.post(it) },
) {
    private val actions
        get() = launcher.homePageActions

    /** The request that runs. */
    private var request: Any? = null

    /** Whether [request] has not started, because an undo is stored first. */
    private var isWaiting = false

    val isRequesting: Boolean
        get() = request != null

    private val isLocked: Boolean
        get() =
            launcher.isDestroyed ||
                launcher.isWorkspaceLoading ||
                launcher.isStackEditing ||
                actions.stackAdd.isOpen

    val canEdit: Boolean
        get() = request == null && !isLocked

    /** Whether a row is on its way out, so that the others can be gone for a moment. */
    val isTakingOut: Boolean
        get() = state.takenOut != null && (request != null || launcher.isStackEditing)

    /** The stack, or the only widget that is left of it or that has yet to become one. */
    fun findView(): LauncherAppWidgetHostView? {
        if (launcher.model.modelDbController.openStoreName != state.store) return null
        val ids = state.ids.filter { it != state.takenOut }
        // Until its undo ends, the row is still stored as a member of the removed one.
        val survivor = launcher.undoDeleteController.singleSurvivor
        val plain = mutableMapOf<Int, LauncherAppWidgetHostView>()
        var stack: WidgetStackView? = null
        launcher.workspace.mapOverItems { info, view ->
            if (view is WidgetStackView) {
                if (view.storedMembers.any { it.id in ids }) stack = view
            } else if (
                view is LauncherAppWidgetHostView &&
                    info is LauncherAppWidgetInfo &&
                    (info.container == CONTAINER_DESKTOP || info === survivor)
            ) {
                plain[info.id] = view
            }
            stack != null
        }
        return stack ?: ids.firstNotNullOfOrNull(plain::get)
    }

    fun currentRows(): List<StackRowKey>? = findView()?.stackKeys

    fun read(): StackSheetContent? {
        val view = findView() ?: return null
        val stack = view as? WidgetStackView
        val target = view.tag as? LauncherAppWidgetInfo ?: return null
        val rows = view.stackRows
        val stored = (stack?.storedMembers ?: rows).map { it.id }
        val takenOut = state.takenOut
        if (takenOut != null && (takenOut !in stored || isBack(takenOut, stored))) {
            state.takenOut = null
        }
        state.ids = stored - setOfNotNull(state.takenOut)

        val result = actions.stackAdd.canAdd(target)
        val fit = if (result.isTransient) StackFit(launcher) else null
        val addition =
            when {
                fit == null -> result
                rows.size >= STACK_LIMIT -> StackAddResult.Full
                else -> fit.check(rows, target)
            }
        val candidates =
            if (addition == StackAddResult.Allowed) {
                actions.stackAdd
                    .pageWidgets(target)
                    .map {
                        if (fit == null) it
                        else it.copy(result = fit.check(rows + it.widget, target))
                    }
                    // Such a widget is about to change, and then the sheet is read again.
                    .filterNot { it.result.isTransient }
                    .sortedWith(CANDIDATE_ORDER)
            } else {
                emptyList()
            }
        return StackSheetContent(
            isStack = stack != null,
            rows = rows,
            shown = stack?.let { rows.getOrNull(it.shownIndex) },
            addition = addition.takeIf { it != StackAddResult.Off },
            candidates = candidates,
        )
    }

    /** Whether taking out [id] was refused, also if that was before the screen was recreated. */
    private fun isBack(id: Int, stored: List<Int>): Boolean {
        if (isTakingOut) return false
        val rows = launcher.model.stackRows(stored.first()).orEmpty()
        return rows.size > 1 && rows.any { it.id == id }
    }

    fun reorder(rows: List<StackRowKey>, order: List<Int>) =
        edit(rows) { view, done -> actions.reorderStack(view, order, done) }

    fun takeOut(rows: List<StackRowKey>, id: Int) =
        edit(rows) { view, done ->
            state.takenOut = id
            actions.takeOutStackMember(view, id) {
                if (it != StackEditResult.DONE) state.takenOut = null
                done(it)
            }
        }

    fun remove(rows: List<StackRowKey>, id: Int) =
        edit(rows) { view, done -> actions.removeStackMember(view, id, done) }

    private fun edit(
        rows: List<StackRowKey>,
        start: (WidgetStackView, (StackEditResult) -> Unit) -> Unit,
    ): Boolean =
        request(rows, StackEditResult.REFUSED, onEdited) { view, done ->
            if (view is WidgetStackView) start(view, done) else done(StackEditResult.REFUSED)
        }

    fun addFromPicker(rows: List<StackRowKey>) = add(rows) { actions.stackAdd.addFromPicker(it) }

    fun addFromPage(rows: List<StackRowKey>, widget: LauncherAppWidgetInfo) =
        add(rows) { actions.stackAdd.addFromPage(it, widget) }

    /** The end does not come back here, but to the sheet that is open by then. */
    private fun add(rows: List<StackRowKey>, start: (LauncherAppWidgetInfo) -> Unit): Boolean {
        if (!canEdit) return false
        // Before it starts, because the sheet can be saved while an undo is stored.
        state.isAdding = true
        val isStarted =
            request<StackAddResult>(
                rows,
                StackAddResult.TargetChanged,
                { launcher.endStackAddition(state, it) },
            ) { view, _ ->
                start(view.tag as LauncherAppWidgetInfo)
            }
        if (!isStarted) state.isAdding = false
        return isStarted
    }

    fun onAdditionEnded() {
        if (!state.isAdding || isWaiting) return
        state.isAdding = false
        request = null
    }

    /**
     * Runs [start] once a removal that waits for undo is stored, because that can change the rows.
     */
    private fun <T> request(
        rows: List<StackRowKey>,
        refused: T,
        onEnd: (T) -> Unit,
        start: (LauncherAppWidgetHostView, (T) -> Unit) -> Unit,
    ): Boolean {
        if (!canEdit || currentRows() != rows) return false
        val token = Any()
        request = token
        val done = { result: T ->
            post {
                if (request === token) {
                    request = null
                    onEnd(result)
                }
            }
        }
        val undo = launcher.undoDeleteController
        fun attempt(action: () -> Unit) {
            try {
                action()
            } catch (e: RuntimeException) {
                Log.e(TAG, "Unable to change the stack", e)
                isWaiting = false
                done(refused)
            }
        }
        fun begin() {
            // The sheet was closed in the meantime.
            if (request !== token) return
            isWaiting = false
            if (launcher.isDestroyed) return done(refused)
            val view = findView()?.takeIf { it.stackKeys == rows }
            if (view == null || undo.hasPending() || isLocked) done(refused) else start(view, done)
        }
        attempt {
            if (undo.hasPending()) {
                isWaiting = true
                AbstractFloatingView.closeOpenViews(
                    launcher,
                    false,
                    AbstractFloatingView.TYPE_SNACKBAR,
                )
                undo.commit()
                // What the model tells about it comes back before this.
                modelExecutor.execute { mainExecutor.execute { attempt(::begin) } }
            } else {
                begin()
            }
        }
        return true
    }

    /** Gives up a request that has not started. */
    fun cancel() {
        if (isWaiting) request = null
        isWaiting = false
    }

    fun openSettings(key: StackRowKey): Boolean {
        if (!canEdit) return false
        val row = findView()?.stackRows?.find { it.stackKey == key }
        if (row?.isReconfigurable != true) return false
        state.isInSetup = true
        AppWidgetSystemShortcuts.openSettings(launcher, row.appWidgetId, row)
        return true
    }

    private companion object {
        const val TAG = "WidgetStackEditor"
        val CANDIDATE_ORDER =
            compareBy<StackCandidate>(
                { it.isPossible.not() },
                { it.widget.screenId },
                { it.widget.cellY },
                { it.widget.cellX },
            )
    }
}

internal val StackCandidate.isPossible
    get() = result == StackAddResult.Allowed
