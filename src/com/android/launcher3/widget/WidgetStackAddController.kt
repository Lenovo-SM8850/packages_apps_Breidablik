// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.app.Activity.RESULT_OK
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import androidx.annotation.MainThread
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_STACK_BIND
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_STACK_CONFIGURE
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_STACK_PICK
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_WIDGETS_TRAY
import com.android.launcher3.endStackAddition
import com.android.launcher3.model.ModelWriter
import com.android.launcher3.model.STACK_LIMIT
import com.android.launcher3.model.StackAddResult
import com.android.launcher3.model.StackAddResult.*
import com.android.launcher3.model.StackAddition
import com.android.launcher3.model.StackProviders
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.stackPlace
import com.android.launcher3.releaseStackEdit
import com.android.launcher3.stackEditBusy
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.widgetpicker.WidgetPickerConfig
import java.util.concurrent.Executor

data class StackCandidate(val widget: LauncherAppWidgetInfo, val result: StackAddResult)

/**
 * One outstanding request per launcher. Only the target and the external step survive recreation.
 */
@MainThread
class WidgetStackAddController
internal constructor(
    private val launcher: Launcher,
    private val modelExecutor: Executor,
    private val mainExecutor: Executor,
    private val prefs: () -> LauncherPrefs,
    private val canStart: () -> Boolean,
    private val host: WidgetReplaceController.Host = LauncherWidgetReplaceHost(launcher),
    helper: () -> WidgetManagerHelper = { WidgetManagerHelper(launcher) },
) {
    private val providers by lazy { StackProviders(helper(), host::isPaused) }
    private val db
        get() = launcher.model.modelDbController

    private val holder
        get() = checkNotNull(launcher.appWidgetHolder)

    private var request: Request? = null
    val isOpen
        get() = request != null

    private class Request(
        val target: Bundle,
        var step: Int = REQUEST_STACK_PICK,
        var provider: ComponentName? = null,
        var widgetId: Int = -1,
    ) {
        val place
            get() =
                StackSheetState(
                    target.getString("store").orEmpty(),
                    target.getIntArray("rows")?.toList().orEmpty(),
                )
    }

    private fun rows(target: LauncherAppWidgetInfo): List<LauncherAppWidgetInfo>? {
        if (target.id <= 0 || target.container != CONTAINER_DESKTOP) return null
        val view =
            launcher.workspace.getViewByItemId(target.id) as? LauncherAppWidgetHostView
                ?: return null
        if (view.tag !== target) return null
        val rows = launcher.model.stackRows(target.id) ?: return null
        if (rows.firstOrNull() !== target) return null
        if (view is WidgetStackView) {
            if (view.members != rows) return null
        } else if (rows.size != 1) return null
        return rows
    }

    private fun pending(row: LauncherAppWidgetInfo): Boolean {
        val view = launcher.workspace.getViewByItemId(row.id)
        return view is PendingAppWidgetHostView ||
            (view is WidgetStackView &&
                (0 until view.childCount).any { view.getChildAt(it) is PendingAppWidgetHostView })
    }

    fun canAdd(target: LauncherAppWidgetInfo): StackAddResult {
        if (!prefs().get(LauncherPrefs.WIDGET_STACKS)) return Off
        if (launcher.model.stackEditPending || launcher.dragController?.isDragging == true)
            return Busy
        if (launcher.undoDeleteController.hasPending()) return UndoPending
        if (isOpen || launcher.widgetReplaceController.blocksAddition(host.pendingId)) return Busy
        if (!canStart()) return TargetChanged
        val rows = rows(target) ?: return TargetChanged
        if (rows.size >= STACK_LIMIT) return Full
        if (pending(target)) return Pending
        return providers.check(rows)
    }

    private fun candidate(
        rows: List<LauncherAppWidgetInfo>,
        widget: LauncherAppWidgetInfo,
        listCache: MutableMap<Int, LauncherAppWidgetProviderInfo>? = null,
    ): StackAddResult {
        if (widget in rows || rows(widget)?.size != 1) return TargetChanged
        if (pending(widget)) return Pending
        return providers.check(rows + widget, listCache = listCache)
    }

    fun pageWidgets(target: LauncherAppWidgetInfo): List<StackCandidate> {
        val base = canAdd(target)
        val rows = rows(target)
        val items = mutableListOf<StackCandidate>()
        // Resolve the shared target once per list, never reuse its providers for a write.
        val cache = mutableMapOf<Int, LauncherAppWidgetProviderInfo>()
        launcher.workspace.mapOverItems { info, view ->
            if (
                info is LauncherAppWidgetInfo &&
                    info.id != target.id &&
                    info.container == CONTAINER_DESKTOP &&
                    view !is WidgetStackView
            ) {
                val result =
                    when {
                        base != Allowed -> base
                        rows == null -> TargetChanged
                        else -> candidate(rows, info, cache)
                    }
                items.add(StackCandidate(info, result))
            }
            false
        }
        return items
    }

    // WidgetStackRestore hears how both end, also if the launcher was recreated in the meantime.
    fun addFromPage(target: LauncherAppWidgetInfo, widget: LauncherAppWidgetInfo) =
        start(target, widget)

    fun addFromPicker(target: LauncherAppWidgetInfo) = start(target, null)

    private fun start(target: LauncherAppWidgetInfo, widget: LauncherAppWidgetInfo?) {
        if (launcher.isDestroyed) return
        val store = host.store
        fun done(result: StackAddResult) =
            launcher.endStackAddition(StackSheetState(store, listOf(target.id)), result)
        if (!prefs().get(LauncherPrefs.WIDGET_STACKS)) return done(Off)
        fun begin() {
            if (launcher.isDestroyed) return done(TargetChanged)
            if (host.store != store) return done(StoreChanged)
            val result = canAdd(target)
            if (result != Allowed) return done(result)
            val rows = rows(target) ?: return done(TargetChanged)
            if (widget != null) {
                val status = candidate(rows, widget)
                if (status != Allowed) return done(status)
            }
            if (launcher.stackEditBusy()) return done(Busy)
            launcher.widgetReplaceController.finishUndoForAddition()
            val snapshot =
                Bundle().apply {
                    putString("store", store)
                    putParcelable("user", target.user)
                    putIntArray("rows", rows.map { it.id }.toIntArray())
                    putIntArray("ids", rows.map { it.appWidgetId }.toIntArray())
                    putParcelableArrayList("providers", ArrayList(rows.map { it.providerName }))
                    putIntArray("place", target.stackPlace().toIntArray())
                }
            val open = Request(snapshot)
            request = open
            try {
                if (widget != null) submit(open, rows, widget)
                else {
                    val users = launcher.getSystemService(UserManager::class.java)!!.userProfiles
                    val intent =
                        Intent(Intent.ACTION_PICK)
                            .setPackage(launcher.packageName)
                            .putExtra(
                                WidgetPickerConfig.EXTRA_REPLACE_ITEM_ID,
                                WidgetPickerConfig.STACK_PICK,
                            )
                            .putIntegerArrayListExtra(
                                "filtered_user_ids",
                                ArrayList(
                                    users.filterNot { it == target.user }.map { it.identifier }
                                ),
                            )
                    launcher.startActivityForResult(intent, REQUEST_STACK_PICK)
                }
            } catch (e: RuntimeException) {
                if (request !== open) throw e
                finish(open, Failed)
            }
        }
        val undo = launcher.undoDeleteController
        if (undo.hasPending()) {
            undo.commit()
            modelExecutor.execute { mainExecutor.execute { begin() } }
        } else begin()
    }

    fun onActivityResult(code: Int, result: Int, data: Intent?): Boolean {
        if (
            code != REQUEST_STACK_PICK &&
                code != REQUEST_STACK_BIND &&
                code != REQUEST_STACK_CONFIGURE
        )
            return false
        val open = request ?: return true
        if (open.step != code) return true
        if (
            result != RESULT_OK ||
                data?.getBooleanExtra(WidgetPickerConfig.EXTRA_IS_PENDING_WIDGET_DRAG, false) ==
                    true
        ) {
            finish(open, Cancelled)
            return true
        }
        if (code == REQUEST_STACK_PICK) {
            open.provider =
                data?.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
            if (open.provider == null) {
                finish(open, UnknownProvider)
                return true
            }
            if (
                data?.getParcelableExtra(Intent.EXTRA_USER, UserHandle::class.java) !=
                    open.target.getParcelable("user", UserHandle::class.java)
            ) {
                finish(open, OtherProfile)
                return true
            }
        }
        // Quickstep cancels activities started before the resume of the previous step.
        open.step = -code
        resume(open)
        return true
    }

    private fun resume(open: Request, retries: Int = BIND_RETRIES) {
        host.runWhenBackHome {
            if (request !== open || launcher.isDestroyed) return@runWhenBackHome
            try {
                // The first resume after recreation can precede even the first bound page.
                if (launcher.isWorkspaceLoading || !launcher.model.isModelLoaded()) {
                    if (retries == 0)
                        finish(open, if (host.isEditAllowed) TargetChanged else Locked)
                    else
                        MAIN_EXECUTOR.handler.postDelayed(
                            { if (request === open) resume(open, retries - 1) },
                            BIND_RETRY_MS,
                        )
                } else advance(open)
            } catch (_: RuntimeException) {
                finish(open, Failed)
            }
        }
    }

    private fun advance(open: Request) {
        val target = open.target
        if (!prefs().get(LauncherPrefs.WIDGET_STACKS)) return finish(open, Off)
        if (!host.isEditAllowed) return finish(open, Locked)
        if (host.store != target.getString("store")) return finish(open, StoreChanged)
        if (launcher.undoDeleteController.hasPending()) return finish(open, UndoPending)
        val ids = checkNotNull(target.getIntArray("rows"))
        val row = host.findWidget(ids.first()) ?: return finish(open, TargetChanged)
        val rows = rows(row) ?: return finish(open, TargetChanged)
        if (
            row.user != target.getParcelable("user", UserHandle::class.java) ||
                rows.map { it.id } != ids.toList() ||
                rows.map { it.appWidgetId } != target.getIntArray("ids")?.toList() ||
                rows.map { it.providerName } !=
                    target.getParcelableArrayList("providers", ComponentName::class.java) ||
                row.stackPlace() != target.getIntArray("place")?.toList()
        )
            return finish(open, TargetChanged)
        if (pending(row)) return finish(open, Pending)
        val name = checkNotNull(open.provider)
        if (name.packageName == LauncherAppWidgetProviderInfo.CUSTOM_WIDGET_PACKAGE)
            return finish(open, Custom)
        val picking = open.step == -REQUEST_STACK_PICK
        val provider =
            if (picking) providers.helper.findProvider(name, row.user)
            else host.boundProvider(open.widgetId, name)
        if (provider == null || provider.provider != name) return finish(open, UnknownProvider)
        val status = providers.check(rows, provider)
        if (status != Allowed) return finish(open, status)
        if (picking) {
            val allocation = db.allocateStackWidgetId(holder)
            allocation.refusal?.let {
                return finish(open, it)
            }
            open.widgetId = allocation.id
            if (!host.bind(open.widgetId, provider, row.spanX, row.spanY)) {
                open.step = REQUEST_STACK_BIND
                holder.startBindFlow(launcher, open.widgetId, provider, REQUEST_STACK_BIND)
                return
            }
        } else {
            if (host.pendingId != open.widgetId) return finish(open, TargetChanged)
            if (open.step == -REQUEST_STACK_BIND)
                host.updateSize(open.widgetId, row.spanX, row.spanY)
        }
        if (
            open.step != -REQUEST_STACK_CONFIGURE && WidgetAddFlowHandler(provider).needsConfigure()
        ) {
            open.step = REQUEST_STACK_CONFIGURE
            holder.startConfigActivity(launcher, open.widgetId, REQUEST_STACK_CONFIGURE)
            return
        }
        val widget =
            LauncherAppWidgetInfo(open.widgetId, provider).apply {
                user = provider.profile
                sourceContainer = CONTAINER_WIDGETS_TRAY
                screenId = row.screenId
                spanX = row.spanX
                spanY = row.spanY
                minSpanX = provider.minSpanX
                minSpanY = provider.minSpanY
            }
        submit(open, rows, widget)
    }

    private fun submit(
        open: Request,
        rows: List<LauncherAppWidgetInfo>,
        widget: LauncherAppWidgetInfo,
    ) {
        if (launcher.stackEditBusy()) return finish(open, Busy)
        val writer = launcher.modelWriter as? ModelWriter ?: return finish(open, Failed)
        val store = checkNotNull(open.target.getString("store"))
        val addition = StackAddition(rows, widget, store, providers, prefs(), writer.resizeGuard())
        open.step = COMMIT
        val model = launcher.model
        model.stackEditPending = true
        try {
            writer.scheduleTransaction<StackAddResult>({ success, result ->
                val status = if (success && result != null) result else Failed
                mainExecutor.completeOn(MAIN_EXECUTOR) { finish(open, status) }
            }) {
                (it as ModelWriter.TransactionContextImpl).addToStack(addition)
            }
        } catch (e: RuntimeException) {
            if (request !== open) throw e
            finish(open, Failed)
        }
    }

    // A rejected callback must not strand the model lock or an allocated id.
    private fun Executor.completeOn(fallback: Executor, action: () -> Unit) {
        var started = false
        try {
            execute {
                started = true
                action()
            }
        } catch (e: RuntimeException) {
            if (started || this === fallback) throw e
            fallback.execute(action)
        }
    }

    private fun finish(open: Request, result: StackAddResult) {
        if (request !== open) return
        request = null
        fun release() {
            if (open.step == COMMIT) launcher.releaseStackEdit()
        }
        fun deliver() {
            try {
                launcher.endStackAddition(open.place, result)
                if (result == Done && open.widgetId <= 0 && !launcher.isDestroyed) {
                    host.removeEmptyPages()
                }
            } finally {
                release()
            }
        }
        val id = open.widgetId
        if (id <= 0 || result == Done) return deliver()
        try {
            val controller = db
            val owner = holder
            controller.retirePendingWidgetId(id)
            modelExecutor.completeOn(MODEL_EXECUTOR) {
                controller.releaseWidgetId(id) { owner.deleteAppWidgetId(id) }
                mainExecutor.completeOn(MAIN_EXECUTOR) { deliver() }
            }
        } catch (e: RuntimeException) {
            deliver()
            throw e
        }
    }

    fun save(state: Bundle) {
        val open = request ?: return
        if (open.step == COMMIT) return
        state.putBundle(
            KEY,
            Bundle(open.target).apply {
                putInt("step", open.step)
                putInt("allocated", open.widgetId)
                putParcelable("provider", open.provider)
            },
        )
    }

    /** False leaves orphan cleanup to the normal replacement restore path. */
    fun restore(state: Bundle?): Boolean {
        val saved = state?.getBundle(KEY) ?: return false
        val id = saved.getInt("allocated", -1)
        if (id != host.pendingId) return false
        val open =
            Request(
                saved,
                saved.getInt("step"),
                saved.getParcelable("provider", ComponentName::class.java),
                id,
            )
        request = open
        if (open.step < 0) resume(open)
        return true
    }

    fun onDestroy() {
        val open = request ?: return
        if (open.step == COMMIT) return
        if (launcher.isFinishing) finish(open, Cancelled) else request = null
    }

    private companion object {
        const val KEY = "launcher.stack_add"
        const val COMMIT = 0
        const val BIND_RETRY_MS = 100L
        const val BIND_RETRIES = 100
    }
}
