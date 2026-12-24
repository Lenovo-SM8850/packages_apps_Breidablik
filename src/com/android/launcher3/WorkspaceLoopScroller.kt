/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

/** Geometry of a single swipe. Page indices always refer to real children. */
class WorkspaceLoopScroller(
    private val count: Int,
    private val rtl: Boolean,
    private val feed: Boolean,
    private val width: Int,
) {
    private val last = count - 1
    private val end = last * width
    private val strip = count * width
    private val forward = if (rtl) -strip else strip

    fun allows(forwardSwipe: Boolean) = count > 1 && (forwardSwipe || !feed)

    val minScroll = if (allows(rtl)) -width else 0
    val maxScroll = if (allows(!rtl)) end + width else end

    fun translation(scroll: Int): Int =
        when {
            scroll < 0 && allows(rtl) -> -strip
            scroll > end && allows(!rtl) -> strip
            else -> 0
        }

    fun translatedPage(offset: Int): Int =
        when (offset) {
            0 -> -1
            forward -> 0
            else -> last
        }

    /** Use the old geometry even if a child has already been added or removed. */
    fun nearestRealPage(scroll: Int): Int {
        val x = scroll.coerceIn(0, end)
        val distance = if (rtl) end - x else x
        return (distance + width / 2) / width
    }

    fun destination(scroll: Int, nearestReal: Int): Int {
        val offset = translation(scroll)
        val distance = maxOf(-scroll, scroll - end)
        return if (offset != 0 && distance * 2 >= width) translatedPage(offset) else nearestReal
    }

    /** Only touch releases may request the virtual neighbours at -1 and count. */
    fun snapOffset(page: Int): Int =
        when {
            page == count && allows(true) -> forward
            page == -1 && allows(false) -> -forward
            else -> 0
        }
}
