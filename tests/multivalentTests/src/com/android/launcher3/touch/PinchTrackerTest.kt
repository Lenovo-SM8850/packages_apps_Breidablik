/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.touch

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.touch.PinchTracker.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class PinchTrackerTest {
    private val tracker = PinchTracker(1f)

    /** Two fingers on one line, [distance] apart around [center]. */
    private fun down(distance: Float, closing: Boolean = false) {
        tracker.firstDown(closing)
        tracker.nextDown(0, 500 - distance / 2, 500f, 500 + distance / 2, 500f)
    }

    private fun move(distance: Float, time: Long = 1000, center: Float = 500f) =
        tracker.move(time, center - distance / 2, 500f, center + distance / 2, 500f)

    private fun pinch(from: Float, to: Float, closing: Boolean = false) {
        down(from, closing)
        assertTrue(move(to))
        tracker.begin(SCALE)
    }

    @Test
    fun startsOnlyPastThreshold() {
        down(400f)
        assertFalse(move(376f))
        assertEquals(State.UNDECIDED, tracker.state)
        assertTrue(tracker.holdsOthers)
        assertTrue(move(375f))
        tracker.begin(SCALE)
        assertEquals(State.PINCHING, tracker.state)
        assertFalse(tracker.holdsOthers)
    }

    @Test
    fun oneMovingFingerIsAPinch() {
        down(400f)
        assertTrue(tracker.move(1000, 330f, 500f, 700f, 500f))
    }

    @Test
    fun wrongDirectionNeitherStartsNorReleasesSwipes() {
        down(400f)
        assertFalse(move(600f))
        assertTrue(tracker.holdsOthers)
        down(400f, closing = true)
        assertFalse(move(200f))
        assertTrue(tracker.holdsOthers)
    }

    @Test
    fun parallelMovementStaysASwipe() {
        down(400f)
        assertFalse(move(390f, center = 530f))
        assertEquals(State.REFUSED, tracker.state)
        assertFalse(tracker.holdsOthers)
        assertFalse(move(100f))

        down(400f)
        assertFalse(tracker.move(1000, 300f, 540f, 700f, 540f))
        assertEquals(State.REFUSED, tracker.state)
    }

    @Test
    fun driftLargerThanPinchIsRefused() {
        down(400f)
        assertFalse(move(370f, center = 540f))
        assertEquals(State.REFUSED, tracker.state)
    }

    @Test
    fun thirdFingerGivesUp() {
        down(400f)
        tracker.nextDown(10, 300f, 500f, 700f, 500f)
        assertEquals(State.REFUSED, tracker.state)
        assertFalse(move(200f))

        pinch(400f, 300f)
        tracker.nextDown(1010, 350f, 500f, 650f, 500f)
        assertEquals(State.ENDED, tracker.state)
        assertFalse(tracker.lift(1020))
    }

    @Test
    fun openingFollowsTheFingers() {
        pinch(400f, 350f)
        assertEquals(0.25f, tracker.progress, DELTA)
        move(300f)
        assertEquals(0.5f, tracker.progress, DELTA)
        move(100f)
        assertEquals(1f, tracker.progress, DELTA)
        move(500f)
        assertEquals(0f, tracker.progress, DELTA)
    }

    @Test
    fun closingFollowsTheFingers() {
        pinch(200f, 300f, closing = true)
        assertEquals(0.5f, tracker.progress, DELTA)
        move(400f)
        assertEquals(1f, tracker.progress, DELTA)
        move(150f)
        assertEquals(0f, tracker.progress, DELTA)
    }

    @Test
    fun closeFingersUseTheSmallestStartDistance() {
        pinch(20f, 72f, closing = true)
        assertEquals(0.5f, tracker.progress, DELTA)
    }

    @Test
    fun releaseByProgress() {
        pinch(400f, 328f)
        assertTrue(tracker.lift(2000))
        assertEquals(State.ENDED, tracker.state)

        pinch(400f, 332f)
        assertFalse(tracker.lift(2000))
        assertTrue(tracker.holdsOthers)
    }

    @Test
    fun releaseBySpeed() {
        down(400f)
        assertTrue(move(370f, time = 50))
        tracker.begin(SCALE)
        assertEquals(3f, tracker.velocity(60), DELTA)
        assertTrue(tracker.lift(60))

        down(400f)
        assertTrue(move(370f, time = 50))
        tracker.begin(SCALE)
        // The fingers rested before they were lifted.
        assertFalse(tracker.lift(500))
    }

    @Test
    fun speedInTheOtherDirectionDoesNotComplete() {
        pinch(400f, 340f)
        move(370f, time = 1050)
        assertTrue(tracker.velocity(1050) < 0)
        assertFalse(tracker.lift(1050))
    }

    @Test
    fun cancelledPinchIgnoresTheRemainingEvents() {
        pinch(400f, 300f)
        tracker.end()
        assertFalse(move(200f))
        assertEquals(0.5f, tracker.progress, DELTA)
        assertFalse(tracker.lift(1100))
    }

    @Test
    fun undecidedLiftHoldsSwipesUntilTheLastFinger() {
        down(400f)
        move(390f)
        assertFalse(tracker.lift(1010))
        assertTrue(tracker.holdsOthers)
        assertFalse(move(100f))
        tracker.refuse()
        assertFalse(tracker.holdsOthers)
    }

    private companion object {
        const val SCALE = 0.5f
        const val DELTA = 0.001f
    }
}
