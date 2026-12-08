package neth.iecal.curbox.ui.fragments.main.usage

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.data.db.ReelUsageStatsEntity
import neth.iecal.curbox.data.db.WebsiteStatsEntity
import neth.iecal.curbox.data.sync.SyncGateway
import neth.iecal.curbox.databinding.FragmentAppUsageBreakdownBinding
import neth.iecal.curbox.databinding.ItemUsageBreakdownRowBinding
import neth.iecal.curbox.databinding.ItemUsageBreakdownTileBinding
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale.CreateGrayscaleGroupFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.CreateAppGroupFragment
import neth.iecal.curbox.ui.fragments.main.usage.story.StoryCard
import neth.iecal.curbox.ui.fragments.main.usage.story.StoryCardDialog
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.ui.openScreen

class AppUsageBreakdown : Fragment() {

    companion object {
        private const val ARG_PACKAGE_NAME = "package_name"
        private const val ARG_TOTAL_TIME = "total_time"
        private const val ARG_SESSIONS = "sessions"
        private const val ARG_HOURLY_USAGE = "hourly_usage"
        private const val ARG_WEBSITE_DOMAINS = "website_domains"
        private const val ARG_WEBSITE_TIMES = "website_times"
        private const val ARG_REEL_COUNT = "reel_count"
        private const val ARG_REEL_TIME = "reel_time"
        private const val ARG_PERIOD_LABEL = "period_label"
        private const val ARG_PERIOD_START = "period_start"
        private const val ARG_PERIOD_END = "period_end"

        private const val MAX_RANGE_DAYS = 30
        private const val MAX_WEBSITES = 5
        private const val MILLIS_PER_MINUTE = 60_000f

        fun newInstance(
            stat: AppUsageStat,
            websites: List<WebsiteStatsEntity> = emptyList(),
            reelUsage: ReelUsageStatsEntity? = null,
            periodLabel: String? = null,
            periodStart: LocalDate? = null,
            periodEnd: LocalDate? = null
        ) = AppUsageBreakdown().apply {
            val domains = websites
                .groupBy { it.domain }
                .map { (domain, stats) -> domain to stats.sumOf { it.totalTime } }
                .filter { it.second > 0L }
                .sortedByDescending { it.second }
            arguments = Bundle().apply {
                putString(ARG_PACKAGE_NAME, stat.packageName)
                putLong(ARG_TOTAL_TIME, stat.totalTime)
                putInt(ARG_SESSIONS, stat.sessions)
                putLongArray(ARG_HOURLY_USAGE, stat.hourlyUsage)
                putStringArray(ARG_WEBSITE_DOMAINS, domains.map { it.first }.toTypedArray())
                putLongArray(ARG_WEBSITE_TIMES, domains.map { it.second }.toLongArray())
                if (reelUsage != null && (reelUsage.reelCount > 0 || reelUsage.totalTime > 0L)) {
                    putInt(ARG_REEL_COUNT, reelUsage.reelCount)
                    putLong(ARG_REEL_TIME, reelUsage.totalTime)
                }
                putString(ARG_PERIOD_LABEL, periodLabel)
                periodStart?.let { putLong(ARG_PERIOD_START, it.toEpochDay()) }
                periodEnd?.let { putLong(ARG_PERIOD_END, it.toEpochDay()) }
            }
        }
    }

    private val args by lazy { requireArguments() }

    private val stat by lazy {
        AppUsageStat(
            packageName = args.getString(ARG_PACKAGE_NAME).orEmpty(),
            totalTime = args.getLong(ARG_TOTAL_TIME),
            sessions = args.getInt(ARG_SESSIONS),
            hourlyUsage = args.getLongArray(ARG_HOURLY_USAGE) ?: LongArray(24)
        )
    }

    // Per domain totals, longest first.
    private val websites by lazy {
        val domains = args.getStringArray(ARG_WEBSITE_DOMAINS).orEmpty()
        val times = args.getLongArray(ARG_WEBSITE_TIMES) ?: LongArray(0)
        domains.zip(times.toList())
    }

    private val periodLabel by lazy { args.getString(ARG_PERIOD_LABEL) }

    private lateinit var binding: FragmentAppUsageBreakdownBinding
    private val viewModel: SetupShortcutViewModel by viewModels()

    // The daily chart ends on the last day of the period picked on the usage screen.
    private val chartEnd: LocalDate by lazy {
        val periodEnd = if (args.containsKey(ARG_PERIOD_END)) {
            LocalDate.ofEpochDay(args.getLong(ARG_PERIOD_END))
        } else {
            LocalDate.now()
        }
        minOf(periodEnd, LocalDate.now())
    }

    // Twice the longest range, so each range can be compared with the days before it.
    // Oldest first.
    private var dailyUsage: List<Long>? = null
    private var dailyUsageJob: Job? = null
    private var selectedRange = 7

    private val dayLabelFormatter = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())
    private val weekdayFormatter = DateTimeFormatter.ofPattern("EEEEE", Locale.getDefault())
    private val hourFormatter = DateTimeFormatter.ofPattern("h a", Locale.getDefault())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = FragmentAppUsageBreakdownBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        bindHeader()
        bindQuickStats()
        bindHours()
        bindReels()
        bindWebsites()
        setupDailyBreakdown()
        observeRules()

        binding.btnCreateNewRule.setOnClickListener { showCreateRuleDialog() }
        binding.openStoryCard.setOnClickListener { openStoryCard() }
        TooltipCompat.setTooltipText(binding.openStoryCard, binding.openStoryCard.contentDescription)
    }

    private fun openStoryCard() {
        viewLifecycleOwner.lifecycleScope.launch {
            // The card shows the days before, which may still be loading.
            dailyUsageJob?.join()
            val start = if (args.containsKey(ARG_PERIOD_START)) {
                LocalDate.ofEpochDay(args.getLong(ARG_PERIOD_START))
            } else {
                chartEnd
            }
            StoryCardDialog.show(
                childFragmentManager,
                StoryCard(
                    packageName = stat.packageName,
                    totalMs = stat.totalTime,
                    start = start,
                    end = chartEnd,
                    days = dailyUsage.orEmpty().takeLast(StoryCard.DAYS),
                    topSites = websites.take(StoryCard.TOP_COUNT),
                    videos = args.getInt(ARG_REEL_COUNT),
                    videoMs = args.getLong(ARG_REEL_TIME)
                )
            )
        }
    }

    private fun bindHeader() {
        val packageManager = requireContext().packageManager
        try {
            val appInfo = packageManager.getApplicationInfo(stat.packageName, 0)
            binding.appName.text = appInfo.loadLabel(packageManager)
            binding.appIcon.setImageDrawable(appInfo.loadIcon(packageManager))
        } catch (_: Exception) {
            binding.appName.text = stat.packageName
            binding.appIcon.setImageResource(R.drawable.baseline_warning_24)
        }
        binding.periodLabel.text = periodLabel ?: getString(R.string.breakdown_total)
        binding.screentime.text = TimeTools.formatDuration(stat.totalTime)
    }

    private fun bindQuickStats() {
        val peakHour = peakHour()
        bindTile(binding.tileOpens, stat.sessions.toString(), R.string.breakdown_tile_opens)
        bindTile(
            binding.tilePerOpen,
            if (stat.sessions > 0) formatShortDuration(stat.totalTime / stat.sessions)
            else getString(R.string.breakdown_none),
            R.string.breakdown_tile_per_open
        )
        bindTile(
            binding.tilePeakHour,
            peakHour?.let(::hourLabel) ?: getString(R.string.breakdown_none),
            R.string.breakdown_tile_peak_hour
        )
    }

    private fun bindTile(tile: ItemUsageBreakdownTileBinding, value: String, labelRes: Int) {
        tile.tileValue.text = value
        tile.tileLabel.setText(labelRes)
    }

    private fun setupDailyBreakdown() {
        binding.chartDays.setOnBarSelectedListener { index -> showSelectedDay(index) }
        binding.chipGroupDays.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedRange = when (checkedIds.firstOrNull()) {
                R.id.chip_14_days -> 14
                R.id.chip_30_days -> 30
                else -> 7
            }
            renderDailyBreakdown()
        }

        dailyUsageJob = viewLifecycleOwner.lifecycleScope.launch {
            dailyUsage = loadDailyUsage(MAX_RANGE_DAYS * 2)
            renderDailyBreakdown()
            binding.chartDays.animate().alpha(1f).setDuration(250).start()
        }
    }

    private suspend fun loadDailyUsage(dayCount: Int): List<Long> {
        val context = requireContext().applicationContext
        return withContext(Dispatchers.IO) { loadDailyUsage(context, dayCount) }
    }

    private suspend fun loadDailyUsage(context: Context, dayCount: Int): List<Long> {
        val dates = (dayCount - 1 downTo 0).map { chartEnd.minusDays(it.toLong()) }
        val local = UsageStatsHelper(context).getForegroundStatsByDays(dates)
        val remote = remoteAppUsage(dates)
        return dates.map { date ->
            val localTime = local[date]?.find { it.packageName == stat.packageName }?.totalTime ?: 0L
            localTime + (remote[date.toString()] ?: 0L)
        }
    }

    // Time spent in this app on other synced devices, keyed by ISO date.
    private suspend fun remoteAppUsage(dates: List<LocalDate>): Map<String, Long> {
        val provider = SyncGateway.provider
        if (!provider.isAvailable) return emptyMap()
        return try {
            provider.remoteUsageForDates(dates.mapTo(linkedSetOf()) { it.toString() })
                .mapValues { (_, totals) -> totals.apps[stat.packageName] ?: 0L }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun renderDailyBreakdown() {
        val usage = dailyUsage ?: return
        val window = usage.takeLast(selectedRange)
        val previous = usage.dropLast(selectedRange).takeLast(selectedRange)

        // Skip the days before the app was first used so a new app's average isn't dragged down.
        val firstUsed = window.indexOfFirst { it > 0L }
        val average = if (firstUsed < 0) 0L else window.drop(firstUsed).average().toLong()
        binding.dailyAverage.text = TimeTools.formatDuration(average)
        renderTrend(window.sum(), previous.sum())

        val labelEvery = when (selectedRange) {
            7 -> 1
            14 -> 2
            else -> 5
        }
        binding.chartDays.setData(
            values = window.map { it / MILLIS_PER_MINUTE },
            labels = window.indices.map { index -> dayAxisLabel(dateForWindowIndex(index)) },
            labelEvery = labelEvery,
            selected = window.lastIndex,
            average = average / MILLIS_PER_MINUTE
        )
        showSelectedDay(window.lastIndex)
    }

    private fun renderTrend(current: Long, previous: Long) {
        if (previous <= 0L) {
            binding.dailyTrend.isVisible = false
            return
        }
        val change = ((current - previous) * 100f / previous).roundToInt()
        val (text, colorAttr) = when {
            abs(change) < 5 -> getString(R.string.breakdown_trend_same, selectedRange) to
                com.google.android.material.R.attr.colorOnSurfaceVariant
            change > 0 -> getString(R.string.breakdown_trend_more, change, selectedRange) to
                com.google.android.material.R.attr.colorError
            else -> getString(R.string.breakdown_trend_less, -change, selectedRange) to
                com.google.android.material.R.attr.colorPrimary
        }
        binding.dailyTrend.text = text
        binding.dailyTrend.setTextColor(MaterialColors.getColor(binding.dailyTrend, colorAttr))
        binding.dailyTrend.isVisible = true
    }

    private fun showSelectedDay(index: Int) {
        val usage = dailyUsage?.takeLast(selectedRange) ?: return
        val time = usage.getOrNull(index) ?: return
        binding.dailySelected.text = getString(
            R.string.breakdown_day_selected,
            dateForWindowIndex(index).format(dayLabelFormatter),
            TimeTools.formatDuration(time)
        )
    }

    private fun dateForWindowIndex(index: Int): LocalDate =
        chartEnd.minusDays((selectedRange - 1 - index).toLong())

    private fun dayAxisLabel(date: LocalDate): String =
        if (selectedRange == 7) date.format(weekdayFormatter) else date.dayOfMonth.toString()

    private fun bindHours() {
        val peak = peakHour()
        if (peak == null) {
            binding.hoursSection.isVisible = false
            return
        }
        binding.hoursHint.text = getString(R.string.breakdown_hours_peak, hourLabel(peak))
        binding.chartHours.setData(
            values = stat.hourlyUsage.map { it / MILLIS_PER_MINUTE },
            labels = (0 until 24).map(::hourLabel),
            labelEvery = 6,
            selected = peak
        )
        binding.chartHours.setOnBarSelectedListener { hour -> showSelectedHour(hour) }
        showSelectedHour(peak)
    }

    private fun showSelectedHour(hour: Int) {
        binding.hoursSelected.text = getString(
            R.string.breakdown_hours_selected,
            hourLabel(hour),
            hourLabel((hour + 1) % 24),
            TimeTools.formatDuration(stat.hourlyUsage[hour])
        )
    }

    private fun peakHour(): Int? {
        val hourly = stat.hourlyUsage
        val peak = hourly.indices.maxByOrNull { hourly[it] } ?: return null
        return peak.takeIf { hourly[it] > 0L }
    }

    private fun hourLabel(hour: Int): String = LocalTime.of(hour, 0).format(hourFormatter)

    private fun bindReels() {
        if (!args.containsKey(ARG_REEL_COUNT)) return
        val reelCount = args.getInt(ARG_REEL_COUNT)
        val reelTime = args.getLong(ARG_REEL_TIME)
        binding.reelsSection.isVisible = true
        bindTile(binding.tileReelCount, reelCount.toString(), R.string.breakdown_tile_videos)
        bindTile(binding.tileReelTime, TimeTools.formatDuration(reelTime), R.string.breakdown_tile_video_time)
        bindTile(
            binding.tileReelAverage,
            if (reelCount > 0) formatShortDuration(reelTime / reelCount)
            else getString(R.string.breakdown_none),
            R.string.breakdown_tile_per_video
        )
    }

    private fun bindWebsites() {
        val domains = websites
        if (domains.isEmpty()) return

        binding.websitesSection.isVisible = true
        val longest = domains.first().second
        val inflater = LayoutInflater.from(requireContext())
        domains.take(MAX_WEBSITES).forEach { (domain, time) ->
            val row = ItemUsageBreakdownRowBinding.inflate(inflater, binding.websitesContainer, false)
            row.rowName.text = domain
            row.rowValue.text = TimeTools.formatDuration(time)
            row.rowBar.max = 1000
            row.rowBar.progress = (time * 1000 / longest).toInt().coerceAtLeast(10)
            binding.websitesContainer.addView(row.root)
        }

        binding.btnAllWebsites.isVisible = domains.size > MAX_WEBSITES
        binding.btnAllWebsites.setOnClickListener {
            activity?.supportFragmentManager?.openScreen(WebsiteUsageFragment.newInstance(stat.packageName))
        }
    }

    // Seconds matter here: a short video or a quick check is often under a minute.
    private fun formatShortDuration(millis: Long): String {
        val seconds = millis / 1000
        return if (seconds < 60) "${seconds}s" else TimeTools.formatDuration(millis)
    }

    private fun observeRules() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.settings.collectLatest { settings ->
                if (settings == null) return@collectLatest
                binding.dynamicShortcutsContainer.removeAllViews()

                val matchedAppGroups = settings.blockedAppGroups.filter { it.selectedPackages.contains(stat.packageName) }
                matchedAppGroups.forEach { group ->
                    addShortcutCard(
                        title = group.name,
                        subtitle = getString(R.string.rule_type_app_blocker),
                        isActive = group.isActive,
                        iconRes = R.drawable.ic_app_blocker_aesthetic,
                        onToggle = { active -> viewModel.toggleAppGroup(group.id, active) },
                        onClick = {
                            startActivity(Intent(requireContext(), FragmentActivity::class.java).apply {
                                putExtra("fragment", CreateAppGroupFragment.FRAGMENT_ID)
                                putExtra("group_id", group.id)
                            })
                        }
                    )
                }

                val matchedGrayscale = settings.grayscaleGroups.filter { it.packages.contains(stat.packageName) }
                matchedGrayscale.forEach { group ->
                    addShortcutCard(
                        title = group.groupName,
                        subtitle = getString(R.string.rule_type_grayscale),
                        isActive = group.isActive,
                        iconRes = R.drawable.ic_grayscale_aesthetic,
                        onToggle = { active -> viewModel.toggleGrayscaleGroup(group.groupId, active) },
                        onClick = {
                            startActivity(Intent(requireContext(), FragmentActivity::class.java).apply {
                                putExtra("fragment", CreateGrayscaleGroupFragment.FRAGMENT_ID)
                                putExtra("group_id", group.groupId)
                            })
                        }
                    )
                }

                binding.noRules.isVisible = matchedAppGroups.isEmpty() && matchedGrayscale.isEmpty()
            }
        }
    }

    private fun showCreateRuleDialog() {
        val options = arrayOf(getString(R.string.rule_type_app_blocker), getString(R.string.rule_type_grayscale))
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.create_new_rule_title)
            .setItems(options) { _, which ->
                val fragmentId = when (which) {
                    0 -> CreateAppGroupFragment.FRAGMENT_ID
                    1 -> CreateGrayscaleGroupFragment.FRAGMENT_ID
                    else -> return@setItems
                }
                startActivity(Intent(requireContext(), FragmentActivity::class.java).apply {
                    putExtra("fragment", fragmentId)
                    putExtra("prefill_package", stat.packageName)
                })
            }
            .show()
    }

    private fun addShortcutCard(
        title: String,
        subtitle: String,
        isActive: Boolean,
        iconRes: Int,
        onToggle: ((Boolean) -> Unit)?,
        onClick: () -> Unit
    ) {
        val item = LayoutInflater.from(requireContext()).inflate(R.layout.item_usage_shortcut, binding.dynamicShortcutsContainer, false)
        item.findViewById<TextView>(R.id.tv_title).text = title
        item.findViewById<TextView>(R.id.tv_subtitle).text = subtitle

        try {
            item.findViewById<ImageView>(R.id.icon_type).setImageResource(iconRes)
        } catch (_: Exception) {}

        val switchView = item.findViewById<SwitchMaterial>(R.id.switch_active)
        if (onToggle != null) {
            switchView.visibility = View.VISIBLE
            switchView.isChecked = isActive
            switchView.setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        } else {
            switchView.visibility = View.GONE
        }

        item.setOnClickListener { onClick() }
        binding.dynamicShortcutsContainer.addView(item)
    }
}
