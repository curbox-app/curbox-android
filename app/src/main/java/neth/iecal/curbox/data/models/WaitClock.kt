package neth.iecal.curbox.data.models

import android.os.SystemClock

/**
 * The clock that waits are measured with. It follows how long the phone has been on, so moving the
 * phone's own clock never ends a wait early. Time spent switched off is not counted, because only
 * the phone's own clock knows about it.
 *
 * [timeMs] is what this clock showed when the phone had been on for [elapsedMs].
 */
data class WaitClock(val timeMs: Long = 0L, val elapsedMs: Long = 0L) {

    fun now(): WaitClock = at(System.currentTimeMillis(), SystemClock.elapsedRealtime())

    internal fun at(wallMs: Long, elapsedNowMs: Long): WaitClock = WaitClock(
        timeMs = when {
            // The first wait starts the clock. Waits saved by older versions used the phone's clock.
            timeMs == 0L -> wallMs
            elapsedNowMs >= elapsedMs -> timeMs + elapsedNowMs - elapsedMs
            // The phone was restarted, so all of the time since then is new.
            else -> timeMs + elapsedNowMs
        },
        elapsedMs = elapsedNowMs
    )
}
