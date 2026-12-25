/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.touch

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.util.FloatProperty
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.WindowInsets
import com.android.app.animation.Interpolators.LINEAR
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.LauncherState.EDIT_MODE
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.Utilities.EDGE_NAV_BAR
import com.android.launcher3.anim.AnimatorListeners.forSuccessCallback
import com.android.launcher3.anim.AnimatorPlaybackController
import com.android.launcher3.anim.SpringAnimationBuilder
import com.android.launcher3.states.StateAnimationConfig
import com.android.launcher3.states.StateAnimationConfig.ANIM_WORKSPACE_SCALE
import com.android.launcher3.states.StateAnimationConfig.ANIM_WORKSPACE_TRANSLATE
import com.android.launcher3.states.StateAnimationConfig.HANDLE_STATE_APPLY
import com.android.launcher3.touch.PinchTracker.State
import com.android.launcher3.util.TouchController
import kotlin.math.abs
import kotlin.math.hypot

/** Opens the small view of the home pages with a pinch, and closes it by spreading two fingers. */
class HomePinchController(private val launcher: Launcher) : TouchController {
    private companion object {
        const val SPRING_STIFFNESS = 400f
        const val SPRING_DAMPING = 0.95f
        const val MIN_VISIBLE_PROGRESS = 0.002f

        val PLAY_FRACTION =
            object : FloatProperty<AnimatorPlaybackController>("playFraction") {
                override fun get(controller: AnimatorPlaybackController) =
                    controller.progressFraction

                override fun setValue(controller: AnimatorPlaybackController, value: Float) =
                    controller.setPlayFraction(value)
            }
    }

    private val edit
        get() = launcher.homeEditController

    private val states
        get() = launcher.stateManager

    private val workspace
        get() = launcher.workspace

    private val tracker = PinchTracker(launcher.resources.displayMetrics.density)
    private var closing = false
    private var passedThreshold = false
    private var animation: AnimatorPlaybackController? = null
    private var settling: Animator? = null

    // Home, screen off or another state change has taken over.
    private val cancelListener =
        object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animator: Animator) = release()
        }

    /** Keeps a swipe controller waiting while two fingers may still become a pinch. */
    fun hold(other: TouchController): TouchController =
        object : TouchController {
            override fun onControllerInterceptTouchEvent(ev: MotionEvent) =
                !tracker.holdsOthers && other.onControllerInterceptTouchEvent(ev)

            override fun onControllerTouchEvent(ev: MotionEvent) = other.onControllerTouchEvent(ev)

            override fun dump(): String = other.dump()

            override fun onTouchControllerDestroyed() = other.onTouchControllerDestroyed()
        }

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The next gesture has to start from a stable state.
                settling?.end()
                closing = edit.isActive
                if (canPinch() && !isInGestureArea(ev)) tracker.firstDown(closing)
                else tracker.refuse()
            }
            MotionEvent.ACTION_POINTER_DOWN ->
                if (isInGestureArea(ev)) {
                    tracker.refuse()
                } else {
                    nextDown(ev)
                    if (tracker.state == State.UNDECIDED) {
                        workspace.cancelCurrentPageLongPress()
                        launcher.hotseat.cancelLongPress()
                    }
                }
            MotionEvent.ACTION_MOVE ->
                if (tracker.state == State.UNDECIDED) {
                    // A child may have kept some events of this gesture for itself.
                    if (ev.pointerCount != 2) tracker.refuse() else if (move(ev)) begin()
                }
            MotionEvent.ACTION_POINTER_UP -> tracker.lift(ev.eventTime)
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> tracker.refuse()
        }
        if (tracker.holdsOthers) workspace.holdPageSwipe(ev.eventTime)
        return tracker.state == State.PINCHING
    }

    override fun onControllerTouchEvent(ev: MotionEvent): Boolean {
        if (tracker.state != State.PINCHING) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                move(ev)
                follow()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                nextDown(ev)
                settle(false, 0f)
            }
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_UP ->
                settle(tracker.lift(ev.eventTime), tracker.velocity(ev.eventTime))
            MotionEvent.ACTION_CANCEL -> {
                tracker.end()
                settle(false, 0f)
            }
        }
        return true
    }

    /** The device profile has changed, so the animation leads to outdated positions. */
    override fun onTouchControllerDestroyed() = finish(states.currentStableState)

    override fun dump() = "HomePinchController state:${tracker.state} closing:$closing"

    private fun canPinch() = if (closing) edit.canLeaveByPinch() else edit.canEnter()

    private fun isInGestureArea(ev: MotionEvent): Boolean {
        if (ev.edgeFlags and EDGE_NAV_BAR != 0) return true
        val view = launcher.dragLayer
        val insets =
            view.rootWindowInsets?.getInsets(WindowInsets.Type.systemGestures()) ?: return true
        val x = ev.getX(ev.actionIndex)
        val y = ev.getY(ev.actionIndex)
        return x < insets.left ||
            x >= view.width - insets.right ||
            y < insets.top ||
            y >= view.height - insets.bottom
    }

    private fun nextDown(ev: MotionEvent) =
        tracker.nextDown(ev.eventTime, ev.getX(0), ev.getY(0), ev.getX(1), ev.getY(1))

    private fun move(ev: MotionEvent) =
        tracker.move(ev.eventTime, ev.getX(0), ev.getY(0), ev.getX(1), ev.getY(1))

    private fun begin() {
        if (!canPinch()) {
            tracker.refuse()
            return
        }
        // Both state geometry and visible elements depend on the controller being active.
        edit.prepare()
        tracker.begin(edit.layout.scale)
        passedThreshold = false
        val config =
            StateAnimationConfig().apply {
                duration = 2L * launcher.dragLayer.height
                // A reapply would end in the target state. finish() applies the right one instead.
                animProps = HANDLE_STATE_APPLY
                setInterpolator(ANIM_WORKSPACE_SCALE, LINEAR)
                setInterpolator(ANIM_WORKSPACE_TRANSLATE, LINEAR)
            }
        val controller =
            states.createAnimationToNewWorkspace(if (closing) NORMAL else EDIT_MODE, config)
        animation = controller
        controller.target.addListener(cancelListener)
        controller.dispatchOnStart()
        follow()
    }

    private fun follow() {
        animation?.setPlayFraction(tracker.progress)
        if (!passedThreshold && tracker.progress >= PinchTracker.COMPLETE_PROGRESS) {
            passedThreshold = true
            launcher.dragLayer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun settle(complete: Boolean, velocity: Float) {
        val controller = animation ?: return
        val state = if (complete != closing) EDIT_MODE else NORMAL
        val spring =
            SpringAnimationBuilder(launcher)
                .setStartValue(tracker.progress)
                .setEndValue(if (complete) 1f else 0f)
                .setStartVelocity(velocity)
                .setMinimumVisibleChange(MIN_VISIBLE_PROGRESS)
                .setStiffness(SPRING_STIFFNESS)
                .setDampingRatio(SPRING_DAMPING)
                .build(controller, PLAY_FRACTION)
        spring.addListener(forSuccessCallback { finish(state) })
        settling = spring
        spring.start()
    }

    /**
     * Applies all properties of [state]. The state manager is still in the target state of the
     * animation, also after a cancelled gesture.
     */
    private fun finish(state: LauncherState) {
        if (animation == null) return
        release()
        states.goToState(state, false)
    }

    private fun release() {
        animation = null
        tracker.end()
        val spring = settling
        settling = null
        spring?.cancel()
    }
}

/** Tells a pinch from other gestures and measures its progress. All positions are in pixels. */
class PinchTracker(density: Float) {
    enum class State {
        REFUSED,
        ONE_FINGER,
        UNDECIDED,
        PINCHING,
        ENDED,
    }

    companion object {
        const val COMPLETE_PROGRESS = 0.35f
        private const val COMPLETE_VELOCITY = 0.8f
        private const val THRESHOLD_DP = 24
        private const val MIN_START_DP = 48
        private const val VELOCITY_WINDOW_MS = 100
    }

    private class Sample(val time: Long, val distance: Float)

    private val threshold = THRESHOLD_DP * density
    private val minStart = MIN_START_DP * density
    private val samples = ArrayDeque<Sample>()

    private var closing = false
    private var downDistance = 0f
    private var downX = 0f
    private var downY = 0f
    private var distance = 0f
    private var progressPerPixel = 0f

    var state = State.REFUSED
        private set

    var progress = 0f
        private set

    /** After an undecided pinch the remaining finger must not start a swipe either. */
    val holdsOthers
        get() = state == State.UNDECIDED || state == State.ENDED

    fun firstDown(closing: Boolean) {
        this.closing = closing
        progress = 0f
        samples.clear()
        state = State.ONE_FINGER
    }

    /** The second finger starts the measurement, every further one gives up. */
    fun nextDown(time: Long, x0: Float, y0: Float, x1: Float, y1: Float) {
        when (state) {
            State.ONE_FINGER -> {
                downDistance = hypot(x1 - x0, y1 - y0)
                downX = (x0 + x1) / 2
                downY = (y0 + y1) / 2
                measure(time, downDistance)
                state = State.UNDECIDED
            }
            State.UNDECIDED -> refuse()
            else -> end()
        }
    }

    /** Returns true once the fingers are a pinch. The caller then calls [begin] or [refuse]. */
    fun move(time: Long, x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
        if (state != State.UNDECIDED && state != State.PINCHING) return false
        measure(time, hypot(x1 - x0, y1 - y0))
        if (state == State.PINCHING) {
            updateProgress()
            return false
        }
        val drift = hypot((x0 + x1) / 2 - downX, (y0 + y1) / 2 - downY)
        val change = if (closing) distance - downDistance else downDistance - distance
        if (change > threshold && change > drift) return true
        if (drift > threshold && drift >= abs(change)) refuse()
        return false
    }

    /** [scale] is the size of the pages in the small view, relative to their full size. */
    fun begin(scale: Float) {
        val factor = if (closing) scale else -1f
        progressPerPixel = factor / (1 - scale) / startDistance
        state = State.PINCHING
        updateProgress()
    }

    /** One finger was lifted. Returns whether the pinch went far enough or was quick enough. */
    fun lift(time: Long): Boolean {
        val complete =
            state == State.PINCHING &&
                (progress >= COMPLETE_PROGRESS || velocity(time) > COMPLETE_VELOCITY)
        if (state == State.UNDECIDED) state = State.ENDED else end()
        return complete
    }

    fun end() {
        if (state == State.PINCHING) state = State.ENDED
    }

    fun refuse() {
        state = State.REFUSED
    }

    /** Progress per second, positive towards the target. */
    fun velocity(time: Long): Float {
        dropOldSamples(time)
        val first = samples.firstOrNull() ?: return 0f
        val last = samples.last()
        if (last.time == first.time) return 0f
        return (last.distance - first.distance) * progressPerPixel * 1000 / (last.time - first.time)
    }

    private val startDistance
        get() = downDistance.coerceAtLeast(minStart)

    private fun updateProgress() {
        progress = ((distance - startDistance) * progressPerPixel).coerceIn(0f, 1f)
    }

    private fun measure(time: Long, newDistance: Float) {
        distance = newDistance
        dropOldSamples(time)
        samples.addLast(Sample(time, newDistance))
    }

    private fun dropOldSamples(time: Long) {
        while (samples.isNotEmpty() && time - samples.first().time > VELOCITY_WINDOW_MS) {
            samples.removeFirst()
        }
    }
}
