// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.util

import android.view.View
import android.view.ViewGroup
import android.view.ViewRootImpl
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import android.view.inspector.WindowInspector
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.model.data.ItemInfo

/** Whether a screen reader is at [view] or at something inside it. */
internal fun hasReaderFocus(view: View): Boolean {
    val focused = view.viewRootImpl?.accessibilityFocusedHost ?: return false
    return ViewRootImpl.isViewDescendantOf(focused, view)
}

/**
 * Whether a screen reader can be in another window than [view]. The taskbar can be read while it
 * has no window focus, but it is a window of this process. The bars of the system are not.
 */
internal fun isReaderInOtherWindow(view: View): Boolean {
    if (!view.hasWindowFocus()) return true
    val window = view.rootView
    return WindowInspector.getGlobalWindowViews().any {
        it !== window && it.viewRootImpl?.accessibilityFocusedHost != null
    }
}

internal fun selfAndParents(view: View) = generateSequence(view) { it.parent as? View }

/** Whether [view] is in a floating view that is only there until its animation ends. */
internal fun isLeaving(view: View) =
    selfAndParents(view).any { it is AbstractFloatingView && !it.isOpen }

/**
 * Hands the focus of items over to the views that take their place. Each focus waits as a test for
 * the row id of the item that gets it.
 */
internal class FocusHandover {
    var input: ((Int) -> Boolean)? = null
    var reader: ((Int) -> Boolean)? = null
    private var window: ViewGroup? = null

    val isEmpty
        get() = input == null && reader == null

    /** Runs [detach] for the [plain] widget, whose focus then waits for [giveTo]. */
    fun take(plain: View, detach: () -> Unit) {
        val row = (plain.tag as ItemInfo).id
        if (hasReaderFocus(plain)) reader = { it == row }
        if (plain.hasFocus()) input = { it == row }
        detachFrom(plain, detach)
    }

    /** Runs [detach] in the window of [view]. */
    fun detachFrom(view: View, detach: () -> Unit) {
        val root = view.rootView as? ViewGroup
        if (input == null || root == null) return detach()
        window = root
        // Otherwise the first item on screen gets the focus until the new view is there.
        val focusability = root.descendantFocusability
        root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        try {
            detach()
            // What fades out passes the focus on when it goes.
            root.findFocus()?.clearFocus()
        } finally {
            root.descendantFocusability = focusability
        }
    }

    /**
     * Asks [find] for the view of an item. What is not found waits for the next call, unless
     * [isComplete]. A focus that is somewhere else by now stays there.
     */
    fun giveTo(isComplete: Boolean = true, find: ((Int) -> Boolean) -> View?) {
        input?.let { isRow ->
            val root = window
            if (root == null || root.isInTouchMode || root.hasFocus()) input = null
            else if (find(isRow)?.requestFocus() == true) input = null
            else if (isComplete) {
                input = null
                root.requestFocus()
            }
        }
        reader?.let { isRow ->
            val view = find(isRow)?.takeIf { it.isImportantForAccessibility }
            if (view != null || isComplete) reader = null
            val focused = view?.viewRootImpl?.accessibilityFocusedHost
            if (focused == null || isLeaving(focused)) {
                view?.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
    }
}
