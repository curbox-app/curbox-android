package neth.iecal.curbox.ui.fragments.main.usage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.WebsiteStatsEntity
import neth.iecal.curbox.ui.views.WeeklyBarGraphView
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageArchive
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

class WebsiteUsageViewModel(application: Application, private val packageName: String) : AndroidViewModel(application) {

    private val websiteStatsDao = AppDatabase.getInstance(application).websiteStatsDao()
    private val isSynced = packageName == neth.iecal.curbox.data.sync.SYNCED_WEB_PACKAGE

    // The days of the week on screen, so picking a day shows it right away.
    private var week: Map<LocalDate, List<WebsiteStatsEntity>> = emptyMap()
    private var loadJob: Job? = null
    private var selectionJob: Job? = null

    private suspend fun websitesForDates(dates: List<LocalDate>): Map<LocalDate, List<WebsiteStatsEntity>> {
        if (isSynced) {
            return dates.associateWith { date ->
                neth.iecal.curbox.data.sync.SyncGateway.provider.remoteWebsiteUsage(date.toString())
                    .map { (domain, ms) -> WebsiteStatsEntity(TimeTools.dayKey(date), packageName, domain, domain, ms, 0L) }
            }
        }
        val datesByKey = dates.associateBy { TimeTools.dayKey(it) }
        val rows = websiteStatsDao.getStatsForDates(datesByKey.keys.toList())
        return UsageArchive.withArchivedWebsites(getApplication<Application>(), dates, rows)
            .filter { it.packageName == packageName && it.isWebsite() }
            .groupBy { datesByKey.getValue(it.date) }
    }

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private val _weekOffset = MutableLiveData(0)
    val weekOffset: LiveData<Int> = _weekOffset

    private val _weekRangeLabel = MutableLiveData<String>()
    val weekRangeLabel: LiveData<String> = _weekRangeLabel

    private val _weeklyData = MutableLiveData<List<WeeklyBarGraphView.BarData>>()
    val weeklyData: LiveData<List<WeeklyBarGraphView.BarData>> = _weeklyData

    private val _selectedDayIndex = MutableLiveData(6)
    val selectedDayIndex: LiveData<Int> = _selectedDayIndex

    private val _selectedDayWebsiteStats = MutableLiveData<List<WebsiteDomainStats>>()
    val selectedDayWebsiteStats: LiveData<List<WebsiteDomainStats>> = _selectedDayWebsiteStats

    private val _totalTime = MutableLiveData<Long>(0L)
    val totalTime: LiveData<Long> = _totalTime

    private val _dateSublabel = MutableLiveData("TOTAL TODAY")
    val dateSublabel: LiveData<String> = _dateSublabel

    private val _canGoNext = MutableLiveData(false)
    val canGoNext: LiveData<Boolean> = _canGoNext

    private val dayLabelFormatter = DateTimeFormatter.ofPattern("MMM d")

    // Search keywords typed in the URL bar get stored with the raw text as the domain.
    // A real website domain has no spaces and contains at least one dot (e.g. "youtube.com").
    private val domainRegex = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$", RegexOption.IGNORE_CASE)

    private fun WebsiteStatsEntity.isWebsite(): Boolean =
        domain.isNotBlank() && !domain.contains(' ') && domainRegex.matches(domain)

    fun initialize() {
        loadWeekData()
        if (isSynced) refreshSyncedUsage()
    }

    // Usage records never send a push to this device, so the freshest browsing
    // from other devices only arrives when we ask. Pull once when the screen
    // opens, then reload with whatever came in.
    private fun refreshSyncedUsage() {
        viewModelScope.launch {
            val provider = neth.iecal.curbox.data.sync.SyncGateway.provider
            if (!provider.isAvailable) return@launch
            withContext(Dispatchers.IO) { runCatching { provider.refresh() } }
            loadWeekData()
        }
    }

    fun goToPreviousWeek() {
        _weekOffset.value = (_weekOffset.value ?: 0) - 1
        loadWeekData()
    }

    fun goToNextWeek() {
        val current = _weekOffset.value ?: 0
        if (current < 0) {
            _weekOffset.value = current + 1
            loadWeekData()
        }
    }

    fun selectDay(index: Int) {
        _selectedDayIndex.value = index
        selectionJob?.cancel()
        // The week being loaded picks its own day.
        if (loadJob?.isActive == true) return
        val date = getWeekStart(_weekOffset.value ?: 0).plusDays(index.toLong())
        val stats = week[date].orEmpty()
        selectionJob = viewModelScope.launch {
            showDay(date, withContext(Dispatchers.Default) { groupByDomain(stats) })
        }
    }

    private fun loadWeekData() {
        loadJob?.cancel()
        selectionJob?.cancel()
        loadJob = viewModelScope.launch {
            val offset = _weekOffset.value ?: 0
            val today = LocalDate.now()
            val weekStart = getWeekStart(offset)
            val days = (0L..6L).map { weekStart.plusDays(it) }
            val todayIndex = days.indexOf(today)
            val defaultSelected = if (todayIndex >= 0) todayIndex else 6

            // Only cover the screen when there is nothing on it yet.
            if (_weeklyData.value == null) _isLoading.value = true

            val (stats, bars, domains) = withContext(Dispatchers.IO) {
                val stats = websitesForDates(days.filterNot { it.isAfter(today) })
                val dayLabels = listOf("M", "T", "W", "T", "F", "S", "S")
                val bars = days.mapIndexed { index, date ->
                    WeeklyBarGraphView.BarData(
                        label = dayLabels[index],
                        value = stats[date].orEmpty().sumOf { it.totalTime } / (1000f * 60f * 60f),
                        dateMillis = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    )
                }
                Triple(stats, bars, groupByDomain(stats[days[defaultSelected]].orEmpty()))
            }

            week = stats
            _canGoNext.value = offset < 0
            _weekRangeLabel.value = "${days.first().format(dayLabelFormatter)} – ${days.last().format(dayLabelFormatter)}"
            _selectedDayIndex.value = defaultSelected
            _weeklyData.value = bars
            showDay(days[defaultSelected], domains)
            _isLoading.value = false
        }
    }

    private fun groupByDomain(stats: List<WebsiteStatsEntity>): List<WebsiteDomainStats> = stats
        .groupBy { it.domain }
        .map { (domain, pages) ->
            WebsiteDomainStats(domain, pages.sumOf { it.totalTime }, pages.sortedBy { it.lastVisited })
        }
        .sortedByDescending { it.totalTime }

    private fun showDay(date: LocalDate, domains: List<WebsiteDomainStats>) {
        _selectedDayWebsiteStats.value = domains
        _totalTime.value = domains.sumOf { it.totalTime }
        _dateSublabel.value =
            if (date == LocalDate.now()) "TOTAL TODAY" else "TOTAL · ${date.format(dayLabelFormatter)}"
    }

    private fun getWeekStart(offset: Int): LocalDate {
        return LocalDate.now()
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            .plusWeeks(offset.toLong())
    }
}
