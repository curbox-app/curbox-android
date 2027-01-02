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
import neth.iecal.curbox.data.models.isFocusGroupInUse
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
    val lostFocusGoal: Boolean = false,
    /** It changes one of the user's own groups, with the same ID, instead of adding a new one. */
    val isChange: Boolean = false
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
        data class Added(
            val appGroups: Int,
            val focusGroups: Int,
            val changed: Int = 0,
            val changedAppGroups: Int = 0,
            /** Changes to focus groups whose session can't be ended, which were left as they are. */
            val keptFocusGroups: Int = 0
        ) : State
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
                // can repeat an ID, and the second group must not take the first one's place. A
                // group that changes one of the user's own keeps its ID, so it replaces that one.
                val focusIds = hashMapOf<String, String>()
                val focusGroups = rules.focusGroups.map {
                    val isChange = it.groupId in rules.changedFocusGroupIds && it.groupId !in focusIds
                    val id = if (isChange) it.groupId else UUID.randomUUID().toString()
                    focusIds.putIfAbsent(it.groupId, id)
                    it.copy(groupId = id) to isChange
                }
                val changedApps = hashSetOf<String>()
                val appGroups = rules.appGroups.map { group ->
                    val warning = group.warningScreenConfig
                    val isChange = group.id in rules.changedAppGroupIds && changedApps.add(group.id)
                    // A goal the file kept that is not for one of its focus groups is for one of the user's.
                    group.copy(
                        id = if (isChange) group.id else UUID.randomUUID().toString(),
                        warningScreenConfig = warning.copy(
                            focusGoalGroupId = focusIds[warning.focusGoalGroupId] ?: warning.focusGoalGroupId
                        )
                    ) to isChange
                }
                val saved = withContext(Dispatchers.IO) {
                    installedPackages = app.packageManager.getInstalledApplications(0).mapTo(hashSetOf()) { it.packageName }
                    // Saved now so the website editor can show and export them. Lists no group
                    // ends up using are deleted later, as with any other unused list.
                    val groups = appGroups.map { it.first }
                    WebsiteLists.restore(app, groups, rules.websiteLists).zip(groups) { restored, group ->
                        // A list the file only names is one the user's group already has.
                        restored.copy(websiteLists = restored.websiteLists + group.websiteLists.filter { it.id !in rules.websiteLists })
                    }
                }
                senderAppNames = rules.appNames
                val found = saved.mapIndexed { index, group ->
                    SharedRule(
                        key = "",
                        appGroup = group,
                        lostFocusGoal = rules.appGroups[index].id in rules.trimmedGroupIds,
                        isChange = appGroups[index].second
                    )
                } + focusGroups.map { (group, isChange) -> SharedRule(key = "", focusGroup = group, isChange = isChange) }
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

    /** The file's new focus groups. One that changes a group of the user's is listed as theirs. */
    fun fileFocusGroups(): List<ManualFocusGroup> =
        (state.value as? State.Ready)?.rules?.filterNot { it.isChange }?.mapNotNull { it.focusGroup }.orEmpty()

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
                val keptFocusGroups = withContext(Dispatchers.IO) { save(chosen) }
                val added = chosen.filterNot { it.isChange }
                State.Added(
                    appGroups = added.count { it.appGroup != null },
                    focusGroups = added.count { it.focusGroup != null },
                    changed = chosen.count { it.isChange } - keptFocusGroups,
                    changedAppGroups = chosen.count { it.isChange && it.appGroup != null },
                    keptFocusGroups = keptFocusGroups
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(getApplication()).logNonFatalError(e)
                ready.copy(isSaving = false, saveFailed = true)
            }
        }
    }

    /** Returns how many focus group changes were left out, since their session can't be ended. */
    private suspend fun save(chosen: List<SharedRule>): Int {
        val app = getApplication<Application>()
        val dataStore = DataStoreManager(app)
        val focusGroups = chosen.mapNotNull { it.focusGroup }
        // A goal can be for a group in the file or, once the user changed it, for one of their own.
        val focusIds = (focusGroups + dataStore.settings.first().manualFocusGroups).mapTo(hashSetOf()) { it.groupId }
        val now = System.currentTimeMillis()
        val appGroups = chosen.mapNotNull { rule -> rule.appGroup?.let { it to rule.isChange } }.map { (group, isChange) ->
            val warning = group.warningScreenConfig
            // The focus group of its goal was left out, and a goal that can't be met never unlocks.
            val keepsGoal = warning.focusGoalGroupId in focusIds
            val ready = if (isChange) group else group.copy(
                isActive = true,
                temporarilyDisabledUntilMs = 0L,
                autoAddCheckedUntilMs = now
            )
            WebsiteLists.moveLargeTypedList(
                app,
                ready.copy(
                    warningScreenConfig = if (keepsGoal) warning else warning.copy(
                        isFocusGoalRequirementEnabled = false,
                        focusGoalGroupId = ""
                    )
                )
            )
        }
        var keptFocusGroups = 0
        // Focus groups go first, so a goal that points to one never points to nothing.
        if (focusGroups.isNotEmpty()) {
            val changes = chosen.filter { it.isChange }.mapNotNull { it.focusGroup }.associateBy { it.groupId }
            dataStore.editManualFocusGroups { settings ->
                keptFocusGroups = 0
                val ownIds = settings.manualFocusGroups.mapTo(hashSetOf()) { it.groupId }
                settings.manualFocusGroups.map { own ->
                    val change = changes[own.groupId] ?: return@map own
                    // As with the API, a session that can't be ended keeps the group it started with.
                    if (settings.isFocusGroupInUse(own.groupId) && !own.exitable) own.also { keptFocusGroups++ } else change
                } + focusGroups.filter { it.groupId !in ownIds }
            }
            app.sendBroadcast(Intent(FocusModeBlocker.INTENT_ACTION_REFRESH_FOCUS_MODE))
        }
        if (appGroups.isNotEmpty()) {
            // New groups only add limits, so the settings change delay lets them apply right away.
            // A change that makes one of the user's groups weaker waits, as any other edit does.
            val current = dataStore.settingsForEditing.first().blockedAppGroups
            val byId = appGroups.associateBy { it.id }
            val currentIds = current.mapTo(hashSetOf()) { it.id }
            dataStore.updateAppGroups(current.map { byId[it.id] ?: it } + appGroups.filter { it.id !in currentIds })
            app.sendBroadcast(Intent(AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER))
        }
        return keptFocusGroups
    }
}
