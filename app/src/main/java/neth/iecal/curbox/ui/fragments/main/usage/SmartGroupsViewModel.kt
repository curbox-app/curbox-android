package neth.iecal.curbox.ui.fragments.main.usage

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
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
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.hardcoded.SMART_GROUP_APP_CATEGORIES
import neth.iecal.curbox.hardcoded.SMART_GROUP_NEVER_SUGGEST
import neth.iecal.curbox.hardcoded.URL_BAR_ID_LIST
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.GroupUsage
import neth.iecal.curbox.utils.KeywordMatcher
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageStatsHelper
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
        val excluded = buildSet {
            add(getApplication<Application>().packageName)
            getDefaultLauncherPackageName(getApplication<Application>().packageManager)?.let(::add)
            addAll(settings.usageTrackerIgnoredApps)
            addAll(URL_BAR_ID_LIST.keys)
            addAll(SMART_GROUP_NEVER_SUGGEST)
        }
        val activeGroups = settings.blockedAppGroups.filter { it.isActive }
        val alreadyLimited = activeGroups
            .flatMap { it.selectedPackages.map(String::trim) + it.selectedKeywords.map(String::lowercase) }
            .toSet()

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

        val packageManager = getApplication<Application>().packageManager
        val launcher = getDefaultLauncherPackageName(packageManager)
        val allDailyOpens = usageByDay.values.flatten()
            .filter { it.packageName != launcher && it.packageName != getApplication<Application>().packageName }
            .sumOf { it.sessions } / days.size
        val existingTools = SmartGroupSuggester.ExistingTools(
            hasGrayscale = settings.grayscaleGroups.any { it.isActive },
            hasAutoDnd = settings.autoDndGroups.any { it.autoTurnOnDnd },
            hasScheduledNotifications = settings.scheduledNotificationsConfig.isActive
        )
        val instantApps = SMART_GROUP_NEVER_SUGGEST
            .filter { packageManager.getLaunchIntentForPackage(it) != null }
            .sorted()

        val suggestions = SmartGroupSuggester.suggest(
            apps, websiteDaily, days, allHourlyUsage, allDailyOpens, alreadyLimited, existingTools, instantApps
        ) + tightenSuggestions(activeGroups, days.takeLast(SmartGroupSuggester.TIGHTEN_DAYS))
        return if (suggestions.isEmpty()) State.NothingToSuggest else State.Ready(suggestions)
    }

    /** Looks for simple all day limits the user kept on almost every recent day. */
    private suspend fun tightenSuggestions(
        groups: List<AppGroup>,
        recentDays: List<LocalDate>,
    ): List<SmartGroupSuggestion> {
        val zone = ZoneId.systemDefault()
        return groups.mapNotNull { group ->
            val config = group.config ?: return@mapNotNull null
            val isAllDay = config.schedule.isEveryday &&
                config.schedule.everydayIntervals == listOf(TimeInterval(0, 0, 24, 0))
            if (!isAllDay || !config.usage.isDailyUniform || config.usage.uniformLimit <= 0L ||
                group.temporarilyDisabledUntilMs > 0L || group.warningScreenConfig.isOnOpenConfig
            ) return@mapNotNull null
            val packages = group.selectedPackages.map(String::trim).toSet()
            val patterns = KeywordMatcher.compileKeywords(group.selectedKeywords)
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
     * Saves new app groups and replaces app groups that share an id, such as a tighter limit.
     * [tools] are suggestions saved as other tools, each with the name the user sees.
     * Returns true once everything is saved and each feature has been asked to reload.
     */
    suspend fun applySuggestions(
        groups: List<AppGroup>,
        tools: List<Pair<SmartGroupSuggestion, String>>,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val settings = dataStoreManager.settingsForEditing.first()
            val app = getApplication<Application>()
            if (groups.isNotEmpty()) {
                val current = settings.blockedAppGroups
                val byId = groups.associateBy { it.id }
                val currentIds = current.map { it.id }.toSet()
                dataStoreManager.updateAppGroups(
                    current.map { byId[it.id] ?: it } + groups.filter { it.id !in currentIds }
                )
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
    }
}
