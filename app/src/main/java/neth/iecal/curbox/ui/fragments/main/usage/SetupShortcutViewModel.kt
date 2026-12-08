package neth.iecal.curbox.ui.fragments.main.usage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.utils.DataStoreManager
import android.content.Intent
import neth.iecal.curbox.anti_stimulants.GrayScaleFilter
import neth.iecal.curbox.blockers.AppBlocker

class SetupShortcutViewModel(application: Application) : AndroidViewModel(application) {
    private var dataStoreManager = DataStoreManager(application)
    
    private val _settings = MutableStateFlow<Settings?>(null)
    val settings: StateFlow<Settings?> = _settings
    
    init {
        viewModelScope.launch {
            dataStoreManager.settings.collectLatest {
                _settings.value = it
            }
        }
    }
    
    fun toggleAppGroup(groupId: String, isActive: Boolean) {
        viewModelScope.launch {
            dataStoreManager.setAppGroupActive(groupId, isActive)
            getApplication<Application>().sendBroadcast(Intent(AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER))
        }
    }

    fun toggleGrayscaleGroup(groupId: String, isActive: Boolean) {
        viewModelScope.launch {
            dataStoreManager.setGrayscaleGroupActive(groupId, isActive)
            getApplication<Application>().sendBroadcast(Intent(GrayScaleFilter.INTENT_ACTION_REFRESH_GRAYSCALE))
        }
    }
}
