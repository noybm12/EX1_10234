package com.example.ex1_10234

import android.os.SystemClock

/** Maximum time allowed between Volume Up and the following Volume Down. */
const val MAX_SEQUENCE_GAP_MS = 2500L

/**
 * Detects the hardware-key sequence Volume Up → Volume Down.
 *
 * Pure logic with an injectable [clock], so it is fully unit-testable. Once [State.VERIFIED] is
 * reached, every further key press is ignored until [reset].
 */
class VolumeSequenceDetector(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {

    enum class State(val progress: Int) {
        IDLE(0),
        WAITING_FOR_DOWN(1),
        VERIFIED(2),
    }

    /** What a key press did — lets the UI pick the right message. */
    enum class Event {
        /** Volume Up from IDLE: now waiting for Volume Down (1/2). */
        STARTED,

        /** Volume Up again while waiting: still 1/2, timer restarted. */
        UP_REFRESHED,

        /** Volume Down within the time window: latched (2/2). */
        VERIFIED,

        /** Volume Down without a preceding Volume Up: back to 0/2. */
        WRONG_ORDER,

        /** Volume Down after [MAX_SEQUENCE_GAP_MS]: back to 0/2. */
        TIMED_OUT,

        /** Already verified: the press changes nothing. */
        IGNORED,
    }

    var state: State = State.IDLE
        private set

    val progress: Int get() = state.progress

    private var upPressedAtMs = 0L

    fun onVolumeUp(): Event = when (state) {
        State.VERIFIED -> Event.IGNORED
        State.IDLE -> {
            state = State.WAITING_FOR_DOWN
            upPressedAtMs = clock()
            Event.STARTED
        }
        State.WAITING_FOR_DOWN -> {
            upPressedAtMs = clock()
            Event.UP_REFRESHED
        }
    }

    fun onVolumeDown(): Event = when (state) {
        State.VERIFIED -> Event.IGNORED
        State.IDLE -> Event.WRONG_ORDER
        State.WAITING_FOR_DOWN -> {
            if (clock() - upPressedAtMs <= MAX_SEQUENCE_GAP_MS) {
                state = State.VERIFIED
                Event.VERIFIED
            } else {
                state = State.IDLE
                Event.TIMED_OUT
            }
        }
    }

    /**
     * Drops a stale Volume Up. @return `true` if the sequence just timed out and reset to IDLE.
     */
    fun checkTimeout(): Boolean {
        if (state != State.WAITING_FOR_DOWN) return false
        if (clock() - upPressedAtMs <= MAX_SEQUENCE_GAP_MS) return false
        state = State.IDLE
        return true
    }

    /** Milliseconds left before a pending Volume Up expires (0 when not waiting). */
    fun remainingMs(): Long =
        if (state == State.WAITING_FOR_DOWN) {
            (MAX_SEQUENCE_GAP_MS - (clock() - upPressedAtMs)).coerceAtLeast(0L)
        } else {
            0L
        }

    fun reset() {
        state = State.IDLE
        upPressedAtMs = 0L
    }
}
