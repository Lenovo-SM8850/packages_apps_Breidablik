/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver.OnGlobalLayoutListener
import androidx.core.view.children
import androidx.core.view.isVisible
import com.android.app.animation.Interpolators.EMPHASIZED_DECELERATE
import com.android.app.animation.Interpolators.LINEAR
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_ALL
import com.android.launcher3.AbstractFloatingView.TYPE_LISTENER
import com.android.launcher3.CellLayout
import com.android.launcher3.HotseatBackground
import com.android.launcher3.LauncherState
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.Reorderable
import com.android.launcher3.statemanager.StateManager.StateListener
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.quickstep.SystemUiProxy
import com.android.systemui.shared.system.smartspace.ILauncherUnlockAnimationController
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Grows and fades in the items of the visible page and the dock, ring by ring, on unlock. */
class LauncherUnlockAnimator(launcher: QuickstepLauncher) :
    ILauncherUnlockAnimationController.Stub() {

    private class Item(val view: View, val ring: Int) {
        var progress = -1f
    }

    // Cleared on destroy, since System UI can hold this binder longer than the activity lives.
    private var launcher: QuickstepLauncher? = launcher

    // Not empty from prepareForUnlock until the end values are set.
    private val items = ArrayList<Item>()
    private var maxRing = 0
    private var dockBackground: HotseatBackground? = null
    private var progress = 1f
    private var animator: ValueAnimator? = null

    private val timeoutRunnable = Runnable { end() }

    // Measuring an icon resets its scale, so set it again before the frame is drawn.
    private val layoutListener = OnGlobalLayoutListener { applyProgress(force = true) }

    private val stateListener =
        object : StateListener<LauncherState> {
            override fun onStateTransitionStart(toState: LauncherState) {
                if (toState != NORMAL) end()
            }
        }

    init {
        register(true)
    }

    fun onDestroy() {
        end()
        register(false)
        launcher = null
    }

    private fun register(enabled: Boolean) {
        val launcher = launcher ?: return
        SystemUiProxy.INSTANCE.get(launcher)
            .setLauncherUnlockAnimationController(
                launcher.javaClass.name,
                if (enabled) this else null,
            )
    }

    override fun prepareForUnlock(
        animateSmartspace: Boolean,
        lockscreenSmartspaceBounds: Rect?,
        selectedPage: Int,
    ) = MAIN_EXECUTOR.execute { prepare() }

    override fun setUnlockAmount(amount: Float, forceIfAnimating: Boolean) =
        MAIN_EXECUTOR.execute { setAmount(amount, forceIfAnimating) }

    override fun playUnlockAnimation(unlocked: Boolean, duration: Long, startDelay: Long) =
        MAIN_EXECUTOR.execute { play(unlocked, duration, startDelay) }

    override fun setSmartspaceSelectedPage(selectedPage: Int) {}

    override fun setSmartspaceVisibility(visibility: Int) {}

    override fun dispatchSmartspaceStateToSysui() {}

    private fun prepare() {
        end()
        val launcher = launcher ?: return
        if (!canAnimate(launcher)) return
        collectItems(launcher)
        if (items.isEmpty()) return

        progress = 0f
        applyProgress(force = true)
        launcher.stateManager.addStateListener(stateListener)
        launcher.dragLayer.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        restartTimeout()
    }

    private fun setAmount(amount: Float, forceIfAnimating: Boolean) {
        if (items.isEmpty() || (animator != null && !forceIfAnimating)) return
        if (amount >= 1f) {
            end()
            return
        }
        cancelAnimator()
        progress = max(0f, amount)
        applyProgress(force = false)
        restartTimeout()
    }

    private fun play(unlocked: Boolean, duration: Long, startDelay: Long) {
        if (items.isEmpty() || animator != null) return
        if (!unlocked || duration <= 0) {
            end()
            return
        }
        MAIN_EXECUTOR.handler.removeCallbacks(timeoutRunnable)
        val anim = ValueAnimator.ofFloat(progress, 1f)
        anim.duration = duration
        anim.startDelay = max(0L, startDelay)
        anim.interpolator = LINEAR
        anim.addUpdateListener {
            progress = it.animatedValue as Float
            applyProgress(force = false)
        }
        anim.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = end()
            }
        )
        animator = anim
        anim.start()
    }

    /** Leaves every item at full size and opacity. Safe to call at any time. */
    private fun end() {
        MAIN_EXECUTOR.handler.removeCallbacks(timeoutRunnable)
        cancelAnimator()
        if (items.isEmpty()) return
        progress = 1f
        applyProgress(force = true)
        items.clear()
        dockBackground = null
        launcher?.let {
            it.stateManager.removeStateListener(stateListener)
            it.dragLayer.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        }
    }

    private fun cancelAnimator() {
        val anim = animator ?: return
        animator = null
        anim.removeAllListeners()
        anim.cancel()
    }

    // System UI may die or give up between preparing and playing.
    private fun restartTimeout() {
        MAIN_EXECUTOR.handler.removeCallbacks(timeoutRunnable)
        MAIN_EXECUTOR.handler.postDelayed(timeoutRunnable, PREPARED_TIMEOUT_MS)
    }

    private fun canAnimate(launcher: QuickstepLauncher) =
        ValueAnimator.areAnimatorsEnabled() &&
            launcher.isInState(NORMAL) &&
            !launcher.workspace.isOverlayShown &&
            AbstractFloatingView.getTopOpenViewWithType(
                launcher,
                TYPE_ALL and TYPE_LISTENER.inv(),
            ) == null

    private fun collectItems(launcher: QuickstepLauncher) {
        maxRing = 0
        val pages = ArrayList<CellLayout>()
        launcher.workspace.forEachVisiblePage { if (it is CellLayout) pages.add(it) }
        if (pages.isEmpty()) return

        val area = Rect()
        val bounds = Rect()
        pages.forEach {
            launcher.dragLayer.getDescendantRectRelativeToSelf(it.shortcutsAndWidgets, bounds)
            area.union(bounds)
        }
        val grid = pages[0]
        val cellWidth = grid.shortcutsAndWidgets.width / grid.countX.toFloat()
        val cellHeight = grid.shortcutsAndWidgets.height / grid.countY.toFloat()
        if (area.isEmpty || cellWidth <= 0f || cellHeight <= 0f) return

        fun addItem(view: View) {
            if (!view.isVisible || view.width == 0 || view.height == 0) return
            val x = bounds.left + view.left + view.width / 2f
            val y = bounds.top + view.top + view.height / 2f
            val cells =
                max(
                    abs(x - area.exactCenterX()) / cellWidth,
                    abs(y - area.exactCenterY()) / cellHeight,
                )
            val ring = (cells + RING_ROUNDING).toInt()
            maxRing = max(maxRing, ring)
            items.add(Item(view, ring))
        }

        val hotseat = launcher.hotseat
        dockBackground = hotseat.background as? HotseatBackground
        (pages + hotseat).forEach {
            val container = it.shortcutsAndWidgets
            launcher.dragLayer.getDescendantRectRelativeToSelf(container, bounds)
            container.children.forEach(::addItem)
        }
        launcher.dragLayer.getDescendantRectRelativeToSelf(hotseat, bounds)
        addItem(hotseat.qsb)
        addItem(hotseat.allAppsButtonContainer)
    }

    private fun applyProgress(force: Boolean) {
        val ringDelay = if (maxRing == 0) 0f else min(RING_DELAY, MAX_TOTAL_DELAY / maxRing)
        val run = 1f - ringDelay * maxRing

        fun ringProgress(ring: Int) =
            // The last ring can miss 1 by a rounding error.
            if (progress >= 1f) 1f else ((progress - ring * ringDelay) / run).coerceIn(0f, 1f)

        // It is behind the dock icons, which are in the outer rings.
        dockBackground?.visibility = min(1f, ringProgress(maxRing) / FADE_FRACTION)
        items.forEach {
            val value = ringProgress(it.ring)
            if (!force && value == it.progress) return@forEach
            it.progress = value

            val scale =
                START_SCALE + (1f - START_SCALE) * EMPHASIZED_DECELERATE.getInterpolation(value)
            val view = it.view
            if (view is Reorderable) {
                view.reorderBounceScale = scale
            } else {
                view.scaleX = scale
                view.scaleY = scale
            }
            // Composited with the view's own alpha, which other code sets.
            view.transitionAlpha = min(1f, value / FADE_FRACTION)
        }
    }

    private companion object {
        const val START_SCALE = 0.65f
        const val FADE_FRACTION = 0.25f

        // Fractions of the total duration.
        const val RING_DELAY = 0.08f
        const val MAX_TOTAL_DELAY = 0.5f

        // Keeps an item on a cell boundary in the same ring despite pixel rounding.
        const val RING_ROUNDING = 0.1f

        const val PREPARED_TIMEOUT_MS = 2000L
    }
}
