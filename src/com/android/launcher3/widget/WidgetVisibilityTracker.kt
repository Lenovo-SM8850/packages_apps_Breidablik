/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.launcher3.widget

import android.os.Looper
import android.os.MessageQueue
import androidx.core.util.forEach
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_ALL
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.PagedView
import com.android.launcher3.Workspace
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.IntSet
import com.android.launcher3.views.ActivityContext

/**
 * Updates visibility hints on widget views in response to swiping on the workspace, opening all
 * apps, or a floating view.
 */
class WidgetVisibilityTracker(
    private val activityContext: ActivityContext,
    private val widgetHolder: LauncherWidgetHolder,
    private val workspace: Workspace<*>,
    private val stateManager: StateManager<LauncherState, Launcher>,
) :
    StateManager.StateListener<LauncherState>,
    PagedView.PageSwitchListener,
    Runnable,
    MessageQueue.IdleHandler {
    private var stacks: MutableSet<WidgetStackView>? = null
    private var scheduled = false

    init {
        widgetHolder.mVisibilityTracker = this
        workspace.addPageSwitchListener(this)
        stateManager.addStateListener(this)
    }

    override fun onPageSwitch() {
        updateVisibility()
    }

    override fun onStateTransitionComplete(finalState: LauncherState?) {
        updateVisibility()
    }

    fun onDragLayerHierarchyChanged() {
        updateVisibility()
    }

    fun onWidgetAdded() {
        updateVisibility()
    }

    private fun workspaceVisible() =
        stateManager.currentStableState == LauncherState.NORMAL &&
            AbstractFloatingView.getAnyView<AbstractFloatingView>(activityContext, TYPE_ALL) == null

    private fun updateVisibility() {
        val visible = workspaceVisible()
        val visiblePages = workspace.visiblePageIndices
        widgetHolder.views.forEach { _, view ->
            if (view.parent is WidgetStackView) return@forEach
            val pageIndex =
                (view.tag as? LauncherAppWidgetInfo)?.screenId?.let {
                    workspace.getPageIndexForModelScreenId(it)
                } ?: return@forEach
            if (visible && pageIndex in visiblePages) {
                view.startVisibilityTracking()
            } else {
                view.stopVisibilityTracking()
            }
        }
        stacks?.let { attached ->
            attached.forEach { updateStack(it, visible, visiblePages) }
            scheduleInflation()
        }
    }

    internal fun attach(stack: WidgetStackView) {
        (stacks ?: mutableSetOf<WidgetStackView>().also { stacks = it }).add(stack)
        onStackChanged(stack)
    }

    internal fun detach(stack: WidgetStackView) {
        stacks?.remove(stack)
        stack.setPageVisible(false)
        if (stacks?.isEmpty() == true) cancelInflation()
    }

    internal fun onStackChanged(stack: WidgetStackView) {
        if (stacks?.contains(stack) == true) {
            updateStack(stack, workspaceVisible(), workspace.visiblePageIndices)
            scheduleInflation()
        }
    }

    private fun updateStack(stack: WidgetStackView, visible: Boolean, pages: IntSet) {
        val screen = stack.storedMembers.first().screenId
        stack.setPageVisible(visible && workspace.getPageIndexForModelScreenId(screen) in pages)
    }

    // Share one idle slot across both panels. Even an empty queue must yield a frame between hosts.
    internal fun scheduleInflation() {
        if (!scheduled && stacks?.any { it.needsNeighbour() } == true) {
            scheduled = true
            workspace.postOnAnimation(this)
        }
    }

    override fun run() {
        if (scheduled) Looper.myQueue().addIdleHandler(this)
    }

    override fun queueIdle(): Boolean {
        if (!scheduled) return false
        scheduled = false
        if (
            activityContext.dragController?.isDragging == true ||
                stateManager.isInTransition ||
                workspace.isSwitchingState ||
                workspace.isPageInTransition ||
                workspace.isHandlingTouch ||
                !workspaceVisible()
        )
            return false
        val launcher = activityContext as? Launcher
        if (launcher == null || (!launcher.isTouchInProgress && !launcher.isWorkspaceLoading)) {
            stacks?.firstOrNull { it.needsNeighbour() }?.inflateNextNeighbour()
        }
        scheduleInflation()
        return false
    }

    private fun cancelInflation() {
        if (!scheduled) return
        scheduled = false
        workspace.removeCallbacks(this)
        Looper.myQueue().removeIdleHandler(this)
    }

    fun trimStacks() {
        cancelInflation()
        stacks?.forEach { it.trimNeighbours() }
    }

    fun destroy() {
        cancelInflation()
        stacks = null
        widgetHolder.mVisibilityTracker = null
        workspace.removePageSwitchListener(this)
        stateManager.removeStateListener(this)
    }
}
