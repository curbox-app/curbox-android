package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.uihider.UiHider
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.blockers.uihider.script.inputs
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.hardcoded.UIHIDER_PRESET_HINTS
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.hardcoded.isPresetUiHiderScript
import neth.iecal.curbox.hardcoded.needsPicks
import neth.iecal.curbox.hardcoded.packagesToRunIn
import neth.iecal.curbox.utils.DataStoreManager

/** A script as the list shows it. */
data class UiHiderScriptItem(
    val script: UiHiderScript,
    /** The apps it runs in, or what it is good for while it has none. */
    val subtitle: String,
    val icon: Drawable?,
    /** True when it can't work until the user picks something on its page. */
    val needsPicks: Boolean
)

data class UiHiderState(
    val isActive: Boolean,
    val anyAppPresets: List<UiHiderScriptItem>,
    val oneAppPresets: List<UiHiderScriptItem>,
    val ownScripts: List<UiHiderScriptItem>
)

class UiHiderViewModel(application: Application) : AndroidViewModel(application) {

    private val dataStoreManager = DataStoreManager(application)
    private val icons = HashMap<String, Drawable?>()

    /** Null until the settings are read. */
    val state: StateFlow<UiHiderState?> = dataStoreManager.settings
        .map { it.uiHiderConfig }
        .distinctUntilChanged()
        .map { config ->
            val (presets, own) = config.allScripts().partition { isPresetUiHiderScript(it.id) }
            val (anyApp, oneApp) = presets.partition { it.packageName.isEmpty() }
            UiHiderState(
                config.isActive,
                anyAppPresets = anyApp.map { item(it, config) },
                oneAppPresets = oneApp.map { item(it, config) },
                ownScripts = own.map { item(it, config) }
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setIsActive(isActive: Boolean) {
        viewModelScope.launch { dataStoreManager.updateUiHider(getApplication()) { it.copy(isActive = isActive) } }
    }

    fun setScriptEnabled(id: String, enabled: Boolean) {
        viewModelScope.launch {
            dataStoreManager.updateUiHider(getApplication()) { it.withScriptEnabled(id, enabled) }
        }
    }

    private fun item(script: UiHiderScript, config: UiHiderConfig): UiHiderScriptItem {
        val inputs = runCatching { Parser.parse(script.source).inputs() }.getOrDefault(emptyList())
        val picked = config.inputValues[script.id].orEmpty()
        val packages = script.packagesToRunIn(inputs, picked)
        val context = getApplication<Application>()
        val names = packages.take(MAX_APP_NAMES).map { packageName ->
            context.appName(packageName) ?: if (isPresetUiHiderScript(script.id) && packageName == script.packageName) {
                context.getString(R.string.ui_hider_not_installed)
            } else {
                packageName
            }
        }.joinToString(", ")
        val rest = packages.size - MAX_APP_NAMES
        val needsPicks = config.needsPicks(script)
        return UiHiderScriptItem(
            script,
            subtitle = when {
                needsPicks || packages.isEmpty() ->
                    context.getString(UIHIDER_PRESET_HINTS[script.id] ?: R.string.ui_hider_needs_picks)
                rest > 0 -> context.getString(R.string.waiting_and_more, names, rest)
                else -> names
            },
            icon = packages.firstOrNull()?.let(::iconOf),
            needsPicks = needsPicks
        )
    }

    private fun iconOf(packageName: String): Drawable? = icons.getOrPut(packageName) {
        runCatching { getApplication<Application>().packageManager.getApplicationIcon(packageName) }.getOrNull()
    }

    private companion object {
        const val MAX_APP_NAMES = 3
    }
}

/**
 * Every change is a transform applied inside DataStore's atomic read-modify-write, never a
 * whole-config snapshot from a ViewModel. The editor runs in its own activity with its own
 * ViewModel, so snapshot writes raced each other and dropped previously saved scripts.
 */
internal suspend fun DataStoreManager.updateUiHider(context: Context, transform: (UiHiderConfig) -> UiHiderConfig) {
    updateUiHiderConfig(transform)
    context.sendBroadcast(Intent(UiHider.INTENT_ACTION_REFRESH_UI_HIDER).setPackage(context.packageName))
}

internal fun UiHiderConfig.withScriptEnabled(id: String, enabled: Boolean): UiHiderConfig =
    if (isPresetUiHiderScript(id)) {
        copy(enabledPresetIds = if (enabled) (enabledPresetIds + id).distinct() else enabledPresetIds - id)
    } else {
        copy(scripts = scripts.map { if (it.id == id) it.copy(isEnabled = enabled) else it })
    }

/** Null when the app is not on this phone. */
internal fun Context.appName(packageName: String): String? = runCatching {
    packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
}.getOrNull()
