/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.view.View
import androidx.annotation.MainThread
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.DeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState.EDIT_MODE
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.LauncherUiState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceLayoutManager.EXTRA_EMPTY_SCREEN_IDS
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
    }

    companion object {
        private const val MAX_PAGES = 20
        /** The time in which the small view grows back. */
        private const val SIDE_PAGE_EXIT_MS = 250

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

    /** Whether the page before the first one is shown, which the workspace can scroll to. */
    var hasSidePage = false
        set(value) {
            if (field == value) return
            field = value
            if (!value && isActive && workspace.isOnSidePage) workspace.snapToPage(0)
        }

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

    @JvmOverloads
    fun restore(savedMode: String, editAllowed: Boolean, onExtraPage: Boolean = false) {
        restoreExtra = onExtraPage
        prepare(if (editAllowed && savedMode == Mode.SELECTING.name) Mode.SELECTING else Mode.PAGES)
    }

    fun prepare() = prepare(Mode.PAGES)

    private fun prepare(initialMode: Mode) {
        if (isActive) return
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

    fun onBackInvoked() {
        if (mode == Mode.SELECTING) stopSelecting() else exit()
    }

    private var syncingPages = false
    private var cleanupPending = false
    private var restoreExtra = false

    fun onPagesChanged() {
        if (!isActive || syncingPages || launcher.isWorkspaceLoading) return
        syncingPages = true
        try {
            val extra = workspace.hasExtraEmptyScreens()
            val count = workspace.pageCount / workspace.panelCount - (if (extra) 1 else 0)
            val editable = Utilities.isWorkspaceEditAllowed(launcher)
            if (!editable) stopSelecting()
            if (editable && count < MAX_PAGES) {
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
            workspace.setCurrentPage((workspace.pageCount - workspace.panelCount).coerceAtLeast(0))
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

    fun onStateSetEnd() {
        if (states.currentStableState == NORMAL) workspace.setHomeEditOverlayBlocked(false)
        if (isActive && states.currentStableState == EDIT_MODE) {
            workspace.translationX = layout.translationX
            return
        }
        if (isActive) {
            cleanupPending = true
            clear()
        }
        if (cleanupPending && states.currentStableState == NORMAL) {
            cleanupPending = false
            val target = realPage(workspace.nextPage)
            if (target != workspace.nextPage || target != workspace.currentPage) {
                workspace.setCurrentPage(target)
            }
            workspace.removeExtraEmptyScreen(true)
        }
    }

    fun clear() {
        workspace.pageIndicator.removeOnLayoutChangeListener(dotsLayoutListener)
        editing.remove(launcher.launcherUiState)
        pageBeforeBind = -1
        restoreExtra = false
        hasSidePage = false
        cachedLayout = null
        mode = Mode.NONE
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
