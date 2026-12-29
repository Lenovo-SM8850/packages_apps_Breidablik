/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import android.app.Activity.RESULT_OK
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID
import android.content.ComponentName
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import android.util.Pair
import android.view.View
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_REPLACE_BIND
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_REPLACE_CONFIGURE
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.R
import com.android.launcher3.ShortcutAndWidgetContainer
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.config.FeatureFlags.FOLDABLE_SINGLE_PAGE
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.model.WidgetSwap
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.IntSet
import com.android.launcher3.views.Snackbar
import com.android.launcher3.widget.custom.CustomWidgetManager

/**
 * Puts a new widget in the place of an old one. The old widget stays as it is until the new one is
 * allowed and set up. Then one transaction exchanges the rows, and undo is the same the other way
 * round, so the database always has exactly one of them. The widget id without a row is in
 * [LauncherPrefs.PENDING_WIDGET_ID].
 */
class WidgetReplaceController(private val host: Host) {

    private enum class Stage {
        BIND,
        /** Waits for the home screen before the setup screen is started. */
        READY,
        CONFIGURE,
        COMMIT,
    }

    private class Request(
        val store: String,
        val oldItemId: Int,
        val oldWidgetId: Int,
        val oldUser: UserHandle,
        val newWidgetId: Int,
        val provider: ComponentName,
        val sourceContainer: Int,
        var stage: Stage,
    )

    /** [keptId] is the id of the old widget, or -1 if there is none to release. */
    private class Undo(
        val store: String,
        val old: LauncherAppWidgetInfo,
        val oldCells: Cells,
        val new: LauncherAppWidgetInfo,
        val keptId: Int,
    )

    private var request: Request? = null
    private var undo: Undo? = null
    private var isUndoing = false
    private var showAfterBinding = false

    /** The number of the message on the screen. The callbacks of older ones do nothing. */
    private var message = 0

    /** Whether the workspace must not change now. */
    val isOpen: Boolean
        get() = request != null || isUndoing

    /**
     * Replaces the widget with the item id [oldItemId] by [info].
     *
     * @return false if nothing was started
     */
    fun start(oldItemId: Int, info: PendingAddWidgetInfo, sourceContainer: Int): Boolean {
        if (isOpen) return false
        val old = if (host.canStart()) host.findWidget(oldItemId) else null
        if (old == null) {
            host.showFailure()
            return false
        }
        val provider = info.info
        endUndo()
        host.finishOtherUndo()

        val newId =
            if (host.isPaused(provider.profile)) INVALID_APPWIDGET_ID else host.allocateId(provider)
        if (newId == INVALID_APPWIDGET_ID) {
            host.showFailure()
            return false
        }
        val next =
            Request(
                host.store,
                oldItemId,
                old.appWidgetId,
                old.user,
                newId,
                provider.provider,
                sourceContainer,
                Stage.BIND,
            )
        request = next
        val (spanX, spanY) = sizeFor(next.store, old, provider)
        if (host.bind(newId, provider, spanX, spanY)) configure(next, provider)
        else host.startBind(newId, provider)
        return true
    }

    /** @return whether the result belongs to this class */
    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        val stage =
            when (requestCode) {
                REQUEST_REPLACE_BIND -> Stage.BIND
                REQUEST_REPLACE_CONFIGURE -> Stage.CONFIGURE
                else -> return false
            }
        val open = request
        if (open == null || open.stage != stage) return true
        if (resultCode != RESULT_OK) {
            cancel(open)
            return true
        }
        val old = host.findWidget(open.oldItemId)
        val provider = host.boundProvider(open.newWidgetId, open.provider)
        if (old == null || provider == null || provider.provider != open.provider) {
            fail(open)
        } else if (stage == Stage.BIND) {
            val (spanX, spanY) = sizeFor(open.store, old, provider)
            // The permission dialog binds without options.
            host.updateSize(open.newWidgetId, spanX, spanY)
            configure(open, provider)
        } else {
            commit(open, provider)
        }
        return true
    }

    private fun configure(open: Request, provider: LauncherAppWidgetProviderInfo) {
        if (WidgetAddFlowHandler(provider).needsConfigure()) {
            open.stage = Stage.READY
            startConfigure(open)
        } else {
            commit(open, provider)
        }
    }

    /** The home screen cancels what is started while it comes back from the permission dialog. */
    private fun startConfigure(open: Request) =
        host.runWhenBackHome {
            if (request === open) {
                open.stage = Stage.CONFIGURE
                host.startConfigure(open.newWidgetId)
            }
        }

    private fun sizeFor(
        store: String,
        old: ItemInfo,
        provider: LauncherAppWidgetProviderInfo,
    ): kotlin.Pair<Int, Int> = sizeFor(host.placement(store), old, provider)

    private fun sizeFor(
        placement: WidgetReplacePlacement,
        old: ItemInfo,
        provider: LauncherAppWidgetProviderInfo,
    ): kotlin.Pair<Int, Int> =
        placement.size(
            old.spanX,
            old.spanY,
            SpanLimits.horizontal(provider),
            SpanLimits.vertical(provider),
        )

    private fun cancel(open: Request) {
        request = null
        host.retire(open.newWidgetId)
        host.release(open.newWidgetId)
    }

    private fun fail(open: Request) {
        cancel(open)
        if (!host.isDestroyed) host.showFailure()
    }

    private fun commit(open: Request, provider: LauncherAppWidgetProviderInfo) {
        open.stage = Stage.COMMIT
        val old = host.findWidget(open.oldItemId)
        if (
            old == null ||
                old.appWidgetId != open.oldWidgetId ||
                old.user != open.oldUser ||
                host.store != open.store ||
                !host.isEditAllowed
        ) {
            fail(open)
            return
        }
        host.finishOtherUndo()

        val new = LauncherAppWidgetInfo(open.newWidgetId, provider)
        new.user = provider.profile
        new.minSpanX = provider.minSpanX
        new.minSpanY = provider.minSpanY
        new.sourceContainer = open.sourceContainer
        val keptId = if (old.isCustomWidget || !old.isWidgetIdAllocated) -1 else old.appWidgetId
        val shownPages = host.shownPages
        val isTwoPanels = host.isTwoPanels
        val placement = host.placement(open.store)
        lateinit var oldCells: Cells
        val swap =
            WidgetSwap(open.store, removed = old, mustExist = true, added = new) { row, desktop ->
                checkNotNull(row)
                oldCells = Cells(row.screenId, row.cellX, row.cellY, row.spanX, row.spanY)
                val (spanX, spanY) = sizeFor(placement, row, provider)
                val pages = desktop.withPages(shownPages, isTwoPanels)
                new.moveTo(placement.place(oldCells, spanX, spanY, pages))
                if (WorkspaceFreeMode.isFreeDb(open.store)) {
                    new.freeX = row.freeX
                    new.freeY = row.freeY
                    new.freeScale = row.freeScale
                    new.freeRotation = row.freeRotation
                    new.rank = row.rank
                }
            }
        host.swap(swap) { result ->
            // On the model thread, before a load can look for ids without a row.
            if (result == WidgetSwap.Result.DONE) host.setPendingId(keptId)
            host.runOnMain {
                if (result == WidgetSwap.Result.DONE) {
                    request = null
                    undo = Undo(open.store, old, oldCells, new, keptId)
                    onReplaced(old, new)
                } else {
                    fail(open)
                }
            }
        }
    }

    private fun ItemInfo.moveTo(cells: Cells) {
        container = CONTAINER_DESKTOP
        screenId = cells.page
        cellX = cells.x
        cellY = cells.y
        spanX = cells.spanX
        spanY = cells.spanY
    }

    private fun onReplaced(old: LauncherAppWidgetInfo, new: LauncherAppWidgetInfo) {
        if (host.isDestroyed) {
            endUndo()
        } else if (host.show(old, new)) {
            showMessage(hasFailed = false)
        } else {
            showAfterBinding = true
            host.reload(new.screenId)
        }
    }

    private fun showMessage(hasFailed: Boolean) {
        val open = undo ?: return
        val shown = ++message
        val text =
            when {
                hasFailed -> R.string.replace_widget_failed
                open.new.screenId != open.oldCells.page -> R.string.replace_widget_moved
                else -> R.string.replace_widget_done
            }
        host.showUndo(
            text,
            onDismissed = { if (shown == message) endUndo() },
            onUndo = { if (shown == message) startUndo() },
        )
    }

    private fun startUndo() {
        val open = undo ?: return
        message++
        isUndoing = true
        host.finishOtherUndo()
        val old = open.old
        val shownPages = host.shownPages
        val isTwoPanels = host.isTwoPanels
        val placement = host.placement(open.store)
        val swap =
            WidgetSwap(open.store, removed = open.new, mustExist = false, added = old) { _, desktop
                ->
                val cells = open.oldCells
                val pages = desktop.withPages(shownPages, isTwoPanels)
                old.moveTo(placement.place(cells, cells.spanX, cells.spanY, pages))
            }
        host.swap(swap) { result ->
            if (result == WidgetSwap.Result.DONE) {
                host.setPendingId(open.new.appWidgetId)
                host.retire(open.new.appWidgetId)
                host.release(open.new.appWidgetId)
            }
            host.runOnMain { onUndone(result) }
        }
    }

    private fun onUndone(result: WidgetSwap.Result) {
        val open = undo
        isUndoing = false
        if (result == WidgetSwap.Result.DONE) {
            undo = null
            showAfterBinding = false
            if (open != null && !host.isDestroyed) host.reload(open.old.screenId)
        } else if (host.isDestroyed) {
            endUndo()
        } else if (result == WidgetSwap.Result.FAILED) {
            // Nothing was written, so the old widget can still come back.
            showMessage(hasFailed = true)
        } else {
            endUndo()
            host.showFailure()
        }
    }

    internal fun blocksAddition(pendingId: Int) =
        isOpen || (pendingId > 0 && undo?.keptId != pendingId)

    /** Dismiss only after the requested addition has passed its preflight checks. */
    internal fun finishUndoForAddition() {
        if (undo == null || isUndoing) return
        endUndo()
        host.finishOtherUndo()
    }

    /** Gives up the offer to undo, and with it the old widget. */
    private fun endUndo() {
        val open = undo ?: return
        undo = null
        message++
        showAfterBinding = false
        host.retire(open.keptId)
        host.release(open.keptId)
        host.removeEmptyPages()
    }

    /** The views are about to go, and the message with them. */
    fun onBindingStarted() {
        if (undo == null || isUndoing) return
        message++
        showAfterBinding = true
    }

    fun onBindingFinished() {
        if (!showAfterBinding) return
        showAfterBinding = false
        if (!isUndoing) showMessage(hasFailed = false)
    }

    fun onDestroy() {
        if (!isUndoing) endUndo()
    }

    fun save(state: Bundle) {
        val open = request ?: return
        // A transaction that has begun ends without the activity.
        if (open.stage == Stage.COMMIT) return
        state.putBundle(
            KEY_REQUEST,
            Bundle().apply {
                putString(KEY_STORE, open.store)
                putInt(KEY_OLD_ITEM, open.oldItemId)
                putInt(KEY_OLD_WIDGET, open.oldWidgetId)
                putParcelable(KEY_OLD_USER, open.oldUser)
                putInt(KEY_NEW_WIDGET, open.newWidgetId)
                putParcelable(KEY_PROVIDER, open.provider)
                putInt(KEY_SOURCE, open.sourceContainer)
                putString(KEY_STAGE, open.stage.name)
            },
        )
    }

    /** Continues the request in [state], or releases the id that an ended process left. */
    fun restore(state: Bundle?) {
        val pendingId = host.pendingId
        val saved = state?.getBundle(KEY_REQUEST)?.let(::read)
        // Without the key, the ghost cleanup may have deleted the id already.
        if (
            saved != null &&
                (saved.newWidgetId == pendingId ||
                    saved.newWidgetId <= LauncherAppWidgetInfo.CUSTOM_WIDGET_ID)
        ) {
            request = saved
            if (saved.stage == Stage.READY) startConfigure(saved)
        } else {
            host.release(pendingId)
        }
    }

    @Suppress("DEPRECATION")
    private fun read(saved: Bundle): Request? {
        return Request(
            saved.getString(KEY_STORE) ?: return null,
            saved.getInt(KEY_OLD_ITEM),
            saved.getInt(KEY_OLD_WIDGET),
            saved.getParcelable<UserHandle>(KEY_OLD_USER) ?: return null,
            saved.getInt(KEY_NEW_WIDGET),
            saved.getParcelable<ComponentName>(KEY_PROVIDER) ?: return null,
            saved.getInt(KEY_SOURCE),
            Stage.valueOf(saved.getString(KEY_STAGE) ?: return null),
        )
    }

    /** What the controller needs from the launcher. */
    interface Host {
        /** The name of the open store. */
        val store: String
        val isDestroyed: Boolean
        val isEditAllowed: Boolean
        val isTwoPanels: Boolean
        /** The ids of the pages on the screen. */
        val shownPages: Set<Int>
        val pendingId: Int

        fun canStart(): Boolean

        fun isPaused(user: UserHandle): Boolean

        /** The widget with this item id, if it is on a page. */
        fun findWidget(itemId: Int): LauncherAppWidgetInfo?

        fun placement(store: String): WidgetReplacePlacement

        /** Returns a new id, which is the pending one from now on. */
        fun allocateId(provider: LauncherAppWidgetProviderInfo): Int

        fun setPendingId(id: Int)

        /** The request or offer has ended. A queued release no longer needs the pending slot. */
        fun retire(id: Int) {}

        /** Deletes the widget id unless a store has it. Ids that are not from the host stay. */
        fun release(id: Int)

        fun bind(id: Int, provider: LauncherAppWidgetProviderInfo, spanX: Int, spanY: Int): Boolean

        fun startBind(id: Int, provider: LauncherAppWidgetProviderInfo)

        fun startConfigure(id: Int)

        fun updateSize(id: Int, spanX: Int, spanY: Int)

        fun boundProvider(id: Int, provider: ComponentName): LauncherAppWidgetProviderInfo?

        /** Writes a deletion that still waits for its undo message to close. */
        fun finishOtherUndo()

        /** [onComplete] runs on the model thread. */
        fun swap(swap: WidgetSwap, onComplete: (WidgetSwap.Result) -> Unit)

        fun runOnMain(action: () -> Unit)

        /** Runs [action] once an activity can be started for a result. */
        fun runWhenBackHome(action: () -> Unit)

        /** Exchanges the views, or returns false if only a reload can do it. */
        fun show(old: LauncherAppWidgetInfo, new: LauncherAppWidgetInfo): Boolean

        /** Loads the model again and stays on [page]. */
        fun reload(page: Int)

        fun removeEmptyPages()

        fun showUndo(text: Int, onDismissed: () -> Unit, onUndo: () -> Unit)

        fun showFailure()
    }

    private companion object {
        const val KEY_REQUEST = "launcher.replace_widget"
        const val KEY_STORE = "store"
        const val KEY_OLD_ITEM = "old_item"
        const val KEY_OLD_WIDGET = "old_widget"
        const val KEY_OLD_USER = "old_user"
        const val KEY_NEW_WIDGET = "new_widget"
        const val KEY_PROVIDER = "provider"
        const val KEY_SOURCE = "source"
        const val KEY_STAGE = "stage"
    }
}

/** Connects [WidgetReplaceController] to the launcher. */
class LauncherWidgetReplaceHost(private val launcher: Launcher) : WidgetReplaceController.Host {

    private val controller
        get() = launcher.model.modelDbController

    private val widgetHolder
        get() = checkNotNull(launcher.appWidgetHolder)

    private val workspace
        get() = launcher.workspace

    override val store: String
        get() = controller.openStoreName

    override val isDestroyed: Boolean
        get() = launcher.isDestroyed

    override val isEditAllowed: Boolean
        get() = Utilities.isWorkspaceEditAllowed(launcher)

    override val isTwoPanels: Boolean
        get() = launcher.deviceProfile.deviceProperties.isTwoPanels

    override val shownPages: Set<Int>
        get() = workspace.screenOrder.toArray().filter { it >= 0 }.toSet()

    override val pendingId: Int
        get() = controller.activePendingWidgetId

    override fun canStart(): Boolean =
        launcher.isInState(NORMAL) &&
            !launcher.isWorkspaceLocked &&
            launcher.model.isModelLoaded() &&
            isEditAllowed

    override fun isPaused(user: UserHandle): Boolean =
        launcher.getSystemService(UserManager::class.java)!!.isQuietModeEnabled(user)

    override fun findWidget(itemId: Int): LauncherAppWidgetInfo? =
        (workspace.getViewByItemId(itemId)?.tag as? LauncherAppWidgetInfo)?.takeIf {
            it.container == CONTAINER_DESKTOP
        }

    override fun placement(store: String): WidgetReplacePlacement {
        val idp = launcher.deviceProfile.inv
        return WidgetReplacePlacement(
            idp.numColumns,
            idp.numRows,
            Utilities.firstPagePinnedItemEnabled(launcher),
            WorkspaceFreeMode.isFreeDb(store),
        )
    }

    override fun allocateId(provider: LauncherAppWidgetProviderInfo): Int =
        if (provider.isCustomWidget) {
            if (pendingId > 0) INVALID_APPWIDGET_ID
            else
                CustomWidgetManager.INSTANCE.get(launcher)
                    .allocateCustomAppWidgetId(provider.provider)
        } else {
            controller.allocatePendingWidgetId { widgetHolder.allocateAppWidgetId() }
        }

    override fun setPendingId(id: Int) = controller.setPendingWidgetId(id)

    override fun retire(id: Int) = controller.retirePendingWidgetId(id)

    override fun release(id: Int) {
        if (id <= 0) return
        val holder = widgetHolder
        val db = controller
        MODEL_EXECUTOR.execute { db.releaseWidgetId(id) { holder.deleteAppWidgetId(id) } }
    }

    private fun sizeOptions(spanX: Int, spanY: Int): Bundle =
        launcher.appComponent.widgetSizeHandler.getWidgetSizeOptions(spanX, spanY)

    override fun bind(
        id: Int,
        provider: LauncherAppWidgetProviderInfo,
        spanX: Int,
        spanY: Int,
    ): Boolean =
        WidgetManagerHelper(launcher)
            .bindAppWidgetIdIfAllowed(id, provider, sizeOptions(spanX, spanY))

    override fun startBind(id: Int, provider: LauncherAppWidgetProviderInfo) =
        widgetHolder.startBindFlow(launcher, id, provider, REQUEST_REPLACE_BIND)

    override fun startConfigure(id: Int) =
        widgetHolder.startConfigActivity(launcher, id, REQUEST_REPLACE_CONFIGURE)

    override fun updateSize(id: Int, spanX: Int, spanY: Int) =
        AppWidgetManager.getInstance(launcher).updateAppWidgetOptions(id, sizeOptions(spanX, spanY))

    override fun boundProvider(id: Int, provider: ComponentName): LauncherAppWidgetProviderInfo? =
        WidgetManagerHelper(launcher).getLauncherAppWidgetInfo(id, provider)

    override fun finishOtherUndo() {
        launcher.undoDeleteController.commit()
        AbstractFloatingView.closeOpenViews(launcher, false, AbstractFloatingView.TYPE_SNACKBAR)
    }

    override fun swap(swap: WidgetSwap, onComplete: (WidgetSwap.Result) -> Unit) =
        launcher.modelWriter.swapWidget(swap, onComplete)

    override fun runOnMain(action: () -> Unit) = MAIN_EXECUTOR.execute { action() }

    override fun runWhenBackHome(action: () -> Unit) = launcher.runWhenBackHome { action() }

    override fun show(old: LauncherAppWidgetInfo, new: LauncherAppWidgetInfo): Boolean {
        // A running load may still bind the old widget.
        if (launcher.isWorkspaceLoading || !launcher.model.isModelLoaded()) return false
        val oldView = workspace.getViewByItemId(old.id) ?: return false
        val newView = launcher.itemInflater.inflateItem(new) ?: return false
        // Not Launcher.removeItem, which plays the effect of a deletion.
        (oldView.parent.parent as CellLayout).removeView(oldView)

        val page = launcher.cellPosMapper.mapModelToPresenter(new).screenId
        val pages =
            if (isTwoPanels && !FOLDABLE_SINGLE_PAGE.get()) {
                listOf(page, workspace.getScreenPair(page))
            } else {
                listOf(page)
            }
        val missing = IntSet.wrap(pages.filterNot { workspace.containsScreenId(it) })
        if (!missing.isEmpty) workspace.insertNewWorkspaceScreens(missing)
        launcher.bindInflatedItems(listOf(Pair<ItemInfo, View>(new, newView)), null)
        launcher.appComponent.widgetSizeHandler.updateSizeRangesAsync(
            new.appWidgetId,
            new.spanX,
            new.spanY,
        )
        if (WorkspaceFreeMode.isEnabled(launcher)) restoreOrder(new)
        // A new page has no scroll position before the next layout.
        workspace.runOnPageScrollsInitialized {
            val index = workspace.getPageIndexForScreenId(page)
            if (index >= 0 && !workspace.currentPageScreenIds.contains(page)) {
                workspace.snapToPage(index)
            }
        }
        return true
    }

    /** A bind sorts the views of a free layout by rank, but a single new one is added on top. */
    private fun restoreOrder(new: LauncherAppWidgetInfo) {
        val container =
            workspace.getViewByItemId(new.id)?.parent as? ShortcutAndWidgetContainer ?: return
        (0 until container.childCount)
            .map { container.getChildAt(it) }
            .filter { ((it.tag as? ItemInfo)?.rank ?: Int.MIN_VALUE) > new.rank }
            .sortedBy { (it.tag as ItemInfo).rank }
            .forEach(container::bringChildToFront)
    }

    override fun reload(page: Int) {
        launcher.setPagesToBindSynchronously(IntSet.wrap(page))
        launcher.model.reloadIfActive("widget-replaced")
    }

    override fun removeEmptyPages() {
        // The end of a drag removes them too.
        if (!isDestroyed && !launcher.isWorkspaceLoading && !launcher.dragController.isDragging) {
            workspace.stripEmptyScreens()
        }
    }

    override fun showUndo(text: Int, onDismissed: () -> Unit, onUndo: () -> Unit) =
        Snackbar.show(launcher, text, R.string.undo, { onDismissed() }, { onUndo() })

    override fun showFailure() = Snackbar.show(launcher, R.string.replace_widget_failed) {}
}
