package com.android.launcher3

import android.animation.AnimatorSet
import android.os.CancellationSignal
import android.os.Trace
import android.util.Log
import android.util.Pair
import android.util.SparseArray
import android.view.View
import android.view.ViewRootImpl
import androidx.annotation.AnyThread
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import com.android.launcher3.LauncherConstants.TraceEvents
import com.android.launcher3.LauncherConstants.TraceEvents.DISPLAY_WORKSPACE_TRACE_METHOD_NAME
import com.android.launcher3.LauncherConstants.TraceEvents.SINGLE_TRACE_COOKIE
import com.android.launcher3.LauncherModel.Companion.useModelRepositoryBinding
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.WorkspaceLayoutManager.FIRST_SCREEN_ID
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.celllayout.CellPosMapper.TwoPanelCellPosMapper
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.dragndrop.DragView
import com.android.launcher3.folder.Folder
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.BgDataModel.FixedContainerItems
import com.android.launcher3.model.HomePages
import com.android.launcher3.model.ItemInstallQueue
import com.android.launcher3.model.ItemInstallQueue.FLAG_LOADER_RUNNING
import com.android.launcher3.model.ModelUtils.currentScreenContentFilter
import com.android.launcher3.model.StringCache
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.CollectionInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.PredictedContainerInfo
import com.android.launcher3.model.data.WorkspaceChangeEvent.AddEvent
import com.android.launcher3.model.data.WorkspaceChangeEvent.FullRefresh
import com.android.launcher3.model.data.WorkspaceChangeEvent.RemoveEvent
import com.android.launcher3.model.data.WorkspaceChangeEvent.UpdateEvent
import com.android.launcher3.model.data.WorkspaceData
import com.android.launcher3.popup.PopupContainer
import com.android.launcher3.util.Executors
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.util.FocusHandover
import com.android.launcher3.util.HybridHotseatOrganizer
import com.android.launcher3.util.IntArray
import com.android.launcher3.util.IntSet as LIntSet
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.ItemInfoMatcher
import com.android.launcher3.util.PackageUserKey
import com.android.launcher3.util.Preconditions
import com.android.launcher3.util.RunnableList
import com.android.launcher3.util.TraceHelper
import com.android.launcher3.util.ViewOnDrawExecutor
import com.android.launcher3.util.hasReaderFocus
import com.android.launcher3.util.isLeaving
import com.android.launcher3.util.isReaderInOtherWindow
import com.android.launcher3.util.selfAndParents
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.WidgetStackView
import com.android.launcher3.widget.model.WidgetsListBaseEntry
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import java.util.function.Predicate

class ModelCallbacks(private var launcher: Launcher) : BgDataModel.Callbacks {

    @VisibleForTesting var activeBindTask = AtomicReference(CancellationSignal())

    var synchronouslyBoundPages = IntSet()
    var pagesToBindSynchronously = IntSet()
    var stringCache: StringCache? = null

    var pendingExecutor: ViewOnDrawExecutor? = null
    var workspaceLoading = true
    var hasBoundStacks = false
    internal var pendingTakeOut: LauncherAppWidgetInfo? = null

    internal fun bindPendingTakeOut() {
        val row = pendingTakeOut ?: return
        pendingTakeOut = null
        if (
            launcher.model.stackRows(row.id)?.singleOrNull() === row &&
                launcher.workspace.getViewByItemId(row.id) == null
        ) {
            bindItems(listOf(row), false)
        }
    }

    var hybridHotseatOrganizer: HybridHotseatOrganizer? = null

    /** The focus that waits for a rebind. */
    private var waitingFocus: FocusHandover? = null

    val extraContainerCallbacks = SparseArray<Consumer<List<ItemInfo>>>()

    init {
        launcher.closeOnDestroy { activeBindTask.get().cancel() }
    }

    fun bindWorkspaceDataModel() {
        if (!useModelRepositoryBinding()) return

        val repo = launcher.appComponent.homeScreenRepository
        val workspaceState = repo.workspaceState

        launcher.closeOnDestroy(
            workspaceState.changes.forEach(MAIN_EXECUTOR) { ev ->
                // Ignore events which originated from our own UI
                if (ev.isSource(launcher)) {
                    when (ev) {
                        is AddEvent -> refreshWidgetStacks(ev.items)
                        is UpdateEvent -> refreshWidgetStacks(ev.items)
                        is RemoveEvent -> refreshWidgetStacks(emptyList(), ev.items)
                        is FullRefresh -> Unit
                    }
                    return@forEach
                }

                when (ev) {
                    is AddEvent -> bindWorkspaceItemsAdded(ev.items)
                    is RemoveEvent -> bindWorkspaceItemsRemoved(ev.items)
                    is UpdateEvent -> bindWorkspaceItemsUpdated(ev.items)
                    is FullRefresh ->
                        bindModelWithAsyncInflation(
                            itemIdMap = workspaceState.value,
                            isBindingSync = false,
                            reason = ev.reason,
                        )
                }
            }
        )

        if (workspaceState.value.version > 0) {
            // If the data is already loaded, bind synchronously so that the first screen is shown
            // immediately
            bindModelWithAsyncInflation(
                itemIdMap = workspaceState.value,
                isBindingSync = true,
                reason = "initial-bind-on-create",
            )
        }
    }

    /** Rebinds the launcher immediately, due to configuration change */
    fun rebindOnConfigChange() {
        val workspaceState = launcher.appComponent.homeScreenRepository.workspaceState
        if (workspaceState.value.version > 0) {
            bindModelWithAsyncInflation(
                itemIdMap = workspaceState.value,
                isBindingSync = true,
                reason = "rebinding-on-config-change",
            )
        }
    }

    /**
     * Refreshes the shortcuts shown on the workspace.
     *
     * Implementation of the method from LauncherModel.Callbacks.
     */
    private fun startBinding() {
        TraceHelper.INSTANCE.beginSection("startBinding")
        takeFocus { clearWorkspace() }
        TraceHelper.INSTANCE.endSection()
    }

    private fun clearWorkspace() {
        // Floating panels (except the full widget sheet) are associated with individual icons. If
        // we are starting a fresh bind, close all such panels as all the icons are about
        // to go away.
        AbstractFloatingView.closeOpenViews(
            launcher,
            true,
            AbstractFloatingView.TYPE_ALL and AbstractFloatingView.TYPE_REBIND_SAFE.inv(),
        )
        workspaceLoading = true

        // Clear the workspace because it's going to be rebound
        launcher.dragController.cancelDrag()
        launcher.workspace.clearDropTargets()
        launcher.workspace.removeAllWorkspaceScreens()
        hasBoundStacks = false
        // Avoid clearing the widget update listeners for staying up-to-date with widget info
        launcher.appWidgetHolder?.also { it.clearWidgetViews() }
            ?: Log.e(TAG, "appWidgetHolder is null, cannot clear widget views.")
        // TODO(b/335141365): Remove this log after the bug is fixed.
        Log.d(
            TAG,
            "startBinding: " +
                "hotseat layout was vertical: ${launcher.hotseat?.isHasVerticalHotseat}" +
                " and is setting to ${launcher.deviceProfile.isVerticalBarLayout}",
        )
        launcher.hotseat?.resetLayout(launcher.deviceProfile.isVerticalBarLayout)
        launcher.startBinding()
    }

    /** Runs [detach], which removes every item. The focus of an item waits for [giveFocus]. */
    private fun takeFocus(detach: () -> Unit) {
        val workspace = launcher.workspace
        if (!workspace.hasWindowFocus()) {
            waitingFocus = null
            return detach()
        }
        val isTouched = workspace.isInTouchMode
        val input = if (isTouched) null else workspace.rootView.findFocus()
        val reader = workspace.viewRootImpl?.accessibilityFocusedHost
        if (input == null && reader == null && waitingFocus == null) return detach()
        val taken = waitingFocus ?: FocusHandover()
        // Without a focus now, the one that an earlier rebind took still waits.
        if (input != null || isTouched) {
            taken.input = input?.let(::rowsWith)?.let { rows -> { it in rows } }
        }
        if (reader != null) {
            val rows = rowsWith(reader)
            if (rows != null) taken.reader = { it in rows }
            else if (!isLeaving(reader)) taken.reader = null
        }
        waitingFocus = taken.takeUnless { it.isEmpty }
        taken.detachFrom(workspace, detach)
    }

    /** The rows of the item with [view], which can be inside a widget or an open folder. */
    private fun rowsWith(view: View): Set<Int>? {
        val folder = selfAndParents(view).firstOrNull { it is Folder } as Folder?
        if (folder != null) {
            val info = folder.info?.takeUnless { folder.isInAppDrawer } ?: return null
            return setOf(info.id)
        }
        val item =
            launcher.workspace.mapOverItems { info, item ->
                info != null &&
                    info.id != ItemInfo.NO_ID &&
                    ViewRootImpl.isViewDescendantOf(view, item)
            }
        // Without its first widget, a stack has the row of another one.
        return when (item) {
            null -> null
            is WidgetStackView -> rowsOf(item.tag as? ItemInfo, item).toSet()
            // An app that has left its folder does not stand for it.
            else -> setOf((item.tag as ItemInfo).id)
        }
    }

    /** The rows that [view] stands for, with the members of a stack or a folder. */
    private fun rowsOf(info: ItemInfo?, view: View): List<Int> {
        val rows =
            when {
                view is WidgetStackView -> view.storedMembers
                info is CollectionInfo -> info.getContents() + info
                else -> listOfNotNull(info)
            }
        return rows.map { it.id }.filter { it != ItemInfo.NO_ID }
    }

    /** Before an undo: the item that comes back gets the focus of the message that offers it. */
    internal fun beforeUndo() {
        if (workspaceLoading) return
        val message =
            AbstractFloatingView.getAnyView<AbstractFloatingView>(
                launcher,
                AbstractFloatingView.TYPE_SNACKBAR,
            ) ?: return
        val isInput = message.hasFocus()
        val isReader = hasReaderFocus(message)
        if (!isInput && !isReader) return
        val present = mutableSetOf<Int>()
        launcher.workspace.mapOverItems { info, view ->
            val hidden = (view as? WidgetStackView)?.hidden?.id
            rowsOf(info, view).filterTo(present) { it != hidden }
            false
        }
        val taken = FocusHandover()
        if (isInput) taken.input = { it !in present }
        if (isReader) taken.reader = { it !in present }
        waitingFocus = taken
        // The message would pass its focus on to the first item when it goes.
        taken.detachFrom(message) {}
    }

    /** Gives back what [takeFocus] took to the items in sight, if the user has not gone on. */
    private fun giveFocus(isComplete: Boolean) {
        val taken = waitingFocus ?: return
        val workspace = launcher.workspace
        // Only a message leaves the items under it in reach.
        val sheets =
            AbstractFloatingView.TYPE_ACCESSIBLE and AbstractFloatingView.TYPE_SNACKBAR.inv()
        if (!workspace.hasWindowFocus() || AbstractFloatingView.hasOpenView(launcher, sheets)) {
            waitingFocus = null
            return
        }
        if (taken.reader != null && isReaderInOtherWindow(workspace)) taken.reader = null
        taken.giveTo(isComplete) { isRow ->
            workspace.mapOverItems { info, view ->
                rowsOf(info, view).any(isRow) && isOnShownPage(view)
            }
        }
        if (taken.isEmpty) waitingFocus = null
    }

    // The focus of an item on another page would scroll to it.
    private fun isOnShownPage(view: View): Boolean {
        val layout = launcher.workspace.getParentCellLayoutForView(view) ?: return false
        return layout === launcher.hotseat || launcher.workspace.isVisible(layout)
    }

    private fun onInitialBindComplete(
        boundPages: LIntSet,
        pendingTasks: RunnableList,
        onCompleteSignal: RunnableList,
        workspaceItemCount: Int,
        isBindSync: Boolean,
    ) {
        Trace.endAsyncSection(DISPLAY_WORKSPACE_TRACE_METHOD_NAME, SINGLE_TRACE_COOKIE)
        synchronouslyBoundPages = boundViewIds(boundPages)
        pagesToBindSynchronously = LIntSet()
        clearPendingBinds()
        val executor =
            ViewOnDrawExecutor(pendingTasks) {
                if (pendingExecutor == it) {
                    pendingExecutor = null
                }
            }
        pendingExecutor = executor

        // Finish the executor as soon as the pending inflation is completed
        onCompleteSignal.add(executor::markCompleted)
        giveFocus(isComplete = false)
        launcher.bindComplete(workspaceItemCount, isBindSync)
    }

    /**
     * Callback saying that there aren't any more items to bind.
     *
     * Implementation of the method from LauncherModel.Callbacks.
     */
    private fun finishBindingItems(pagesBoundFirst: IntSet?) {
        TraceHelper.INSTANCE.beginSection("finishBindingItems")
        val deviceProfile = launcher.deviceProfile
        launcher.workspace.restoreInstanceStateForRemainingPages()
        workspaceLoading = false
        bindPendingTakeOut()
        hybridHotseatOrganizer?.fillGapsWithPrediction(true)
        launcher.processActivityResult()
        // When undoing the removal of the last item on a page, return to that page.
        showBoundPage(pagesBoundFirst)
        pagesToBindSynchronously = IntSet()

        // Cache one page worth of icons
        launcher.viewCache.setCacheSize(
            R.layout.folder_application,
            deviceProfile.folderProfile.numColumns * deviceProfile.folderProfile.numRows,
        )
        launcher.viewCache.setCacheSize(R.layout.folder_page, 2)
        TraceHelper.INSTANCE.endSection()
        launcher.workspace.removeExtraEmptyScreen(/* stripEmptyScreens= */ true)
        launcher.workspace.pageIndicator.setPauseScroll(
            /*pause=*/ false,
            deviceProfile.deviceProperties.isTwoPanels,
        )
        launcher.finishBindingItems(pagesBoundFirst)
        launcher.workspace.sortPagesIfPending()
        giveFocus(isComplete = true)
    }

    /**
     * Clear any pending bind callbacks. This is called when is loader is planning to perform a full
     * rebind from scratch.
     */
    fun clearPendingBinds() {
        pendingExecutor?.cancel() ?: return
        pendingExecutor = null

        // We might have set this flag previously and forgot to clear it.
        launcher.activityComponent.appsStore.disableDeferUpdatesSilently(
            AllAppsStore.DEFER_UPDATES_NEXT_DRAW
        )
    }

    @UiThread
    override fun bindAllApplications(
        apps: Array<AppInfo>,
        flags: Int,
        packageUserKeytoUidMap: Map<PackageUserKey, Int>,
    ) {
        if (useModelRepositoryBinding()) return
        Preconditions.assertUIThread()
        val hadWorkApps = launcher.appsView.shouldShowTabs()
        launcher.activityComponent.appsStore.setApps(apps, flags, packageUserKeytoUidMap)
        PopupContainer.dismissInvalidPopup(launcher)
        if (
            hadWorkApps != launcher.appsView.shouldShowTabs() &&
                launcher.stateManager.state == LauncherState.ALL_APPS
        ) {
            launcher.stateManager.goToState(LauncherState.NORMAL)
        }
        Trace.endAsyncSection(TraceEvents.DISPLAY_ALL_APPS_TRACE_METHOD_NAME, SINGLE_TRACE_COOKIE)
    }

    override fun bindIncrementalDownloadProgressUpdated(app: AppInfo) {
        if (useModelRepositoryBinding()) return
        launcher.activityComponent.appsStore.updateProgressBar(app)
    }

    override fun bindItemsUpdated(updates: Set<ItemInfo>) {
        if (useModelRepositoryBinding()) return
        bindWorkspaceItemsUpdated(updates)
    }

    /**
     * Update the state of a package, typically related to install state. Implementation of the
     * method from LauncherModel.Callbacks.
     */
    private fun bindWorkspaceItemsUpdated(updates: Set<ItemInfo>) {
        val workspace = launcher.workspace
        refreshWidgetStacks(updates)
        // An earlier provider event can arrive after the old anchor has left the model.
        val current =
            if (
                hasBoundStacks &&
                    updates.any { it is LauncherAppWidgetInfo && it.placementSuccessor != null }
            )
                updates.filterNotTo(mutableSetOf()) {
                    it is LauncherAppWidgetInfo && it.placementSuccessor != null
                }
            else updates
        val itemsToRebind = workspace.updateContainerItems(current, launcher)
        PopupContainer.dismissInvalidPopup(launcher)

        updates
            .mapNotNull { if (it is PredictedContainerInfo) it else null }
            .forEach { launcher.bindPredictedContainerInfo(it) }

        if (itemsToRebind.isEmpty()) return
        workspace.removeItemsByMatcher(ItemInfoMatcher.ofItems(itemsToRebind), false)
        itemsToRebind
            .filter { workspace.isContainerSupported(it.container) }
            .let {
                if (it.isNotEmpty()) {
                    bindAddScreens(it)
                    bindItems(it, false)
                }
            }
        workspace.stripEmptyScreens()
    }

    /** Positive widget containers are stack anchors, never folders. */
    internal fun refreshWidgetStacks(
        changes: Collection<ItemInfo>,
        removed: Predicate<ItemInfo?>? = null,
    ) {
        if (launcher.isDestroyed) return
        val undo: UndoDeleteController? = launcher.undoDeleteController
        if (!hasBoundStacks && !launcher.model.hasWidgetStacks) {
            if (undo?.singleSurvivor?.container == CONTAINER_DESKTOP) undo.singleSurvivor = null
            return
        }
        if (removed == null && changes.none { it is LauncherAppWidgetInfo }) return
        val workspace = launcher.workspace
        cancelChangingStackDrag(changes, removed)
        val affected = mutableListOf<LauncherAppWidgetHostView>()
        workspace.mapOverItems { info, view ->
            if (info is LauncherAppWidgetInfo && view is LauncherAppWidgetHostView) {
                if (view is WidgetStackView) {
                    if (
                        view.storedMembers.any { row ->
                            removed?.test(row) == true ||
                                changes.any { it.id == row.id || it.container == info.id }
                        }
                    )
                        affected.add(view)
                } else if (
                    removed?.test(info) == true && launcher.model.stackRows(info.id) == null
                ) {
                    affected.add(view)
                } else if (
                    undo?.singleSurvivor === info &&
                        (info.container > 0 || launcher.model.isWidgetStackAnchor(info))
                ) {
                    // The plain host already occupies this slot while its old link is stored.
                    return@mapOverItems false
                } else if (
                    changes.any { it.id == info.id || it.container == info.id } &&
                        (info.container > 0 || launcher.model.isWidgetStackAnchor(info))
                ) {
                    affected.add(view)
                }
            }
            false
        }
        val focus = FocusHandover()
        // Release page hosts before any stack can register their ids, in either page order.
        for (view in affected) {
            if (view is WidgetStackView) continue
            closeWidgetControls(view)
            focus.take(view) { workspace.detachWorkspaceItem(view) }
            launcher.appWidgetHolder?.dropView(view)
        }
        for (view in affected) {
            if (view is WidgetStackView) {
                refreshStack(view, changes, removed != null)
            } else {
                val anchor = view.tag as LauncherAppWidgetInfo
                if (anchor.container == CONTAINER_DESKTOP && removed?.test(anchor) != true)
                    bindItems(listOf(anchor), false)
            }
        }
        focus.giveTo { isRow ->
            workspace.mapOverItems { info, view -> rowsOf(info, view).any(isRow) }
        }
        val survivor = undo?.singleSurvivor ?: return
        if (
            survivor.container == CONTAINER_DESKTOP && !launcher.model.isWidgetStackAnchor(survivor)
        )
            undo.singleSurvivor = null
    }

    private fun closeWidgetControls(view: LauncherAppWidgetHostView) {
        PopupContainer.getOpen(launcher)?.takeIf { it.originalView === view }?.close(false)
        AbstractFloatingView.getOpenView<AppWidgetResizeFrameBase>(
                launcher,
                AbstractFloatingView.TYPE_WIDGET_RESIZE_FRAME,
            )
            ?.takeIf { it.getViewForAccessibility() === view }
            ?.close(false)
    }

    // A dragged widget is temporarily a child of DragView. Cancel first so the ordinary
    // workspace traversal sees the reattached stack and its occupied cells.
    fun cancelChangingStackDrag(changes: Collection<ItemInfo>, removed: Predicate<ItemInfo?>?) {
        val stack = launcher.workspace.dragInfo?.cell as? WidgetStackView ?: return
        if (
            stack.storedMembers.none { row ->
                removed?.test(row) == true ||
                    changes.any {
                        it.id == row.id || it.container == stack.storedMembers.first().id
                    }
            }
        )
            return
        val rows = currentRows(stack)
        if (rows == null && launcher.model.stackLoadPending) return
        if (stack.bindingChanged(rows)) {
            // Pre-drag cancellation skips Workspace.onDropCompleted.
            if (launcher.dragController.isInPreDrag) {
                (stack.parent as? DragView)?.detachContentView(true)
                stack.visibility = android.view.View.VISIBLE
            }
            launcher.dragController.cancelDrag()
        }
    }

    private fun currentRows(stack: WidgetStackView): List<LauncherAppWidgetInfo>? {
        // Taking out the anchor leaves two desktop rows. Prefer the original slot.
        val groups = stack.storedMembers.mapNotNull { launcher.model.stackRows(it.id) }
        return groups.firstOrNull { stack.occupies(it.first()) }
            ?: groups.firstOrNull { it.size > 1 }
            // A moved pair can leave two plain rows, neither at the old coordinates.
            ?: groups.firstOrNull { it.first().id != stack.takingOut }
            ?: groups.firstOrNull()
    }

    fun refreshStack(stack: WidgetStackView, changes: Collection<ItemInfo>, removal: Boolean) {
        val rows = currentRows(stack)
        if (rows == null && (!removal || launcher.model.stackLoadPending)) return

        val undo: UndoDeleteController? = launcher.undoDeleteController
        if (rows != null && undo?.hasPending() == true) {
            stack.hidden = undo.hiddenMember(rows, launcher.model.modelDbController.openStoreName)
        }
        val visible = if (stack.hidden == null) rows else rows?.filterNot { it === stack.hidden }
        if (visible == null || visible.size <= 1 || visible != stack.members) {
            closeWidgetControls(stack)
        }
        when {
            rows == null || visible.isNullOrEmpty() -> {
                launcher.model.widgetStackPages.forget(stack.storedMembers)
                launcher.workspace.removeWorkspaceItem(stack)
            }
            visible.size == 1 -> {
                val survivor = visible.single()
                if (rows.size > 1) undo?.showSurvivor(survivor, rows.first())
                val plain = stack.asPlainWidget(survivor)
                if (plain == null) launcher.workspace.removeWorkspaceItem(stack)
                else launcher.workspace.replaceStack(stack, plain)
            }
            else -> stack.rebind(rows, changes)
        }
    }

    override fun bindWorkspaceComponentsRemoved(matcher: Predicate<ItemInfo?>) {
        if (useModelRepositoryBinding()) return
        bindWorkspaceItemsRemoved(matcher)
    }

    /**
     * A package was uninstalled/updated. We take both the super set of packageNames in addition to
     * specific applications to remove, the reason being that this can be called when a package is
     * updated as well. In that scenario, we only remove specific components from the workspace and
     * hotseat, where as package-removal should clear all items by package name.
     */
    private fun bindWorkspaceItemsRemoved(matcher: Predicate<ItemInfo?>) {
        launcher.workspace.removeItemsByMatcher(matcher, true)
        launcher.dragController.onAppsRemoved(matcher)
        PopupContainer.dismissInvalidPopup(launcher)
        hybridHotseatOrganizer?.onModelItemsRemoved(matcher)
    }

    override fun bindAllWidgets(widgets: List<WidgetsListBaseEntry>) {
        if (useModelRepositoryBinding()) return
        launcher.widgetPickerDataProvider.setWidgets(widgets)
    }

    @VisibleForTesting
    fun orderedScreenIds(ids: IntArray): IntArray {
        val screens = IntSet.wrap(ids)
        screens.add(FIRST_SCREEN_ID)
        val pairs = launcher.deviceProfile.deviceProperties.isTwoPanels
        val ordered = HomePages(launcher.applicationContext).sorted(screens, pairs)
        return IntArray.wrap(*ordered.toIntArray())
    }

    /** Returns the ids of the workspaces to bind. */
    @VisibleForTesting
    fun getPagesToBindSynchronously(orderedScreenIds: IntArray): IntSet {
        // If workspace binding is still in progress, getCurrentPageScreenIds won't be
        // accurate, and we should use mSynchronouslyBoundPages that's set during initial binding.
        val visibleIds =
            when {
                !pagesToBindSynchronously.isEmpty -> pagesToBindSynchronously
                !workspaceLoading -> launcher.workspace.currentPageScreenIds
                else -> synchronouslyBoundPages
            }
        val result = IntSet()
        if (visibleIds.isEmpty) {
            val main = launcher.homePageActions.mainScreenId()
            if (main < 0) return result
            if (!orderedScreenIds.contains(main)) {
                if (launcher.cellPosMapper is TwoPanelCellPosMapper) {
                    val pair = launcher.workspace.getScreenPair(main)
                    if (orderedScreenIds.contains(pair)) result.add(pair)
                }
                return result
            }
            result.add(main)
            // bindScreens supplies the other half even when it has no rows.
            if (launcher.deviceProfile.deviceProperties.isTwoPanels) {
                result.add(launcher.workspace.getScreenPair(main))
            }
            return result
        }
        val firstId = visibleIds.first()
        val pairId = launcher.workspace.getScreenPair(firstId)
        // Double check that actual screenIds contains the visibleId, as empty screens are hidden
        // in single panel.
        if (orderedScreenIds.contains(firstId)) {
            result.add(firstId)
            if (
                launcher.deviceProfile.deviceProperties.isTwoPanels &&
                    orderedScreenIds.contains(pairId)
            ) {
                result.add(pairId)
            }
        } else if (
            orderedScreenIds.contains(pairId) &&
                (launcher.deviceProfile.deviceProperties.isTwoPanels ||
                    LauncherAppState.getIDP(launcher).supportedProfiles.any {
                        it.deviceProperties.isTwoPanels
                    })
        ) {
            // Add the right panel if left panel is hidden when switching display, due to empty
            // pages being hidden in single panel.
            result.add(pairId)
        }
        return result
    }

    // Launcher restores child state by view id, while the item filter needs the stored ids.
    private fun boundViewIds(pages: IntSet): IntSet =
        if (launcher.cellPosMapper is TwoPanelCellPosMapper) IntSet.wrap(pages.map { it - it % 2 })
        else pages

    private fun showBoundPage(pages: IntSet?) {
        val workspace = launcher.workspace
        val id = pages?.firstOrNull()
        if (id == null && launcher.homeEditController?.willRestoreExtraPage == true) return
        val page = id?.let { workspace.getPageIndexForModelScreenId(it) } ?: 0
        // Resetting the page is not a swipe.
        workspace.setCurrentPage(page, page)
    }

    @VisibleForTesting
    fun bindScreens(orderedScreenIds: IntArray, pagesBoundFirst: IntSet) {
        launcher.workspace.pageIndicator.setPauseScroll(
            /*pause=*/ true,
            launcher.deviceProfile.deviceProperties.isTwoPanels,
        )
        val workspace = launcher.workspace
        val pairs = launcher.deviceProfile.deviceProperties.isTwoPanels
        for (id in orderedScreenIds) {
            val left = if (pairs) id - id % 2 else id
            if (workspace.containsScreenId(left)) continue
            if (left == FIRST_SCREEN_ID) workspace.bindAndInitFirstWorkspaceScreen()
            else workspace.insertNewWorkspaceScreen(left)
            if (workspace.panelCount > 1) workspace.insertNewWorkspaceScreen(left + 1)
        }
        showBoundPage(pagesBoundFirst)

        // After we have added all the screens, if the wallpaper was locked to the default state,
        // then notify to indicate that it can be released and a proper wallpaper offset can be
        // computed before the next layout
        launcher.workspace.unlockWallpaperFromDefaultPageOnNextLayout()
    }

    override fun bindItemsAdded(items: List<ItemInfo>) {
        if (useModelRepositoryBinding()) return
        bindWorkspaceItemsAdded(items)
    }

    private fun bindWorkspaceItemsAdded(items: List<ItemInfo>) {
        refreshWidgetStacks(items)
        bindAddScreens(items)
        val workspace = launcher.workspace
        val nonAnimatedItems = mutableListOf<ItemInfo>()
        val animatedItems = mutableListOf<ItemInfo>()
        val folderItems = mutableListOf<ItemInfo>()
        val lastScreen =
            items
                .filter { it.container == CONTAINER_DESKTOP }
                .maxWithOrNull(
                    compareBy<ItemInfo> { workspace.getPageIndexForModelScreenId(it.screenId) }
                        .thenBy { it.screenId }
                )
                ?.screenId

        items.forEach {
            when (it.container) {
                CONTAINER_HOTSEAT -> nonAnimatedItems.add(it)
                CONTAINER_DESKTOP -> {
                    if (it.screenId == lastScreen) animatedItems.add(it)
                    else nonAnimatedItems.add(it)
                }
                else -> if (it !is LauncherAppWidgetInfo) folderItems.add(it)
            }
        }

        // We add the items without animation on non-visible pages, and with
        // animations on the new page (which we will try and snap to).
        if (nonAnimatedItems.isNotEmpty()) {
            bindItems(nonAnimatedItems, false)
        }
        if (animatedItems.isNotEmpty()) {
            bindItems(animatedItems, true)
        }

        // Remove the extra empty screen
        workspace.removeExtraEmptyScreen(false)
    }

    @VisibleForTesting
    fun bindAddScreens(items: List<ItemInfo>) {
        val workspace = launcher.workspace
        val missing = IntSet()
        for (item in items) {
            if (item.container != CONTAINER_DESKTOP) continue
            val id = launcher.cellPosMapper.mapModelToPresenter(item).screenId
            if (!workspace.containsScreenId(id)) {
                missing.add(id)
                if (workspace.panelCount > 1) missing.add(workspace.getScreenPair(id))
            }
        }
        if (!missing.isEmpty) workspace.insertNewWorkspaceScreens(missing)
    }

    override fun bindStringCache(cache: StringCache) {
        if (LauncherModel.useModelRepositoryBinding()) return
        stringCache = cache
        launcher.appsView.updateWorkUI()
    }

    /** Bind the items start-end from the list. */
    @VisibleForTesting
    fun bindItems(items: List<ItemInfo>, forceAnimateIcons: Boolean) {
        launcher.bindInflatedItems(
            items.map { Pair.create(it, launcher.itemInflater.inflateItem(it)) },
            if (forceAnimateIcons) AnimatorSet() else null,
        )
    }

    @AnyThread
    override fun bindCompleteModelAsync(itemIdMap: WorkspaceData, isBindingSync: Boolean) {
        if (useModelRepositoryBinding()) return

        if (launcher.isDestroyed) {
            Log.e(TAG, "Attempting to bind complete model after Launcher was destroyed")
            return
        }

        if (useSimplifiedModelBinding()) {
            bindModelWithAsyncInflation(itemIdMap, isBindingSync, "bindCompleteModelAsync")
            return
        }
        val taskTracker = CancellationSignal()
        activeBindTask.getAndSet(taskTracker).cancel()
        val inflater = launcher.itemInflater

        fun executeCallbacksTask(executor: Executor = MAIN_EXECUTOR, task: () -> Unit) {
            executor.execute {
                if (taskTracker.isCanceled) {
                    Log.d(TAG, "Too many consecutive reloads, skipping obsolete data-bind")
                } else {
                    task.invoke()
                }
            }
        }

        // Tries to inflate the items asynchronously and bind. Returns true on success or false if
        // async-binding is not supported in this case
        fun inflateAsyncAndBind(items: List<ItemInfo>, executor: Executor) {
            if (taskTracker.isCanceled) {
                Log.d(TAG, "Too many consecutive reloads, skipping obsolete view inflation")
                return
            }

            val bindItems =
                items.map { Pair.create(it, inflater.inflateItem(it, workspace = itemIdMap)) }
            if (bindItems.isNotEmpty())
                executeCallbacksTask(executor) { launcher.bindInflatedItems(bindItems, null) }
        }

        MAIN_EXECUTOR.execute { clearPendingBinds() }

        val orderedScreenIds = orderedScreenIds(itemIdMap.collectWorkspaceScreens(launcher))
        val currentScreenIds = getPagesToBindSynchronously(orderedScreenIds)

        fun setupPendingBind(pendingExecutor: Executor) {
            executeCallbacksTask(pendingExecutor) { finishBindingItems(currentScreenIds) }
            pendingExecutor.execute {
                ItemInstallQueue.INSTANCE[launcher].resumeModelPush(FLAG_LOADER_RUNNING)
            }
        }

        // Separate the items that are on the current screen, and all the other remaining items
        val currentWorkspaceItems = ArrayList<ItemInfo>()
        val otherWorkspaceItems = ArrayList<ItemInfo>()

        val currentScreenCheck = currentScreenContentFilter(currentScreenIds)
        itemIdMap.forEach { item: ItemInfo ->
            if (currentScreenCheck.test(item)) {
                currentWorkspaceItems.add(item)
            } else if (item.container == CONTAINER_DESKTOP) {
                otherWorkspaceItems.add(item)
            }
        }

        // Tell the workspace that we're about to start binding items
        executeCallbacksTask {
            clearPendingBinds()
            startBinding()
            bindScreens(orderedScreenIds, currentScreenIds)
        }

        // Load items on the current page.
        inflateAsyncAndBind(currentWorkspaceItems, MAIN_EXECUTOR)

        itemIdMap
            .mapNotNull { if (it is PredictedContainerInfo) it else null }
            .forEach { executeCallbacksTask { launcher.bindPredictedContainerInfo(it) } }

        val pendingTasks = RunnableList()
        val pendingExecutor = Executor { pendingTasks.add(it) }

        val onCompleteSignal = RunnableList()
        onCompleteSignal.add { Log.d(TAG, "Calling onCompleteSignal") }

        Log.d(TAG, "Starting async inflation")
        Executors.MODEL_EXECUTOR.execute {
            inflateAsyncAndBind(otherWorkspaceItems, pendingExecutor)
            setupPendingBind(pendingExecutor)

            // Wait for the async inflation to complete and then notify the completion
            // signal on UI thread.
            MAIN_EXECUTOR.execute { onCompleteSignal.executeAllAndDestroy() }
        }

        // Only include the first level items on desktop (excluding folder contents) for item count
        val workspaceItemCount = currentWorkspaceItems.size + otherWorkspaceItems.size
        executeCallbacksTask {
            onInitialBindComplete(
                currentScreenIds,
                pendingTasks,
                onCompleteSignal,
                workspaceItemCount,
                isBindingSync,
            )
        }
    }

    /**
     * Helper method for chaining calls while keeping the callback cancelable. This executes the
     * [block] on the [executor] passing in the result of the previous block. If the [taskTracker]
     * is cancelled, everything in the chain is cancelled
     */
    private inline fun <T, R> CompletionStage<T>.thenOn(
        executor: Executor,
        taskTracker: CancellationSignal,
        crossinline block: (T) -> List<R>,
    ) =
        this.thenApplyAsync(
            { if (taskTracker.isCanceled) emptyList() else block.invoke(it) },
            executor,
        )

    /** Binds the model while inflating items asynchronously */
    private fun bindModelWithAsyncInflation(
        itemIdMap: WorkspaceData,
        isBindingSync: Boolean,
        reason: String,
    ) {
        if (launcher.isDestroyed) {
            Log.e(TAG, "Attempting to bind complete model after Launcher was destroyed")
            return
        }

        val taskTracker = CancellationSignal()
        // Cancel any previously running task and set the current as active task
        activeBindTask.getAndSet(taskTracker).cancel()

        val tracer = TraceHelper.INSTANCE.beginAsyncSection("launcher-bind-$reason")

        val orderedScreenIds = orderedScreenIds(itemIdMap.collectWorkspaceScreens(launcher))
        val currentScreenIds = getPagesToBindSynchronously(orderedScreenIds)

        // Separate the items that are on the current screen, and all the other remaining items
        val (firstBindItems, lastBindItems) =
            itemIdMap.partition(currentScreenContentFilter(currentScreenIds)::test).run {
                kotlin.Pair(first, second.filter { it.container == CONTAINER_DESKTOP })
            }

        val inflater = launcher.itemInflater
        CompletableFuture.completedFuture(null)
            .thenOn(MAIN_EXECUTOR, taskTracker) {
                // Tell the workspace that we're about to start binding items
                clearPendingBinds()
                startBinding()
                bindScreens(orderedScreenIds, currentScreenIds)
                emptyList<Void>()
            }
            .thenOn(if (isBindingSync) MAIN_EXECUTOR else UI_HELPER_EXECUTOR, taskTracker) {
                // If we are binding synchronously, inflate the first items on main thread,
                // otherwise on background thread
                firstBindItems.map {
                    Pair.create(it, inflater.inflateItem(it, workspace = itemIdMap))
                }
            }
            .thenOn(MAIN_EXECUTOR, taskTracker) { inflatedItems ->
                // Bind items
                launcher.bindInflatedItems(inflatedItems, null)
                itemIdMap.filterIsInstance<PredictedContainerInfo>().forEach {
                    launcher.bindPredictedContainerInfo(it)
                }

                // Initial bind complete
                Trace.endAsyncSection(DISPLAY_WORKSPACE_TRACE_METHOD_NAME, SINGLE_TRACE_COOKIE)
                synchronouslyBoundPages = boundViewIds(currentScreenIds)
                pagesToBindSynchronously = IntSet()
                giveFocus(isComplete = false)

                // Log the total number of workspace items as soon as the first screen is shown as
                // it accounts for time it took before the user can use their device
                val totalWorkspaceItems = firstBindItems.size + lastBindItems.size
                launcher.bindComplete(totalWorkspaceItems, isBindingSync)
                emptyList<Void>()
            }
            .thenOn(UI_HELPER_EXECUTOR, taskTracker) {
                // Inflate remaining items on background thread
                lastBindItems.map {
                    Pair.create(it, inflater.inflateItem(it, workspace = itemIdMap))
                }
            }
            .thenOn(MAIN_EXECUTOR, taskTracker) { inflatedItems ->
                // Bind items
                launcher.bindInflatedItems(inflatedItems, null)

                finishBindingItems(currentScreenIds)
                tracer.close()
                emptyList<Void>()
            }
    }

    override fun bindExtraContainerItems(item: FixedContainerItems) {
        extraContainerCallbacks[item.containerId]?.accept(item.items)
    }

    companion object {
        private const val TAG = "ModelCallbacks"

        private fun useSimplifiedModelBinding() = false
    }
}
