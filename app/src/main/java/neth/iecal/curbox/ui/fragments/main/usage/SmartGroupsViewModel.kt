package neth.iecal.curbox.ui.fragments.main.usage

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Telephony
import android.telecom.TelecomManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.anti_stimulants.GrayScaleFilter
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.blockers.FocusModeBlocker
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.ScheduledNotificationsConfig
import neth.iecal.curbox.hardcoded.SMART_GROUP_APP_CATEGORIES
import neth.iecal.curbox.hardcoded.SMART_GROUP_NEVER_SUGGEST
import neth.iecal.curbox.hardcoded.URL_BAR_ID_LIST
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.GroupUsage
import neth.iecal.curbox.utils.KeywordMatcher
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.WebsiteLists
import neth.iecal.curbox.utils.getDefaultLauncherPackageName
import java.time.LocalDate
import java.time.ZoneId

class SmartGroupsViewModel(application: Application) : AndroidViewModel(application) {

    sealed class State {
        object Loading : State()
        object NotEnoughData : State()
        object NothingToSuggest : State()
        data class Ready(val suggestions: List<SmartGroupSuggestion>) : State()
    }

    private val dataStoreManager = DataStoreManager(application)
    private val usageStatsHelper = UsageStatsHelper(application)
    private val websiteStatsDao = AppDatabase.getInstance(application).websiteStatsDao()

    // Search text typed in a URL bar is stored like a domain, so keep only real domains.
    private val domainRegex = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$", RegexOption.IGNORE_CASE)

    private val _state = MutableLiveData<State>(State.Loading)
    val state: LiveData<State> = _state

    // Where the user is in the ideas. Kept here so turning the phone does not start them over.
    var ideas: List<SmartGroupSuggestion> = emptyList()
        private set
    val picked = mutableSetOf<String>()

    /** The idea on screen, or [roundEnd] while the user reviews their picks. */
    var step = 0

    /** Where the ideas of this round end. */
    var roundEnd = 0
        private set
    val currentIdea get() = if (step < roundEnd) ideas[step] else null
    val hasMoreIdeas get() = roundEnd < ideas.size

    /** True once the picks are saved and the last note shows, so they cannot be saved twice. */
    var showsTamperNote = false

    fun startIdeas(newIdeas: List<SmartGroupSuggestion>) {
        if (ideas.isNotEmpty()) return
        ideas = newIdeas
        startNextRound()
    }

    fun startNextRound() {
        step = roundEnd
        roundEnd = minOf(roundEnd + IDEAS_PER_ROUND, ideas.size)
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                analyze()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                CrashLogger(getApplication()).logNonFatalError(error)
                State.NothingToSuggest
            }
            _state.postValue(result)
        }
    }

    private suspend fun analyze(): State {
        val today = LocalDate.now()
        // Today is still in progress, so it would pull a normal day down.
        val dates = (1..ANALYSIS_DAYS).map { today.minusDays(it.toLong()) }
        val usageByDay = usageStatsHelper.getForegroundStatsByDays(dates)
            .filterValues { it.isNotEmpty() }
        val days = usageByDay.keys.sorted()
        if (days.size < SmartGroupSuggester.MIN_DAYS) return State.NotEnoughData
        val dayIndex = days.withIndex().associate { (index, date) -> date to index }

        val settings = dataStoreManager.settingsForEditing.first()
        val contactApps = SMART_GROUP_NEVER_SUGGEST + defaultPhoneAndSmsApps()
        val excluded = buildSet {
            add(getApplication<Application>().packageName)
            getDefaultLauncherPackageName(getApplication<Application>().packageManager)?.let(::add)
            addAll(settings.usageTrackerIgnoredApps)
            addAll(URL_BAR_ID_LIST.keys)
            addAll(contactApps)
        }
        val activeGroups = settings.blockedAppGroups.filter { it.isActive }

        // Every app counts here, even ones that are never limited, so sleep shows as quiet time.
        val allHourlyUsage = LongArray(24)
        usageByDay.values.flatten().forEach { stat ->
            for (hour in 0 until 24) allHourlyUsage[hour] += stat.hourlyUsage[hour]
        }

        val apps = usageByDay.entries
            .flatMap { (date, stats) -> stats.map { date to it } }
            .filter { (_, stat) -> stat.packageName !in excluded }
            .groupBy({ it.second.packageName }, { it })
            .mapNotNull { (packageName, rows) ->
                val category = categoryOf(packageName) ?: return@mapNotNull null
                val dailyTime = LongArray(days.size)
                val hourly = LongArray(24)
                rows.forEach { (date, stat) ->
                    dailyTime[dayIndex.getValue(date)] += stat.totalTime
                    for (hour in 0 until 24) hourly[hour] += stat.hourlyUsage[hour]
                }
                SmartGroupSuggester.AppInput(
                    packageName = packageName,
                    dailyTime = dailyTime,
                    sessions = rows.sumOf { it.second.sessions },
                    hourlyUsage = hourly,
                    category = category
                )
            }

        val dayKeyIndex = days.withIndex().associate { (index, date) -> TimeTools.dayKey(date) to index }
        val websiteDaily = HashMap<String, LongArray>()
        websiteStatsDao
            .getStatsForDates(dayKeyIndex.keys.toList())
            .filter { it.domain.isNotBlank() && domainRegex.matches(it.domain) }
            .forEach { stat ->
                val index = dayKeyIndex[stat.date] ?: return@forEach
                websiteDaily.getOrPut(stat.domain.lowercase()) { LongArray(days.size) }[index] += stat.totalTime
            }

        // Groups that are turned off still count, since the user already decided about them.
        val existing = SmartGroupSuggester.existingRules(
            groups = settings.blockedAppGroups,
            hasGrayscale = settings.grayscaleGroups.isNotEmpty(),
            hasAutoDnd = settings.autoDndGroups.isNotEmpty(),
            // Changed from the defaults means the user set it up before, even if it is off now.
            hasScheduledNotifications = settings.scheduledNotificationsConfig.isActive ||
                settings.scheduledNotificationsConfig != ScheduledNotificationsConfig(),
            usageOf = { group -> groupDailyUsage(group, days, usageByDay, websiteDaily) },
            categoryOf = ::categoryOf,
            websitesOf = { group -> WebsiteLists.compile(getApplication(), group) }
        )

        val packageManager = getApplication<Application>().packageManager
        val launcher = getDefaultLauncherPackageName(packageManager)
        val allDailyOpens = usageByDay.values.flatten()
            .filter { it.packageName != launcher && it.packageName != getApplication<Application>().packageName }
            .sumOf { it.sessions } / days.size
        val instantApps = contactApps
            .filter { packageManager.getLaunchIntentForPackage(it) != null }
            .sorted()

        val suggestions = SmartGroupSuggester.suggest(
            apps, websiteDaily, days, allHourlyUsage, allDailyOpens, existing, instantApps
        )
        // A group that is getting new apps already gets a stricter limit from them.
        val growing = suggestions.mapNotNull { it.existingGroup?.id }.toSet()
        val tighten = tightenSuggestions(
            activeGroups.filter { it.id !in growing },
            days.takeLast(SmartGroupSuggester.TIGHTEN_DAYS)
        )
        return if (suggestions.isEmpty() && tighten.isEmpty()) State.NothingToSuggest
        else State.Ready(suggestions + tighten)
    }

    /** Phone makers ship their own call and text apps, so the fixed list cannot name them all. */
    private fun defaultPhoneAndSmsApps(): Set<String> {
        val app = getApplication<Application>()
        return setOfNotNull(
            runCatching { app.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull(),
            runCatching { Telephony.Sms.getDefaultSmsPackage(app) }.getOrNull()
        )
    }

    /** A group's apps and matching websites on each day, from the usage already loaded. */
    private fun groupDailyUsage(
        group: AppGroup,
        days: List<LocalDate>,
        usageByDay: Map<LocalDate, List<AppUsageStat>>,
        websiteDaily: Map<String, LongArray>,
    ): LongArray {
        val packages = group.selectedPackages.map(String::trim).toSet()
        val patterns = WebsiteLists.compile(getApplication(), group)
        val sites = websiteDaily.filterKeys { KeywordMatcher.matchesPatterns(patterns, it) }.values
        return LongArray(days.size) { day ->
            usageByDay[days[day]].orEmpty().filter { it.packageName in packages }.sumOf { it.totalTime } +
                sites.sumOf { it[day] }
        }
    }

    /** Looks for simple all day limits the user kept on almost every recent day. */
    private suspend fun tightenSuggestions(
        groups: List<AppGroup>,
        recentDays: List<LocalDate>,
    ): List<SmartGroupSuggestion> {
        val zone = ZoneId.systemDefault()
        return groups.mapNotNull { group ->
            val config = group.config ?: return@mapNotNull null
            if (!SmartGroupSuggester.isAllDay(config.schedule) ||
                !config.usage.isDailyUniform || config.usage.uniformLimit <= 0L ||
                group.temporarilyDisabledUntilMs > 0L || group.warningScreenConfig.isOnOpenConfig
            ) return@mapNotNull null
            val packages = group.selectedPackages.map(String::trim).toSet()
            val patterns = WebsiteLists.compile(getApplication(), group)
            val dailyUsage = recentDays.map { date ->
                GroupUsage.between(
                    getApplication(),
                    usageStatsHelper,
                    packages,
                    patterns,
                    date.atStartOfDay(zone).toInstant().toEpochMilli(),
                    date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                )
            }
            SmartGroupSuggester.tightenSuggestion(group, config.usage.uniformLimit, dailyUsage)
        }
    }

    /** Returns null for apps that should never be limited, such as maps or work tools. */
    private fun categoryOf(packageName: String): SmartAppCategory? {
        val packageManager = getApplication<Application>().packageManager
        // Skips uninstalled apps and system parts the user cannot open directly.
        if (packageManager.getLaunchIntentForPackage(packageName) == null) return null
        SMART_GROUP_APP_CATEGORIES[packageName]?.let { return it }
        val appInfo = try {
            packageManager.getApplicationInfo(packageName, 0)
        } catch (_: Exception) {
            return null
        }
        return when (appInfo.category) {
            ApplicationInfo.CATEGORY_SOCIAL -> SmartAppCategory.SOCIAL
            ApplicationInfo.CATEGORY_VIDEO -> SmartAppCategory.VIDEO
            ApplicationInfo.CATEGORY_GAME -> SmartAppCategory.GAME
            ApplicationInfo.CATEGORY_NEWS -> SmartAppCategory.NEWS
            ApplicationInfo.CATEGORY_PRODUCTIVITY,
            ApplicationInfo.CATEGORY_MAPS,
            ApplicationInfo.CATEGORY_AUDIO,
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> null
            else -> SmartAppCategory.OTHER
        }
    }

    /**
     * Saves new app groups and applies [edits] to the groups they change, such as a tighter
     * limit or more apps. Edits work on the saved groups, so changes made since the analysis stay.
     * [tools] are suggestions saved as other tools, each with the name the user sees.
     * Returns true once everything is saved and each feature has been asked to reload.
     */
    suspend fun applySuggestions(
        groups: List<AppGroup>,
        edits: List<SmartGroupSuggestion>,
        tools: List<Pair<SmartGroupSuggestion, String>>,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val settings = dataStoreManager.settingsForEditing.first()
            val app = getApplication<Application>()
            if (groups.isNotEmpty() || edits.isNotEmpty()) {
                val current = settings.blockedAppGroups.map { group ->
                    edits.filter { it.existingGroup?.id == group.id }
                        .fold(group) { changed, edit -> edit.applyTo(changed) }
                }
                dataStoreManager.updateAppGroups(current + groups)
                app.sendBroadcast(Intent(AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER))
            }

            val grayscale = tools.filter { it.first.kind == SmartGroupSuggestion.Kind.GRAYSCALE }
                .map { (suggestion, name) -> suggestion.toGrayscaleGroup(name) }
            if (grayscale.isNotEmpty()) {
                dataStoreManager.updateGrayscaleGroups(settings.grayscaleGroups + grayscale)
                app.sendBroadcast(Intent(GrayScaleFilter.INTENT_ACTION_REFRESH_GRAYSCALE))
            }

            val dnd = tools.filter { it.first.kind == SmartGroupSuggestion.Kind.QUIET_NIGHTS }
                .map { (suggestion, name) -> suggestion.toAutoDndGroup(name) }
            if (dnd.isNotEmpty()) {
                dataStoreManager.updateAutoDndGroups(settings.autoDndGroups + dnd)
                app.sendBroadcast(Intent(FocusModeBlocker.INTENT_ACTION_REFRESH_FOCUS_MODE))
            }

            tools.firstOrNull { it.first.kind == SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS }
                ?.let { (suggestion, _) ->
                    val current = settings.scheduledNotificationsConfig
                    // The notification service follows the settings flow, so no refresh is sent.
                    dataStoreManager.updateScheduledNotificationsConfig(
                        current.copy(
                            isActive = true,
                            deliveryMinutes = suggestion.deliveryMinutes,
                            allowedApps = (current.allowedApps + suggestion.allowedApps).distinct()
                        )
                    )
                }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CrashLogger(getApplication()).logNonFatalError(error)
            false
        }
    }

    private companion object {
        const val ANALYSIS_DAYS = 14

        // A few rules kept beat many rules dropped, so only the strongest are shown at first.
        const val IDEAS_PER_ROUND = 3
    }
}
