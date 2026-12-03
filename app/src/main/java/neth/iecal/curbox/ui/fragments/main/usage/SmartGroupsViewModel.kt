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
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.hardcoded.SMART_GROUP_APP_CATEGORIES
import neth.iecal.curbox.hardcoded.SMART_GROUP_NEVER_SUGGEST
import neth.iecal.curbox.hardcoded.URL_BAR_ID_LIST
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.getDefaultLauncherPackageName
import java.time.LocalDate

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
        // Today is still in progress, so it would pull the daily average down.
        val dates = (1..ANALYSIS_DAYS).map { today.minusDays(it.toLong()) }
        val usageByDay = usageStatsHelper.getForegroundStatsByDays(dates)
            .filterValues { it.isNotEmpty() }
        val days = usageByDay.size
        if (days < SmartGroupSuggester.MIN_DAYS) return State.NotEnoughData

        val settings = dataStoreManager.settingsForEditing.first()
        val excluded = buildSet {
            add(getApplication<Application>().packageName)
            getDefaultLauncherPackageName(getApplication<Application>().packageManager)?.let(::add)
            addAll(settings.usageTrackerIgnoredApps)
            addAll(URL_BAR_ID_LIST.keys)
            addAll(SMART_GROUP_NEVER_SUGGEST)
        }
        val alreadyLimited = settings.blockedAppGroups
            .filter { it.isActive }
            .flatMap { it.selectedPackages.map(String::trim) + it.selectedKeywords.map(String::lowercase) }
            .toSet()

        val apps = mergeDays(usageByDay.values.flatten())
            .filter { it.packageName !in excluded }
            .mapNotNull { stat ->
                val category = categoryOf(stat.packageName) ?: return@mapNotNull null
                SmartGroupSuggester.AppInput(
                    packageName = stat.packageName,
                    totalTime = stat.totalTime,
                    sessions = stat.sessions,
                    hourlyUsage = stat.hourlyUsage,
                    category = category
                )
            }

        val websiteTotals = websiteStatsDao
            .getStatsForDates(usageByDay.keys.map(TimeTools::dayKey))
            .filter { it.domain.isNotBlank() && domainRegex.matches(it.domain) }
            .groupBy { it.domain.lowercase() }
            .mapValues { (_, stats) -> stats.sumOf { it.totalTime } }

        val suggestions = SmartGroupSuggester.suggest(apps, websiteTotals, days, alreadyLimited)
        return if (suggestions.isEmpty()) State.NothingToSuggest else State.Ready(suggestions)
    }

    private fun mergeDays(stats: List<AppUsageStat>): List<AppUsageStat> {
        return stats.groupBy { it.packageName }.map { (packageName, rows) ->
            val hourly = LongArray(24)
            rows.forEach { row -> for (hour in 0 until 24) hourly[hour] += row.hourlyUsage[hour] }
            AppUsageStat(
                packageName = packageName,
                totalTime = rows.sumOf { it.totalTime },
                sessions = rows.sumOf { it.sessions },
                hourlyUsage = hourly
            )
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

    /** Returns true once every group is saved and the blocker has been asked to reload. */
    suspend fun addGroups(groups: List<AppGroup>): Boolean = withContext(Dispatchers.IO) {
        try {
            val current = dataStoreManager.settingsForEditing.first().blockedAppGroups
            dataStoreManager.updateAppGroups(current + groups)
            getApplication<Application>().sendBroadcast(
                Intent(AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER)
            )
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
