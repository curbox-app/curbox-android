package neth.iecal.curbox.ui.fragments.main.usage.story

import android.os.Bundle

/** What a [StoryCard] about focus sessions shows. Names and labels are already in the user's words. */
class FocusStory(
    /** What the time was, to go right after it, such as "of focus". */
    val label: String,
    /** Short facts for the overview, such as "Sessions" and "12". */
    val stats: List<Pair<String, String>>,
    /** The bars of the chart on the stats screen, oldest first. A bar without a label has an empty one. */
    val bars: List<Pair<String, Long>>,
    /** Focus time in each hour of the day, midnight first. */
    val hours: List<Pair<String, Long>>,
    /** The groups with the most focus, longest first. */
    val topGroups: List<Pair<String, Long>>,
    /** How this period did better than the one before it, or null if it did not. */
    val progress: String? = null
) {
    val details: List<StoryCardDetail>
        get() = listOfNotNull(
            StoryCardDetail.FOCUS_OVERVIEW,
            StoryCardDetail.FOCUS_CHART.takeIf { bars.size > 1 },
            StoryCardDetail.FOCUS_HOURS.takeIf { hours.any { it.second > 0L } },
            StoryCardDetail.FOCUS_GROUPS.takeIf { topGroups.size > 1 },
            StoryCardDetail.TOTAL
        )

    fun toBundle() = Bundle().apply {
        putString(KEY_LABEL, label)
        putStringArray(KEY_STATS, stats.map { it.first }.toTypedArray())
        putStringArray(KEY_STAT_VALUES, stats.map { it.second }.toTypedArray())
        putTimes(KEY_BARS, KEY_BAR_TIMES, bars)
        putTimes(KEY_HOURS, KEY_HOUR_TIMES, hours)
        putTimes(KEY_GROUPS, KEY_GROUP_TIMES, topGroups)
        putString(KEY_PROGRESS, progress)
    }

    companion object {
        private const val KEY_LABEL = "label"
        private const val KEY_STATS = "stats"
        private const val KEY_STAT_VALUES = "stat_values"
        private const val KEY_BARS = "bars"
        private const val KEY_BAR_TIMES = "bar_times"
        private const val KEY_HOURS = "hours"
        private const val KEY_HOUR_TIMES = "hour_times"
        private const val KEY_GROUPS = "groups"
        private const val KEY_GROUP_TIMES = "group_times"
        private const val KEY_PROGRESS = "progress"

        fun fromBundle(bundle: Bundle) = FocusStory(
            label = bundle.getString(KEY_LABEL).orEmpty(),
            stats = bundle.getStringArray(KEY_STATS).orEmpty().zip(bundle.getStringArray(KEY_STAT_VALUES).orEmpty()),
            bars = bundle.getTimes(KEY_BARS, KEY_BAR_TIMES),
            hours = bundle.getTimes(KEY_HOURS, KEY_HOUR_TIMES),
            topGroups = bundle.getTimes(KEY_GROUPS, KEY_GROUP_TIMES),
            progress = bundle.getString(KEY_PROGRESS)
        )
    }
}
