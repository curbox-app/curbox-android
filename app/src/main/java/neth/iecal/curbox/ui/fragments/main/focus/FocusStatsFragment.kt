package neth.iecal.curbox.ui.fragments.main.focus

import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.data.db.FocusStatsEntity
import neth.iecal.curbox.databinding.FragmentFocusStatsBinding
import neth.iecal.curbox.databinding.ItemAnalyticsRowBinding
import neth.iecal.curbox.databinding.ItemFocusStatBinding
import neth.iecal.curbox.ui.fragments.main.focus.FocusStatsCalculator.BarSize
import neth.iecal.curbox.ui.fragments.main.focus.FocusStatsCalculator.Period
import neth.iecal.curbox.ui.fragments.main.focus.achievement.SavedFocusCardsFragment
import neth.iecal.curbox.ui.fragments.main.usage.story.FocusStory
import neth.iecal.curbox.ui.fragments.main.usage.story.StoryCard
import neth.iecal.curbox.ui.fragments.main.usage.story.StoryCardDialog
import neth.iecal.curbox.ui.openScreen
import neth.iecal.curbox.ui.views.StackedBarChartView
import neth.iecal.curbox.utils.TimeTools
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

class FocusStatsFragment : Fragment() {

    private var _binding: FragmentFocusStatsBinding? = null
    private val binding get() = _binding!!

    // Shared ViewModel with FocusFragment to get stats
    private val viewModel: FocusViewModel by activityViewModels()

    private var selectedGroupId: String? = null // null means "All Groups"
    private var rangeDays: Int? = 7 // null means all time
    /** The bar the user tapped. Null shows the whole range. */
    private var selectedPeriod: Period? = null
    private var latestSessions: List<FocusStatsEntity>? = null
    private var shown: Shown? = null
    private var renderJob: Job? = null

    private val rangeChips by lazy {
        mapOf(
            R.id.chip7Days to 7,
            R.id.chip30Days to 30,
            R.id.chipAllTime to null
        )
    }

    private class Shown(
        val chart: FocusStatsCalculator.Chart,
        val range: FocusStatsCalculator.Report,
        val period: Period?,
        val periodReport: FocusStatsCalculator.Report?,
        /** Focus time in as many days before the range. Null for all time, or if focus only started later. */
        val focusBeforeMs: Long?
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFocusStatsBinding.inflate(inflater, container, false)

        binding.toolbar.setNavigationOnClickListener {
            parentFragmentManager.popBackStack()
        }
        binding.toolbar.inflateMenu(R.menu.menu_focus_stats)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.menu_share_stats -> openStoryCard()
                R.id.menu_saved_cards -> parentFragmentManager.openScreen(SavedFocusCardsFragment())
                else -> return@setOnMenuItemClickListener false
            }
            true
        }

        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setLabel(binding.statDailyAverage, R.string.focus_stats_daily_average)
        setLabel(binding.statDaysFocused, R.string.focus_stats_days_focused)
        setLabel(binding.statSessions, R.string.focus_sessions_label)
        setLabel(binding.statCompletion, R.string.focus_completion_rate)
        setLabel(binding.statAvgSession, R.string.focus_avg_duration)
        setLabel(binding.statLongest, R.string.focus_stats_longest)
        setLabel(binding.statPomodoros, R.string.focus_stats_pomodoros)
        setLabel(binding.statPomodoroRounds, R.string.focus_stats_rounds)
        setLabel(binding.statPomodoroTime, R.string.focus_stats_focus_time)

        binding.chipGroupRange.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            rangeDays = rangeChips[checkedId]
            selectedPeriod = null
            render()
        }

        binding.chartFocus.setOnBarTappedListener { index ->
            val chart = shown?.chart ?: return@setOnBarTappedListener
            val period = chart.bars.getOrNull(index)?.period ?: return@setOnBarTappedListener
            // Tapping the picked bar again goes back to the whole range.
            selectedPeriod = if (period == selectedPeriod) null else period
            binding.chartFocus.setSelectedIndex(if (selectedPeriod == null) -1 else index)
            render()
        }
        binding.btnShowAll.setOnClickListener {
            selectedPeriod = null
            binding.chartFocus.setSelectedIndex(-1)
            render()
        }

        setupGroupFilter()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.allSessions.collectLatest { sessions ->
                    latestSessions = sessions
                    render()
                }
            }
        }
    }

    private fun setLabel(stat: ItemFocusStatBinding, label: Int) {
        stat.tvLabel.setText(label)
    }

    private fun setupGroupFilter() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.groups.collectLatest {
                    updateGroupChip()
                    render()
                }
            }
        }

        val showMenu = View.OnClickListener { showGroupMenu() }
        binding.chipGroup.setOnClickListener(showMenu)
        binding.chipGroup.setOnCloseIconClickListener(showMenu)
    }

    private fun showGroupMenu() {
        val options = groupOptions()
        val popup = PopupMenu(requireContext(), binding.chipGroup)
        options.forEachIndexed { index, option -> popup.menu.add(0, index, index, option.second) }
        popup.setOnMenuItemClickListener { item ->
            selectGroup(options.getOrNull(item.itemId)?.first)
            true
        }
        popup.show()
    }

    private fun selectGroup(groupId: String?) {
        selectedGroupId = groupId
        updateGroupChip()
        render()
    }

    // Auto DND groups never record focus sessions, so only manual groups are offered.
    private fun groupOptions(): List<Pair<String?, String>> =
        listOf<Pair<String?, String>>(null to getString(R.string.all_groups)) +
            viewModel.groups.value.map { it.groupId to it.groupName }

    private fun updateGroupChip() {
        if (!isAdded) return
        val options = groupOptions()
        if (options.none { it.first == selectedGroupId }) selectedGroupId = null
        binding.chipGroup.text = options.first { it.first == selectedGroupId }.second
    }

    private fun render() {
        val sessions = latestSessions ?: return
        val groupId = selectedGroupId
        val days = rangeDays
        val period = selectedPeriod
        val knownGroups = viewModel.groups.value.map { it.groupId }.toSet()
        val firstDayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek
        renderJob?.cancel()
        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val shown = withContext(Dispatchers.Default) {
                val now = System.currentTimeMillis()
                val zone = ZoneId.systemDefault()
                // Every deleted group shares one name, so they are counted as one.
                val rows = sessions
                    .filter { groupId == null || it.groupId == groupId }
                    .map { if (it.groupId in knownGroups) it else it.copy(groupId = DELETED_GROUP) }
                val chart = FocusStatsCalculator.chart(rows, days, now, zone, firstDayOfWeek)
                val stillShown = period?.takeIf { picked -> chart.bars.any { it.period == picked } }
                Shown(
                    chart = chart,
                    range = FocusStatsCalculator.build(rows, chart.range, now, zone),
                    period = stillShown,
                    periodReport = stillShown?.let { FocusStatsCalculator.build(rows, it, now, zone) },
                    focusBeforeMs = days?.let { FocusStatsCalculator.focusBefore(rows, chart.range, now, zone) }
                )
            }
            if (_binding != null) show(shown)
        }
    }

    private fun show(shown: Shown) {
        selectedPeriod = shown.period
        this.shown = shown
        val report = shown.periodReport ?: shown.range
        val isDay = shown.period != null && shown.chart.size == BarSize.DAY

        showChart(shown)
        showHeader(shown)

        val hasFocus = report.sessionCount > 0 || report.totalFocusMs > 0
        binding.tvEmpty.setText(if (shown.period != null) R.string.focus_stats_period_empty else R.string.focus_stats_empty)
        binding.tvEmpty.isVisible = !hasFocus
        binding.cardOverview.isVisible = hasFocus
        binding.toolbar.menu.findItem(R.id.menu_share_stats).isVisible = report.totalFocusMs > 0
        // One day has no average to show, and the date is already in the header.
        binding.rowRangeStats.isVisible = !isDay
        binding.statDailyAverage.tvValue.text = formatDuration(report.dailyAverageMs)
        binding.statDaysFocused.tvValue.text = getString(R.string.focus_stats_days_of, report.daysFocused, report.daysInPeriod)
        binding.statSessions.tvValue.text = report.sessionCount.toString()
        binding.statCompletion.tvValue.text = getString(R.string.percent_value, report.completionPercent)
        binding.statAvgSession.tvValue.text = formatDuration(report.averageSessionMs)
        binding.statLongest.tvValue.text = formatDuration(report.longestSessionMs)

        binding.sectionPomodoro.isVisible = report.pomodoroCount > 0
        binding.statPomodoros.tvValue.text = report.pomodoroCount.toString()
        binding.statPomodoroRounds.tvValue.text = report.pomodoroRounds.toString()
        binding.statPomodoroTime.tvValue.text = formatDuration(report.pomodoroFocusMs)

        updateHours(report)
        updateGroups(report)
        updateSessions(report, isDay)
    }

    /** Shares what is on the screen now, with the picked group, range, and bar. */
    private fun openStoryCard() {
        val shown = shown ?: return
        val report = shown.periodReport ?: shown.range
        val days = shown.period ?: shown.chart.range
        val focus = FocusStory(
            label = selectedGroupId?.let { getString(R.string.story_card_of_group_focus, groupName(it)) }
                ?: getString(R.string.story_card_of_focus),
            stats = storyStats(shown, report),
            // One bar on its own has nothing to compare it to.
            bars = if (shown.period != null) emptyList() else shown.chart.bars.mapIndexed { index, bar ->
                val isToday = shown.chart.size == BarSize.DAY && bar.period.start == LocalDate.now()
                val label = if (isToday) getString(R.string.story_card_today) else barLabel(shown.chart, index).orEmpty()
                label to bar.totalMs
            },
            hours = report.hourly.mapIndexed { hour, ms -> hourLabel(hour) to ms },
            topGroups = if (selectedGroupId != null) emptyList() else report.groups
                .filter { it.focusMs > 0L && it.groupId != DELETED_GROUP }
                .take(StoryCard.TOP_COUNT)
                .map { groupName(it.groupId) to it.focusMs },
            progress = progressText(shown)
        )
        StoryCardDialog.show(
            childFragmentManager,
            StoryCard(
                packageName = null,
                totalMs = report.totalFocusMs,
                start = days.start,
                end = minOf(days.end.minusDays(1), LocalDate.now()),
                focus = focus
            )
        )
    }

    /** Only says something when there was more focus, since nobody shares a card to say there was less. */
    private fun progressText(shown: Shown): String? {
        val days = rangeDays ?: return null
        val before = shown.focusBeforeMs ?: return null
        val more = shown.range.totalFocusMs - before
        // A few minutes more is as good as the same.
        if (shown.period != null || more < maxOf(60_000L, before / 20)) return null
        return getString(R.string.story_card_more_focus, TimeTools.formatDuration(more), days)
    }

    private fun storyStats(shown: Shown, report: FocusStatsCalculator.Report): List<Pair<String, String>> {
        val sessions = getString(R.string.focus_sessions_label) to report.sessionCount.toString()
        val longest = getString(R.string.focus_stats_longest_session) to TimeTools.formatDuration(report.longestSessionMs)
        if (shown.period != null && shown.chart.size == BarSize.DAY) {
            val average = getString(R.string.focus_stats_average_session) to TimeTools.formatDuration(report.averageSessionMs)
            return listOf(sessions, longest, average)
        }
        val average = getString(R.string.focus_stats_daily_average) to TimeTools.formatDuration(report.dailyAverageMs)
        // Streaks run up to today, so they say nothing about a week or month from before.
        val days = if (shown.period != null) {
            getString(R.string.focus_stats_days_focused) to
                getString(R.string.focus_stats_days_of, report.daysFocused, report.daysInPeriod)
        } else {
            val isAlive = report.currentStreak > 0
            val streak = if (isAlive) report.currentStreak else report.bestStreak
            getString(if (isAlive) R.string.focus_stats_streak_label else R.string.focus_stats_best_streak_label) to
                resources.getQuantityString(R.plurals.focus_stats_days, streak, streak)
        }
        return listOf(average, sessions, longest, days)
    }

    private fun showChart(shown: Shown) {
        val chart = shown.chart
        val bars = chart.bars.mapIndexed { index, bar ->
            val segments = bar.focusByGroup.entries
                .sortedBy { colorSlot(it.key) }
                .map { StackedBarChartView.Segment(it.value / 60_000f, groupColor(it.key)) }
            StackedBarChartView.Bar(mergeSameColor(segments), barLabel(chart, index))
        }
        val selected = chart.bars.indexOfFirst { it.period == shown.period }
        binding.chartFocus.setData(bars, ticks(bars.maxOfOrNull { it.total } ?: 0f), selected)

        val groupIds = chart.bars.flatMap { it.focusByGroup.keys }.distinct().sortedBy { colorSlot(it) }
        binding.legend.removeAllViews()
        binding.legend.isVisible = groupIds.size > 1
        if (groupIds.size > 1) {
            for (groupId in groupIds) binding.legend.addView(legendItem(groupId))
        }
    }

    // Groups past the palette and deleted groups share one gray, so their parts join.
    private fun mergeSameColor(segments: List<StackedBarChartView.Segment>): List<StackedBarChartView.Segment> {
        val merged = mutableListOf<StackedBarChartView.Segment>()
        for (segment in segments) {
            val last = merged.lastOrNull()
            if (last != null && last.color == segment.color) {
                merged[merged.lastIndex] = last.copy(value = last.value + segment.value)
            } else {
                merged.add(segment)
            }
        }
        return merged
    }

    private fun barLabel(chart: FocusStatsCalculator.Chart, index: Int): String? {
        val start = chart.bars[index].period.start
        val fromEnd = chart.bars.lastIndex - index
        return when (chart.size) {
            BarSize.DAY ->
                if (chart.bars.size <= 7) start.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                else if (fromEnd % 7 == 0) start.format(datePattern("MMMd")) else null
            BarSize.WEEK -> if (fromEnd % 4 == 0) start.format(datePattern("MMMd")) else null
            BarSize.MONTH -> {
                val every = ceil(chart.bars.size / 6f).toInt().coerceAtLeast(1)
                if (fromEnd % every == 0) start.format(datePattern(if (chart.bars.size > 12) "MMMyy" else "MMM")) else null
            }
        }
    }

    private fun datePattern(skeleton: String): DateTimeFormatter =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton))

    /** Round gridlines in minutes: at most three above zero, the top one over the tallest bar. */
    private fun ticks(maxMinutes: Float): List<StackedBarChartView.Tick> {
        val step = TICK_STEPS_MINUTES.firstOrNull { maxMinutes / it <= 3f }
            ?: (ceil(maxMinutes / 3f / MINUTES_PER_DAY) * MINUTES_PER_DAY).toInt()
        val count = ceil(maxMinutes / step).toInt().coerceAtLeast(1)
        return (0..count).map { i ->
            val minutes = i * step
            StackedBarChartView.Tick(minutes.toFloat(), if (i == 0) "" else formatDuration(minutes * 60_000L))
        }
    }

    private fun showHeader(shown: Shown) {
        val period = shown.period
        val report = shown.periodReport
        binding.btnShowAll.isVisible = period != null

        val label: String
        val detail: String?
        if (period == null || report == null) {
            label = rangeDays?.let { getString(R.string.focus_stats_last_days, it) }
                ?: getString(R.string.focus_stats_all_time)
            binding.tvPeriodValue.text = formatDuration(shown.range.totalFocusMs)
            detail = streakText(shown.range)
        } else {
            label = periodLabel(period, shown.chart.size)
            binding.tvPeriodValue.text = formatDuration(report.totalFocusMs)
            detail = if (shown.chart.size == BarSize.DAY) {
                comparedToAverage(report.totalFocusMs, shown.range.dailyAverageMs)
            } else {
                getString(R.string.focus_stats_a_day, formatDuration(report.dailyAverageMs))
            }
        }
        binding.tvPeriodLabel.text = label
        binding.tvPeriodDetail.isVisible = detail != null
        binding.tvPeriodDetail.text = detail
        binding.chartFocus.contentDescription = "$label, ${binding.tvPeriodValue.text}"

        val hasFocus = shown.range.totalFocusMs > 0
        binding.tvChartHint.isVisible = period == null && hasFocus
        binding.tvChartHint.setText(
            when (shown.chart.size) {
                BarSize.DAY -> R.string.focus_stats_tap_day
                BarSize.WEEK -> R.string.focus_stats_tap_week
                BarSize.MONTH -> R.string.focus_stats_tap_month
            }
        )
    }

    private fun periodLabel(period: Period, size: BarSize): String {
        val millis = period.start.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return when (size) {
            BarSize.DAY -> if (period.start == LocalDate.now()) {
                getString(R.string.focus_stats_today)
            } else {
                getString(
                    R.string.focus_stats_focused_on,
                    DateUtils.formatDateTime(
                        requireContext(),
                        millis,
                        DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
                    )
                )
            }
            BarSize.WEEK -> getString(
                R.string.focus_stats_week_of,
                DateUtils.formatDateTime(requireContext(), millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
            )
            BarSize.MONTH -> DateUtils.formatDateTime(
                requireContext(),
                millis,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY or DateUtils.FORMAT_SHOW_YEAR
            )
        }
    }

    private fun comparedToAverage(dayMs: Long, averageMs: Long): String? {
        if (averageMs <= 0L) return null
        val difference = dayMs - averageMs
        return when {
            abs(difference) < SAME_AS_AVERAGE_MS -> getString(R.string.focus_stats_same_as_average)
            difference > 0 -> getString(R.string.focus_stats_more_than_average, formatDuration(difference))
            else -> getString(R.string.focus_stats_less_than_average, formatDuration(-difference))
        }
    }

    private fun streakText(report: FocusStatsCalculator.Report): String? {
        if (report.bestStreak <= 0) return null
        val best = resources.getQuantityString(R.plurals.focus_stats_days, report.bestStreak, report.bestStreak)
        return if (report.currentStreak > 0) {
            val current = resources.getQuantityString(R.plurals.focus_stats_days, report.currentStreak, report.currentStreak)
            getString(R.string.focus_stats_streak, current, best)
        } else {
            getString(R.string.focus_stats_best_streak, best)
        }
    }

    private fun updateHours(report: FocusStatsCalculator.Report) {
        val hourly = report.hourly
        binding.sectionTimeOfDay.isVisible = hourly.any { it > 0L }
        if (!binding.sectionTimeOfDay.isVisible) return

        val peak = hourly.indices.maxByOrNull { hourly[it] } ?: 0
        binding.tvHourDetail.text = getString(R.string.focus_stats_peak_hour, hourLabel(peak))
        binding.chartHours.setData(
            values = hourly.map { it / 60_000f },
            labels = (0 until 24).map { hourLabel(it) },
            labelEvery = 6
        )
        binding.chartHours.setOnBarSelectedListener { hour ->
            binding.tvHourDetail.text = getString(
                R.string.focus_stats_hour_value,
                hourLabel(hour),
                hourLabel((hour + 1) % 24),
                formatDuration(hourly[hour])
            )
        }
    }

    private fun updateGroups(report: FocusStatsCalculator.Report) {
        val groups = report.groups.filter { it.focusMs > 0L }
        binding.sectionGroups.isVisible = selectedGroupId == null && groups.size > 1
        binding.llGroups.removeAllViews()
        if (!binding.sectionGroups.isVisible) return

        val total = groups.sumOf { it.focusMs }
        val maxGroup = groups.maxOf { it.focusMs }
        for (group in groups) {
            val percent = (group.focusMs * 100f / total).roundToInt()
            val row = addRow(
                container = binding.llGroups,
                label = groupName(group.groupId),
                value = formatDuration(group.focusMs),
                progress = group.focusMs.toFloat() / maxGroup,
                detail = resources.getQuantityString(R.plurals.focus_stats_group_share, group.sessions, group.sessions, percent)
            )
            val color = groupColor(group.groupId)
            row.rowProgress.setIndicatorColor(color)
            setDot(row.rowLabel, color)
            if (group.groupId != DELETED_GROUP) {
                row.root.setBackgroundResource(selectableBackground())
                row.root.setOnClickListener { selectGroup(group.groupId) }
            }
        }
    }

    private fun updateSessions(report: FocusStatsCalculator.Report, isDay: Boolean) {
        val sessions = if (isDay) report.sessions else report.sessions.take(RECENT_SESSION_COUNT)
        binding.sectionRecent.isVisible = sessions.isNotEmpty()
        binding.tvSessionsTitle.setText(if (isDay) R.string.focus_sessions_label else R.string.focus_stats_recent)
        binding.llRecent.removeAllViews()

        for (session in sessions) {
            val whenText = if (isDay) {
                val start = DateUtils.formatDateTime(requireContext(), session.startMs, DateUtils.FORMAT_SHOW_TIME)
                if (session.isRunning) start else getString(
                    R.string.analytics_range_label,
                    start,
                    DateUtils.formatDateTime(requireContext(), session.endMs, DateUtils.FORMAT_SHOW_TIME)
                )
            } else {
                DateUtils.formatDateTime(
                    requireContext(),
                    session.startMs,
                    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or
                        DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
                )
            }
            val status = getString(
                when {
                    session.isRunning -> R.string.focus_stats_running
                    session.endedEarly -> R.string.focus_stats_ended_early
                    else -> R.string.focus_stats_finished
                }
            )
            val pomodoro = if (session.isPomodoro) {
                resources.getQuantityString(R.plurals.focus_stats_pomodoro_rounds, session.rounds, session.rounds)
            } else null
            val row = addRow(
                container = binding.llRecent,
                label = groupName(session.groupId),
                value = formatDuration(session.focusMs),
                detail = listOfNotNull(whenText, pomodoro, status)
                    .joinToString(getString(R.string.analytics_detail_separator))
            )
            setDot(row.rowLabel, groupColor(session.groupId))
        }
    }

    private fun addRow(
        container: LinearLayout,
        label: String,
        value: String,
        progress: Float? = null,
        detail: String? = null
    ): ItemAnalyticsRowBinding {
        val row = ItemAnalyticsRowBinding.inflate(layoutInflater, container, false)
        row.rowLabel.text = label
        row.rowValue.text = value
        row.rowProgress.isVisible = progress != null
        progress?.let { row.rowProgress.setProgressCompat((it * 1000).roundToInt().coerceIn(0, 1000), false) }
        row.rowDetail.isVisible = !detail.isNullOrEmpty()
        row.rowDetail.text = detail
        container.addView(row.root)
        return row
    }

    private fun legendItem(groupId: String): TextView = TextView(requireContext()).apply {
        TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        text = groupName(groupId)
        setDot(this, groupColor(groupId))
    }

    /** Group colors ride on a dot beside the name; text stays in text colors. */
    private fun setDot(view: TextView, @ColorInt color: Int) {
        val dot = ContextCompat.getDrawable(view.context, R.drawable.bg_legend_dot)?.mutate() ?: return
        dot.setTint(color)
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
        view.compoundDrawablePadding = (8 * resources.displayMetrics.density).roundToInt()
    }

    private fun selectableBackground(): Int {
        val value = TypedValue()
        requireContext().theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
        return value.resourceId
    }

    /** A group keeps its color in every range and filter, set by where it sits in the group list. */
    private fun colorSlot(groupId: String): Int =
        viewModel.groups.value.indexOfFirst { it.groupId == groupId }.takeIf { it >= 0 } ?: Int.MAX_VALUE

    @ColorInt
    private fun groupColor(groupId: String): Int {
        val slot = colorSlot(groupId)
        return if (slot < GROUP_COLORS.size) {
            ContextCompat.getColor(requireContext(), GROUP_COLORS[slot])
        } else {
            MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOutline)
        }
    }

    private fun groupName(groupId: String): String =
        if (groupId == DELETED_GROUP) getString(R.string.focus_stats_deleted_groups)
        else viewModel.groups.value.find { it.groupId == groupId }?.groupName
            ?: getString(R.string.focus_unknown_group)

    private fun hourLabel(hour: Int): String = LocalTime.of(hour, 0).format(HOUR_FORMAT)

    private fun formatDuration(millis: Long): String {
        val totalMinutes = millis / 60_000L
        if (totalMinutes < 60) {
            return getString(R.string.focus_duration_minutes_short, totalMinutes)
        }
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return if (mins > 0) {
            getString(R.string.focus_duration_hours_minutes_short, hours, mins)
        } else {
            getString(R.string.focus_duration_hours_short, hours)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        renderJob = null
        shown = null
        _binding = null
    }

    private companion object {
        /** Stands in for every group that was deleted. Real ids are UUIDs, so it cannot clash. */
        const val DELETED_GROUP = ""
        const val RECENT_SESSION_COUNT = 5
        const val SAME_AS_AVERAGE_MS = 5 * 60_000L
        const val MINUTES_PER_DAY = 24 * 60
        val TICK_STEPS_MINUTES = listOf(15, 30, 60, 120, 180, 240, 360, 480, 720, 1440)
        val HOUR_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("h a")
        val GROUP_COLORS = listOf(
            R.color.chart_series_1,
            R.color.chart_series_2,
            R.color.chart_series_3,
            R.color.chart_series_4,
            R.color.chart_series_5,
            R.color.chart_series_6,
            R.color.chart_series_7,
            R.color.chart_series_8
        )
    }
}
