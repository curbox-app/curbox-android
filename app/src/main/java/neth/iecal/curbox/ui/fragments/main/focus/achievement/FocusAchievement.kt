package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.os.Bundle
import neth.iecal.curbox.data.db.FocusStatsEntity
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.ui.fragments.main.focus.FocusStatsCalculator
import java.time.ZoneId

/** What one finished focus session or Pomodoro earned, shown on the shareable card. */
data class FocusAchievement(
    val endMs: Long,
    val focusMs: Long,
    val groupName: String,
    val isPomodoro: Boolean,
    val rounds: Int,
    val streakDays: Int,
    val todayMs: Long,
    val totalMs: Long
) {
    fun toBundle() = Bundle().apply {
        putLong(KEY_END, endMs)
        putLong(KEY_FOCUS, focusMs)
        putString(KEY_GROUP, groupName)
        putBoolean(KEY_POMODORO, isPomodoro)
        putInt(KEY_ROUNDS, rounds)
        putInt(KEY_STREAK, streakDays)
        putLong(KEY_TODAY, todayMs)
        putLong(KEY_TOTAL, totalMs)
    }

    companion object {
        private const val KEY_END = "achievement_end"
        private const val KEY_FOCUS = "achievement_focus"
        private const val KEY_GROUP = "achievement_group"
        private const val KEY_POMODORO = "achievement_pomodoro"
        private const val KEY_ROUNDS = "achievement_rounds"
        private const val KEY_STREAK = "achievement_streak"
        private const val KEY_TODAY = "achievement_today"
        private const val KEY_TOTAL = "achievement_total"

        const val PREF_LAST_CELEBRATED_END = "lastCelebratedFocusEndMs"

        // A card for a session that ended long ago would feel random, so old ones are skipped.
        private const val MAX_AGE_MS = 12 * 60 * 60 * 1000L
        private const val MIN_FOCUS_MS = 60_000L

        fun fromBundle(bundle: Bundle) = FocusAchievement(
            endMs = bundle.getLong(KEY_END),
            focusMs = bundle.getLong(KEY_FOCUS),
            groupName = bundle.getString(KEY_GROUP).orEmpty(),
            isPomodoro = bundle.getBoolean(KEY_POMODORO),
            rounds = bundle.getInt(KEY_ROUNDS),
            streakDays = bundle.getInt(KEY_STREAK),
            todayMs = bundle.getLong(KEY_TODAY),
            totalMs = bundle.getLong(KEY_TOTAL)
        )

        /**
         * Returns the newest session or Pomodoro that ended after [lastCelebratedEndMs], in full or early.
         * An early end shows the time actually focused. A Pomodoro counts once, after it ends, and not while it is still going.
         */
        fun findNew(
            rows: List<FocusStatsEntity>,
            settings: Settings,
            lastCelebratedEndMs: Long,
            now: Long,
            zone: ZoneId
        ): FocusAchievement? {
            val (pomodoroRows, plainRows) = rows.partition { it.pomodoroCycleId != null }
            val activeCycleId = settings.activePomodoroState.cycleId
                .takeIf { settings.activePomodoroState.isActive }
            val units = plainRows.map { listOf(it) } +
                pomodoroRows.groupBy { it.pomodoroCycleId }
                    .filterKeys { it != activeCycleId }
                    .values

            val newest = units
                .filter { members -> members.none { it.status == FocusStatsEntity.STATUS_RUNNING } }
                .map { members -> members to members.maxOf { it.actualEndTimeInMillis } }
                .filter { (_, end) -> end > lastCelebratedEndMs && now - end in 0..MAX_AGE_MS }
                .maxByOrNull { (_, end) -> end }
                ?: return null

            val (members, endMs) = newest
            val focusMs = members.sumOf { (it.actualEndTimeInMillis - it.startTimeInMillis).coerceAtLeast(0L) }
            if (focusMs < MIN_FOCUS_MS) return null

            val groupId = members.first().groupId
            val report = FocusStatsCalculator.build(rows, null, now, zone)
            return FocusAchievement(
                endMs = endMs,
                focusMs = focusMs,
                groupName = settings.manualFocusGroups.find { it.groupId == groupId }?.groupName.orEmpty(),
                isPomodoro = members.first().pomodoroCycleId != null,
                rounds = members.size,
                streakDays = report.currentStreak,
                todayMs = report.todayMs,
                totalMs = report.totalFocusMs
            )
        }
    }
}
