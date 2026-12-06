package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.nudges

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import neth.iecal.curbox.data.models.NudgeConfig
import neth.iecal.curbox.utils.DataStoreManager

class NudgesViewModel(application: Application) : AndroidViewModel(application) {

    private val dataStoreManager = DataStoreManager(application)

    private val _configState = MutableStateFlow(NudgeConfig())
    val configState: StateFlow<NudgeConfig> = _configState.asStateFlow()

    init {
        viewModelScope.launch {
            dataStoreManager.settings.collectLatest { settings ->
                _configState.value = settings.nudgeConfig
            }
        }
    }

    fun updateIsEnabled(isEnabled: Boolean) = update { it.copy(isEnabled = isEnabled) }

    fun updateIntensity(intensity: Int) = update { it.copy(intensity = intensity) }

    fun updateLateNight(isOn: Boolean) = update { it.copy(isLateNightOn = isOn) }

    fun updateBedtime(minutes: Int) = update { it.copy(bedtimeMinutes = minutes) }

    fun updateIgnoredApps(apps: List<String>) = update { it.copy(ignoredApps = apps) }

    fun updateReason(reason: String) = update { it.copy(reason = reason.trim()) }

    private fun update(change: (NudgeConfig) -> NudgeConfig) {
        val current = _configState.value
        val updated = change(current)
        if (updated == current) return
        _configState.value = updated
        viewModelScope.launch {
            dataStoreManager.updateNudgeConfig(updated)
        }
    }
}
