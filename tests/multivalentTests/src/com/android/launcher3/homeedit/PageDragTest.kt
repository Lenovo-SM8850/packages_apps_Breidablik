/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.animation.ValueAnimator
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.View.LAYOUT_DIRECTION_LTR
import android.view.View.LAYOUT_DIRECTION_RTL
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.children
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Dragging a tile of the strip to another place. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class PageDragTest {

    private val context =
        object : ContextWrapper(getInstrumentation().targetContext) {
            override fun getApplicationInfo() =
                ApplicationInfo(super.getApplicationInfo()).apply {
                    flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
                }
        }
    private val durationScale = ValueAnimator.getDurationScale()

    private lateinit var scroller: FrameLayout
    private lateinit var cells: LinearLayout
    private lateinit var tiles: List<View>
    private lateinit var drag: PageDrag
    private var isNearEnd = false
    private val drops = mutableListOf<Int>()

    /** Without animations, unless a test needs them. */
    @Before fun setUp() = ValueAnimator.setDurationScale(0f)

    @After fun tearDown() = ValueAnimator.setDurationScale(durationScale)

    @Test
    fun placeInRow() {
        val starts = listOf(0, 100, 200, 300, 400)
        // Held in the middle.
        assertEquals(0, placeAt(50f, 0, 50f, starts))
        assertEquals(0, placeAt(99f, 0, 50f, starts))
        assertEquals(1, placeAt(101f, 0, 50f, starts))
        assertEquals(3, placeAt(350f, 0, 50f, starts))
        // Held at its end, the finger is on the next tile first.
        assertEquals(0, placeAt(130f, 0, 90f, starts))
        assertEquals(1, placeAt(141f, 0, 90f, starts))
    }

    @Test
    fun placeInScrolledRow() {
        val starts = listOf(0, 100, 200, 300, 400)
        assertEquals(1, placeAt(50f, 130, 50f, starts))
        assertEquals(2, placeAt(50f, 160, 50f, starts))
        assertEquals(4, placeAt(200f, 250, 50f, starts))
    }

    @Test
    fun placeBeyondTheEnds() {
        val starts = listOf(0, 100, 200)
        assertEquals(0, placeAt(-500f, 0, 50f, starts))
        assertEquals(2, placeAt(900f, 0, 50f, starts))
        assertEquals(2, placeAt(-500f, 0, 50f, starts.reversed()))
        assertEquals(0, placeAt(900f, 0, 50f, starts.reversed()))
    }

    @Test
    fun placeFromRightToLeft() {
        val starts = listOf(400, 300, 200, 100, 0)
        assertEquals(0, placeAt(200f, 250, 50f, starts))
        assertEquals(1, placeAt(200f, 160, 50f, starts))
        assertEquals(4, placeAt(50f, 0, 50f, starts))
    }

    @Test
    fun placeInColumnWithGaps() {
        val starts = listOf(0, 120, 240)
        assertEquals(0, placeAt(109f, 0, 50f, starts))
        assertEquals(1, placeAt(111f, 0, 50f, starts))
        assertEquals(2, placeAt(111f, 130, 50f, starts))
    }

    @Test
    fun placeOfTwoPages() {
        assertEquals(0, placeAt(99f, 0, 50f, listOf(0, 100)))
        assertEquals(1, placeAt(101f, 0, 50f, listOf(0, 100)))
        assertEquals(1, placeAt(99f, 0, 50f, listOf(100, 0)))
        assertEquals(0, placeAt(101f, 0, 50f, listOf(100, 0)))
    }

    @Test
    fun movedEntryHasTheFinalPlace() {
        assertEquals(listOf(0, 5, 8, 2), listOf(0, 2, 5, 8).moved(1, 3))
        assertEquals(listOf(8, 0, 2, 5), listOf(0, 2, 5, 8).moved(3, 0))
        assertEquals(listOf(2, 0), listOf(0, 2).moved(0, 1))
        assertEquals(listOf(0, 2), listOf(0, 2).moved(1, 1))
    }

    /** Tiles of 100 px, of which 250 px are in sight. */
    private fun strip(count: Int = 5, vertical: Boolean = false, rtl: Boolean = false) {
        cells = LinearLayout(context)
        cells.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        tiles = List(count) { View(context) }
        tiles.forEachIndexed { i, tile ->
            val params =
                if (vertical) LinearLayout.LayoutParams(CROSS, TILE)
                else LinearLayout.LayoutParams(TILE, CROSS)
            if (vertical && i > 0) params.topMargin = GAP
            cells.addView(tile, params)
        }
        scroller = if (vertical) ScrollView(context) else HorizontalScrollView(context)
        scroller.addView(cells)
        scroller.layoutDirection = if (rtl) LAYOUT_DIRECTION_RTL else LAYOUT_DIRECTION_LTR
        layOut(vertical)
        drag = PageDrag(scroller, cells, vertical, { isNearEnd }, { drops += it })
    }

    private fun layOut(vertical: Boolean = false) {
        val width = if (vertical) CROSS else SHOWN
        val height = if (vertical) SHOWN else CROSS
        scroller.measure(makeMeasureSpec(width, EXACTLY), makeMeasureSpec(height, EXACTLY))
        scroller.layout(0, 0, width, height)
    }

    /** Puts the tiles into the order that they have after a bind. */
    private fun bind(newTiles: List<View>) {
        drag.onReorder(newTiles)
        cells.removeAllViews()
        newTiles.forEach(cells::addView)
        layOut()
    }

    private fun lefts() = tiles.map { it.x.toInt() }

    private fun assertAtRest() {
        assertFalse(drag.isBusy)
        for (tile in cells.children) {
            assertEquals(0f, tile.translationX, 0f)
            assertEquals(0f, tile.translationY, 0f)
            assertEquals(0f, tile.translationZ, 0f)
            assertFalse(tile.isActivated)
        }
    }

    @Test
    fun othersMakeRoomForTheHeldTile() {
        strip()
        drag.lift(tiles[0], 30f)
        assertTrue(drag.isHeld)
        assertTrue(tiles[0].isActivated)
        assertEquals(listOf(0, 100, 200, 300, 400), lefts())
        drag.moveTo(150f)
        assertEquals(listOf(120, 0, 200, 300, 400), lefts())
        drag.moveTo(240f)
        assertEquals(listOf(210, 0, 100, 300, 400), lefts())
        drag.moveTo(40f)
        assertEquals(listOf(10, 100, 200, 300, 400), lefts())
        // It stays in the strip.
        drag.moveTo(-90f)
        assertEquals(listOf(0, 100, 200, 300, 400), lefts())
        assertEquals(emptyList<Int>(), drops)
    }

    @Test
    fun heldTileStaysUnderTheFingerWhileTheStripScrolls() {
        strip()
        drag.lift(tiles[1], 150f)
        scroller.scrollTo(250, 0)
        drag.moveTo(150f)
        assertEquals(listOf(0, 350, 100, 200, 400), lefts())
        drag.drop()
        assertEquals(listOf(3), drops)
        assertEquals(listOf(0, 300, 100, 200, 400), lefts())
    }

    @Test
    fun dropShowsTheNewOrderUntilItIsBound() {
        strip()
        drag.lift(tiles[0], 50f)
        drag.moveTo(250f)
        drag.drop()
        assertEquals(listOf(2), drops)
        assertFalse(drag.isHeld)
        assertTrue(drag.isBusy)
        val shown = listOf(200, 0, 100, 300, 400)
        assertEquals(shown, lefts())
        // The pages are not sorted yet.
        drag.onReorder(tiles)
        assertEquals(shown, lefts())
        bind(tiles.moved(0, 2))
        assertEquals(shown, lefts())
        assertAtRest()
        assertEquals(listOf(2), drops)
    }

    @Test
    fun bindDoesNotMoveATileThatStillSlides() {
        ValueAnimator.setDurationScale(1f)
        strip()
        getInstrumentation().runOnMainSync {
            drag.lift(tiles[0], 50f)
            drag.moveTo(230f)
            drag.drop()
            val shown = lefts()
            bind(tiles.moved(0, 2))
            assertEquals(shown, lefts())
            assertFalse(drag.isBusy)
            drag.reset()
            assertAtRest()
        }
    }

    @Test
    fun tileDroppedOnItsOwnPlaceIsNotMoved() {
        strip()
        drag.lift(tiles[1], 150f)
        drag.moveTo(240f)
        drag.moveTo(170f)
        drag.drop()
        assertEquals(emptyList<Int>(), drops)
        assertAtRest()
    }

    @Test
    fun cancelPutsTheTilesBack() {
        strip()
        drag.lift(tiles[0], 50f)
        drag.moveTo(250f)
        drag.cancel()
        assertAtRest()
        drag.moveTo(150f)
        drag.drop()
        assertAtRest()
        // A move that was refused.
        drag.lift(tiles[0], 50f)
        drag.moveTo(250f)
        drag.drop()
        drag.cancel()
        assertAtRest()
        assertEquals(listOf(2), drops)
    }

    @Test
    fun otherPagesEndTheDrag() {
        strip()
        drag.lift(tiles[0], 50f)
        drag.moveTo(250f)
        drag.onReorder(tiles)
        assertTrue(drag.isHeld)
        bind(tiles - tiles[4])
        assertAtRest()
        drag.lift(tiles[0], 50f)
        drag.moveTo(250f)
        drag.drop()
        bind(tiles.moved(0, 1) - tiles[4])
        assertAtRest()
    }

    @Test
    fun onlyOneTileIsHeld() {
        strip()
        drag.lift(tiles[0], 50f)
        drag.lift(tiles[1], 150f)
        assertTrue(tiles[0].isActivated)
        assertFalse(tiles[1].isActivated)
        drag.moveTo(250f)
        drag.drop()
        drag.lift(tiles[1], 50f)
        assertFalse(drag.isHeld)
    }

    @Test
    fun dragFromRightToLeft() {
        strip(rtl = true)
        assertEquals(listOf(400, 300, 200, 100, 0), lefts())
        scroller.scrollTo(250, 0)
        drag.lift(tiles[0], 200f)
        drag.moveTo(90f)
        assertEquals(listOf(290, 400, 200, 100, 0), lefts())
        drag.drop()
        assertEquals(listOf(1), drops)
        assertEquals(listOf(300, 400, 200, 100, 0), lefts())
    }

    @Test
    fun dragInColumn() {
        strip(vertical = true)
        drag.lift(tiles[0], 50f)
        drag.moveTo(180f)
        assertEquals(listOf(130, 0, 240, 360, 480), tiles.map { it.y.toInt() })
        assertEquals(List(5) { 0 }, lefts())
        drag.drop()
        assertEquals(listOf(1), drops)
        assertEquals(listOf(120, 0, 240, 360, 480), tiles.map { it.y.toInt() })
        drag.reset()
        assertAtRest()
    }

    private companion object {
        const val TILE = 100
        const val GAP = 20
        const val SHOWN = 250
        const val CROSS = 80
    }
}
