package neth.iecal.curbox.ui.fragments.main.usage

import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupConfig
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.AppUsageConfig
import neth.iecal.curbox.data.models.TimeInterval
import java.util.UUID

enum class SmartAppCategory { SOCIAL, VIDEO, GAME, NEWS, OTHER }

data class SmartGroupSuggestion(
    val kind: Kind,
    val packages: List<String>,
    val websites: List<String>,
    /** Average daily time on the group's apps and websites. For bedtime, only the late night part. */
    val dailyAverageMs: Long,
    /** Daily limit in minutes. Bedtime uses 0 so the apps stay blocked for the whole window. */
    val limitMinutes: Long,
) {
    enum class Kind { SOCIAL, VIDEO, GAMES, NEWS, HABIT, WEBSITES, BEDTIME }

    fun toAppGroup(name: String, nowMs: Long = System.currentTimeMillis()): AppGroup {
        val schedule = if (kind == Kind.BEDTIME) {
            AppTimeConfig(
                isEveryday = true,
                everydayIntervals = mutableListOf(
                    TimeInterval(SmartGroupSuggester.BEDTIME_START_HOUR, 0, 24, 0),
                    TimeInterval(0, 0, SmartGroupSuggester.BEDTIME_END_HOUR, 0)
                )
            )
        } else {
            AppTimeConfig.allDay()
        }
        return AppGroup(
            id = UUID.randomUUID().toString(),
            name = name,
            selectedPackages = packages,
            selectedKeywords = websites,
            config = AppGroupConfig(
                schedule = schedule,
                usage = AppUsageConfig(isDailyUniform = true, uniformLimit = limitMinutes)
            ),
            isActive = true,
            autoAddCheckedUntilMs = nowMs
        )
    }
}

/**
 * Turns past usage into ready to use app groups. Everything runs on the device with
 * simple rules: group the heavy apps by kind, then set a limit a bit below today's habit
 * so the change feels doable instead of harsh.
 */
object SmartGroupSuggester {

    data class AppInput(
        val packageName: String,
        val totalTime: Long,
        val sessions: Int,
        val hourlyUsage: LongArray,
        val category: SmartAppCategory,
    )

    const val MIN_DAYS = 3
    const val BEDTIME_START_HOUR = 23
    const val BEDTIME_END_HOUR = 6

    private const val MINUTE_MS = 60_000L
    private val LATE_HOURS = listOf(23, 0, 1, 2, 3, 4, 5)

    // An app counts once it takes a few minutes a day; a group is suggested once the
    // whole group takes long enough that a limit would make a real difference.
    private const val MIN_APP_DAILY_MS = 3 * MINUTE_MS
    private const val MIN_GROUP_DAILY_MS = 15 * MINUTE_MS
    private const val MIN_HABIT_DAILY_MS = 20 * MINUTE_MS
    private const val MIN_HABIT_DAILY_OPENS = 20
    private const val MIN_WEBSITE_DAILY_MS = 5 * MINUTE_MS
    private const val MAX_WEBSITES = 10
    private const val MIN_LATE_APP_DAILY_MS = 2 * MINUTE_MS
    private const val MIN_LATE_GROUP_DAILY_MS = 10 * MINUTE_MS

    private const val LIMIT_SHARE = 0.7
    private const val LIMIT_STEP_MINUTES = 5L
    private const val MIN_LIMIT_MINUTES = 10L

    private val categoryKinds = listOf(
        SmartAppCategory.SOCIAL to SmartGroupSuggestion.Kind.SOCIAL,
        SmartAppCategory.VIDEO to SmartGroupSuggestion.Kind.VIDEO,
        SmartAppCategory.GAME to SmartGroupSuggestion.Kind.GAMES,
        SmartAppCategory.NEWS to SmartGroupSuggestion.Kind.NEWS,
    )

    /**
     * [apps] and [websiteTotals] hold totals over [days] days. Apps and websites in
     * [alreadyLimited] already have a group, so they are left out of new limits.
     */
    fun suggest(
        apps: List<AppInput>,
        websiteTotals: Map<String, Long>,
        days: Int,
        alreadyLimited: Set<String>,
    ): List<SmartGroupSuggestion> {
        if (days < MIN_DAYS) return emptyList()
        fun daily(total: Long) = total / days

        val suggestions = mutableListOf<SmartGroupSuggestion>()
        val distracting = mutableListOf<AppInput>()

        for ((category, kind) in categoryKinds) {
            val members = apps.filter {
                it.category == category && daily(it.totalTime) >= MIN_APP_DAILY_MS
            }
            distracting += members
            limitSuggestion(kind, members.filter { it.packageName !in alreadyLimited }, days)
                ?.let(suggestions::add)
        }

        val habits = apps.filter {
            it.category == SmartAppCategory.OTHER &&
                daily(it.totalTime) >= MIN_HABIT_DAILY_MS &&
                it.sessions / days >= MIN_HABIT_DAILY_OPENS
        }
        distracting += habits
        limitSuggestion(
            SmartGroupSuggestion.Kind.HABIT,
            habits.filter { it.packageName !in alreadyLimited },
            days
        )?.let(suggestions::add)

        websiteSuggestion(websiteTotals, days, alreadyLimited)?.let(suggestions::add)
        bedtimeSuggestion(distracting, days)?.let(suggestions::add)

        return suggestions
    }

    fun suggestedLimitMinutes(dailyAverageMs: Long): Long {
        val minutes = dailyAverageMs / MINUTE_MS * LIMIT_SHARE
        val rounded = (minutes / LIMIT_STEP_MINUTES).toLong() * LIMIT_STEP_MINUTES
        return rounded.coerceAtLeast(MIN_LIMIT_MINUTES)
    }

    private fun limitSuggestion(
        kind: SmartGroupSuggestion.Kind,
        members: List<AppInput>,
        days: Int,
    ): SmartGroupSuggestion? {
        val dailyAverage = members.sumOf { it.totalTime } / days
        if (members.isEmpty() || dailyAverage < MIN_GROUP_DAILY_MS) return null
        return SmartGroupSuggestion(
            kind = kind,
            packages = members.sortedByDescending { it.totalTime }.map { it.packageName },
            websites = emptyList(),
            dailyAverageMs = dailyAverage,
            limitMinutes = suggestedLimitMinutes(dailyAverage)
        )
    }

    private fun websiteSuggestion(
        websiteTotals: Map<String, Long>,
        days: Int,
        alreadyLimited: Set<String>,
    ): SmartGroupSuggestion? {
        val top = websiteTotals.entries
            .filter { (domain, total) ->
                domain !in alreadyLimited && total / days >= MIN_WEBSITE_DAILY_MS
            }
            .sortedByDescending { it.value }
            .take(MAX_WEBSITES)
        val dailyAverage = top.sumOf { it.value } / days
        if (top.isEmpty() || dailyAverage < MIN_GROUP_DAILY_MS) return null
        return SmartGroupSuggestion(
            kind = SmartGroupSuggestion.Kind.WEBSITES,
            packages = emptyList(),
            websites = top.map { it.key },
            dailyAverageMs = dailyAverage,
            limitMinutes = suggestedLimitMinutes(dailyAverage)
        )
    }

    // Late night scrolling hurts sleep more than the same time during the day, so these
    // apps get a full block overnight even when they already have a daily limit.
    private fun bedtimeSuggestion(distracting: List<AppInput>, days: Int): SmartGroupSuggestion? {
        val lateByApp = distracting
            .distinctBy { it.packageName }
            .associate { app -> app.packageName to LATE_HOURS.sumOf { app.hourlyUsage[it] } }
            .filterValues { it / days >= MIN_LATE_APP_DAILY_MS }
        val dailyAverage = lateByApp.values.sum() / days
        if (lateByApp.isEmpty() || dailyAverage < MIN_LATE_GROUP_DAILY_MS) return null
        return SmartGroupSuggestion(
            kind = SmartGroupSuggestion.Kind.BEDTIME,
            packages = lateByApp.entries.sortedByDescending { it.value }.map { it.key },
            websites = emptyList(),
            dailyAverageMs = dailyAverage,
            limitMinutes = 0L
        )
    }
}
