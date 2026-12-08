package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.anti_stimulants.GrayScaleFilter
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.ListedGroup
import neth.iecal.curbox.utils.LiveAndRequested

class GrayscaleViewModel(application: Application) : AndroidViewModel(application) {
    private val dataStoreManager = DataStoreManager(application)
    
    /** The groups the user asked for, including changes that are still waiting. For editing. */
    private val _groups = MutableStateFlow<List<GrayscaleGroup>>(emptyList())
    val groups: StateFlow<List<GrayscaleGroup>> = _groups
    /** The groups as they work right now. For showing. */
    private val _listedGroups = MutableStateFlow<List<ListedGroup<GrayscaleGroup>>>(emptyList())
    val listedGroups: StateFlow<List<ListedGroup<GrayscaleGroup>>> = _listedGroups

    var currentTimeConfig: AppTimeConfig = AppTimeConfig()

    init {
        viewModelScope.launch {
            dataStoreManager.liveAndRequested.collectLatest { settings ->
                _groups.value = settings.requested.grayscaleGroups
                _listedGroups.value = settings.listGrayscaleGroups()
            }
        }
    }

    fun addGroup(group: GrayscaleGroup) = viewModelScope.launch {
        addGroupAndWait(group)
    }

    suspend fun addGroupAndWait(group: GrayscaleGroup) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val currentGroups = currentSettings.grayscaleGroups.toMutableList()
        currentGroups.add(group)
        updateGroups(currentGroups)
    }

    fun removeGroup(group: GrayscaleGroup) = viewModelScope.launch {
        removeGroupAndWait(group)
    }

    suspend fun removeGroupAndWait(group: GrayscaleGroup) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val currentGroups = currentSettings.grayscaleGroups.toMutableList()
        currentGroups.remove(group)
        updateGroups(currentGroups)
    }

    suspend fun updateGroupAndWait(group: GrayscaleGroup) {
        val currentSettings = dataStoreManager.settingsForEditing.first()
        val currentGroups = currentSettings.grayscaleGroups.toMutableList()
        val index = currentGroups.indexOfFirst { it.groupId == group.groupId }
        if (index != -1) {
            currentGroups[index] = group
            updateGroups(currentGroups)
        }
    }

    fun setGroupActive(groupId: String, isActive: Boolean) = viewModelScope.launch {
        val group = dataStoreManager.settingsForEditing.first().grayscaleGroups
            .find { it.groupId == groupId } ?: return@launch
        updateGroupAndWait(group.copy(isActive = isActive))
    }

    fun undoWaitingChange(groupId: String) {
        viewModelScope.launch { dataStoreManager.undoWaitingGrayscaleGroup(groupId) }
    }

    suspend fun hasWaitingChange(groupId: String): Boolean =
        dataStoreManager.liveAndRequested.first().listGrayscaleGroups()
            .any { it.group.groupId == groupId && it.waiting != null }

    private fun LiveAndRequested.listGrayscaleGroups() = listGroups(
        GatedSettingsField.GRAYSCALE_GROUPS, { it.grayscaleGroups }, GrayscaleGroup::groupId, GrayscaleGroup::isActive
    )

    private suspend fun updateGroups(newGroups: List<GrayscaleGroup>) {
        dataStoreManager.updateGrayscaleGroups(newGroups)
        requestGrayscaleRefresh()
    }

    private fun requestGrayscaleRefresh() {
        val intent = Intent(GrayScaleFilter.INTENT_ACTION_REFRESH_GRAYSCALE)
        getApplication<Application>().sendBroadcast(intent)
    }
}
