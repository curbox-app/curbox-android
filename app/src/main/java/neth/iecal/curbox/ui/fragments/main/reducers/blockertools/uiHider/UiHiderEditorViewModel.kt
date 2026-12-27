package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.blockers.uihider.script.ScriptInput
import neth.iecal.curbox.blockers.uihider.script.inputs
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.hardcoded.isPresetUiHiderScript
import neth.iecal.curbox.utils.DataStoreManager

/**
 * Holds one script while its page is open. Picks for a preset save right away, like any other
 * setting. The user's own script saves as a whole, since its code and picks belong together.
 */
class UiHiderEditorViewModel(application: Application) : AndroidViewModel(application) {

    data class State(
        val script: UiHiderScript,
        val inputs: List<ScriptInput>,
        /** What the user picked, by variable name. */
        val picks: Map<String, List<String>>
    ) {
        val isPreset get() = isPresetUiHiderScript(script.id)

        fun valueOf(input: ScriptInput): List<String> = input.resolve(picks[input.name])

        fun missingInput(): ScriptInput? = inputs.find { it.isMissing(valueOf(it)) }
    }

    private val dataStoreManager = DataStoreManager(application)
    private var loadJob: Job? = null
    private var parseJob: Job? = null

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state

    /** Pass null to start a new script, which begins as [draft] if there is one. */
    fun load(id: String?, draft: UiHiderScript? = null) {
        if (loadJob != null) return
        loadJob = viewModelScope.launch {
            when {
                id == null -> {
                    val script = (draft ?: UiHiderScript()).copy(id = "uihider_${System.currentTimeMillis()}")
                    _state.value = State(script, parseInputs(script.source).orEmpty(), emptyMap())
                }
                isPresetUiHiderScript(id) -> dataStoreManager.liveAndRequested.collect { settings ->
                    val script = settings.live.uiHiderConfig.allScripts().first { it.id == id }
                    _state.value = stateOf(script, settings.requested.uiHiderConfig)
                }
                else -> {
                    val config = dataStoreManager.settingsForEditing.first().uiHiderConfig
                    val script = config.allScripts().find { it.id == id } ?: UiHiderScript(id = id)
                    _state.value = stateOf(script, config)
                }
            }
        }
    }

    private suspend fun stateOf(script: UiHiderScript, config: UiHiderConfig) =
        State(script, parseInputs(script.source).orEmpty(), config.inputValues[script.id].orEmpty())

    fun edit(change: (UiHiderScript) -> UiHiderScript) {
        val before = _state.value?.script ?: return
        _state.update { it?.copy(script = change(it.script)) }
        val source = _state.value?.script?.source ?: return
        if (source == before.source) return
        parseJob?.cancel()
        parseJob = viewModelScope.launch {
            delay(PARSE_DELAY_MS)
            // Half typed code can't be read, so the last variables stay until it can.
            val inputs = parseInputs(source) ?: return@launch
            _state.update { it?.copy(inputs = inputs) }
        }
    }

    fun pick(name: String, values: List<String>) {
        val state = _state.value ?: return
        val input = state.inputs.find { it.name == name } ?: return
        if (state.valueOf(input) == values) return
        val changed = state.copy(picks = state.picks + (name to values))
        _state.value = changed
        if (state.isPreset) saveNow { it.withPicks(changed) }
    }

    fun setPresetEnabled(enabled: Boolean) {
        val id = _state.value?.script?.id ?: return
        saveNow { it.withScriptEnabled(id, enabled) }
    }

    /** The problem with the script as it is now, or null when it can be read. */
    fun validate(): String? = try {
        val inputs = Parser.parse(_state.value?.script?.source.orEmpty()).inputs()
        _state.update { it?.copy(inputs = inputs) }
        null
    } catch (e: Exception) {
        e.message ?: "Invalid script"
    }

    suspend fun isUiHiderOn(): Boolean = dataStoreManager.settingsForEditing.first().uiHiderConfig.isActive

    /** [turnOn] also turns on the UI hider, without which no script runs. */
    suspend fun saveScript(turnOn: Boolean = false) {
        val state = _state.value ?: return
        val script = state.script
        dataStoreManager.updateUiHider(getApplication()) { config ->
            val scripts = if (config.scripts.any { it.id == script.id }) {
                // The list can turn it on or off while this page is open.
                config.scripts.map { if (it.id == script.id) script.copy(isEnabled = it.isEnabled) else it }
            } else {
                config.scripts + script
            }
            config.copy(scripts = scripts, isActive = config.isActive || turnOn).withPicks(state)
        }
    }

    suspend fun deleteScript() {
        val id = _state.value?.script?.id ?: return
        dataStoreManager.updateUiHider(getApplication()) { config ->
            config.copy(scripts = config.scripts.filterNot { it.id == id }, inputValues = config.inputValues - id)
        }
    }

    /** Apps that can be opened, by name, to help fill in a script's app. */
    suspend fun installedApps(): List<AppSuggestion> = withContext(Dispatchers.IO) {
        val packageManager = getApplication<Application>().packageManager
        packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .distinctBy { it.activityInfo.packageName }
            .map { AppSuggestion(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .sortedBy { it.name.lowercase() }
    }

    // The user may leave the page right after picking, which must not lose the pick.
    private fun saveNow(transform: (UiHiderConfig) -> UiHiderConfig) {
        viewModelScope.launch {
            withContext(NonCancellable) { dataStoreManager.updateUiHider(getApplication(), transform) }
        }
    }

    /** Only keeps picks that differ from the default, so a preset's better default reaches everyone else. */
    private fun UiHiderConfig.withPicks(state: State): UiHiderConfig {
        val picks = state.inputs
            .associate { it.name to state.valueOf(it) }
            .filter { (name, values) -> state.inputs.first { it.name == name }.default != values }
        val id = state.script.id
        return copy(inputValues = if (picks.isEmpty()) inputValues - id else inputValues + (id to picks))
    }

    private suspend fun parseInputs(source: String): List<ScriptInput>? = withContext(Dispatchers.Default) {
        runCatching { Parser.parse(source).inputs() }.getOrNull()
    }

    private companion object {
        const val PARSE_DELAY_MS = 300L
    }
}
