package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.MindfulMessageConfig
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.MindfulPictures

class MindfulMessagesViewModel(application: Application) : AndroidViewModel(application) {

    private val dataStoreManager = DataStoreManager(application)

    private val _configState = MutableStateFlow(MindfulMessageConfig())
    val configState: StateFlow<MindfulMessageConfig> = _configState.asStateFlow()

    /** Whether it works right now. [configState] also has the changes that are still waiting. */
    val isOn: StateFlow<Boolean> = dataStoreManager.settings
        .map { it.mindfulMessageConfig.isActive }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Blocking groups, which a message can show the time of. */
    val appGroups: StateFlow<List<AppGroup>> = dataStoreManager.settings
        .map { it.blockedAppGroups }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Keeps cleanup from deleting a picture that was just copied in but is not saved yet.
    private val pictureLock = Mutex()

    private var stored = MindfulMessageConfig()

    // Every key saves, and an older save can come back after newer keys were typed.
    // Until storage holds the last typed text, that text is what the screen shows.
    private var typedMessages: String? = null
    private var messageSaves = 0

    init {
        viewModelScope.launch {
            dataStoreManager.settingsForEditing.collectLatest { settings ->
                stored = settings.mindfulMessageConfig
                forgetTypedMessagesIfSaved()
                _configState.value = typedMessages?.let { stored.copy(messages = it) } ?: stored
            }
        }
        viewModelScope.launch { deleteUnusedPictures() }
    }

    fun addPicture(uri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                pictureLock.withLock {
                    val name = withContext(Dispatchers.IO) {
                        MindfulPictures.import(app) {
                            app.contentResolver.openInputStream(uri) ?: error("Picture could not be opened")
                        }
                    }
                    val current = _configState.value
                    dataStoreManager.updateMindfulMessageConfig(
                        current.copy(pictures = (current.pictures + name).takeLast(MindfulPictures.MAX_COUNT))
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(app).logNonFatalError(e)
                Toast.makeText(app, R.string.mindful_picture_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** The file stays until the next visit to this screen, so [restorePicture] can bring it back. */
    fun removePicture(name: String) {
        val current = _configState.value
        if (name in current.pictures) updateConfig(current.copy(pictures = current.pictures - name))
    }

    fun restorePicture(name: String, index: Int) {
        val current = _configState.value
        if (name in current.pictures) return
        val pictures = current.pictures.toMutableList()
        pictures.add(index.coerceIn(0, pictures.size), name)
        updateConfig(current.copy(pictures = pictures))
    }

    fun updatePictureSize(pictureSize: Int) {
        val current = _configState.value
        if (current.pictureSize != pictureSize) updateConfig(current.copy(pictureSize = pictureSize))
    }

    fun updatePictureOpacity(pictureOpacity: Int) {
        val current = _configState.value
        if (current.pictureOpacity != pictureOpacity) updateConfig(current.copy(pictureOpacity = pictureOpacity))
    }

    // Keeps pictures that the live settings or a waiting change still use.
    private suspend fun deleteUnusedPictures() {
        try {
            pictureLock.withLock {
                val inUse = dataStoreManager.settings.first().mindfulMessageConfig.pictures +
                    dataStoreManager.settingsForEditing.first().mindfulMessageConfig.pictures
                withContext(Dispatchers.IO) {
                    MindfulPictures.deleteUnused(getApplication(), inUse.toSet())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(getApplication()).logNonFatalError(e)
        }
    }

    fun updateIsActive(isActive: Boolean) {
        val current = _configState.value
        if (current.isActive != isActive) updateConfig(current.copy(isActive = isActive))
    }

    fun updateMessages(messages: String) {
        val current = _configState.value
        if (current.messages == messages) return
        val config = current.copy(messages = messages)
        typedMessages = messages
        messageSaves++
        _configState.value = config
        viewModelScope.launch {
            try {
                dataStoreManager.updateMindfulMessageConfig(config)
            } finally {
                messageSaves--
                forgetTypedMessagesIfSaved()
            }
        }
    }

    private fun forgetTypedMessagesIfSaved() {
        if (messageSaves == 0 && stored.messages == typedMessages) typedMessages = null
    }

    fun updateTextSize(textSize: Float) {
        val current = _configState.value
        if (current.textSize != textSize) updateConfig(current.copy(textSize = textSize))
    }

    fun updateTextColor(textColor: Int) {
        val current = _configState.value
        if (current.textColor != textColor) updateConfig(current.copy(textColor = textColor))
    }

    fun updateBgColor(bgColor: Int) {
        val current = _configState.value
        if (current.bgColor != bgColor) updateConfig(current.copy(bgColor = bgColor))
    }

    fun updateBgOpacity(bgOpacity: Int) {
        val current = _configState.value
        if (current.bgOpacity != bgOpacity) updateConfig(current.copy(bgOpacity = bgOpacity))
    }

    fun updateTextOpacity(textOpacity: Int) {
        val current = _configState.value
        if (current.textOpacity != textOpacity) updateConfig(current.copy(textOpacity = textOpacity))
    }

    fun updatePosition(positionX: Float, positionY: Float) {
        val current = _configState.value
        if (current.positionX != positionX || current.positionY != positionY) {
            updateConfig(current.copy(positionX = positionX, positionY = positionY))
        }
    }

    fun updateSelectedApps(selectedApps: List<String>) {
        val current = _configState.value
        if (current.selectedApps != selectedApps) updateConfig(current.copy(selectedApps = selectedApps))
    }

    private fun updateConfig(config: MindfulMessageConfig) {
        viewModelScope.launch {
            dataStoreManager.updateMindfulMessageConfig(config)
        }
    }
}
