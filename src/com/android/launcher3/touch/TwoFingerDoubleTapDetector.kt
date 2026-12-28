/*
 * SPDX-FileCopyrightText: Evolution X
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.touch

import android.content.Context
import android.graphics.PointF
import android.util.SparseArray
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import java.util.function.Predicate
import kotlin.math.hypot

/**
 * Recognizes two taps with two fingers at about the same place. [canTouchDown] tells for the event
 * of each finger that comes down whether it may be part of them.
 */
class TwoFingerDoubleTapDetector(
    context: Context,
    private val canTouchDown: Predicate<MotionEvent>,
) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop
    private val tapTimeout = ViewConfiguration.getTapTimeout()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout()

    // Where the fingers of the present touch came down, by pointer id.
    private val downs = SparseArray<PointF>()
    private var isTap = false
    private var isLifting = false
    private var stepTime = 0L

    // The point between the fingers of the first tap.
    private var firstTap: PointF? = null
    private var firstTapTime = 0L

    /** Returns true at the end of the second tap. */
    fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (ev.eventTime - firstTapTime > doubleTapTimeout) firstTap = null
                downs.clear()
                isLifting = false
                isTap = ev.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                addFinger(ev)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (downs.size() != 1 || isLifting || !isInTime(ev)) cancel()
                addFinger(ev)
                // The finger that is already down can have moved since the last sample.
                if (!isStill(ev)) cancel()
            }
            MotionEvent.ACTION_MOVE -> if (!isStill(ev)) cancel()
            MotionEvent.ACTION_POINTER_UP -> {
                // The fingers may rest a little longer than it takes the second one to follow.
                val isHeld = ev.eventTime - stepTime > doubleTapTimeout
                if (downs.size() != 2 || isLifting || isHeld || !isStill(ev)) cancel()
                isLifting = true
                stepTime = ev.eventTime
            }
            MotionEvent.ACTION_UP -> {
                if (!isLifting || !isInTime(ev) || !isStill(ev)) cancel()
                return isTap && finishTap(ev.eventTime)
            }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return false
    }

    /** The present touch is something else, and a tap before it does not count either. */
    fun cancel() {
        isTap = false
        firstTap = null
    }

    private fun addFinger(ev: MotionEvent) {
        if (!isTap || !canTouchDown.test(ev)) {
            cancel()
            return
        }
        val index = ev.actionIndex
        downs.put(ev.getPointerId(index), PointF(ev.getX(index), ev.getY(index)))
        stepTime = ev.eventTime
    }

    // The second finger has the time of a tap to follow the first one, down as well as up.
    private fun isInTime(ev: MotionEvent) = ev.eventTime - stepTime <= tapTimeout

    private fun isStill(ev: MotionEvent) =
        (0 until ev.pointerCount).all { pointer ->
            val down = downs[ev.getPointerId(pointer)]
            down != null &&
                isNear(down, ev.getX(pointer), ev.getY(pointer)) &&
                (0 until ev.historySize).all {
                    isNear(down, ev.getHistoricalX(pointer, it), ev.getHistoricalY(pointer, it))
                }
        }

    private fun isNear(down: PointF, x: Float, y: Float) =
        hypot(x - down.x, y - down.y) <= touchSlop

    private fun finishTap(time: Long): Boolean {
        isTap = false
        val a = downs.valueAt(0)
        val b = downs.valueAt(1)
        val tap = PointF((a.x + b.x) / 2, (a.y + b.y) / 2)
        val first = firstTap
        if (first != null && hypot(tap.x - first.x, tap.y - first.y) <= doubleTapSlop) {
            firstTap = null
            return true
        }
        firstTap = tap
        firstTapTime = time
        return false
    }
}
