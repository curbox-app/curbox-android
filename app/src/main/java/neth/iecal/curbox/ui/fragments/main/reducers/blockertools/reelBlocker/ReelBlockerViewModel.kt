package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.reelBlocker

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.application
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import neth.iecal.curbox.data.models.ReelBlocker
import neth.iecal.curbox.data.models.ReelCountConfig
import neth.iecal.curbox.data.models.ReelTimeConfig
import neth.iecal.curbox.data.models.ReelUsageConfig
import neth.iecal.curbox.data.models.ReelBlockerConfig
import neth.iecal.curbox.data.models.holdsWeakerChanges
import neth.iecal.curbox.data.models.upgradeLegacyConfig
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.DataStoreManager

class ReelBlockerViewModel(application: Application) : AndroidViewModel(application) {
    private val dataStoreManager = DataStoreManager(application)
    private val _reelBlockerConfig = MutableStateFlow(ReelBlocker())
    val reelBlockerConfig: StateFlow<ReelBlocker> = _reelBlockerConfig
    /** Whether it works right now. [reelBlockerConfig] also has the changes that are still waiting. */
    val isOn: StateFlow<Boolean> = dataStoreManager.settings
        .map { it.reelBlockerConfig.isActive }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val _temporaryDisableAvailable = MutableStateFlow(true)
    val temporaryDisableAvailable: StateFlow<Boolean> = _temporaryDisableAvailable

    init {
        viewModelScope.launch {
            dataStoreManager.settings.collectLatest { settings ->
                _temporaryDisableAvailable.value =
                    !settings.holdsWeakerChanges(AntiUninstallBridge.isLocked(getApplication()))
            }
        }
        viewModelScope.launch {
            dataStoreManager.settingsForEditing.collectLatest { settings ->
                _reelBlockerConfig.value = settings.reelBlockerConfig.upgradeLegacyConfig()
            }
        }
    }


    private fun requestReelBlockerRefresh() {
        val intent = Intent(neth.iecal.curbox.blockers.ReelBlocker.INTENT_ACTION_REFRESH_REEL_BLOCKER)
        application.sendBroadcast(intent)
    }
    private fun updateConfig(newConfig: ReelBlocker) {
        viewModelScope.launch {
            dataStoreManager.updateReelBlockerConfig(newConfig)
            requestReelBlockerRefresh()
        }
    }

    fun setIsActive(isActive: Boolean) {
        viewModelScope.launch {
            dataStoreManager.setReelBlockerActive(isActive)
            requestReelBlockerRefresh()
        }
    }

    fun temporarilyDisable(durationMinutes: Long) {
        viewModelScope.launch {
            if (dataStoreManager.temporarilyDisableReelBlocker(durationMinutes)) {
                requestReelBlockerRefresh()
            }
        }
    }

    fun updateWarningConfig(config: AppBlockerWarningScreenConfig) {
        updateConfig(_reelBlockerConfig.value.copy(warningScreenConfig = config))
    }

    fun updateExcludedPackages(packages: List<String>) {
        updateConfig(_reelBlockerConfig.value.copy(excludedPackages = packages.distinct()))
    }

    fun setAllowInstagramReelsFromDmInbox(allow: Boolean) {
        viewModelScope.launch {
            dataStoreManager.updateAllowInstagramReelsFromDmInbox(allow)
            requestReelBlockerRefresh()
        }
    }

    fun getReelTimeConfig(): ReelTimeConfig {
        return _reelBlockerConfig.value.config?.schedule ?: ReelTimeConfig()
    }

    fun saveReelTimeConfig(config: ReelTimeConfig) {
        val current = _reelBlockerConfig.value.config ?: ReelBlockerConfig()
        updateConfig(_reelBlockerConfig.value.copy(config = current.copy(schedule = config)))
    }

    fun getReelUsageConfig(): ReelUsageConfig {
        return _reelBlockerConfig.value.config?.usage ?: ReelUsageConfig(uniformLimit = 0)
    }

    fun saveReelUsageConfig(config: ReelUsageConfig) {
        val current = _reelBlockerConfig.value.config ?: ReelBlockerConfig()
        updateConfig(_reelBlockerConfig.value.copy(config = current.copy(usage = config)))
    }

    fun getReelCountConfig(): ReelCountConfig {
        return _reelBlockerConfig.value.config?.reelCount ?: ReelCountConfig(uniformLimit = 0)
    }

    fun saveReelCountConfig(config: ReelCountConfig) {
        val current = _reelBlockerConfig.value.config ?: ReelBlockerConfig()
        updateConfig(_reelBlockerConfig.value.copy(config = current.copy(reelCount = config)))
    }
}
