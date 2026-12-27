/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.android.launcher3.Utilities
import com.android.launcher3.model.data.ItemInfo

/**
 * Gives accessibility services and the keyboard the single apps of a folder that scrolls in place.
 * The folder itself keeps the actions of [base]. An app has the id of its item, as its place can
 * change at any time.
 */
class FolderIconItemAccess(
    private val icon: FolderIcon,
    private val base: View.AccessibilityDelegate?,
) : ExploreByTouchHelper(icon) {

    private val scroll = icon.itemScroll

    private val shownBounds = Rect()

    /** The app with the keyboard focus, or [INVALID_ID] if the folder itself has it. */
    private var focusedId = INVALID_ID

    /** The place of the app with the keyboard focus, or -1. */
    val focusedIndex: Int
        get() = indexOf(focusedId)

    // Without an iterator, as this is called for drawing.
    private fun indexOf(id: Int): Int {
        if (id == INVALID_ID || id == ItemInfo.NO_ID) return -1
        val items = icon.mInfo.getContents()
        for (i in items.indices) if (items[i].id == id) return i
        return -1
    }

    /** Follows a change of the apps or of their places. */
    fun onItemsChanged() {
        if (focusedIndex < 0) clearItemFocus()
        invalidateRoot()
    }

    // Accessibility services

    override fun getVirtualViewAt(x: Float, y: Float): Int {
        val placement = icon.previewItemManager.findDirectItemAt(x, y) ?: return INVALID_ID
        return placement.item.id.takeIf { it != ItemInfo.NO_ID } ?: INVALID_ID
    }

    override fun getVisibleVirtualViews(ids: MutableList<Int>) {
        if (!icon.canUseItemsInPlace()) return
        val items = icon.mInfo.getContents()
        for (index in scroll.firstVisibleIndex..scroll.lastVisibleIndex) {
            val id = items.getOrNull(index)?.id ?: break
            if (id != ItemInfo.NO_ID && scroll.getShownBounds(index, shownBounds)) ids.add(id)
        }
    }

    override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
        val index = indexOf(id)
        val item = icon.mInfo.getContents().getOrNull(index)
        // The helper asks for nodes that are already gone, and needs a description for them.
        node.contentDescription = item?.contentDescription ?: item?.title ?: ""
        val bounds = Rect()
        if (!scroll.getShownBounds(index, bounds)) bounds.set(0, 0, 1, 1)
        node.setBoundsInParent(bounds)
        node.addAction(AccessibilityActionCompat.ACTION_CLICK)
    }

    override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean =
        action == AccessibilityNodeInfo.ACTION_CLICK && icon.launchItemInPlace(indexOf(id))

    override fun onPopulateNodeForHost(node: AccessibilityNodeInfoCompat) {
        val forward = scroll.canScroll(1)
        val backward = scroll.canScroll(-1)
        node.isScrollable = forward || backward
        if (forward) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
        if (backward) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
    }

    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        base?.onInitializeAccessibilityNodeInfo(host, info.unwrap())
    }

    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> scroll.scrollPage(1)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> scroll.scrollPage(-1)
            else ->
                base?.performAccessibilityAction(host, action, args)
                    ?: super.performAccessibilityAction(host, action, args)
        }

    // Keyboard

    override fun onVirtualViewKeyboardFocusChanged(id: Int, hasFocus: Boolean) {
        focusedId = if (hasFocus) id else INVALID_ID
        icon.invalidate()
    }

    /** Gives the focus back to the folder itself. */
    fun clearItemFocus() {
        if (focusedId != INVALID_ID) clearKeyboardFocusForVirtualView(focusedId)
    }

    /**
     * Moves between the apps with the arrow keys and launches them. A key that leads out of the
     * folder is not handled, so that the focus moves on. Without a focused app the folder opens.
     */
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (!icon.isFocused || !event.hasNoModifiers() || !icon.canUseItemsInPlace()) return false
        if (isConfirmKey(event.keyCode)) {
            if (focusedIndex < 0) return false
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                icon.launchItemInPlace(focusedIndex)
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val next = nextIndex(event.keyCode)
        if (next == INVALID_ID) return false
        val id = icon.mInfo.getContents()[next].id
        if (id == ItemInfo.NO_ID) return false
        scroll.reveal(next)
        return requestKeyboardFocusForVirtualView(id)
    }

    private fun isConfirmKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == KeyEvent.KEYCODE_SPACE

    private fun nextIndex(keyCode: Int): Int {
        val columns = scroll.grid?.columns ?: return INVALID_ID
        val last = icon.mInfo.getContents().size - 1
        if (last < 0) return INVALID_ID
        val forwardKey =
            if (Utilities.isRtl(icon.resources)) KeyEvent.KEYCODE_DPAD_LEFT
            else KeyEvent.KEYCODE_DPAD_RIGHT
        val isSideways =
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        val index = focusedIndex
        if (index !in 0..last) {
            // Enters the apps that can be seen at the side the key comes from.
            val top = scroll.topIndex
            return when {
                keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == forwardKey -> top
                keyCode == KeyEvent.KEYCODE_DPAD_UP ->
                    scroll.lastVisibleIndex.let { it - it % columns }
                isSideways -> minOf(top + columns - 1, last)
                else -> INVALID_ID
            }
        }
        val column = index % columns
        return when {
            keyCode == KeyEvent.KEYCODE_DPAD_UP ->
                if (index >= columns) index - columns else INVALID_ID
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ->
                if (index / columns < last / columns) minOf(index + columns, last) else INVALID_ID
            keyCode == forwardKey ->
                if (column < columns - 1 && index < last) index + 1 else INVALID_ID
            isSideways -> if (column > 0) index - 1 else INVALID_ID
            else -> INVALID_ID
        }
    }
}
