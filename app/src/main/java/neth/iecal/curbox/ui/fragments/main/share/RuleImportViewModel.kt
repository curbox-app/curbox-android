package neth.iecal.curbox.ui.fragments.main.share

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.blockers.FocusModeBlocker
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.WebsiteListRef
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.isSetUp
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.RuleShare
import neth.iecal.curbox.utils.WebsiteLists
import java.util.UUID

/** One group from a shared file, as the user is looking it over. Exactly one of the groups is set. */
data class SharedRule(
    /** Its place in the file, so a screen that is rebuilt finds it again after the file is read anew. */
    val key: String,
    val appGroup: AppGroup? = null,
    val focusGroup: ManualFocusGroup? = null,
    val isIncluded: Boolean = true,
    /** Its focus goal was left out, since the goal's focus group is not in the file. */
    val lostFocusGoal: Boolean = false
) {
    val name: String get() = appGroup?.name ?: focusGroup?.groupName.orEmpty()
    val packages: List<String> get() = appGroup?.selectedPackages ?: focusGroup?.packages?.sorted().orEmpty()
    val keywords: List<String> get() = appGroup?.selectedKeywords ?: focusGroup?.keywords?.sorted().orEmpty()
    val websiteLists: List<WebsiteListRef> get() = appGroup?.websiteLists.orEmpty()
    val autoAddNewApps: Boolean get() = appGroup?.autoAddNewApps == true
    val websiteCount: Int get() = keywords.size + websiteLists.sumOf { it.count }

    /**
     * Unlock steps that still need the user's own code, tag, friend, or app. The file leaves those
     * out, and a step without them could never be done, so the rule can't be added until they are set.
     */
    val stepsToSetUp: List<UnlockTask>
        get() = appGroup?.warningScreenConfig
            ?.takeUnless { it.isProceedDisabled }
            ?.unlockTasks
            ?.filterNot { it.isSetUp() }
            ?.map { it.task }
            ?.distinct()
            .orEmpty()

    fun withName(name: String) = copy(
        appGroup = appGroup?.copy(name = name),
        focusGroup = focusGroup?.copy(groupName = name)
    )

    fun withApps(packages: Collection<String>, autoAddNewApps: Boolean = this.autoAddNewApps) = copy(
        appGroup = appGroup?.copy(selectedPackages = packages.toList(), autoAddNewApps = autoAddNewApps),
        focusGroup = focusGroup?.copy(packages = packages.toHashSet())
    )

    fun withWarning(config: AppBlockerWarningScreenConfig) = copy(
        appGroup = appGroup?.copy(warningScreenConfig = config)
    )

    fun withWebsites(keywords: Collection<String>, lists: List<WebsiteListRef>) = copy(
        appGroup = appGroup?.copy(selectedKeywords = keywords.toList(), websiteLists = lists),
        focusGroup = focusGroup?.copy(keywords = keywords.toHashSet())
    )
}

class RuleImportViewModel(application: Application) : AndroidViewModel(application) {

    sealed interface State {
        object Loading : State
        object Failed : State
        data class Ready(val rules: List<SharedRule>, val isSaving: Boolean = false, val saveFailed: Boolean = false) : State
        data class Added(val appGroups: Int, val focusGroups: Int) : State
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state

    /** App names on the sender's phone, for apps this phone does not have. */
    var senderAppNames: Map<String, String> = emptyMap()
        private set

    /** Packages on this phone, to point out the apps of a rule that are missing here. */
    var installedPackages: Set<String> = emptySet()
        private set

    private var loadStarted = false

    fun load(uri: Uri?) {
        if (loadStarted) return
        loadStarted = true
        if (uri == null) {
            _state.value = State.Failed
            return
        }
        viewModelScope.launch {
            _state.value = try {
                val app = getApplication<Application>()
                val rules = RuleShare.read(app, uri)
                // New IDs keep the groups apart from the user's own, and from each other. A file
                // can repeat an ID, and the second group must not take the first one's place.
                val focusIds = rules.focusGroups.associate { it.groupId to UUID.randomUUID().toString() }
                val usedFocusIds = hashSetOf<String>()
                val focusGroups = rules.focusGroups.map {
                    it.copy(groupId = focusIds[it.groupId]?.takeIf(usedFocusIds::add) ?: UUID.randomUUID().toString())
                }
                val appGroups = rules.appGroups.map { group ->
                    val warning = group.warningScreenConfig
                    group.copy(
                        id = UUID.randomUUID().toString(),
                        warningScreenConfig = warning.copy(focusGoalGroupId = focusIds[warning.focusGoalGroupId].orEmpty())
                    )
                }
                val saved = withContext(Dispatchers.IO) {
                    installedPackages = app.packageManager.getInstalledApplications(0).mapTo(hashSetOf()) { it.packageName }
                    // Saved now so the website editor can show and export them. Lists no group
                    // ends up using are deleted later, as with any other unused list.
                    WebsiteLists.restore(app, appGroups, rules.websiteLists)
                }
                senderAppNames = rules.appNames
                val found = saved.mapIndexed { index, group ->
                    SharedRule(key = "", appGroup = group, lostFocusGoal = rules.appGroups[index].id in rules.trimmedGroupIds)
                } + focusGroups.map { SharedRule(key = "", focusGroup = it) }
                State.Ready(found.mapIndexed { index, rule -> rule.copy(key = "rule$index") })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(getApplication()).logNonFatalError(e)
                State.Failed
            }
        }
    }

    fun rule(key: String): SharedRule? = (state.value as? State.Ready)?.rules?.find { it.key == key }

    fun fileFocusGroups(): List<ManualFocusGroup> =
        (state.value as? State.Ready)?.rules?.mapNotNull { it.focusGroup }.orEmpty()

    fun update(key: String, change: (SharedRule) -> SharedRule) {
        val ready = state.value as? State.Ready ?: return
        if (ready.isSaving) return
        _state.value = ready.copy(rules = ready.rules.map { if (it.key == key) change(it) else it })
    }

    fun dismissSaveError() {
        val ready = state.value as? State.Ready ?: return
        _state.value = ready.copy(saveFailed = false)
    }

    fun add() {
        val ready = state.value as? State.Ready ?: return
        val chosen = ready.rules.filter { it.isIncluded }
        if (ready.isSaving || chosen.isEmpty() || chosen.any { it.stepsToSetUp.isNotEmpty() }) return
        _state.value = ready.copy(isSaving = true, saveFailed = false)
        viewModelScope.launch {
            _state.value = try {
                withContext(Dispatchers.IO) { save(chosen) }
                State.Added(chosen.count { it.appGroup != null }, chosen.count { it.focusGroup != null })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(getApplication()).logNonFatalError(e)
                ready.copy(isSaving = false, saveFailed = true)
            }
        }
    }

    private suspend fun save(chosen: List<SharedRule>) {
        val app = getApplication<Application>()
        val dataStore = DataStoreManager(app)
        val focusGroups = chosen.mapNotNull { it.focusGroup }
        // A goal can be for a group in the file or, once the user changed it, for one of their own.
        val focusIds = (focusGroups + dataStore.settings.first().manualFocusGroups).mapTo(hashSetOf()) { it.groupId }
        val now = System.currentTimeMillis()
        val appGroups = chosen.mapNotNull { it.appGroup }.map { group ->
            val warning = group.warningScreenConfig
            // The focus group of its goal was left out, and a goal that can't be met never unlocks.
            val keepsGoal = warning.focusGoalGroupId in focusIds
            WebsiteLists.moveLargeTypedList(
                app,
                group.copy(
                    isActive = true,
                    temporarilyDisabledUntilMs = 0L,
                    autoAddCheckedUntilMs = now,
                    warningScreenConfig = if (keepsGoal) warning else warning.copy(
                        isFocusGoalRequirementEnabled = false,
                        focusGoalGroupId = ""
                    )
                )
            )
        }
        // Focus groups go first, so a goal that points to one never points to nothing.
        if (focusGroups.isNotEmpty()) {
            dataStore.editManualFocusGroups { it.manualFocusGroups + focusGroups }
            app.sendBroadcast(Intent(FocusModeBlocker.INTENT_ACTION_REFRESH_FOCUS_MODE))
        }
        if (appGroups.isNotEmpty()) {
            // New groups only add limits, so the settings change delay lets them apply right away.
            val current = dataStore.settingsForEditing.first().blockedAppGroups
            dataStore.updateAppGroups(current + appGroups)
            app.sendBroadcast(Intent(AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER))
        }
    }
}
