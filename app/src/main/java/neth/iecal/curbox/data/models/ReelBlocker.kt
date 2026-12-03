package neth.iecal.curbox.data.models

import com.google.gson.Gson

data class ReelBlocker(
    val warningScreenConfig: AppBlockerWarningScreenConfig = AppBlockerWarningScreenConfig(),
    val config: ReelBlockerConfig? = null,
    @Deprecated("Use config")
    val blockingType: ReelBlockingType = ReelBlockingType.TIMED,
    @Deprecated("Use config")
    val settings: String = "",
    val isActive: Boolean = false,
    val temporarilyDisabledUntilMs: Long = 0L,
    val excludedPackages: List<String> = emptyList(),
    val allowInstagramReelsFromDmInbox: Boolean = false,
    // Older versions stored the hours when reels were allowed. False means the schedule still has that meaning.
    val scheduleIsActiveHours: Boolean = false
)

data class ReelBlockerConfig(
    val schedule: ReelTimeConfig = ReelTimeConfig(),
    val usage: ReelUsageConfig = ReelUsageConfig(uniformLimit = 0),
    val reelCount: ReelCountConfig = ReelCountConfig(uniformLimit = 0)
)

@Suppress("DEPRECATION")
fun ReelBlocker.upgradeLegacyConfig(gson: Gson = Gson()): ReelBlocker {
    if (config != null && scheduleIsActiveHours) return this

    val allowedHoursConfig = config ?: when (blockingType) {
        ReelBlockingType.TIMED -> ReelBlockerConfig(
            schedule = gson.fromJsonOrNull<ReelTimeConfig>(settings) ?: ReelTimeConfig()
        )
        ReelBlockingType.USAGE -> ReelBlockerConfig(
            schedule = ReelTimeConfig.allDay(),
            usage = gson.fromJsonOrNull<ReelUsageConfig>(settings) ?: ReelUsageConfig(uniformLimit = 0)
        )
        ReelBlockingType.REEL_COUNT -> ReelBlockerConfig(
            schedule = ReelTimeConfig.allDay(),
            reelCount = gson.fromJsonOrNull<ReelCountConfig>(settings) ?: ReelCountConfig(uniformLimit = 0)
        )
    }
    return copy(
        config = allowedHoursConfig.toActiveHoursConfig(),
        settings = "",
        scheduleIsActiveHours = true
    )
}

/**
 * Old rule: reels were blocked outside the allowed hours, and limits applied inside them.
 * New rule: reels are free outside the active hours, and inside them they are blocked once a
 * limit is used up, or right away when no limit is set. Without limits the old meaning maps
 * exactly onto the opposite hours. With limits there is no exact match, so the limits are kept
 * and apply all day.
 */
private fun ReelBlockerConfig.toActiveHoursConfig(): ReelBlockerConfig {
    val hasLimit = (0..6).any { day -> usage.limitFor(day) > 0 || reelCount.limitFor(day) > 0 }
    return copy(schedule = if (hasLimit) ReelTimeConfig.allDay() else schedule.opposite())
}

private fun ReelTimeConfig.opposite(): ReelTimeConfig {
    if (isEveryday) {
        return ReelTimeConfig(isEveryday = true, everydayIntervals = oppositeOf(everydayIntervals))
    }
    val opposite = mutableMapOf<Int, MutableList<TimeInterval>>()
    for (day in 0..6) opposite[day] = oppositeOf(dailyIntervals[day].orEmpty())
    return ReelTimeConfig(isEveryday = false, dailyIntervals = opposite)
}

// The old check read only the current day's list, so an overnight interval covered both ends of that same day.
private fun oppositeOf(intervals: List<TimeInterval>): MutableList<TimeInterval> {
    val covered = BooleanArray(1440)
    intervals.forEach { interval ->
        val start = (interval.startHour * 60 + interval.startMinute).coerceIn(0, 1440)
        val end = (interval.endHour * 60 + interval.endMinute).coerceIn(0, 1440)
        if (start <= end) {
            for (minute in start until end) covered[minute] = true
        } else {
            for (minute in start until 1440) covered[minute] = true
            for (minute in 0 until end) covered[minute] = true
        }
    }
    val result = mutableListOf<TimeInterval>()
    var minute = 0
    while (minute < 1440) {
        if (covered[minute]) {
            minute++
            continue
        }
        val start = minute
        while (minute < 1440 && !covered[minute]) minute++
        result += TimeInterval(start / 60, start % 60, minute / 60, minute % 60)
    }
    return result
}

enum class ReelBlockingType{
    TIMED, USAGE, REEL_COUNT
}

data class ReelTimeConfig(
    var isEveryday: Boolean = true,
    var everydayIntervals: MutableList<TimeInterval> = mutableListOf(),
    var dailyIntervals: MutableMap<Int, MutableList<TimeInterval>> = mutableMapOf()
) {
    companion object {
        fun allDay() = ReelTimeConfig(
            everydayIntervals = mutableListOf(TimeInterval(0, 0, 24, 0))
        )
    }
}


data class ReelUsageConfig(
    var isDailyUniform: Boolean = true,
    var uniformLimit: Long = 0,
    val dailyLimits: LongArray = LongArray(7) { 0 } // 0=Sunday
) {
    /** Minutes allowed on [day] (0=Sunday). Zero means no limit is set. */
    fun limitFor(day: Int): Long = if (isDailyUniform) uniformLimit else dailyLimits[day]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as ReelUsageConfig

        if (isDailyUniform != other.isDailyUniform) return false
        if (uniformLimit != other.uniformLimit) return false
        if (!dailyLimits.contentEquals(other.dailyLimits)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = isDailyUniform.hashCode()
        result = 31 * result + uniformLimit.hashCode()
        result = 31 * result + dailyLimits.contentHashCode()
        return result
    }
}

data class ReelCountConfig(
    var isDailyUniform: Boolean = true,
    var uniformLimit: Int = 10,
    val dailyLimits: IntArray = IntArray(7) { 0 } // 0=Sunday
) {
    /** Reels allowed on [day] (0=Sunday). Zero means no limit is set. */
    fun limitFor(day: Int): Int = if (isDailyUniform) uniformLimit else dailyLimits[day]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as ReelCountConfig

        if (isDailyUniform != other.isDailyUniform) return false
        if (uniformLimit != other.uniformLimit) return false
        if (!dailyLimits.contentEquals(other.dailyLimits)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = isDailyUniform.hashCode()
        result = 31 * result + uniformLimit.hashCode()
        result = 31 * result + dailyLimits.contentHashCode()
        return result
    }
}
