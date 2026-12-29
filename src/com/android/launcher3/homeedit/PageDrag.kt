/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.animation.ValueAnimator.areAnimatorsEnabled
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import com.android.app.animation.Interpolators.EMPHASIZED_DECELERATE
import kotlin.math.abs

/**
 * The place, in [starts] of all places, that is nearest to a tile. The finger is at [finger] of a
 * scroller that is scrolled by [scroll], and holds the tile at [grab] from its start. All are along
 * the strip and from the left or the top, so that the places go down from right to left.
 */
internal fun placeAt(finger: Float, scroll: Int, grab: Float, starts: List<Int>): Int {
    val start = finger + scroll - grab
    return starts.indices.minBy { abs(starts[it] - start) }
}

/** The same list with the entry at [from] at the final place [to]. */
internal fun <T> List<T>.moved(from: Int, to: Int): List<T> =
    toMutableList().apply { add(to, removeAt(from)) }

/**
 * Moves the tiles in [cells], which are all of one size, while one of them is held. The tiles keep
 * their order in [cells] and are only translated: [onReorder] has to be told of a new one.
 */
internal class PageDrag(
    private val scroller: View,
    private val cells: ViewGroup,
    private val vertical: Boolean,
    /** Scrolls if the finger is near an end of the scroller, and returns whether it is. */
    private val scrollNear: (Float) -> Boolean,
    /** Gets the place where the tile was dropped, unless it is its own. */
    private val onDrop: (Int) -> Unit,
) {
    private var held: View? = null
    private var finger = 0f
    private var grab = 0f
    private var place = 0

    /** The order after a drop, which is shown until it is that of [cells], or [cancel]. */
    private var dropped: List<View>? = null

    private val frame = Runnable { follow() }

    val isHeld
        get() = held != null

    /** Whether no other tile can be moved yet. */
    val isBusy
        get() = isHeld || dropped != null

    private val scroll
        get() = if (vertical) scroller.scrollY - cells.top else scroller.scrollX - cells.left

    private val View.start
        get() = if (vertical) top else left

    private var View.shift
        get() = if (vertical) translationY else translationX
        set(value) {
            if (vertical) translationY = value else translationX = value
        }

    private fun starts() = cells.children.map { it.start }.toList()

    /** [position] is that of the finger along the scroller, as in [moveTo]. */
    fun lift(tile: View, position: Float) {
        if (isBusy) return
        // It can still be on its way back.
        tile.animate().cancel()
        held = tile
        place = cells.indexOfChild(tile)
        grab = position + scroll - tile.start - tile.shift
        // Only for the order of drawing. Nothing in a tile has a shadow.
        tile.translationZ = 1f
        tile.isActivated = true
        moveTo(position)
    }

    fun moveTo(position: Float) {
        finger = position
        follow()
    }

    private fun follow() {
        val tile = held ?: return
        cells.removeCallbacks(frame)
        // The finger can rest there.
        if (scrollNear(finger)) cells.postOnAnimation(frame)
        val starts = starts()
        val start =
            (finger + scroll - grab).coerceIn(starts.min().toFloat(), starts.max().toFloat())
        tile.shift = start - tile.start
        val newPlace = placeAt(finger, scroll, grab, starts)
        if (newPlace == place) return
        place = newPlace
        cells.children.toList().moved(cells.indexOfChild(tile), place).forEachIndexed { i, other ->
            if (other !== tile) slide(other, (starts[i] - other.start).toFloat())
        }
    }

    fun drop() {
        val tile = held ?: return
        val from = cells.indexOfChild(tile)
        if (place == from) {
            cancel()
            return
        }
        release()
        dropped = cells.children.toList().moved(from, place)
        slide(tile, (starts()[place] - tile.start).toFloat())
        onDrop(place)
    }

    /** Lets all tiles slide back to their own places. */
    fun cancel() {
        if (!isBusy) return
        release()
        dropped = null
        cells.children.forEach { slide(it, 0f) }
    }

    /** Puts all tiles to their own places at once. */
    fun reset() {
        release()
        dropped = null
        cells.children.forEach { put(it, 0f) }
    }

    private fun release() {
        cells.removeCallbacks(frame)
        held?.isActivated = false
        held = null
    }

    /** To be called before the children of [cells] become [tiles]. */
    fun onReorder(tiles: List<View>) {
        val old = cells.children.toList()
        if (tiles == old) return
        if (tiles != dropped) {
            reset()
            return
        }
        dropped = null
        // Some can still be on their way to where they will be.
        tiles.forEachIndexed { i, tile ->
            val left = tile.start + tile.shift - old[i].start
            put(tile, left)
            if (left != 0f) slide(tile, 0f)
        }
    }

    private fun slide(tile: View, shift: Float) {
        if (!areAnimatorsEnabled()) {
            put(tile, shift)
            return
        }
        val animator = tile.animate()
        if (vertical) animator.translationY(shift) else animator.translationX(shift)
        animator
            .setDuration(SLIDE_MS)
            .setInterpolator(EMPHASIZED_DECELERATE)
            .withEndAction { tile.translationZ = 0f }
            .start()
    }

    private fun put(tile: View, shift: Float) {
        tile.animate().cancel()
        tile.shift = shift
        tile.translationZ = 0f
    }

    private companion object {
        const val SLIDE_MS = 200L
    }
}
