/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver.OnPreDrawListener
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Insettable
import com.android.launcher3.R
import com.android.launcher3.views.Snackbar
import com.android.quickstep.views.OverviewActionsView.HIDDEN_TASK_PICK

/**
 * Asks for the task to select text and images from. Recents below stays usable, and darkens the
 * tasks that do not allow it.
 */
class TaskPickView(context: Context, attrs: AttributeSet?) :
    AbstractFloatingView(context, attrs), Insettable, OnPreDrawListener {

    private val container: RecentsViewContainer = RecentsViewContainer.containerFromContext(context)
    private val recentsView: RecentsView<*, *> = container.getOverviewPanel()
    private val darkened = mutableSetOf<TaskView>()

    override fun onFinishInflate() {
        super.onFinishInflate()
        findViewById<View>(R.id.task_pick_cancel).setOnClickListener { close(true) }
    }

    override fun setInsets(insets: Rect) {
        // The hint takes the place of the action buttons.
        setPadding(
            insets.left,
            insets.top,
            insets.right,
            container.deviceProfile.overviewActionsClaimedSpaceBelow,
        )
    }

    fun show() {
        container.dragLayer.addView(this)
        mIsOpen = true
        container.actionsView.updateHiddenFlags(HIDDEN_TASK_PICK, true)
        alpha = 0f
        animate().alpha(1f).setDuration(FADE_DURATION_MS)
        accessibilityPaneTitle = resources.getText(R.string.recents_select_pick)
    }

    /** Called when a task was tapped, or its icon. */
    fun onTaskTapped(taskContainer: TaskContainer) {
        if (!canPick(taskContainer)) {
            showBlocked(container)
            return
        }
        close(true)
        taskContainer.overlay.selectContent()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        super.onDetachedFromWindow()
    }

    override fun onPreDraw(): Boolean {
        if (!mIsOpen) return true
        val isInteractive = recentsView.stateManager.state.isTaskViewInteractive
        if (!isInteractive || recentsView.taskViewCount == 0) {
            post { close(true) }
            return true
        }
        // A snapshot can turn out to be hidden when it is loaded.
        recentsView.taskViews.forEach {
            darken(it, it.taskContainers.none { task -> canPick(task) })
        }
        return true
    }

    /** Called after recents set its own tint on all tasks. */
    fun onTasksTinted() {
        darkened.forEach { it.setColorTint(DARK_AMOUNT, Color.BLACK) }
    }

    private fun darken(taskView: TaskView, isDark: Boolean) {
        val changed = if (isDark) darkened.add(taskView) else darkened.remove(taskView)
        if (changed) taskView.setColorTint(if (isDark) DARK_AMOUNT else 0f, Color.BLACK)
    }

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        darkened.toList().forEach { darken(it, false) }
        container.actionsView.updateHiddenFlags(HIDDEN_TASK_PICK, false)
        recentsView.onTaskPickClosed()
        animate().cancel()
        if (animate) {
            animate().alpha(0f).setDuration(FADE_DURATION_MS).withEndAction(::remove)
        } else {
            remove()
        }
    }

    private fun remove() {
        container.dragLayer.removeView(this)
    }

    // Other popups would keep gestures and screen readers away from recents.
    override fun isOfType(type: Int) = (type and TYPE_LISTENER) != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent) = false

    // Covers recents, and must let taps on tasks through.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent) = false

    companion object {
        private const val FADE_DURATION_MS = 150L
        private const val DARK_AMOUNT = 0.5f

        @JvmStatic
        fun show(container: RecentsViewContainer): TaskPickView {
            AbstractFloatingView.closeAllOpenViews(container)
            val view =
                container.layoutInflater.inflate(R.layout.task_pick, container.dragLayer, false)
                    as TaskPickView
            view.show()
            return view
        }

        // The windows of a desk are too small, and lie over each other.
        @JvmStatic
        fun canPick(taskContainer: TaskContainer) =
            taskContainer.taskView !is DesktopTaskView && taskContainer.overlay.canSelectContent()

        @JvmStatic
        fun showBlocked(container: RecentsViewContainer) {
            Snackbar.show(
                container,
                container.dragLayer.resources.getText(R.string.recents_select_blocked),
                null,
            )
        }
    }
}
