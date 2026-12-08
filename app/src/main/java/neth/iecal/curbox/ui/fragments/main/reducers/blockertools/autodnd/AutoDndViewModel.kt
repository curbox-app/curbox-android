package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.autodnd

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.blockers.FocusModeBlocker
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.AutoDndGroup
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.ListedGroup
import neth.iecal.curbox.utils.LiveAndRequested

class AutoDndViewModel(application: Application) : AndroidViewModel(application) {
    private val dataStoreManager = DataStoreManager(application)
    
    /** The groups the user asked for, including changes that are still waiting. For editing. */
    private val _groups = MutableStateFlow<List<AutoDndGroup>>(emptyList())
    val groups: StateFlow<List<AutoDndGroup>> = _groups
    /** The groups as they work right now. For showing. */
    private val _listedGroups = MutableStateFlow<List<ListedGroup<AutoDndGroup>>>(emptyList())
    val listedGroups: StateFlow<List<ListedGroup<AutoDndGroup>>> = _listedGroups

    var currentTimeConfig: AppTimeConfig = AppTimeConfig()

    init {
        viewModelScope.launch {
            dataStoreManager.liveAndRequested.collectLatest { settings ->
                _groups.value = settings.requested.autoDndGroups
                _listedGroups.value = settings.listAutoDndGroups()
            }
        }
    }

    fun addGroup(group: AutoDndGroup) = viewModelScope.launch {
        addGroupAndWait(group)
    }

    suspend fun addGroupAndWait(group: AutoDndGroup) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val currentGroups = currentSettings.autoDndGroups.toMutableList()
        currentGroups.add(group)
        updateGroups(currentGroups)
    }

    fun removeGroup(group: AutoDndGroup) = viewModelScope.launch {
        removeGroupAndWait(group)
    }

    suspend fun removeGroupAndWait(group: AutoDndGroup) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val currentGroups = currentSettings.autoDndGroups.toMutableList()
        currentGroups.removeIf { it.groupId == group.groupId }
        updateGroups(currentGroups)
    }

    fun updateGroup(group: AutoDndGroup) = viewModelScope.launch {
        updateGroupAndWait(group)
    }

    suspend fun updateGroupAndWait(group: AutoDndGroup) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val currentGroups = currentSettings.autoDndGroups.toMutableList()
        val index = currentGroups.indexOfFirst { it.groupId == group.groupId }
        if (index != -1) {
            currentGroups[index] = group
            updateGroups(currentGroups)
        }
    }

    fun undoWaitingChange(groupId: String) {
        viewModelScope.launch { dataStoreManager.undoWaitingAutoDndGroup(groupId) }
    }

    suspend fun hasWaitingChange(groupId: String): Boolean =
        dataStoreManager.liveAndRequested.first().listAutoDndGroups()
            .any { it.group.groupId == groupId && it.waiting != null }

    private fun LiveAndRequested.listAutoDndGroups() = listGroups(
        GatedSettingsField.AUTO_DND_GROUPS, { it.autoDndGroups }, AutoDndGroup::groupId, AutoDndGroup::autoTurnOnDnd
    )

    private suspend fun updateGroups(newGroups: List<AutoDndGroup>) {
        dataStoreManager.updateAutoDndGroups(newGroups)
        requestFocusBlockerRefresh()
    }

    private fun requestFocusBlockerRefresh() {
        val intent = Intent(FocusModeBlocker.INTENT_ACTION_REFRESH_FOCUS_MODE)
        getApplication<Application>().sendBroadcast(intent)
    }
}
