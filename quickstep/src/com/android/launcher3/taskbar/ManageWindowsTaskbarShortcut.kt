/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.taskbar

import android.content.Context
import android.graphics.Region
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import com.android.internal.jank.Cuj
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.taskbar.TaskbarAutohideSuspendController.FLAG_AUTOHIDE_SUSPEND_MULTI_INSTANCE_MENU_OPEN
import com.android.launcher3.taskbar.overlay.TaskbarOverlayContext
import com.android.launcher3.util.CancellableTask
import com.android.launcher3.util.Executors.getTaskbarUiThread
import com.android.launcher3.util.TouchController
import com.android.launcher3.views.ActivityContext
import com.android.quickstep.RecentsModel
import com.android.quickstep.SystemUiProxy
import com.android.quickstep.util.DesktopTask
import com.android.quickstep.util.safeDisplayId
import com.android.systemui.shared.recents.model.Task
import com.android.systemui.shared.recents.model.ThumbnailData
import com.android.systemui.shared.system.ActivityManagerWrapper
import com.android.systemui.shared.system.InteractionJankMonitorWrapper
import com.android.wm.shell.shared.desktopmode.DesktopTaskToFrontReason
import com.android.wm.shell.shared.multiinstance.ManageWindowsViewContainer
import com.android.wm.shell.shared.multiinstance.ManageWindowsViewContainer.ManageWindowsInstanceData
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.BiConsumer
import java.util.function.Consumer
import java.util.function.Function

/** Windows of the app among [tasks]; a null [displayId] accepts every display. */
fun appWindows(
    tasks: List<Task>,
    packageName: String?,
    userId: Int?,
    displayId: Int?,
): List<Task> =
    tasks
        .filter { task ->
            task.key?.packageName == packageName &&
                task.key.userId == userId &&
                (displayId == null || task.safeDisplayId == displayId)
        }
        .distinctBy { it.key.id }

/** Hover leaves a single window to the text label; the menu item lists even one. */
fun opensChooser(windowCount: Int, onHover: Boolean) =
    windowCount >= if (onHover) 2 else 1

/**
 * Open and close timing of the window chooser shown on pointer hover. At most one is open; [open]
 * returns how to close it, or null when the icon gets none.
 */
class HoverChooserTimer<K : Any>(
    private val delayMs: Long,
    private val postDelayed: BiConsumer<Runnable, Long>,
    private val removeCallbacks: Consumer<Runnable>,
    private val open: Function<K, Runnable?>,
) {
    private var hovered: K? = null
    private var suppressed: K? = null
    private var pending: K? = null
    private var shown: K? = null
    private var closeShown: Runnable? = null
    private var closePending = false

    private val openRunnable = Runnable {
        val icon = pending ?: return@Runnable
        pending = null
        closeShown = open.apply(icon)
        shown = icon.takeIf { closeShown != null }
    }
    private val closeRunnable = Runnable { close() }

    fun onIconEnter(icon: K) {
        hovered = icon
        if (icon != suppressed) suppressed = null
        cancelOpen()
        cancelClose()
        if (icon == shown) return
        close()
        if (icon == suppressed) return
        pending = icon
        postDelayed.accept(openRunnable, delayMs)
    }

    /** A button press also ends the hover, with the pointer still over the icon. */
    fun onIconExit(icon: K, pointerStillOverIcon: Boolean) {
        cancelOpen()
        if (!pointerStillOverIcon) {
            if (hovered == icon) hovered = null
            if (suppressed == icon) suppressed = null
        }
        scheduleClose()
    }

    fun onChooserHover(isOver: Boolean) {
        if (isOver) cancelClose() else scheduleClose()
    }

    /** Something else took over, such as a click or the long press menu. */
    fun dismiss() {
        cancelOpen()
        cancelClose()
        suppressed = hovered
        close()
    }

    private fun scheduleClose() {
        // Further moves outside must not restart the delay.
        if (shown == null || closePending) return
        closePending = true
        postDelayed.accept(closeRunnable, delayMs)
    }

    private fun cancelOpen() {
        pending = null
        removeCallbacks.accept(openRunnable)
    }

    private fun cancelClose() {
        closePending = false
        removeCallbacks.accept(closeRunnable)
    }

    private fun close() {
        closePending = false
        val closer = closeShown
        closeShown = null
        shown = null
        closer?.run()
    }
}

/**
 * A single menu item shortcut to execute displaying open instances of an app. Default interaction
 * for [onClick] is to open the menu in a floating window. Touching one of the displayed tasks
 * launches it.
 */
class ManageWindowsTaskbarShortcut<T>(
    private val target: T,
    private val itemInfo: ItemInfo?,
    private val originalView: View,
    private val controllers: TaskbarControllers,
) :
    SystemShortcut<T>(
        R.drawable.desktop_mode_ic_taskbar_menu_manage_windows,
        R.string.manage_windows_option_taskbar,
        target,
        itemInfo,
        originalView,
    ) where T : Context?, T : ActivityContext? {
    private var taskbarShortcutAllWindowsView: TaskbarShortcutManageWindowsView? = null
    private val recentsModel = RecentsModel.INSTANCE[controllers.taskbarActivityContext]
    private val thumbnailRequests = CopyOnWriteArrayList<CancellableTask<ThumbnailData>>()
    private var onChooserHover: Consumer<Boolean>? = null
    @Volatile private var closed = false

    override fun onClick(v: View?) = showWindows()

    /** Opens the menu for a hovering pointer, only when there is a window to choose. */
    fun showOnHover(onChooserHover: Consumer<Boolean>) {
        this.onChooserHover = onChooserHover
        showWindows()
    }

    private fun showWindows() {
        closed = false
        val onHover = onChooserHover != null
        val displayId = if (onHover) controllers.taskbarActivityContext.displayId else null
        val targetPackage = itemInfo?.getTargetPackage()
        val targetUserId = itemInfo?.user?.identifier
        val recentsViewInteractor = controllers.uiController.recentsViewInteractor

        recentsModel.getTasks { tasks ->
            if (closed) return@getTasks
            val desktopTask = tasks.filterIsInstance<DesktopTask>().firstOrNull()
            // Desktop tasks first, deduplicated by task ID
            val packageTasks =
                appWindows(
                    (desktopTask?.tasks ?: emptyList()) + tasks.flatMap { it.tasks },
                    targetPackage,
                    targetUserId,
                    displayId,
                )

            val onTasksFiltered = { filteredTasks: List<Task> ->
                if (!closed && opensChooser(filteredTasks.size, onHover)) {
                    // Since fetching thumbnails is asynchronous, use `awaitedTaskIds` to gate until
                    // the tasks are ready to display
                    val awaitedTaskIds = filteredTasks.map { it.key.id }.toMutableSet()
                    createAndShowTaskShortcutView(filteredTasks, awaitedTaskIds)
                }
            }

            if (recentsViewInteractor != null) {
                recentsViewInteractor.filterOutInitialSplitTask(packageTasks, onTasksFiltered)
            } else {
                onTasksFiltered(packageTasks)
            }
        }
    }

    /**
     * Processes a list of tasks to generate thumbnails and create a taskbar shortcut view.
     *
     * Iterates through the tasks, retrieves thumbnails, and adds them to a list. When all
     * thumbnails are processed, it creates a [TaskbarShortcutManageWindowsView] with the collected
     * thumbnails and positions it appropriately.
     */
    private fun createAndShowTaskShortcutView(tasks: List<Task>, pendingTaskIds: MutableSet<Int>) {
        val taskList = arrayListOf<ManageWindowsInstanceData>()
        tasks.forEach { task ->
            val request = recentsModel.thumbnailCache.getThumbnailInBackground(task) {
                thumbnailData: ThumbnailData ->
                pendingTaskIds.remove(task.key.id)
                // Add the current pair of task id and ThumbnailData to the list of all tasks
                // Only load the icon if the thumbnail is missing - icon is used only as a fallback
                // when thumbnail is not available.
                var iconDrawable: Drawable? = null
                if (thumbnailData.thumbnail == null) {
                    iconDrawable =
                        task.icon
                            ?.constantState
                            ?.newDrawable(
                                controllers.taskbarActivityContext.resources,
                                controllers.taskbarActivityContext.theme,
                            )
                            ?: (itemInfo as? ItemInfoWithIcon)
                                ?.bitmap
                                ?.newIcon(controllers.taskbarActivityContext)
                }

                taskList.add(
                    ManageWindowsInstanceData(
                        taskId = task.key.id,
                        snapshot = thumbnailData.thumbnail,
                        icon = iconDrawable,
                        backgroundColor = task.colorBackground,
                    )
                )
                // If the set is empty, all thumbnails have been fetched
                if (pendingTaskIds.isEmpty() && taskList.isNotEmpty()) {
                    getTaskbarUiThread().execute {
                        if (!closed) createAndPositionTaskbarShortcut(taskList)
                    }
                }
            }
            request?.let { thumbnailRequests.add(it) }
        }
    }

    /**
     * Creates and positions the [TaskbarShortcutManageWindowsView] with the provided thumbnails.
     */
    private fun createAndPositionTaskbarShortcut(taskList: List<ManageWindowsInstanceData>) {
        val onIconClickListener =
            ({ taskId: Int? ->
                taskbarShortcutAllWindowsView?.animateClose()
                if (taskId != null) {
                    SystemUiProxy.INSTANCE.get(target)
                        .showDesktopApp(
                            taskId,
                            /* transition= */ null,
                            DesktopTaskToFrontReason.TASKBAR_MANAGE_WINDOW,
                        )
                }
            })

        val onCloseContainerRequested: () -> Unit = {
            taskbarShortcutAllWindowsView?.animateClose()
        }

        val onCloseInstanceClickListener =
            { taskId: Int ->
                ActivityManagerWrapper.getInstance().removeTask(taskId)
            }

        val overlay = controllers.taskbarOverlayController
        if (onChooserHover != null && overlay.isWindowOpen) {
            // Something else took the overlay window while the thumbnails loaded.
            closed = true
            return
        }
        val menu =
            TaskbarShortcutManageWindowsView(
                originalView,
                if (onChooserHover != null) overlay.requestPassiveWindow()
                else overlay.requestWindow(),
                taskList,
                onIconClickListener,
                onCloseContainerRequested,
                onCloseInstanceClickListener,
                controllers,
                ::onMenuRemoved,
                onChooserHover,
            )
        taskbarShortcutAllWindowsView = menu

        // If the view is removed from elsewhere, reset the state to allow the taskbar to auto-stash
        menu.menuView.scrollableMenuView.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    return
                }

                override fun onViewDetachedFromWindow(v: View) {
                    onMenuRemoved()
                }
            }
        )
    }

    fun isMultiInstanceMenuOpen(): Boolean {
        return taskbarShortcutAllWindowsView
            ?.menuView
            ?.scrollableMenuView
            ?.isAttachedToWindow == true
    }

    /** Only a menu opened by hover leaves the rest of the screen to the app below. */
    fun addHoverRegion(region: Region): Boolean {
        if (onChooserHover == null) return false
        val menu = taskbarShortcutAllWindowsView?.menuView?.scrollableMenuView ?: return false
        val left = menu.x.toInt()
        val top = menu.y.toInt()
        region.op(left, top, left + menu.width, top + menu.height, Region.Op.UNION)
        return true
    }

    fun isMenuOpenFor(view: View) = originalView === view && isMultiInstanceMenuOpen()

    /** Closes the multi-instance menu, or keeps a still loading one from opening. */
    fun closeMultiInstanceMenu() {
        if (closed) return
        cancelLoading()
        taskbarShortcutAllWindowsView?.animateClose()
    }

    private fun cancelLoading() {
        closed = true
        thumbnailRequests.forEach { it.cancel() }
        thumbnailRequests.clear()
    }

    private fun onMenuRemoved() {
        cancelLoading()
        taskbarShortcutAllWindowsView = null
        if (controllers.taskbarPopupController.releaseMultiInstanceMenu(this)) {
            controllers.taskbarAutohideSuspendController.updateFlag(
                FLAG_AUTOHIDE_SUSPEND_MULTI_INSTANCE_MENU_OPEN,
                false,
            )
        }
    }

    /**
     * A view container for displaying the window of open instances of an app
     *
     * Handles showing the window snapshots, adding the carousel to the overlay, and closing it.
     * Also acts as a touch controller to intercept touch events outside the carousel to close it.
     */
    class TaskbarShortcutManageWindowsView(
        private val originalView: View,
        private val taskbarOverlayContext: TaskbarOverlayContext,
        snapshotList: List<ManageWindowsInstanceData>,
        onIconClickListener: (Int) -> Unit,
        onCloseContainerRequested: () -> Unit,
        onCloseInstanceClickListener: (Int) -> Unit,
        private val controllers: TaskbarControllers,
        private val onRemoved: () -> Unit,
        private val onChooserHover: Consumer<Boolean>?,
    ) :
        ManageWindowsViewContainer(
            originalView.context,
            originalView.context.getColor(R.color.materialColorSurfaceBright),
        ),
        TouchController {
        private val taskbarActivityContext = controllers.taskbarActivityContext
        private var hoverFrame: View? = null

        init {
            createAndShowMenuView(
                snapshotList,
                onIconClickListener,
                onCloseContainerRequested,
                onCloseInstanceClickListener,
                /* updateMenuOnInstanceClose= */ true,
            )
            taskbarOverlayContext.dragLayer.addTouchController(this)
            InteractionJankMonitorWrapper.begin(
                originalView,
                Cuj.CUJ_DESKTOP_MODE_TASKBAR_MULTI_INSTANCE_MENU_OPEN,
            )
            animateOpen {
                InteractionJankMonitorWrapper.end(
                    Cuj.CUJ_DESKTOP_MODE_TASKBAR_MULTI_INSTANCE_MENU_OPEN
                )
            }
        }

        /** Adds the carousel menu to the taskbar overlay drag layer */
        override fun addToContainer(menuView: ManageWindowsView) {
            positionCarouselMenu()

            controllers.taskbarAutohideSuspendController.updateFlag(
                FLAG_AUTOHIDE_SUSPEND_MULTI_INSTANCE_MENU_OPEN,
                true,
            )
            AbstractFloatingView.closeAllOpenViewsExcept(
                taskbarActivityContext,
                AbstractFloatingView.TYPE_TASKBAR_OVERLAY_PROXY,
            )
            val layoutParams =
                android.widget.FrameLayout.LayoutParams(
                    menuView.menuWidth,
                    menuView.scrollableMenuHeight,
                )
            val hoverListener = onChooserHover
            if (hoverListener == null) {
                taskbarOverlayContext.dragLayer?.addView(menuView.scrollableMenuView, layoutParams)
            } else {
                val frame =
                    HoverFrame(taskbarOverlayContext, menuView.scrollableMenuView, hoverListener)
                frame.addView(menuView.scrollableMenuView, layoutParams)
                hoverFrame = frame
                taskbarOverlayContext.dragLayer.addView(
                    frame,
                    FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT),
                )
            }

            if (hoverListener == null) menuView.scrollableMenuView.requestFocus()
        }

        override fun updateContainerSize() {
            val layoutParams = menuView.scrollableMenuView.layoutParams
                as FrameLayout.LayoutParams
            layoutParams.width = menuView.menuWidth
            layoutParams.height = menuView.scrollableMenuHeight
            menuView.scrollableMenuView.minimumHeight = menuView.scrollableMenuHeight
            menuView.scrollableMenuView.minimumWidth = menuView.menuWidth
            menuView.scrollableMenuView.layoutParams = layoutParams
            positionCarouselMenu()
        }

        /**
         * Positions the carousel menu relative to the taskbar and the calling app's icon.
         *
         * Calculates the Y position to place the carousel above the taskbar, and the X position to
         * align with the calling app while ensuring it doesn't go beyond the screen edge.
         */
        private fun positionCarouselMenu() {
            val deviceProfile = taskbarActivityContext.deviceProfile
            val margin =
                context.resources.getDimension(
                    R.dimen.taskbar_multi_instance_menu_min_padding_from_screen_edge
                )

            // Calculate the Y position to place the carousel above the taskbar
            menuView.scrollableMenuView.y =
                deviceProfile.deviceProperties.availableHeightPx -
                    menuView.scrollableMenuHeight -
                    controllers.taskbarStashController.touchableHeight -
                    margin

            // Calculate the X position to align with the calling app,
            // but avoid clashing with the screen edge
            menuView.scrollableMenuView.translationX =
                if (Utilities.isRtl(context.resources)) {
                    -(deviceProfile.deviceProperties.availableWidthPx - menuView.menuWidth) / 2f
                } else {
                    val maxX =
                        deviceProfile.deviceProperties.availableWidthPx -
                            menuView.menuWidth -
                            margin
                    minOf(originalView.x, maxX)
                }
        }

        /** Closes the carousel menu and removes it from the taskbar overlay drag layer */
        override fun removeFromContainer() {
            taskbarOverlayContext.dragLayer?.removeView(hoverFrame ?: menuView.scrollableMenuView)
            taskbarOverlayContext.dragLayer.removeTouchController(this)
            onRemoved()
        }

        /** TouchController implementations for closing the carousel when touched outside */
        override fun onControllerTouchEvent(ev: MotionEvent?): Boolean {
            return false
        }

        override fun onControllerInterceptTouchEvent(ev: MotionEvent?): Boolean {
            ev?.let {
                if (
                    it.action == MotionEvent.ACTION_DOWN &&
                        !taskbarOverlayContext.dragLayer.isEventOverView(
                            menuView.scrollableMenuView,
                            it,
                        )
                ) {
                    animateClose()
                }
            }
            return false
        }
    }

    /**
     * Reports whether the pointer is over the menu. The menu's own hover events stop at whichever
     * child is hovered, so a parent has to watch them.
     */
    private class HoverFrame(
        context: Context,
        private val menu: View,
        private val onChooserHover: Consumer<Boolean>,
    ) : FrameLayout(context) {
        override fun dispatchHoverEvent(event: MotionEvent): Boolean {
            onChooserHover.accept(
                event.actionMasked != MotionEvent.ACTION_HOVER_EXIT &&
                    event.x >= menu.x &&
                    event.x < menu.x + menu.width &&
                    event.y >= menu.y &&
                    event.y < menu.y + menu.height
            )
            return super.dispatchHoverEvent(event)
        }
    }
}
