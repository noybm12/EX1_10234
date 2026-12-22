package com.example.ex1_10234

import com.example.ex1_10234.CompassHeadingTracker.Companion.cardinal
import com.example.ex1_10234.CompassHeadingTracker.Companion.distanceFromNorth
import com.example.ex1_10234.CompassHeadingTracker.Companion.normalize
import com.example.ex1_10234.CompassHeadingTracker.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CompassHeadingTrackerTest {

    private var now = 0L
    private lateinit var tracker: CompassHeadingTracker

    @Before
    fun setUp() {
        now = 50_000L
        tracker = CompassHeadingTracker(clock = { now })
    }

    /** Feeds the same raw azimuth [times] times at the current clock value. */
    private fun feed(degrees: Float, times: Int = 1): CompassHeadingTracker.Reading {
        var last = tracker.update(degrees)
        repeat(times - 1) { last = tracker.update(degrees) }
        return last
    }

    @Test
    fun normalize_wrapsIntoZeroTo360() {
        assertEquals(0f, normalize(0f), 0.001f)
        assertEquals(0f, normalize(360f), 0.001f)
        assertEquals(355f, normalize(-5f), 0.001f)
        assertEquals(10f, normalize(730f), 0.001f)
        assertEquals(180f, normalize(-180f), 0.001f)
    }

    @Test
    fun distanceFromNorth_isCircular() {
        assertEquals(5f, distanceFromNorth(355f), 0.001f)
        assertEquals(5f, distanceFromNorth(5f), 0.001f)
        assertEquals(180f, distanceFromNorth(180f), 0.001f)
        assertEquals(0f, distanceFromNorth(360f), 0.001f)
        assertEquals(15f, distanceFromNorth(-15f), 0.001f)
    }

    @Test
    fun smoothing_acrossSeam_staysNearNorth() {
        repeat(20) {
            tracker.update(359f)
            val reading = tracker.update(1f)
            assertTrue(
                "jumped to ${reading.headingDeg}",
                reading.distanceFromNorthDeg < 2f,
            )
        }
    }

    @Test
    fun smoothing_convergesTowardNewHeading() {
        feed(0f)
        val reading = feed(90f, times = 30)
        assertEquals(90f, reading.headingDeg, 1f)
    }

    @Test
    fun cardinalLabels_use45DegreeSectors() {
        assertEquals("N", cardinal(0f))
        assertEquals("N", cardinal(350f))
        assertEquals("N", cardinal(22f))
        assertEquals("NE", cardinal(23f))
        assertEquals("NE", cardinal(45f))
        assertEquals("E", cardinal(90f))
        assertEquals("SE", cardinal(128f))
        assertEquals("S", cardinal(180f))
        assertEquals("SW", cardinal(225f))
        assertEquals("W", cardinal(270f))
        assertEquals("NW", cardinal(315f))
        assertEquals("N", cardinal(337.5f))
    }

    @Test
    fun hold_requiresFullDuration() {
        assertEquals(Phase.HOLDING, feed(5f).phase)

        now += HOLD_DURATION_MS - 1
        assertEquals(Phase.HOLDING, feed(5f).phase)
        assertFalse(tracker.isVerified)

        now += 1
        assertEquals(Phase.VERIFIED, feed(5f).phase)
        assertTrue(tracker.isVerified)
    }

    @Test
    fun outsideTolerance_isTracking() {
        val reading = feed(128f)
        assertEquals(Phase.TRACKING, reading.phase)
        assertEquals("SE", reading.cardinal)
    }

    @Test
    fun driftingOutsideTolerance_resetsHoldTimer() {
        feed(0f) // Hold starts at t0.
        now += 400
        assertEquals(Phase.TRACKING, feed(90f, times = 15).phase)

        now += 100 // t0 + 500: back to north, new hold starts here.
        assertEquals(Phase.HOLDING, feed(0f, times = 15).phase)

        now += 500 // 1000 ms since t0 but only 500 ms into the new hold.
        assertEquals(Phase.HOLDING, feed(0f).phase)
        assertFalse(tracker.isVerified)

        now += 100
        assertEquals(Phase.VERIFIED, feed(0f).phase)
    }

    @Test
    fun verified_latchesEvenWhenTurningAway() {
        feed(0f)
        now += HOLD_DURATION_MS
        feed(0f)
        assertTrue(tracker.isVerified)

        now += 1_000
        val reading = feed(180f, times = 30)
        assertEquals(Phase.VERIFIED, reading.phase)
        assertTrue(tracker.isVerified)
    }

    @Test
    fun reset_clearsVerifiedHoldAndSmoothing() {
        feed(0f)
        now += HOLD_DURATION_MS
        feed(0f)
        assertTrue(tracker.isVerified)

        tracker.reset()
        assertFalse(tracker.isVerified)
        assertNull(tracker.smoothedHeadingDeg)

        // No smoothing history: the first sample is taken as-is.
        val first = feed(200f)
        assertEquals(200f, first.headingDeg, 0.01f)
        assertEquals(Phase.TRACKING, first.phase)

        // Hold timer was cleared too: a fresh hold must last the full duration.
        tracker.reset()
        feed(0f)
        now += HOLD_DURATION_MS - 1
        assertEquals(Phase.HOLDING, feed(0f).phase)
    }
}
