/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.os.SystemClock
import android.view.View
import androidx.annotation.MainThread
import com.android.app.animation.Interpolators.EMPHASIZED_DECELERATE
import com.android.app.animation.Interpolators.LINEAR
import com.android.app.animation.Interpolators.clampToProgress
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.DeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState.EDIT_MODE
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.LauncherUiState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_IDS
import com.android.launcher3.anim.AnimatedFloat
import com.android.launcher3.anim.AnimatorListeners
import com.android.launcher3.anim.PropertySetter
import com.android.launcher3.homeedit.HomeEditLayout.Bounds
import com.android.launcher3.homeedit.HomeEditLayout.Sizes
import com.android.launcher3.taskbar.TaskbarManagerImpl.ENABLE_TASKBAR_URI
import com.android.launcher3.util.SettingsCache
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs

@MainThread
class HomeEditController
@JvmOverloads
constructor(
    private val launcher: Launcher,
    private val showView: (Launcher) -> View = { HomeEditView.show(it) },
) {
    enum class Mode {
        NONE,
        PAGES,
        SELECTING,
    }

    fun interface Listener {
        fun onModeChanged(mode: Mode)

        fun onPagesChanged() {}

        /** Returns whether it closed something that stands in the small view. */
        fun onBackInvoked() = false
    }

    companion object {
        private const val MAX_PAGES = 20
        /** The time in which the small view grows back. */
        private const val SIDE_PAGE_EXIT_MS = 250
        /** Longer than a page scroll, a state animation or a rebind after a rotation. */
        private const val ENTER_WAIT_MS = 1500L

        // getVisibleElements receives only LauncherUiState, including on the taskbar thread.
        private val editing =
            Collections.synchronizedSet(
                Collections.newSetFromMap(WeakHashMap<LauncherUiState, Boolean>())
            )

        fun isEditing(state: LauncherUiState) = state in editing
    }

    private val states
        get() = launcher.stateManager

    private val workspace
        get() = launcher.workspace

    private var view: View? = null
    var listener: Listener? = null
    var mode = Mode.NONE
        private set(value) {
            if (field == value) return
            val switchingModes = field != Mode.NONE && value != Mode.NONE
            field = value
            if (switchingModes) {
                launcher.workspaceSelection.onModeChanged()
                workspace.updateAccessibilityFlags()
            }
            listener?.onModeChanged(value)
        }

    val isActive
        get() = mode != Mode.NONE

    /** How far the buttons in the place of the dock are shown. */
    val rowProgress = AnimatedFloat()

    /** How far the buttons around the pages and the check boxes are shown. */
    val controlsProgress = AnimatedFloat { value: Float ->
        launcher.workspaceSelection.setMarkAlpha(value)
    }

    /** Shows or hides everything that belongs to the small view along with the pages. */
    fun animateControls(setter: PropertySetter, show: Boolean) {
        controlsShown = show
        showSideMarker()
        val target = if (show) 1f else 0f
        val leave = clampToProgress(LINEAR, 0f, 0.3f)
        setter.setFloat(
            rowProgress,
            AnimatedFloat.VALUE,
            target,
            if (show) clampToProgress(EMPHASIZED_DECELERATE, 0.25f, 1f) else leave,
        )
        setter.setFloat(
            controlsProgress,
            AnimatedFloat.VALUE,
            target,
            if (show) clampToProgress(LINEAR, 0.2f, 0.7f) else leave,
        )
    }

    /** Whether the page before the first one is shown, which the workspace can scroll to. */
    var hasSidePage = false
        set(value) {
            if (field == value) return
            field = value
            showSideMarker()
            if (!value && isActive && workspace.isOnSidePage) workspace.snapToPage(0)
        }

    private var controlsShown = false

    private fun showSideMarker() =
        workspace.pageIndicator.setSideMarkerVisible(controlsShown && hasSidePage)

    val stableMode
        get() = if (states.currentStableState == EDIT_MODE) mode else Mode.NONE

    fun canEnter() =
        !isActive &&
            states.isInStableState(NORMAL) &&
            !states.isInTransition &&
            !launcher.isWorkspaceLocked &&
            launcher.model.isModelLoaded() &&
            !launcher.isSplitSelectionActive &&
            !launcher.dragController.isDragging &&
            AbstractFloatingView.getTopOpenView(launcher) == null &&
            workspace.canEnterHomeEdit()

    fun canLeaveByPinch() =
        isActive &&
            !workspace.isOnSidePage &&
            states.isInStableState(EDIT_MODE) &&
            !states.isInTransition &&
            !launcher.isWorkspaceLoading &&
            !launcher.dragController.isDragging &&
            AbstractFloatingView.getTopOpenView(launcher) == null &&
            workspace.canEnterHomeEdit()

    fun enter(): Boolean {
        if (!canEnter()) return false
        prepare()
        states.goToState(EDIT_MODE)
        return true
    }

    private var pendingEnter: Runnable? = null

    /**
     * Enters as soon as a page scroll, a state animation or a rebind that is still going on has
     * ended. Runs [onUnavailable] if the home screen stays busy, and nothing at all if something
     * else takes over in the meantime.
     */
    fun enterWhenReady(onUnavailable: Runnable) {
        cancelPendingEnter()
        if (isActive) return
        if (launcher.isInState(NORMAL)) states.finishInterruptedTransition()
        if (enter()) return
        val deadline = SystemClock.uptimeMillis() + ENTER_WAIT_MS
        pendingEnter =
            object : Runnable {
                override fun run() {
                    pendingEnter = null
                    val superseded =
                        isActive ||
                            !launcher.isStarted ||
                            !launcher.isInState(NORMAL) ||
                            launcher.dragController.isDragging ||
                            AbstractFloatingView.getTopOpenView(launcher) != null
                    if (superseded || enter()) return
                    if (SystemClock.uptimeMillis() >= deadline) {
                        onUnavailable.run()
                    } else {
                        pendingEnter = this
                        workspace.postOnAnimation(this)
                    }
                }
            }
        workspace.postOnAnimation(pendingEnter)
    }

    fun cancelPendingEnter() {
        pendingEnter?.let { workspace.removeCallbacks(it) }
        pendingEnter = null
    }

    @JvmOverloads
    fun restore(savedMode: String, editAllowed: Boolean, onExtraPage: Boolean = false) {
        restoreExtra = onExtraPage
        prepare(if (editAllowed && savedMode == Mode.SELECTING.name) Mode.SELECTING else Mode.PAGES)
    }

    fun prepare() = prepare(Mode.PAGES)

    private fun prepare(initialMode: Mode) {
        if (isActive) return
        rowProgress.value = 0f
        controlsProgress.value = 0f
        editing.add(launcher.launcherUiState)
        workspace.setHomeEditOverlayBlocked(true)
        workspace.pageIndicator.addOnLayoutChangeListener(dotsLayoutListener)
        mode = initialMode
        view = showView(launcher)
    }

    fun startSelecting() {
        if (
            mode == Mode.PAGES &&
                states.isInStableState(EDIT_MODE) &&
                !states.isInTransition &&
                !launcher.isWorkspaceLocked &&
                Utilities.isWorkspaceEditAllowed(launcher)
        ) {
            mode = Mode.SELECTING
        }
    }

    fun stopSelecting() {
        if (mode == Mode.SELECTING) mode = Mode.PAGES
    }

    private fun realPage(index: Int): Int {
        if (!EXTRA_EMPTY_SCREEN_IDS.contains(workspace.getScreenIdForPageIndex(index))) return index
        return (workspace.childCount - 2 * workspace.panelCount).coerceAtLeast(0)
    }

    fun exit(pageIndex: Int = workspace.currentPage) {
        if (!isActive) return
        if (workspace.isOnSidePage) workspace.snapToPage(0, SIDE_PAGE_EXIT_MS)
        else if (pageIndex in 0 until workspace.childCount) {
            workspace.setCurrentPage(realPage(pageIndex))
        }
        states.goToState(NORMAL)
    }

    /**
     * Leaves, and runs [action] when the home screen is back, unless something else comes first.
     */
    fun exitThen(action: Runnable) {
        if (!isActive) return
        workspace.setCurrentPage(realPage(workspace.currentPage))
        states.goToState(NORMAL, AnimatorListeners.forSuccessCallback(action))
    }

    fun onBackInvoked() {
        if (listener?.onBackInvoked() == true) return
        if (mode == Mode.SELECTING) stopSelecting() else exit()
    }

    private var syncingPages = false
    private var cleanupPending = false
    private var restoreExtra = false

    private fun hasRoomForExtraPage(extra: Boolean): Boolean {
        val count = workspace.pageCount / workspace.panelCount - (if (extra) 1 else 0)
        return count < MAX_PAGES
    }

    fun onPagesChanged() {
        if (!isActive || syncingPages || launcher.isWorkspaceLoading) return
        syncingPages = true
        try {
            val extra = workspace.hasExtraEmptyScreens()
            val editable = Utilities.isWorkspaceEditAllowed(launcher)
            if (!editable) stopSelecting()
            if (editable && hasRoomForExtraPage(extra)) {
                if (!extra) workspace.insertExtraEmptyScreens()
            } else if (extra) {
                workspace.removeExtraEmptyScreen(false)
            }
            workspace.updateAccessibilityFlags()
            listener?.onPagesChanged()
        } finally {
            syncingPages = false
        }
    }

    private var pageBeforeBind = -1
    private var screenBeforeBind = -1
    private var screenAfterBind = -1

    internal val willRestoreExtraPage: Boolean
        get() =
            isActive &&
                restoreExtra &&
                (screenAfterBind < 0 || !workspace.containsScreenId(screenAfterBind)) &&
                Utilities.isWorkspaceEditAllowed(launcher) &&
                hasRoomForExtraPage(workspace.hasExtraEmptyScreens())

    /** Goes to the page of [screenId] once the home screen is bound again. */
    fun showAfterRebind(screenId: Int) {
        if (isActive) screenAfterBind = screenId
    }

    fun beforeRebind() {
        if (!isActive || pageBeforeBind >= 0) return
        val index = workspace.currentPage
        val screen = workspace.getScreenIdForPageIndex(index)
        if (EXTRA_EMPTY_SCREEN_IDS.contains(screen)) restoreExtra = true
        if (screen >= 0) {
            pageBeforeBind = index
            screenBeforeBind = screen
        }
    }

    fun finishRebind() {
        val restoredScreen = screenAfterBind
        screenAfterBind = -1
        if (!isActive) return
        onPagesChanged()
        val restored =
            if (restoredScreen < 0) -1 else workspace.getPageIndexForScreenId(restoredScreen)
        if (restored >= 0) {
            restoreExtra = false
            pageBeforeBind = -1
            workspace.setCurrentPage(workspace.getLeftmostVisiblePageForIndex(restored))
            return
        }
        if (restoreExtra) {
            restoreExtra = false
            if (workspace.hasExtraEmptyScreens()) {
                workspace.setCurrentPage(workspace.pageCount - workspace.panelCount)
            }
        }
        if (pageBeforeBind < 0) return
        if (workspace.getPageIndexForScreenId(screenBeforeBind) < 0 && workspace.childCount > 0) {
            val index =
                workspace.getLeftmostVisiblePageForIndex(
                    realPage(pageBeforeBind.coerceAtMost(workspace.childCount - 1))
                )
            workspace.setCurrentPage(index, index)
        }
        pageBeforeBind = -1
    }

    // Whether the workspace was still scrolled towards the side page when the edit screen went.
    private var leftOffPage = false

    fun onStateSetEnd() {
        if (states.currentStableState == NORMAL) workspace.setHomeEditOverlayBlocked(false)
        if (isActive && states.currentStableState == EDIT_MODE) {
            workspace.translationX = layout.translationX
            return
        }
        if (isActive) {
            cleanupPending = true
            leftOffPage = workspace.isPartlyOnSidePage
            clear()
        }
        if (cleanupPending && states.currentStableState == NORMAL) {
            cleanupPending = false
            val target = realPage(workspace.nextPage)
            if (leftOffPage || target != workspace.nextPage || target != workspace.currentPage) {
                workspace.setCurrentPage(target)
            }
            leftOffPage = false
            workspace.removeExtraEmptyScreen(true)
        }
    }

    fun clear() {
        workspace.pageIndicator.removeOnLayoutChangeListener(dotsLayoutListener)
        editing.remove(launcher.launcherUiState)
        pageBeforeBind = -1
        restoreExtra = false
        cachedLayout = null
        mode = Mode.NONE
        // Without a scroll to the first page, which would go on in the normal state.
        hasSidePage = false
        view?.let { launcher.dragLayer.removeView(it) }
        view = null
    }

    private val dotsLayoutListener =
        View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (states.isInStableState(EDIT_MODE)) {
                workspace.pageIndicator.translationY = dotsTranslationY()
                launcher.hotseat.translationY = workspace.pageIndicator.translationY
            }
        }

    private var cachedLayout: HomeEditLayout? = null

    fun invalidateLayout() {
        cachedLayout = null
    }

    /**
     * The height of the navigation buttons or the taskbar's handle. The window insets do not have
     * them where the taskbar draws them, and on the home screen they stand as high as the dock.
     */
    private fun bottomBarHeight(dp: DeviceProfile): Int {
        val inset = dp.insets.bottom
        if (
            dp.isVerticalBarLayout ||
                !dp.deviceProperties.taskbarConfiguration.isTaskbarPresent ||
                !SettingsCache.INSTANCE[launcher].getValue(ENABLE_TASKBAR_URI)
        ) {
            return inset
        }
        val taskbar = dp.taskbarProfile
        val bar =
            if (dp.hotseatProfile.areNavButtonsInline) dp.taskbarOffsetY + taskbar.height
            else taskbar.stashedTaskbarHeight
        return maxOf(inset, bar)
    }

    val layout: HomeEditLayout
        get() {
            cachedLayout?.let {
                return it
            }
            val dp = launcher.deviceProfile
            val insets = dp.insets
            val width = workspace.width.takeIf { it > 0 } ?: dp.deviceProperties.widthPx
            val height = workspace.height.takeIf { it > 0 } ?: dp.deviceProperties.heightPx
            val panels = workspace.panelCount
            val first = workspace.getChildAt(0)
            val second = if (panels == 2) workspace.getChildAt(1) else null
            val page =
                if (first != null && first.width > 0 && first.height > 0) {
                    val left =
                        minOf(first.left, second?.left ?: first.left) -
                            workspace.getScrollForPage(0)
                    Bounds(
                        left.toFloat(),
                        first.top.toFloat(),
                        (left + first.width).toFloat(),
                        first.bottom.toFloat(),
                    )
                } else {
                    Bounds(0f, 0f, width.toFloat() / panels, height.toFloat())
                }
            val gap =
                if (second == null || first == null) 0
                else abs(second.left - first.left) - first.width
            return HomeEditLayout(
                    width,
                    height,
                    Bounds(
                        insets.left.toFloat(),
                        insets.top.toFloat(),
                        insets.right.toFloat(),
                        bottomBarHeight(dp).toFloat(),
                    ),
                    page,
                    dp.isVerticalBarLayout,
                    dp.isSeascape,
                    launcher.resources.displayMetrics.density,
                    launcher.resources.configuration.fontScale,
                    panels,
                    with(launcher.resources) {
                        Sizes(
                            getDimension(R.dimen.home_edit_row_size),
                            getDimension(R.dimen.home_edit_header_size),
                            getDimension(R.dimen.home_edit_gap),
                            getDimension(R.dimen.home_edit_margin),
                            getDimension(R.dimen.home_edit_dots_size),
                        )
                    },
                    gap.toFloat(),
                )
                .also { cachedLayout = it }
        }

    fun dotsTranslationY(): Float {
        val dots = workspace.pageIndicator
        return layout.dotsY - dots.top - dots.height / 2f
    }
}
