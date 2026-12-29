// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.animation.ValueAnimator
import android.graphics.Outline
import android.graphics.Rect
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import androidx.core.view.children
import com.android.app.animation.Interpolators.SCROLL
import com.android.launcher3.Launcher
import com.android.launcher3.Utilities
import com.android.launcher3.Workspace
import com.android.launcher3.anim.AnimatorListeners.forSuccessCallback
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Moves a stack from the shown widget to the next or previous one, as a swipe moves the home pages.
 * The [Workspace] asks [start] when its own rules let a page move, so that the owner of a gesture
 * is settled once. All positions are in the stack, which can be scaled and rotated.
 */
class WidgetStackSwipe(private val stack: WidgetStackView, private val launcher: Launcher?) {
    private enum class Gesture {
        NONE,
        /** The widget has the events, and nobody has taken the gesture yet. */
        WAITING,
        /** The widgets follow the finger. */
        OWNED,
        /** The movement has ended, but not the gesture. It does not go to anybody else. */
        ENDED,
    }

    /** Null in a preview. */
    internal var workspace: Workspace<*>? = null
        get() = field ?: launcher?.workspace

    private var gesture = Gesture.NONE
    private var activePointer = 0
    private var downX = 0f
    private var lastX = 0f
    private var totalMotion = 0f
    private var isWidgetTouched = false
    private var isTouched = false
    private var tracker: VelocityTracker? = null

    /** 1 while the next widget is in sight, -1 for the previous one, 0 at rest. */
    private var direction = 0
    private var offset = 0f

    /** The [offset] that has the neighbour in place. */
    private var travel = 0f
    private var animator: ValueAnimator? = null
    private var endsAtNeighbour = false
    private var change = StackChange.SWIPE

    private var dots: WidgetStackDots? = null

    // A movement that starts before this runs is another one, and has the new width.
    private val finishAfterLayout = Runnable { finish() }

    // The shown widget alone sets the usual outline, which can be smaller than its neighbour.
    private val frame =
        object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, stack.enforcedCornerRadius)
                outline.alpha = 0f
            }
        }

    val isMoving
        get() = direction != 0

    val ownsGesture
        get() = gesture == Gesture.OWNED || gesture == Gesture.ENDED

    private val isRtl
        get() = Utilities.isRtl(stack.resources)

    private val isNearNeighbour
        get() = abs(offset) > abs(travel) / 2

    private val goesToNeighbour
        get() = isMoving && if (animator != null) endsAtNeighbour else isNearNeighbour

    /** The index that [finish] shows. */
    val destination
        get() = stack.shownIndex + if (goesToNeighbour) direction else 0

    fun dispatchTouchEvent(ev: MotionEvent, toWidget: (MotionEvent) -> Boolean): Boolean {
        val action = ev.actionMasked
        val isLast = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        isTouched = !isLast
        if (action == MotionEvent.ACTION_DOWN) onDown(ev)
        tracker?.addMovement(ev)
        if (!ownsGesture) {
            if (isLast) endGesture()
            return toWidget(ev)
        }
        val index = ev.findPointerIndex(activePointer)
        val x = if (index < 0) lastX else ev.getX(index)
        if (isWidgetTouched) {
            isWidgetTouched = false
            val cancel = MotionEvent.obtain(ev)
            cancel.action = MotionEvent.ACTION_CANCEL
            toWidget(cancel)
            cancel.recycle()
            // As for a page, the way up to here only counts for the release.
            totalMotion = abs(x - downX)
            lastX = x
        }
        if (gesture == Gesture.OWNED) {
            when (action) {
                MotionEvent.ACTION_MOVE -> {
                    totalMotion += abs(x - lastX)
                    moveTo(offset + x - lastX)
                    lastX = x
                }
                MotionEvent.ACTION_UP -> {
                    totalMotion += abs(x - lastX)
                    release(x)
                }
                MotionEvent.ACTION_CANCEL -> settle(isNearNeighbour, 0)
            }
        }
        if (isLast) endGesture()
        return true
    }

    private fun onDown(ev: MotionEvent) {
        endGesture()
        val pages = workspace ?: return
        // The finger catches moving widgets like a moving page, unless they have almost arrived.
        val rest = abs((if (endsAtNeighbour) travel else 0f) - offset)
        val slop = ViewConfiguration.get(stack.context).scaledPagingTouchSlop
        val catches = isMoving && rest >= slop / 3 && pages.canSwipeStacks()
        val isFirstFinger = pages.setStackUnderFinger(stack, ev, catches)
        val isCaught = catches && isFirstFinger
        if (isCaught) {
            stopAnimator()
            change = StackChange.SWIPE
        } else finish()
        if (!isFirstFinger) return
        gesture = if (isCaught) Gesture.OWNED else Gesture.WAITING
        isWidgetTouched = !isCaught
        activePointer = ev.getPointerId(0)
        downX = ev.x
        lastX = ev.x
        totalMotion = 0f
        tracker = VelocityTracker.obtain()
    }

    /**
     * Takes the gesture if there is a widget in the direction of a finger that moved by [deltaX].
     */
    fun start(deltaX: Float): Boolean {
        if (gesture == Gesture.WAITING) {
            gesture =
                if (begin(if ((deltaX < 0) != isRtl) 1 else -1)) Gesture.OWNED else Gesture.NONE
        }
        if (!ownsGesture) return false
        stack.parent.requestDisallowInterceptTouchEvent(true)
        return true
    }

    /** Two fingers are not a swipe. A gesture without an owner stays with the widget and page. */
    fun onSecondFinger() {
        if (gesture == Gesture.WAITING) endGesture()
        if (gesture != Gesture.OWNED) return
        gesture = Gesture.ENDED
        settle(isNearNeighbour, 0)
    }

    /** Ends everything at once, because the widgets go away or change. */
    fun leave() {
        finish()
        workspace?.releaseStackUnderFinger(stack)
        if (gesture == Gesture.WAITING) endGesture()
    }

    private fun endGesture() {
        gesture = Gesture.NONE
        tracker?.recycle()
        tracker = null
    }

    /** Handles the wheel and touchpad like a page. At the ends the page gets the event. */
    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val pages = workspace ?: return false
        val step = pages.getScrollDirection(event)
        if (step == 0) return false
        // One widget at a time, as a touchpad sends many of these events. A finger goes first.
        if (isMoving || isTouched) return true
        // Unlike a finger, the wheel does not move a page until the state has changed completely.
        if (pages.isSwitchingState || !pages.canSwipeStacks() || !begin(step)) return false
        settle(true, 0)
        return true
    }

    /**
     * Shows the next (1) or previous (-1) widget for an accessibility action or a key. A second one
     * goes on from where the first one was going.
     */
    fun step(direction: Int): Boolean {
        val pages = workspace ?: return false
        if (isTouched || pages.isSwitchingState || !pages.canSwipeStacks()) return false
        if (!stack.hasNeighbour(direction)) return false
        finish()
        if (!begin(direction)) return false
        change = StackChange.COMMAND
        settle(true, 0)
        return true
    }

    private fun begin(step: Int): Boolean {
        if (isMoving || stack.width == 0 || stack.neighbour(step) == null) return false
        direction = step
        change = StackChange.SWIPE
        travel = if ((step > 0) != isRtl) -stack.width.toFloat() else stack.width.toFloat()
        stack.outlineProvider = frame
        if (dots == null) dots = WidgetStackDots(stack)
        dots?.show(stack.members.size)
        placeDots()
        moveTo(0f)
        return true
    }

    private fun moveTo(position: Float) {
        if (!isMoving) return
        offset = position.coerceIn(min(0f, travel), max(0f, travel))
        // Both can be inflated again at any time, so they are not kept.
        stack.shownHost?.translationX = offset
        stack.neighbour(direction)?.run {
            visibility = View.VISIBLE
            translationX = offset - travel
        }
        val progress = offset / travel
        dots?.moveTo(stack.shownIndex + direction * progress, progress)
    }

    /** Keeps the dots inside the clip that applies after the movement, at both of its ends. */
    private fun placeDots() {
        val dots = dots?.takeIf { it.isShown } ?: return
        val shown = clipOf(stack.shownHost) ?: return
        val next = stack.members.getOrNull(stack.shownIndex + direction)
        val nextHost = stack.children.firstOrNull { it.tag === next }
        dots.place(shown, clipOf(nextHost) ?: shown, stack.enforcedCornerRadius, isMoving)
    }

    /** For a change of the widgets, which the dots would show too late. */
    fun dropDots() {
        dots?.drop()
    }

    /** What the stack is clipped to while [host] is shown, or null before its first layout. */
    private fun clipOf(host: View?): Rect? {
        if (host !is LauncherAppWidgetHostView || host.width == 0) return null
        val clip = Rect()
        if (host.hasEnforcedCornerRadius()) {
            RoundedCornerEnforcement.findBackground(host)?.let {
                RoundedCornerEnforcement.computeRoundedRectangle(stack, it, clip)
            }
        }
        // An empty outline does not clip.
        if (clip.isEmpty || !clip.intersect(0, 0, stack.width, stack.height)) {
            clip.set(0, 0, stack.width, stack.height)
        }
        return clip
    }

    private fun release(x: Float) {
        val pages = workspace ?: return finish()
        val maxVelocity = ViewConfiguration.get(stack.context).scaledMaximumFlingVelocity.toFloat()
        val velocity =
            tracker?.run {
                computeCurrentVelocity(1000, maxVelocity)
                getXVelocity(activePointer).toInt()
            } ?: 0
        val side = pages.getReleaseDirection(x - downX, velocity, totalMotion, stack.width)
        settle(if (side == 0f) isNearNeighbour else side == sign(travel), velocity)
    }

    private fun settle(atNeighbour: Boolean, velocity: Int) {
        if (!isMoving) return
        endsAtNeighbour = atNeighbour
        val end = if (atNeighbour) travel else 0f
        val pages = workspace
        if (pages == null || offset == end || !ValueAnimator.areAnimatorsEnabled()) {
            end(atNeighbour)
            return
        }
        animator =
            ValueAnimator.ofFloat(offset, end).apply {
                duration =
                    pages
                        .getSnapDuration(stack.width, (end - offset).roundToInt(), velocity)
                        .toLong()
                interpolator = SCROLL
                addUpdateListener { moveTo(it.animatedValue as Float) }
                addListener(forSuccessCallback { finish() })
                start()
            }
    }

    /** Ends a movement at once where it is going, or at the nearest widget. */
    fun finish() = end(goesToNeighbour)

    private fun end(atNeighbour: Boolean) {
        if (!isMoving) return
        moveTo(if (atNeighbour) travel else 0f)
        stack.showMember(stack.shownIndex + if (atNeighbour) direction else 0, change)
    }

    /** Forgets a movement. For [WidgetStackView.showMember], which has the widgets in place. */
    fun reset() {
        if (!isMoving) return
        direction = 0
        offset = 0f
        stopAnimator()
        stack.removeCallbacks(finishAfterLayout)
        stack.children.forEach { it.translationX = 0f }
        dots?.hide()
        if (gesture == Gesture.OWNED) gesture = Gesture.ENDED
    }

    private fun stopAnimator() {
        val running = animator
        animator = null
        running?.cancel()
    }

    /** Keeps the clip of a movement, which every layout replaces by the one of the shown widget. */
    fun onLayout() {
        placeDots()
        if (!isMoving) return
        if (abs(travel) == stack.width.toFloat()) stack.outlineProvider = frame
        else stack.post(finishAfterLayout)
    }
}
