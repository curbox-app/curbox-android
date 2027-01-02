package neth.iecal.curbox.ui.fragments.main.usage

import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.views.WeeklyBarGraphView
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.utils.UsageArchive
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.WellbeingUsageImporter
import neth.iecal.curbox.utils.getDefaultLauncherPackageName
import java.util.concurrent.ConcurrentHashMap
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import neth.iecal.curbox.data.db.WebsiteStatsEntity
import neth.iecal.curbox.data.db.ReelUsageStatsEntity
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.models.MissedUsageGap
import neth.iecal.curbox.utils.DataStoreManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AllAppsUsageViewModel(application: Application) : AndroidViewModel(application) {

    private val usageStatsHelper = UsageStatsHelper(application)
    private val packageManager = application.packageManager
    private val websiteStatsDao = AppDatabase.getInstance(application).websiteStatsDao()
    private val reelUsageStatsDao = AppDatabase.getInstance(application).reelUsageStatsDao()

    // Search keywords typed in the URL bar get stored with the raw text as the domain.
    // A real website domain has no spaces and contains at least one dot (e.g. "youtube.com").
    private val domainRegex = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$", RegexOption.IGNORE_CASE)

    private fun WebsiteStatsEntity.isWebsite(): Boolean =
        domain.isNotBlank() && !domain.contains(' ') && domainRegex.matches(domain)

    val ignoredPackages: MutableSet<String> = mutableSetOf()

    // The chart needs the apps of every day it shows, but only the picked days need the rest.
    private val dayAppsCache = ConcurrentHashMap<LocalDate, DayApps>()
    private val dayDetailsCache = ConcurrentHashMap<LocalDate, DayDetails>()
    private val appMetadataCache = ConcurrentHashMap<String, AppMetadata>()

    private class DayApps(
        val localApps: List<AppUsageStat>,
        val remoteApps: Map<String, Long>,
        val remoteWebsites: Map<String, Long>
    )

    private class DayDetails(
        val websites: List<WebsiteStatsEntity>,
        val reels: List<ReelUsageStatsEntity>
    )

    data class AppMetadata(
        val label: CharSequence,
        val category: String,
        val isSystemApp: Boolean,
        val installDate: String,
        val lastUpdate: String,
        val icon: Drawable?
    )

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private var anchorWeekOffset = 0
    private var currentScale = AppUsageChartScale.DAYS
    private var displayedPeriods: List<AppUsagePeriod> = emptyList()
    private var displayedDefaultIndex = -1
    private var chartLoadJob: Job? = null
    private var selectionLoadJob: Job? = null

    private val _chartScale = MutableLiveData(currentScale)
    val chartScale: LiveData<AppUsageChartScale> = _chartScale

    private val _isChartTransitioning = MutableLiveData(false)
    val isChartTransitioning: LiveData<Boolean> = _isChartTransitioning

    private val _chartRangeLabel = MutableLiveData<String>()
    val chartRangeLabel: LiveData<String> = _chartRangeLabel

    private val _chartData = MutableLiveData<List<WeeklyBarGraphView.BarData>>()
    val chartData: LiveData<List<WeeklyBarGraphView.BarData>> = _chartData

    private val _selectedPeriodIndex = MutableLiveData(6)
    val selectedPeriodIndex: LiveData<Int> = _selectedPeriodIndex

    private val _selectedPeriodAnalytics = MutableLiveData<AppUsageAnalytics>()
    val selectedPeriodAnalytics: LiveData<AppUsageAnalytics> = _selectedPeriodAnalytics

    // Can navigate forward?
    private val _canGoNext = MutableLiveData(false)
    val canGoNext: LiveData<Boolean> = _canGoNext

    private val _showWellbeingImport = MutableLiveData(false)
    val showWellbeingImport: LiveData<Boolean> = _showWellbeingImport

    private val _isImportingWellbeing = MutableLiveData(false)
    val isImportingWellbeing: LiveData<Boolean> = _isImportingWellbeing

    // Number of imported days, or -1 when the import failed. Null once the fragment has shown it.
    private val _wellbeingImportResult = MutableLiveData<Int?>()
    val wellbeingImportResult: LiveData<Int?> = _wellbeingImportResult

    // Candidate gaps. The fragment asks the user before checking and importing app use.
    private val _missedUsageGaps = MutableLiveData<List<MissedUsageGap>>(emptyList())
    val missedUsageGaps: LiveData<List<MissedUsageGap>> = _missedUsageGaps

    // Null once the fragment has shown it.
    private val _missedUsageImportResult = MutableLiveData<MissedUsageImportResult?>()
    val missedUsageImportResult: LiveData<MissedUsageImportResult?> = _missedUsageImportResult

    enum class MissedUsageImportResult { ADDED, NOTHING, FAILED }

    private val dayLabelFormatter = DateTimeFormatter.ofPattern("MMM d")

    // The fragment's view gets recreated (and initialize() re-invoked) whenever
    // it returns from a child screen like AppUsageBreakdown, even though this
    // same ViewModel instance already has data loaded. Guard against redoing
    // that first-time setup, which would otherwise re-flash the loading overlay.
    private var hasLoadedOnce = false

    fun initialize() {
        if (hasLoadedOnce) return
        hasLoadedOnce = true
        chartLoadJob = viewModelScope.launch(Dispatchers.IO) {
            getDefaultLauncherPackageName(getApplication<Application>().packageManager)?.let {
                ignoredPackages.add(it)
            }
            val datastore = DataStoreManager(getApplication())
            ignoredPackages.addAll(datastore.settings.first().usageTrackerIgnoredApps)
            loadChartData()
            refreshSyncedUsage()
        }
    }

    // Usage records never send a push to this device, so the freshest usage from
    // other devices only arrives when we ask. Pull once when the screen opens,
    // then reload with whatever came in.
    private suspend fun refreshSyncedUsage() {
        val provider = neth.iecal.curbox.data.sync.SyncGateway.provider
        if (!provider.isAvailable) return
        refreshProvider(provider)
        clearDayCaches()
        loadChartData()
    }

    fun goToPreviousPeriod() {
        anchorWeekOffset -= AppUsageChartTimeline.navigationStep(currentScale)
        requestChartLoad()
    }

    fun goToNextPeriod() {
        if (anchorWeekOffset >= 0) return
        anchorWeekOffset = (anchorWeekOffset + AppUsageChartTimeline.navigationStep(currentScale))
            .coerceAtMost(0)
        requestChartLoad()
    }

    fun setChartScale(scale: AppUsageChartScale) {
        if (scale == currentScale) return
        if (scale == AppUsageChartScale.DAYS && currentScale == AppUsageChartScale.WEEKS) {
            displayedPeriods.getOrNull(_selectedPeriodIndex.value ?: -1)?.let { selectedPeriod ->
                anchorWeekOffset = AppUsageChartTimeline.weekOffsetFor(selectedPeriod, LocalDate.now())
            }
        }
        currentScale = scale
        _chartScale.value = scale
        _isChartTransitioning.value = true
        requestChartLoad()
    }

    /** Empty periods have nothing to show. The current one always works, so there is a way back to it. */
    fun canSelect(bar: WeeklyBarGraphView.BarData): Boolean {
        if (bar.value > 0f) return true
        val period = displayedPeriods.getOrNull(_chartData.value.orEmpty().indexOf(bar)) ?: return false
        return LocalDate.now() in period.start..period.endInclusive
    }

    fun selectPeriod(index: Int) {
        val period = displayedPeriods.getOrNull(index) ?: return
        _selectedPeriodIndex.value = index
        selectionLoadJob?.cancel()
        selectionLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val analytics = withOverlayIfSlow { periodStats(period) }
            withContext(Dispatchers.Main) {
                _selectedPeriodAnalytics.value = analytics
                if (_isLoading.value == true) _isLoading.value = false
            }
            preloadAppMetadata(analytics.apps)
        }
    }

    // Stats are usually ready right away. Hiding the screen for that would also hide the art
    // while it reacts to the tap. The caller takes the overlay away once it shows the result.
    private suspend fun <T> withOverlayIfSlow(load: suspend () -> T): T = coroutineScope {
        val overlay = launch(Dispatchers.Main) {
            delay(SLOW_LOAD_MS)
            _isLoading.value = true
        }
        load().also { overlay.cancel() }
    }

    fun selectedPeriod(): AppUsagePeriod? =
        displayedPeriods.getOrNull(_selectedPeriodIndex.value ?: -1)

    fun reload() {
        if (_chartData.value == null && chartLoadJob?.isActive == true) return
        val today = LocalDate.now()
        dayAppsCache.remove(today)
        dayDetailsCache.remove(today)
        requestChartLoad()
    }

    // A user asked refresh: drop the cached day stats so the system's freshest
    // usage is read again, pull the latest usage from other devices, then reload.
    // Unlike reload() this always shows the loading overlay so the tap has visible feedback.
    fun refresh() {
        chartLoadJob?.cancel()
        selectionLoadJob?.cancel()
        chartLoadJob = viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { _isLoading.value = true }
            clearDayCaches()
            val provider = neth.iecal.curbox.data.sync.SyncGateway.provider
            if (provider.isAvailable) refreshProvider(provider)
            loadChartData()
        }
    }

    fun importFromWellbeing() {
        if (_isImportingWellbeing.value == true) return
        _isImportingWellbeing.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val importedDays = try {
                WellbeingUsageImporter.import(getApplication())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                CrashLogger(getApplication()).logNonFatalError(error)
                -1
            }
            withContext(Dispatchers.Main) {
                _isImportingWellbeing.value = false
                _wellbeingImportResult.value = importedDays
                clearDayCaches()
                // From the welcome screen, initialize() runs the first load once the usage screen opens.
                if (hasLoadedOnce) requestChartLoad()
            }
        }
    }

    fun importMissedUsage() {
        val gaps = _missedUsageGaps.value.orEmpty()
        if (gaps.isEmpty()) return
        _missedUsageGaps.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                val added = WellbeingUsageImporter.importGaps(getApplication(), gaps)
                DataStoreManager(getApplication()).removeMissedUsageGaps(gaps)
                if (added) MissedUsageImportResult.ADDED else MissedUsageImportResult.NOTHING
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                CrashLogger(getApplication()).logNonFatalError(error)
                MissedUsageImportResult.FAILED
            }
            withContext(Dispatchers.Main) {
                _missedUsageImportResult.value = result
                clearDayCaches()
                requestChartLoad()
            }
        }
    }

    fun dismissMissedUsage() {
        val gaps = _missedUsageGaps.value.orEmpty()
        if (gaps.isEmpty()) return
        _missedUsageGaps.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            DataStoreManager(getApplication()).removeMissedUsageGaps(gaps)
        }
    }

    fun consumeMissedUsageImportResult() {
        _missedUsageImportResult.value = null
    }

    fun consumeWellbeingImportResult() {
        _wellbeingImportResult.value = null
    }

    private fun requestChartLoad() {
        chartLoadJob?.cancel()
        selectionLoadJob?.cancel()
        if (_isLoading.value == true) _isLoading.value = false
        chartLoadJob = viewModelScope.launch(Dispatchers.IO) { loadChartData() }
    }

    private fun clearDayCaches() {
        dayAppsCache.clear()
        dayDetailsCache.clear()
    }

    private suspend fun loadChartData() = coroutineScope {
        val today = LocalDate.now()
        val (scale, weekOffset) = withContext(Dispatchers.Main) { currentScale to anchorWeekOffset }
        val periods = periodsFor(scale, weekOffset, today)
        val defaultIndex = AppUsageChartTimeline.defaultSelectedIndex(periods, today)

        // Coming back to this screen refreshes it. That should not undo what the user picked.
        val (indexBefore, selectedIndex) = withContext(Dispatchers.Main) {
            val current = _selectedPeriodIndex.value ?: defaultIndex
            val wasPicked = periods == displayedPeriods && current != displayedDefaultIndex
            current to if (wasPicked) current else defaultIndex
        }

        val settings = async { DataStoreManager(getApplication()).settings.first() }
        val hasHistory = async { usageStatsHelper.hasUsageBeforeToday() }

        suspend fun load(): Pair<List<WeeklyBarGraphView.BarData>, AppUsageAnalytics> {
            primeApps(periods.flatMap { datesIn(it, today) })
            val bars = periods.map { period ->
                WeeklyBarGraphView.BarData(
                    label = period.label,
                    value = totalTimeForPeriod(period, today) / MILLIS_PER_HOUR,
                    dateMillis = period.start.atStartOfDay(ZoneId.systemDefault())
                        .toInstant().toEpochMilli()
                )
            }
            return bars to periodStats(periods[selectedIndex])
        }

        // Only cover the screen when there is nothing on it yet. Otherwise what is there can stay
        // until the new stats are ready.
        val (bars, analytics) = if (_selectedPeriodAnalytics.value == null) withOverlayIfSlow { load() } else load()

        // Any finished import hides the card, even one that found nothing.
        // A failed import keeps it so the user can try again.
        val offerImport = !hasHistory.await() && !settings.await().wellbeingUsageImported
        val savedGaps = settings.await().missedUsageGaps
        val missedGaps = savedGaps.filter {
            WellbeingUsageImporter.inspectGap(getApplication(), it) != WellbeingUsageImporter.GapUsage.EMPTY
        }
        val emptyGaps = savedGaps - missedGaps.toSet()
        if (emptyGaps.isNotEmpty()) {
            try {
                DataStoreManager(getApplication()).removeMissedUsageGaps(emptyGaps)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                CrashLogger(getApplication()).logNonFatalError(error)
            }
        }

        // Everything goes out together, so the screen is laid out once.
        withContext(Dispatchers.Main) {
            // A bar tapped during this load has its own load, which shows the right stats.
            val wasTapped = periods == displayedPeriods && _selectedPeriodIndex.value != indexBefore
            if (!wasTapped) {
                selectionLoadJob?.cancel()
                _selectedPeriodIndex.value = selectedIndex
                _selectedPeriodAnalytics.value = analytics
            }
            displayedPeriods = periods
            displayedDefaultIndex = defaultIndex
            _canGoNext.value = weekOffset < 0
            _chartRangeLabel.value = formatRange(periods.first().start, periods.last().endInclusive)
            _chartData.value = bars
            _showWellbeingImport.value = offerImport
            _missedUsageGaps.value = missedGaps
            if (_isLoading.value == true) _isLoading.value = false
            _isChartTransitioning.value = false
        }

        // The page before this one is the likely next tap, so have it ready.
        val previousPage = periodsFor(scale, weekOffset - AppUsageChartTimeline.navigationStep(scale), today)
        primeApps(previousPage.flatMap { datesIn(it, today) })
        preloadAppMetadata(analytics.apps)
    }

    private fun periodsFor(scale: AppUsageChartScale, weekOffset: Int, today: LocalDate) =
        AppUsageChartTimeline.periods(scale, AppUsageChartTimeline.weekStart(today, weekOffset))

    private suspend fun periodStats(period: AppUsagePeriod): AppUsageAnalytics {
        val today = LocalDate.now()
        val dates = datesIn(period, today)
        primeApps(dates)
        primeDetails(dates)
        val appStats = AppUsageAggregator.appStats(dates.map { appsForDay(it) })
        val websiteStats = AppUsageAggregator.websiteStats(dates.map { websitesForDay(it) })
        val reelStats = AppUsageAggregator.reelStats(dates.map { dayDetailsCache[it]?.reels.orEmpty() })
        loadFirstRowsMetadata(appStats)

        val sublabel = when {
            period.start == today && period.endInclusive == today ->
                getApplication<Application>().getString(R.string.total_today)
            period.start != period.endInclusive && today in period.start..period.endInclusive ->
                getApplication<Application>().getString(R.string.total_this_week)
            else -> getApplication<Application>().getString(
                R.string.total_for_period,
                formatRange(period.start, period.endInclusive)
            )
        }
        return AppUsageAnalytics(
            apps = appStats,
            rows = AppUsageAggregator.rows(appStats, websiteStats, reelStats),
            websites = websiteStats,
            reels = reelStats,
            totalTime = appStats.sumOf { it.totalTime },
            totalLabel = sublabel
        )
    }

    private fun totalTimeForPeriod(period: AppUsagePeriod, today: LocalDate): Long =
        datesIn(period, today).sumOf { date -> appsForDay(date).sumOf { it.totalTime } }

    /** The total time on each of the [count] days up to [end], oldest first. */
    suspend fun dailyTotals(end: LocalDate, count: Int): List<Long> = withContext(Dispatchers.IO) {
        val dates = (count - 1 downTo 0).map { end.minusDays(it.toLong()) }
        primeApps(dates)
        dates.map { date -> appsForDay(date).sumOf { it.totalTime } }
    }

    private fun appsForDay(date: LocalDate): List<AppUsageStat> {
        val source = dayAppsCache[date] ?: return emptyList()
        val localApps = source.localApps.filter {
            it.totalTime >= 1_000 && it.packageName !in ignoredPackages
        }
        val apps = mergeRemoteApps(localApps, source.remoteApps)
        if (source.remoteWebsites.isEmpty()) return apps
        return apps + AppUsageStat(
            neth.iecal.curbox.data.sync.SYNCED_WEB_PACKAGE,
            source.remoteWebsites.values.sum()
        )
    }

    private fun websitesForDay(date: LocalDate): List<WebsiteStatsEntity> {
        val websites = dayDetailsCache[date]?.websites.orEmpty()
        val remote = dayAppsCache[date]?.remoteWebsites.orEmpty()
        if (remote.isEmpty()) return websites
        val dateString = neth.iecal.curbox.utils.TimeTools.dayKey(date)
        return websites + remote.map { (domain, duration) ->
            WebsiteStatsEntity(
                date = dateString,
                packageName = neth.iecal.curbox.data.sync.SYNCED_WEB_PACKAGE,
                urlIdentifier = domain,
                domain = domain,
                totalTime = duration
            )
        }
    }

    private suspend fun primeApps(dates: Collection<LocalDate>) = coroutineScope {
        val missingDates = dates.distinct().filterNot(dayAppsCache::containsKey)
        if (missingDates.isEmpty()) return@coroutineScope

        val isoDates = missingDates.mapTo(linkedSetOf()) { it.toString() }
        val remoteUsage = async {
            remoteUsageForDates(neth.iecal.curbox.data.sync.SyncGateway.provider, isoDates)
        }
        val appStatsByDate = usageStatsHelper.getForegroundStatsByDays(missingDates)
        val remoteUsageByDate = remoteUsage.await()
        missingDates.forEach { date ->
            val remote = remoteUsageByDate[date.toString()]
            dayAppsCache[date] = DayApps(
                localApps = appStatsByDate[date].orEmpty(),
                remoteApps = remote?.apps.orEmpty(),
                remoteWebsites = remote?.websites.orEmpty()
            )
        }
    }

    private suspend fun primeDetails(dates: Collection<LocalDate>) = coroutineScope {
        val missingDates = dates.distinct().filterNot(dayDetailsCache::containsKey)
        if (missingDates.isEmpty()) return@coroutineScope

        val datesByKey = missingDates.associateBy { neth.iecal.curbox.utils.TimeTools.dayKey(it) }
        val keys = datesByKey.keys.toList()
        val websites = async {
            val rows = websiteStatsDao.getDomainTotalsForDates(keys)
            UsageArchive.withArchivedWebsites(getApplication<Application>(), missingDates, rows)
                .filter { it.isWebsite() }
                .groupBy { datesByKey[it.date] }
        }
        val reels = async {
            val rows = reelUsageStatsDao.getForDates(keys)
            UsageArchive.withArchivedReelUsage(getApplication<Application>(), missingDates, rows)
                .groupBy { datesByKey[it.date] }
        }
        val websitesByDate = websites.await()
        val reelsByDate = reels.await()
        missingDates.forEach { date ->
            dayDetailsCache[date] = DayDetails(websitesByDate[date].orEmpty(), reelsByDate[date].orEmpty())
        }
    }

    private suspend fun refreshProvider(provider: neth.iecal.curbox.data.sync.SyncProvider) {
        try {
            provider.refresh()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Local usage remains available when a sync refresh fails.
        }
    }

    private suspend fun remoteUsageForDates(
        provider: neth.iecal.curbox.data.sync.SyncProvider,
        dates: Set<String>
    ): Map<String, neth.iecal.curbox.data.sync.RemoteUsageTotals> = try {
        provider.remoteUsageForDates(dates)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        emptyMap()
    }

    // Combines other devices' per app time into this device's list: matching apps
    // get their time added together, and apps that only ran on another device are
    // appended as their own rows.
    private fun mergeRemoteApps(
        local: List<AppUsageStat>,
        remote: Map<String, Long>,
    ): List<AppUsageStat> {
        val localByPkg = local.associateBy { it.packageName }
        val merged = ArrayList<AppUsageStat>(local.size + remote.size)
        for (st in local) {
            val extra = remote[st.packageName] ?: 0L
            merged.add(
                if (extra > 0L) {
                    AppUsageStat(st.packageName, st.totalTime + extra, st.sessions, st.hourlyUsage)
                } else {
                    st
                },
            )
        }
        for ((pkg, ms) in remote) {
            if (pkg !in localByPkg && ms >= 1_000 && pkg !in ignoredPackages) {
                merged.add(AppUsageStat(pkg, ms))
            }
        }
        return merged
    }

    private fun datesIn(period: AppUsagePeriod, today: LocalDate): List<LocalDate> {
        val dates = mutableListOf<LocalDate>()
        var date = period.start
        val end = minOf(period.endInclusive, today)
        while (!date.isAfter(end)) {
            dates += date
            date = date.plusDays(1)
        }
        return dates
    }

    private fun formatRange(start: LocalDate, endInclusive: LocalDate): String {
        val startLabel = start.format(dayLabelFormatter)
        if (start == endInclusive) return startLabel
        return getApplication<Application>().getString(
            R.string.usage_date_range,
            startLabel,
            endInclusive.format(dayLabelFormatter)
        )
    }

    // Names and icons of the rows on screen are loaded first, so they never pop in. The rest
    // follows once the stats are showing.
    private suspend fun loadFirstRowsMetadata(apps: List<AppUsageStat>) = coroutineScope {
        apps.take(FIRST_ROWS)
            .filter { cachedAppMetadata(it.packageName) == null }
            .map { async(Dispatchers.IO) { getAppMetadata(it.packageName) } }
            .awaitAll()
    }

    private suspend fun preloadAppMetadata(apps: List<AppUsageStat>) {
        apps.forEach {
            yield()
            getAppMetadata(it.packageName)
        }
    }

    fun cachedAppMetadata(packageName: String): AppMetadata? = appMetadataCache[packageName]

    /** Reads the app's name and icon, which is slow the first time. Call this off the main thread. */
    fun getAppMetadata(packageName: String): AppMetadata =
        appMetadataCache[packageName] ?: loadAppMetadata(packageName).also { appMetadataCache[packageName] = it }

    private fun loadAppMetadata(packageName: String): AppMetadata {
        if (packageName == neth.iecal.curbox.data.sync.SYNCED_WEB_PACKAGE) {
            return AppMetadata(
                label = getApplication<android.app.Application>().getString(neth.iecal.curbox.R.string.synced_browsing),
                category = getApplication<android.app.Application>().getString(neth.iecal.curbox.R.string.synced_other_devices),
                isSystemApp = false,
                installDate = "",
                lastUpdate = "",
                icon = androidx.core.content.ContextCompat.getDrawable(getApplication(), neth.iecal.curbox.R.drawable.ic_synced_web),
            )
        }
        return try {
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            val appInfo = packageInfo.applicationInfo ?: packageManager.getApplicationInfo(packageName, 0)
            val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
            val category = when (appInfo.category) {
                ApplicationInfo.CATEGORY_GAME -> "GAME"
                ApplicationInfo.CATEGORY_SOCIAL -> "SOCIAL NETWORKING"
                ApplicationInfo.CATEGORY_PRODUCTIVITY -> "PRODUCTIVITY"
                ApplicationInfo.CATEGORY_VIDEO -> "VIDEO"
                ApplicationInfo.CATEGORY_AUDIO -> "AUDIO"
                ApplicationInfo.CATEGORY_NEWS -> "NEWS"
                ApplicationInfo.CATEGORY_IMAGE -> "IMAGE"
                ApplicationInfo.CATEGORY_MAPS -> "MAPS"
                else -> "APP"
            }

            AppMetadata(
                label = appInfo.loadLabel(packageManager),
                category = category,
                isSystemApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                installDate = dateFormat.format(Date(packageInfo.firstInstallTime)),
                lastUpdate = dateFormat.format(Date(packageInfo.lastUpdateTime)),
                icon = drawOnce(appInfo.loadIcon(packageManager))
            )
        } catch (e: Exception) {
            AppMetadata(
                label = packageName,
                category = "APP",
                isSystemApp = false,
                installDate = "N/A",
                lastUpdate = "N/A",
                icon = null
            )
        }
    }

    // Icons come in layers and large sizes. Drawing them at the size of the list here keeps that
    // work off the main thread while scrolling.
    private fun drawOnce(icon: Drawable): Drawable {
        val resources = getApplication<Application>().resources
        val size = (ICON_SIZE_DP * resources.displayMetrics.density).toInt()
        return BitmapDrawable(resources, icon.toBitmap(size, size))
    }

    fun getAppCategory(packageName: String): String {
        return getAppMetadata(packageName).category
    }

    private companion object {
        const val SLOW_LOAD_MS = 500L
        const val ICON_SIZE_DP = 40

        /** About as many rows as fit on a tall phone. */
        const val FIRST_ROWS = 10
        const val MILLIS_PER_HOUR = 1000f * 60f * 60f
    }
}
