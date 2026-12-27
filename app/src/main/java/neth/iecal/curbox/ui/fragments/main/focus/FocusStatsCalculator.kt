package neth.iecal.curbox.ui.fragments.main.focus

import neth.iecal.curbox.data.db.FocusStatsEntity
import neth.iecal.curbox.utils.FocusGoalProgress
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Turns raw focus rows into the numbers shown on the focus stats screen. */
object FocusStatsCalculator {

    /** One thing the user started: a plain focus session, or every focus round of one Pomodoro. */
    data class Session(
        val groupId: String,
        val startMs: Long,
        val endMs: Long,
        val focusMs: Long,
        val rounds: Int,
        val isPomodoro: Boolean,
        val endedEarly: Boolean,
        val isRunning: Boolean
    )

    data class GroupShare(val groupId: String, val focusMs: Long, val sessions: Int)

    /** The days from [start] up to, but not including, [end]. */
    data class Period(val start: LocalDate, val end: LocalDate)

    enum class BarSize { DAY, WEEK, MONTH }

    /** Focus time inside one bar's [period], split by group id. */
    data class Bar(val period: Period, val focusByGroup: Map<String, Long>) {
        val totalMs: Long get() = focusByGroup.values.sum()
    }

    data class Chart(val size: BarSize, val bars: List<Bar>, val range: Period)

    data class Report(
        val totalFocusMs: Long,
        val todayMs: Long,
        val dailyAverageMs: Long,
        /** Days in the period with any focus, out of [daysInPeriod]. */
        val daysFocused: Int,
        val daysInPeriod: Int,
        val sessionCount: Int,
        val completionPercent: Int,
        val averageSessionMs: Long,
        val longestSessionMs: Long,
        val currentStreak: Int,
        val bestStreak: Int,
        /** Focus time in each hour of the day, midnight first. */
        val hourly: List<Long>,
        val pomodoroCount: Int,
        val pomodoroRounds: Int,
        val pomodoroFocusMs: Long,
        val groups: List<GroupShare>,
        /** Sessions that started in the period, newest first. */
        val sessions: List<Session>
    )

    private const val MAX_DAY_BARS = 31L
    private const val MAX_WEEK_BARS = 26L

    /** [rangeDays] counts today as one day. Null means all time. */
    fun build(rows: List<FocusStatsEntity>, rangeDays: Int?, now: Long, zone: ZoneId): Report =
        build(rows, range(rows, rangeDays, now, zone), now, zone)

    /** The days a range chip covers. All time starts on the first day with focus. */
    fun range(rows: List<FocusStatsEntity>, rangeDays: Int?, now: Long, zone: ZoneId): Period {
        val today = dayOf(now, zone)
        val start = if (rangeDays == null) firstDay(rows, zone) ?: today else today.minusDays(rangeDays - 1L)
        return Period(start, today.plusDays(1))
    }

    /** Focus time in as many days before [period] as it has. Null if the first focus came later than those days began. */
    fun focusBefore(rows: List<FocusStatsEntity>, period: Period, now: Long, zone: ZoneId): Long? {
        val start = period.start.minusDays(ChronoUnit.DAYS.between(period.start, period.end))
        if (firstDay(rows, zone)?.isAfter(start) != false) return null
        return FocusGoalProgress.focusRanges(rows, startOf(start, zone), startOf(period.start, zone), now)
            .sumOf { it.second - it.first }
    }

    fun build(rows: List<FocusStatsEntity>, period: Period, now: Long, zone: ZoneId): Report {
        val today = dayOf(now, zone)
        val tomorrowStart = startOf(today.plusDays(1), zone)
        val periodStart = startOf(period.start, zone)
        val periodEnd = startOf(period.end, zone)

        val ranges = FocusGoalProgress.focusRanges(rows, periodStart, periodEnd, now)
        val totalFocusMs = ranges.sumOf { it.second - it.first }

        // Days before the first session or after today cannot hold focus, so they do not lower the average.
        val countedStart = maxOf(period.start, firstDay(rows, zone) ?: period.start)
        val countedEnd = minOf(period.end, today.plusDays(1))
        val daysInPeriod = ChronoUnit.DAYS.between(countedStart, countedEnd).coerceAtLeast(1L).toInt()
        val daysFocused = focusDays(ranges, zone).size

        val sessions = toSessions(rows, now)
            .filter { it.startMs >= periodStart && it.startMs < periodEnd }
            .sortedByDescending { it.startMs }
        val doneSessions = sessions.filterNot { it.isRunning }
        val finishedCount = doneSessions.count { !it.endedEarly }
        val pomodoros = sessions.filter { it.isPomodoro }
        val (currentStreak, bestStreak) = streaks(rows, today, now, zone)

        return Report(
            totalFocusMs = totalFocusMs,
            todayMs = FocusGoalProgress.durationWithinDay(rows, startOf(today, zone), tomorrowStart, now),
            dailyAverageMs = totalFocusMs / daysInPeriod,
            daysFocused = daysFocused,
            daysInPeriod = daysInPeriod,
            sessionCount = sessions.size,
            completionPercent = if (doneSessions.isEmpty()) 0 else finishedCount * 100 / doneSessions.size,
            averageSessionMs = if (doneSessions.isEmpty()) 0L else doneSessions.sumOf { it.focusMs } / doneSessions.size,
            longestSessionMs = doneSessions.maxOfOrNull { it.focusMs } ?: 0L,
            currentStreak = currentStreak,
            bestStreak = bestStreak,
            hourly = hourly(ranges, zone),
            pomodoroCount = pomodoros.size,
            pomodoroRounds = pomodoros.sumOf { it.rounds },
            pomodoroFocusMs = pomodoros.sumOf { it.focusMs },
            groups = groupShares(rows, sessions, periodStart, periodEnd, now),
            sessions = sessions
        )
    }

    /**
     * One bar per day for a set range. All time uses days, weeks, or months, whichever keeps the
     * bars few enough to tap, and always shows at least a week.
     */
    fun chart(
        rows: List<FocusStatsEntity>,
        rangeDays: Int?,
        now: Long,
        zone: ZoneId,
        firstDayOfWeek: DayOfWeek
    ): Chart {
        val range = range(rows, rangeDays, now, zone)
        val today = range.end.minusDays(1)
        val start = if (rangeDays == null) minOf(range.start, today.minusDays(6)) else range.start
        val spanDays = ChronoUnit.DAYS.between(start, today)
        val size = when {
            rangeDays != null || spanDays < MAX_DAY_BARS -> BarSize.DAY
            spanDays < MAX_WEEK_BARS * 7 -> BarSize.WEEK
            else -> BarSize.MONTH
        }

        val periods = mutableListOf<Period>()
        var cursor = when (size) {
            BarSize.DAY -> start
            BarSize.WEEK -> start.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
            BarSize.MONTH -> start.withDayOfMonth(1)
        }
        while (!cursor.isAfter(today)) {
            val next = when (size) {
                BarSize.DAY -> cursor.plusDays(1)
                BarSize.WEEK -> cursor.plusWeeks(1)
                BarSize.MONTH -> cursor.plusMonths(1)
            }
            periods.add(Period(cursor, next))
            cursor = next
        }

        val chartStart = startOf(periods.first().start, zone)
        val chartEnd = startOf(periods.last().end, zone)
        val rangesByGroup = rows.groupBy { it.groupId }
            .mapValues { (_, groupRows) -> FocusGoalProgress.focusRanges(groupRows, chartStart, chartEnd, now) }

        val bars = periods.map { period ->
            val from = startOf(period.start, zone)
            val to = startOf(period.end, zone)
            val byGroup = rangesByGroup
                .mapValues { (_, ranges) -> overlap(ranges, from, to) }
                .filterValues { it > 0L }
            Bar(period, byGroup)
        }
        return Chart(size, bars, range)
    }

    private fun toSessions(rows: List<FocusStatsEntity>, now: Long): List<Session> {
        val (pomodoroRows, plainRows) = rows.partition { it.pomodoroCycleId != null }
        val units = plainRows.map { listOf(it) } +
            pomodoroRows.groupBy { it.pomodoroCycleId }.values
        return units.map { members ->
            Session(
                groupId = members.first().groupId,
                startMs = members.minOf { it.startTimeInMillis },
                endMs = members.maxOf { FocusGoalProgress.effectiveEnd(it, now) },
                focusMs = members.sumOf {
                    (FocusGoalProgress.effectiveEnd(it, now) - it.startTimeInMillis).coerceAtLeast(0L)
                },
                rounds = members.size,
                isPomodoro = members.first().pomodoroCycleId != null,
                endedEarly = members.any { it.status == FocusStatsEntity.STATUS_STOPPED_EARLY },
                isRunning = members.any {
                    it.status == FocusStatsEntity.STATUS_RUNNING && it.estimatedEndTimeInMillis > now
                }
            )
        }
    }

    /** Time is cut to the period, so the groups add up to the period's total. */
    private fun groupShares(
        rows: List<FocusStatsEntity>,
        sessions: List<Session>,
        from: Long,
        to: Long,
        now: Long
    ): List<GroupShare> {
        val sessionCounts = sessions.groupingBy { it.groupId }.eachCount()
        return rows.groupBy { it.groupId }
            .map { (groupId, groupRows) ->
                GroupShare(groupId, FocusGoalProgress.durationWithinDay(groupRows, from, to, now), sessionCounts[groupId] ?: 0)
            }
            .filter { it.focusMs > 0L || it.sessions > 0 }
            .sortedByDescending { it.focusMs }
    }

    /** Days in a row with any focus, counting a streak as alive until today ends. */
    private fun streaks(rows: List<FocusStatsEntity>, today: LocalDate, now: Long, zone: ZoneId): Pair<Int, Int> {
        val focusDays = focusDays(rows.map { it.startTimeInMillis to FocusGoalProgress.effectiveEnd(it, now) }, zone)

        var current = 0
        var day = if (today in focusDays) today else today.minusDays(1)
        while (day in focusDays) {
            current++
            day = day.minusDays(1)
        }

        var best = 0
        var run = 0
        var previous: LocalDate? = null
        for (focusDay in focusDays.sorted()) {
            run = if (previous != null && focusDay == previous.plusDays(1)) run + 1 else 1
            best = maxOf(best, run)
            previous = focusDay
        }
        return current to best
    }

    private fun focusDays(ranges: List<Pair<Long, Long>>, zone: ZoneId): Set<LocalDate> {
        val days = mutableSetOf<LocalDate>()
        for ((start, end) in ranges) {
            if (end <= start) continue
            var day = dayOf(start, zone)
            val lastDay = dayOf(end - 1, zone)
            while (!day.isAfter(lastDay)) {
                days.add(day)
                day = day.plusDays(1)
            }
        }
        return days
    }

    private fun hourly(ranges: List<Pair<Long, Long>>, zone: ZoneId): List<Long> {
        val totals = LongArray(24)
        for ((start, end) in ranges) {
            var cursor = start
            while (cursor < end) {
                val time = Instant.ofEpochMilli(cursor).atZone(zone)
                val nextHour = time.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
                val sliceEnd = minOf(nextHour, end)
                totals[time.hour] += sliceEnd - cursor
                cursor = sliceEnd
            }
        }
        return totals.toList()
    }

    private fun overlap(ranges: List<Pair<Long, Long>>, from: Long, to: Long): Long =
        ranges.sumOf { (start, end) -> (minOf(end, to) - maxOf(start, from)).coerceAtLeast(0L) }

    private fun firstDay(rows: List<FocusStatsEntity>, zone: ZoneId): LocalDate? =
        rows.minOfOrNull { it.startTimeInMillis }?.let { dayOf(it, zone) }

    private fun dayOf(millis: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    private fun startOf(day: LocalDate, zone: ZoneId): Long =
        day.atStartOfDay(zone).toInstant().toEpochMilli()
}
