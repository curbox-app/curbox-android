package neth.iecal.curbox.utils

/** Clips reconstructed app visits to the part of a queried range that can count as screen time. */
internal class ScreenTimeIntervals(private val startMs: Long, private val endMs: Long) {
    data class Interval(val startMs: Long, val endMs: Long)

    private val intervals = ArrayList<Interval>()
    private var screenOn = true
    private var unlocked = true
    private var openStart: Long? = startMs

    fun onEvent(type: Int, timestamp: Long) {
        val wasActive = screenOn && unlocked
        when (type) {
            SCREEN_INTERACTIVE -> screenOn = true
            SCREEN_NON_INTERACTIVE -> screenOn = false
            KEYGUARD_SHOWN -> unlocked = false
            KEYGUARD_HIDDEN -> unlocked = true
            DEVICE_SHUTDOWN, DEVICE_STARTUP -> {
                screenOn = false
                unlocked = false
            }
            else -> return
        }
        val isActive = screenOn && unlocked
        if (wasActive && !isActive) close(timestamp)
        if (!wasActive && isActive) openStart = timestamp.coerceIn(startMs, endMs)
    }

    fun finish() = close(endMs)

    private fun close(timestamp: Long) {
        val from = openStart ?: return
        val to = timestamp.coerceIn(startMs, endMs)
        if (to > from) intervals += Interval(from, to)
        openStart = null
    }

    fun clip(start: Long, end: Long): List<Interval> {
        val result = ArrayList<Interval>()
        var index = firstEndingAfter(start)
        while (index < intervals.size) {
            val interval = intervals[index++]
            if (interval.startMs >= end) break
            val from = maxOf(start, interval.startMs)
            val to = minOf(end, interval.endMs)
            if (to > from) result += Interval(from, to)
        }
        return result
    }

    fun contains(timestamp: Long): Boolean {
        val interval = intervals.getOrNull(firstEndingAfter(timestamp)) ?: return false
        return timestamp >= interval.startMs
    }

    private fun firstEndingAfter(timestamp: Long): Int {
        var low = 0
        var high = intervals.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (intervals[middle].endMs <= timestamp) low = middle + 1 else high = middle
        }
        return low
    }

    private companion object {
        // UsageEvents.Event values, kept here so interval clipping can be tested without Android.
        const val SCREEN_INTERACTIVE = 15
        const val SCREEN_NON_INTERACTIVE = 16
        const val KEYGUARD_SHOWN = 17
        const val KEYGUARD_HIDDEN = 18
        const val DEVICE_SHUTDOWN = 26
        const val DEVICE_STARTUP = 27
    }
}
