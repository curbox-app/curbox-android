package neth.iecal.curbox.data.models

import kotlin.math.abs

/**
 * Notices when the phone's clock was moved during a focus session, so its end can move along and
 * the session neither stops early nor gets longer. The end itself stays a time on the phone's
 * clock, which companion apps and focus stats rely on.
 *
 * [wallMs] is what the phone's clock showed when the phone had been on for [elapsedMs] since start
 * number [bootCount].
 */
data class FocusClock(val wallMs: Long = 0L, val elapsedMs: Long = 0L, val bootCount: Int = 0) {

    /** How far the phone's clock was moved between this and [now]. Negative when it was set back. */
    fun movedMs(now: FocusClock): Long {
        if (wallMs == 0L) return 0L
        val moved = if (isSameBoot(now)) {
            (now.wallMs - wallMs) - (now.elapsedMs - elapsedMs)
        } else {
            // Only the phone's clock knows how long it was off, so it is trusted unless it went back.
            minOf(now.wallMs - wallMs, 0L)
        }
        return if (abs(moved) > TOLERANCE_MS) moved else 0L
    }

    /** False when this has to be saved again to keep noticing moves. */
    fun isUsable(now: FocusClock): Boolean = wallMs != 0L && isSameBoot(now) && movedMs(now) == 0L

    private fun isSameBoot(now: FocusClock) = bootCount == now.bootCount && now.elapsedMs >= elapsedMs

    private companion object {
        // The network corrects the clock by a second or two now and then, which is not a move.
        const val TOLERANCE_MS = 5_000L
    }
}
