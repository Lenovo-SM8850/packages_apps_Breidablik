/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.view.MotionEvent
import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_POINTER_UP
import android.view.MotionEvent.ACTION_UP
import android.view.View
import com.android.launcher3.Launcher
import com.android.launcher3.util.TouchController

/** Moves the selected items with the finger that holds one of them. */
class SelectionDrag(private val launcher: Launcher) : TouchController {

    /** Where the items can be dropped on another page. Only in the small view. */
    internal var pageTarget: PageDropTarget? = null

    private var view: SelectionDragView? = null
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var touchX = 0f
    private var touchY = 0f

    private val isDragging
        get() = view?.isHeld == true

    // A long press of a screen reader has no finger that could move the items.
    val canStart
        get() = pointerId != MotionEvent.INVALID_POINTER_ID && view == null

    /** Picks up [items], of which the first is the one under the finger. */
    fun start(items: List<View>): Boolean {
        if (!canStart || items.isEmpty()) return false
        view =
            SelectionDragView(launcher, items, pageTarget) { view = null }
                .also {
                    it.show()
                    it.moveTo(touchX, touchY)
                }
        return true
    }

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        val wasDragging = isDragging
        handle(ev)
        return wasDragging
    }

    override fun onControllerTouchEvent(ev: MotionEvent): Boolean {
        handle(ev)
        return true
    }

    override fun onTouchControllerDestroyed() {
        view?.cancel()
    }

    private fun handle(ev: MotionEvent) {
        val action = ev.actionMasked
        if (action == ACTION_DOWN) pointerId = ev.getPointerId(0)
        val index = ev.findPointerIndex(pointerId)
        if (index >= 0) {
            touchX = ev.getX(index)
            touchY = ev.getY(index)
            view?.moveTo(touchX, touchY)
        }
        val isLifted =
            action == ACTION_UP ||
                (action == ACTION_POINTER_UP && ev.getPointerId(ev.actionIndex) == pointerId)
        if (isLifted || action == ACTION_CANCEL) {
            pointerId = MotionEvent.INVALID_POINTER_ID
            // Such as a palm, while another finger stays.
            val isCanceled = !isLifted || (ev.flags and MotionEvent.FLAG_CANCELED) != 0
            if (isCanceled) view?.cancel() else view?.release()
        }
    }
}
