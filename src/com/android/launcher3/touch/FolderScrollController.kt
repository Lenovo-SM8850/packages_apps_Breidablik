/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.touch

import android.graphics.PointF
import android.view.InputDevice
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_TOUCH_CONTROLLER_NO_INTERCEPT
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.MotionEventsUtils.isTrackpadMultiFingerSwipe
import com.android.launcher3.MotionEventsUtils.isTrackpadScroll
import com.android.launcher3.Utilities
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.util.TouchController
import kotlin.math.abs
import kotlin.math.max

/**
 * Takes the vertical drags that scroll the apps of a large folder in place. It has to come before
 * the controllers of the app drawer and the notification shade: they start at the same distance, so
 * the first one asked gets the drag. A drag towards an end that is already reached, a horizontal
 * one and a second finger are left to them and to the pages.
 */
class FolderScrollController(private val launcher: Launcher) : TouchController {

    private val touchSlop: Int
    private val maxVelocity: Float
    private val down = PointF()
    private val points = FloatArray(6)

    /** The folder below the finger as long as the drag can still be, or is, for it. */
    private var icon: FolderIcon? = null
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var isDragging = false
    private val start = PointF()

    /** Movements in the folder for one to the right and one down on the screen in free layout. */
    private val right = PointF()
    private val below = PointF()
    private var velocityTracker: VelocityTracker? = null

    init {
        val configuration = ViewConfiguration.get(launcher)
        touchSlop = configuration.scaledTouchSlop
        maxVelocity = configuration.scaledMaximumFlingVelocity.toFloat()
    }

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finish(0f)
                val found = if (canStart() && isForContent(ev)) findFolder(ev) else null
                if (found == null) return false
                icon = found
                pointerId = ev.getPointerId(0)
                down.set(ev.x, ev.y)
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> if (icon != null) decide(ev)
            // Two fingers may be a pinch.
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> finish(0f)
        }
        return isDragging
    }

    private fun decide(ev: MotionEvent) {
        velocityTracker?.addMovement(ev)
        val index = ev.findPointerIndex(pointerId)
        if (index < 0) {
            finish(0f)
            return
        }
        val dx = ev.getX(index) - down.x
        val dy = ev.getY(index) - down.y
        if (max(abs(dx), abs(dy)) < touchSlop) return
        val along = alongFolder(dx, dy)
        val isVertical = abs(along) >= abs(acrossFolder(dx, dy))
        val direction = if (along < 0) 1 else -1
        if (isVertical && canStart() && icon?.itemScroll?.canScroll(direction) == true) {
            isDragging = true
            start.set(ev.getX(index), ev.getY(index))
            icon?.itemScroll?.startDrag()
        } else {
            // Final for this gesture, so that it cannot change hands half way.
            finish(0f)
        }
    }

    /** The part of a movement on the screen that goes down in the folder. */
    private fun alongFolder(dx: Float, dy: Float) = dx * right.y + dy * below.y

    /** The part of a movement on the screen that goes to the right in the folder. */
    private fun acrossFolder(dx: Float, dy: Float) = dx * right.x + dy * below.x

    override fun onControllerTouchEvent(ev: MotionEvent): Boolean {
        if (!isDragging) return true
        velocityTracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val index = ev.findPointerIndex(pointerId)
                if (index >= 0) {
                    val along = alongFolder(ev.getX(index) - start.x, ev.getY(index) - start.y)
                    icon?.itemScroll?.dragTo(-along)
                }
            }
            MotionEvent.ACTION_POINTER_UP ->
                if (ev.getPointerId(ev.actionIndex) == pointerId) {
                    // Goes on with another finger from where the apps are.
                    val next = if (ev.actionIndex == 0) 1 else 0
                    start.offset(
                        ev.getX(next) - ev.getX(ev.actionIndex),
                        ev.getY(next) - ev.getY(ev.actionIndex),
                    )
                    pointerId = ev.getPointerId(next)
                    velocityTracker?.clear()
                }
            MotionEvent.ACTION_UP -> {
                val velocity =
                    velocityTracker?.run {
                        computeCurrentVelocity(1000, maxVelocity)
                        alongFolder(getXVelocity(pointerId), getYVelocity(pointerId))
                    } ?: 0f
                finish(-velocity)
            }
            MotionEvent.ACTION_CANCEL -> finish(0f)
        }
        return true
    }

    private fun finish(velocity: Float) {
        if (isDragging) icon?.itemScroll?.endDrag(velocity)
        isDragging = false
        icon = null
        pointerId = MotionEvent.INVALID_POINTER_ID
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onTouchControllerDestroyed() = finish(0f)

    override fun dump() = "FolderScrollController dragging:$isDragging"

    private fun canStart() =
        launcher.isInState(LauncherState.NORMAL) &&
            launcher.workspace.isFinishedSwitchingState &&
            !launcher.workspaceSelection.isActive &&
            !launcher.dragController.isDragging &&
            AbstractFloatingView.getTopOpenViewWithType(
                launcher,
                TYPE_TOUCH_CONTROLLER_NO_INTERCEPT,
            ) == null

    private fun isForContent(ev: MotionEvent): Boolean {
        if (ev.edgeFlags and Utilities.EDGE_NAV_BAR != 0 || isTrackpadMultiFingerSwipe(ev)) {
            return false
        }
        // Dragging with the mouse moves icons.
        return ev.source != InputDevice.SOURCE_MOUSE ||
            isTrackpadScroll(ev) ||
            !Utilities.shouldEnableMouseInteractionChanges(launcher)
    }

    /** Finds the folder that gets the touch and has more apps than fit. */
    private fun findFolder(ev: MotionEvent): FolderIcon? {
        var result: FolderIcon? = null
        launcher.workspace.forEachVisiblePage { page ->
            if (result == null && page is CellLayout) result = findFolder(page, ev)
        }
        return result
    }

    private fun findFolder(page: CellLayout, ev: MotionEvent): FolderIcon? {
        val items = page.shortcutsAndWidgets
        // From the top, as items can overlap in free layout.
        for (i in items.childCount - 1 downTo 0) {
            val child = items.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            points[0] = ev.x
            points[1] = ev.y
            points[2] = ev.x + PROBE_DISTANCE
            points[3] = ev.y
            points[4] = ev.x
            points[5] = ev.y + PROBE_DISTANCE
            Utilities.mapCoordInSelfToDescendant(child, launcher.dragLayer, points)
            val x = points[0]
            val y = points[1]
            if (x < 0 || y < 0 || x >= child.width || y >= child.height) continue
            if (child !is FolderIcon) return null
            // Touches beside the background go on to the item below.
            if (!child.isPointInBackground(x, y)) continue
            right.set((points[2] - x) / PROBE_DISTANCE, (points[3] - y) / PROBE_DISTANCE)
            below.set((points[4] - x) / PROBE_DISTANCE, (points[5] - y) / PROBE_DISTANCE)
            return child.takeIf { it.itemScroll.isOn && it.itemScroll.range > 0 }
        }
        return null
    }

    private companion object {
        const val PROBE_DISTANCE = 100f
    }
}
