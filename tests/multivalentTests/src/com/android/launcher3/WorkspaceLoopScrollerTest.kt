/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceLoopScrollerTest {
    @Test
    fun bothDirectionsWithAndWithoutFeed() {
        for (count in 2..3) {
            for (rtl in listOf(false, true)) {
                for (feed in listOf(false, true)) {
                    val loop = WorkspaceLoopScroller(count, rtl, feed, 100)
                    val last = count - 1
                    val end = last * 100
                    val sign = if (rtl) -1 else 1
                    val firstX = if (rtl) end else 0
                    val lastX = if (rtl) 0 else end
                    val strip = sign * count * 100

                    assertTrue(loop.allows(true))
                    assertEquals(!feed, loop.allows(false))
                    assertEquals(if (feed && !rtl) 0 else -100, loop.minScroll)
                    assertEquals(if (feed && rtl) end else end + 100, loop.maxScroll)

                    assertEquals(last, loop.nearestRealPage(lastX + sign * 100))
                    assertEquals(0, loop.nearestRealPage(firstX - sign * 100))
                    assertEquals(1, loop.nearestRealPage(firstX + sign * 51))
                    assertEquals(strip, loop.snapOffset(count))
                    assertEquals(0, loop.translatedPage(strip))
                    assertEquals(strip, loop.translation(lastX + sign))
                    assertEquals(last, loop.destination(lastX + sign * 49, last))
                    assertEquals(0, loop.destination(lastX + sign * 50, last))
                    assertEquals(0, loop.destination(lastX + sign * 100, last))

                    assertEquals(if (feed) 0 else -strip, loop.snapOffset(-1))
                    assertEquals(last, loop.translatedPage(-strip))
                    assertEquals(if (feed) 0 else -strip, loop.translation(firstX - sign))
                    assertEquals(0, loop.destination(firstX - sign * 49, 0))
                    assertEquals(if (feed) 0 else last, loop.destination(firstX - sign * 51, 0))
                    assertEquals(if (feed) 0 else last, loop.destination(firstX - sign * 100, 0))

                    for (page in 0..last) {
                        val x = firstX + sign * page * 100
                        assertEquals(0, loop.snapOffset(page))
                        assertEquals(0, loop.translation(x))
                        assertEquals(page, loop.destination(x, page))
                    }
                }
            }
        }
    }

    @Test
    fun singlePageHasNoVirtualNeighbours() {
        val loop = WorkspaceLoopScroller(1, false, false, 100)
        assertFalse(loop.allows(true))
        assertFalse(loop.allows(false))
        assertEquals(0, loop.minScroll)
        assertEquals(0, loop.maxScroll)
        assertEquals(0, loop.translation(-1))
        assertEquals(0, loop.translation(1))
    }
}
