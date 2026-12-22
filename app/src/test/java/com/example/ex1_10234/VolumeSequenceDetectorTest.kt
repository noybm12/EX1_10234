package com.example.ex1_10234

import com.example.ex1_10234.VolumeSequenceDetector.Event
import com.example.ex1_10234.VolumeSequenceDetector.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VolumeSequenceDetectorTest {

    private var now = 0L
    private lateinit var detector: VolumeSequenceDetector

    @Before
    fun setUp() {
        now = 10_000L
        detector = VolumeSequenceDetector(clock = { now })
    }

    @Test
    fun startsIdle() {
        assertEquals(State.IDLE, detector.state)
        assertEquals(0, detector.progress)
    }

    @Test
    fun happyPath_upThenDown_verifies() {
        assertEquals(Event.STARTED, detector.onVolumeUp())
        assertEquals(State.WAITING_FOR_DOWN, detector.state)
        assertEquals(1, detector.progress)

        now += 800
        assertEquals(Event.VERIFIED, detector.onVolumeDown())
        assertEquals(State.VERIFIED, detector.state)
        assertEquals(2, detector.progress)
    }

    @Test
    fun wrongOrder_downFirst_staysIdle() {
        assertEquals(Event.WRONG_ORDER, detector.onVolumeDown())
        assertEquals(State.IDLE, detector.state)
        assertEquals(0, detector.progress)
    }

    @Test
    fun downAfterGap_timesOutAndResets() {
        detector.onVolumeUp()
        now += MAX_SEQUENCE_GAP_MS + 1
        assertEquals(Event.TIMED_OUT, detector.onVolumeDown())
        assertEquals(State.IDLE, detector.state)
    }

    @Test
    fun downExactlyAtGap_isAccepted() {
        detector.onVolumeUp()
        now += MAX_SEQUENCE_GAP_MS
        assertEquals(Event.VERIFIED, detector.onVolumeDown())
    }

    @Test
    fun repeatedUp_refreshesTimestamp() {
        detector.onVolumeUp()
        now += 2_000
        assertEquals(Event.UP_REFRESHED, detector.onVolumeUp())
        assertEquals(1, detector.progress)

        // 4 s after the first Up but only 2 s after the refresh.
        now += 2_000
        assertEquals(Event.VERIFIED, detector.onVolumeDown())
    }

    @Test
    fun checkTimeout_resetsOnlyAfterGap() {
        assertFalse(detector.checkTimeout()) // Nothing pending.

        detector.onVolumeUp()
        now += MAX_SEQUENCE_GAP_MS
        assertFalse(detector.checkTimeout())
        assertEquals(State.WAITING_FOR_DOWN, detector.state)

        now += 1
        assertTrue(detector.checkTimeout())
        assertEquals(State.IDLE, detector.state)
        assertEquals(0L, detector.remainingMs())
    }

    @Test
    fun remainingMs_countsDown() {
        detector.onVolumeUp()
        now += 1_000
        assertEquals(MAX_SEQUENCE_GAP_MS - 1_000, detector.remainingMs())
    }

    @Test
    fun verified_ignoresFurtherEventsUntilReset() {
        detector.onVolumeUp()
        detector.onVolumeDown()

        assertEquals(Event.IGNORED, detector.onVolumeUp())
        assertEquals(Event.IGNORED, detector.onVolumeDown())
        now += MAX_SEQUENCE_GAP_MS * 10
        assertFalse(detector.checkTimeout())
        assertEquals(State.VERIFIED, detector.state)

        detector.reset()
        assertEquals(State.IDLE, detector.state)
        assertEquals(Event.STARTED, detector.onVolumeUp())
    }

    @Test
    fun wrongOrderThenCorrectSequence_verifies() {
        detector.onVolumeDown()
        detector.onVolumeUp()
        now += 500
        assertEquals(Event.VERIFIED, detector.onVolumeDown())
    }
}
