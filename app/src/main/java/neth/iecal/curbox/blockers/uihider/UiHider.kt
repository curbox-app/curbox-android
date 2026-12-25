package neth.iecal.curbox.blockers.uihider

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Context.RECEIVER_EXPORTED
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.blockers.BaseBlocker
import neth.iecal.curbox.blockers.uihider.script.Budget
import neth.iecal.curbox.blockers.uihider.script.Interpreter
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.blockers.uihider.script.ScriptError
import neth.iecal.curbox.blockers.uihider.script.Stmt
import neth.iecal.curbox.blockers.uihider.script.inputs
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.runningFocusGroup
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.hardcoded.packagesToRunIn
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.utils.AntiUninstallBridge
import java.time.LocalDate
import java.util.Calendar

/**
 * Advanced, scriptable view hider. Each script is bound to an app, or to the apps the user picked
 * for one of its variables, and runs in the background only while one of them is foreground. Scripts
 * read the accessibility tree, compute geometry, and draw overlays / press back / press home.
 *
 * Robustness: every run is sandboxed with a [Budget] and wrapped in try/catch so a faulty or
 * runaway script can never crash or hang the accessibility service.
 */
class UiHider : BaseBlocker() {

    companion object {
        const val INTENT_ACTION_REFRESH_UI_HIDER = "neth.iecal.curbox.refresh.uihider"
        /** How long the worker is left to other features after each run. */
        private const val REST_BETWEEN_RUNS_MS = 80L
        /** Enough to read a whole feed on a slow phone. */
        private const val RUN_BUDGET_MS = 150L
        private const val MINUTE_MS = 60_000L
        private val SETTLE_RETRY_DELAYS_MS = longArrayOf(200L, 500L, 1_000L, 2_000L)
    }

    private lateinit var service: BaseBlockingService
    private lateinit var overlay: UiHiderOverlayManager
    private var store: ScriptStore? = null

    private var config = UiHiderConfig()
    private var blockerScope: CoroutineScope? = null
    private var settingsJob: Job? = null
    private var settleRetryJob: Job? = null
    private var trailingRunJob: Job? = null

    @Volatile private var scriptsByPackage: Map<String, List<CompiledScript>> = emptyMap()

    @Volatile private var lastPackage = ""
    @Volatile private var lastRunEndedAt = 0L
    @Volatile private var skippedEvent: EventContext? = null
    @Volatile private var scrolledPackage: String? = null

    // Last overlay set handed to the manager; lets us skip re-posting an identical frame.
    @Volatile private var lastCommands: List<DrawCommand> = emptyList()

    private class CompiledScript(
        val id: String,
        val program: List<Stmt>,
        val inputs: Map<String, List<String>>
    )

    private data class EventContext(
        val type: String,
        val packageName: String,
        val text: String?,
        val className: String?
    )

    fun setupBlocker(service: BaseBlockingService) {
        this.service = service
        overlay = UiHiderOverlayManager(service)
        if (store == null) store = ScriptStore(java.io.File(service.filesDir, "uihider_store.json"))

        blockerScope?.cancel()
        val errorHandler = CoroutineExceptionHandler { _, error ->
            Log.e("UiHider", "Background work failed", error)
            CrashLogger(service).logNonFatalError(Exception(error))
        }
        blockerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + errorHandler)
        settingsJob = blockerScope?.launch(Dispatchers.IO) {
            // Most settings changes have nothing to do with scripts, so don't parse them all again.
            service.dataStoreManager.settings
                .map { it.uiHiderConfig to it.runningFocusGroup()?.uiHiderScriptIds.orEmpty() }
                .distinctUntilChanged()
                .collectLatest { (ownConfig, focusScriptIds) ->
                    config = withFocusScripts(ownConfig, focusScriptIds)
                    recompile()
                }
        }
        blockerScope?.launch { runEveryMinute() }
    }

    /** Scripts can depend on the time, and a screen that stays still sends no events. */
    private suspend fun runEveryMinute() {
        while (true) {
            delay(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS)
            if (scriptsFor(lastPackage).isNotEmpty()) runScripts(contentEvent(lastPackage))
        }
    }

    /**
     * Turns on the rules a running focus session asks for. When the UI hider itself is off,
     * only those rules run, so the user's other rules stay off.
     */
    private fun withFocusScripts(config: UiHiderConfig, focusScriptIds: Set<String>): UiHiderConfig {
        if (focusScriptIds.isEmpty()) return config
        val keepOwnRules = config.isActive
        return config.copy(
            isActive = true,
            scripts = config.scripts.map {
                it.copy(isEnabled = it.id in focusScriptIds || (keepOwnRules && it.isEnabled))
            },
            enabledPresetIds = focusScriptIds.toList() + if (keepOwnRules) config.enabledPresetIds else emptyList()
        )
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun setupReceivers() {
        val filter = IntentFilter(INTENT_ACTION_REFRESH_UI_HIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            service.registerReceiver(refreshReceiver, filter, RECEIVER_EXPORTED)
        } else {
            service.registerReceiver(refreshReceiver, filter)
        }
    }

    fun removeReceivers() {
        try { service.unregisterReceiver(refreshReceiver) } catch (_: Exception) {}
        settingsJob?.cancel()
        settleRetryJob?.cancel()
        trailingRunJob?.cancel()
        blockerScope?.cancel()
        blockerScope = null
        clearOverlays()
        store?.close()
        store = null
    }

    private fun recompile() {
        val newMap = HashMap<String, MutableList<CompiledScript>>()
        if (config.isActive) {
            for (script in config.allScripts()) {
                if (!script.isEnabled || script.source.isBlank()) continue
                try {
                    val program = Parser.parse(script.source)
                    val inputs = program.inputs()
                    val picked = config.inputValues[script.id].orEmpty()
                    val compiled = CompiledScript(script.id.ifEmpty { script.packageName }, program, picked)
                    for (packageName in script.packagesToRunIn(inputs, picked)) {
                        newMap.getOrPut(packageName) { ArrayList() }.add(compiled)
                    }
                } catch (e: Throwable) {
                    Log.w("UiHider", "Compile error in '${script.label}': ${e.message}")
                }
            }
        }
        scriptsByPackage = newMap
        if (lastPackage !in newMap) clearAfterRun()
        if (config.isActive) scheduleCurrentWindowRetries()
    }

    /**
     * Cheap enough for every event as it arrives. The worker only gets the newest event, so a scroll
     * is mostly gone by the time scripts run.
     */
    fun noteScroll(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED) return
        // A list also reports a scroll when it first fills up, and so does a row that moves sideways.
        val movedUpOrDown = Build.VERSION.SDK_INT < Build.VERSION_CODES.P || event.scrollDeltaY != 0
        if (movedUpOrDown) scrolledPackage = event.packageName?.toString()
    }

    fun doUiHiderCheck(event: AccessibilityEvent?) {
        if (event == null || !config.isActive) return
        val pkg = event.packageName?.toString() ?: return
        if (scriptsFor(pkg).isEmpty()) {
            if (lastPackage != pkg) onOtherPackage(pkg)
            return
        }
        val packageChanged = lastPackage != pkg
        lastPackage = pkg

        val eventContext = EventContext(
            type = eventTypeName(event.eventType),
            packageName = pkg,
            text = event.text.joinToString(" ").takeIf { it.isNotEmpty() },
            className = event.className?.toString()
        )
        val isWindowChange = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val waitMs = REST_BETWEEN_RUNS_MS - (SystemClock.uptimeMillis() - lastRunEndedAt)
        if (isWindowChange || waitMs <= 0) runScripts(eventContext) else scheduleTrailingRun(eventContext, waitMs)
        if (packageChanged || isWindowChange) scheduleSettleRetries(eventContext)
    }

    /** Never covers Curbox or Commitment Lock, so the user can always get back to their settings. */
    private fun scriptsFor(pkg: String): List<CompiledScript> {
        val scripts = scriptsByPackage[pkg] ?: return emptyList()
        val isOwnApp = pkg == service.packageName || AntiUninstallBridge.isCommitmentLock(service, pkg)
        return if (isOwnApp) emptyList() else scripts
    }

    /**
     * Keyboards, notifications, and Curbox's own overlays send events while the app under them is
     * still in front, and clearing then would show what the user hid. The retries clear it if the
     * app does turn out to be gone.
     */
    private fun onOtherPackage(pkg: String) {
        val active = activePackage()
        if (active != null && scriptsFor(active).isNotEmpty()) {
            val mayBeOutdated = active != lastPackage || lastCommands.isNotEmpty()
            if (mayBeOutdated && settleRetryJob?.isActive != true) scheduleSettleRetries(contentEvent(active))
            return
        }
        clearOverlays()
        lastPackage = pkg
    }

    /** Runs once more after a burst of events, so overlays end up where the last scroll left the screen. */
    private fun scheduleTrailingRun(event: EventContext, waitMs: Long) {
        skippedEvent = event
        if (trailingRunJob?.isActive == true) return
        trailingRunJob = blockerScope?.launch {
            delay(waitMs)
            runScripts(skippedEvent ?: event)
        }
    }

    /**
     * Runs the scripts of the app in front, which may not be the one that sent [latestEvent]. The app
     * the user just left can send its last events after the new one has opened and gone still.
     */
    @Synchronized
    private fun runScripts(latestEvent: EventContext) {
        val store = store ?: return
        val root = activeRoot() ?: return
        try {
            val pkg = root.packageName?.toString() ?: return
            val scripts = scriptsFor(pkg)
            if (scripts.isEmpty()) {
                if (lastCommands.isNotEmpty()) clearOverlays()
                return
            }
            lastPackage = pkg
            val event = if (latestEvent.packageName == pkg) latestEvent else contentEvent(pkg)

            val commands = ArrayList<DrawCommand>()
            val hasScrolled = scrolledPackage == pkg
            scrolledPackage = null
            val globals = buildGlobals(event, hasScrolled)
            for (compiled in scripts) {
                val budget = Budget(timeBudgetMs = RUN_BUDGET_MS)
                val runtime = UiHiderRuntime(service, root, budget, globals, compiled.id, store, compiled.inputs)
                try {
                    Interpreter(runtime, budget).run(compiled.program)
                    for (cmd in runtime.drawCommands) {
                        commands.add(cmd.copy(key = "${compiled.id}::${cmd.key}"))
                    }
                } catch (e: ScriptError) {
                    Log.w("UiHider", "Runtime error in script '${compiled.id}': ${e.message}")
                } finally {
                    if (runtime.output.isNotEmpty()) {
                        Log.i("UiHider", "[${compiled.id}] ${runtime.output.toString().trimEnd()}")
                    }
                    runtime.finish()
                }
            }
            if (commands != lastCommands) {
                overlay.apply(commands)
                lastCommands = commands
            }
        } catch (t: Throwable) {
            Log.e("UiHider", "Error running scripts", t)
        } finally {
            lastRunEndedAt = SystemClock.uptimeMillis()
            @Suppress("DEPRECATION") root.recycle()
        }
    }

    private fun scheduleCurrentWindowRetries() {
        val pkg = activePackage() ?: return
        if (scriptsFor(pkg).isNotEmpty()) scheduleSettleRetries(contentEvent(pkg))
    }

    private fun activeRoot(): AccessibilityNodeInfo? = try {
        service.rootInActiveWindow
    } catch (t: Throwable) {
        Log.e("UiHider", "Error reading the active window", t)
        null
    }

    private fun activePackage(): String? {
        val root = activeRoot() ?: return null
        return try {
            root.packageName?.toString()
        } finally {
            @Suppress("DEPRECATION") root.recycle()
        }
    }

    private fun contentEvent(pkg: String) = EventContext("content", pkg, text = null, className = null)

    private fun scheduleSettleRetries(event: EventContext) {
        settleRetryJob?.cancel()
        settleRetryJob = blockerScope?.launch {
            for (delayMs in SETTLE_RETRY_DELAYS_MS) {
                delay(delayMs)
                runScripts(event)
            }
        }
    }

    /**
     * Waits for a run that is under way, which could otherwise draw its covers again right after
     * they were cleared. Never call this on the main thread.
     */
    @Synchronized
    private fun clearAfterRun() = clearOverlays()

    /** Remove all overlays and invalidate the dedupe cache so the next run re-applies cleanly. */
    private fun clearOverlays() {
        overlay.clearAll()
        lastCommands = emptyList()
    }

    private fun buildGlobals(event: EventContext, hasScrolled: Boolean): Map<String, Any?> {
        // Read on every run, since turning the phone swaps the two.
        val metrics = service.resources.displayMetrics
        val now = Calendar.getInstance()
        val hour = now.get(Calendar.HOUR_OF_DAY)
        val minute = now.get(Calendar.MINUTE)
        return mapOf(
            "app" to event.packageName,
            "screen" to mapOf(
                "width" to metrics.widthPixels.toDouble(),
                "height" to metrics.heightPixels.toDouble()
            ),
            "event" to mapOf(
                "type" to event.type,
                "package" to event.packageName,
                "text" to event.text,
                "class" to event.className,
                // True when the app scrolled up or down since the last run, even if this event is about something else.
                "scrolled" to hasScrolled
            ),
            "now" to mapOf(
                "hour" to hour.toDouble(),
                "minute" to minute.toDouble(),
                // Goes up by one each midnight, so a script can tell a new day.
                "day" to LocalDate.now().toEpochDay().toDouble(),
                // Minutes after midnight, the same as a time input.
                "minutes" to (hour * 60 + minute).toDouble()
            )
        )
    }

    private fun eventTypeName(type: Int): String = when (type) {
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "window_state"
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "content"
        AccessibilityEvent.TYPE_VIEW_SCROLLED -> "scrolled"
        AccessibilityEvent.TYPE_VIEW_CLICKED -> "clicked"
        AccessibilityEvent.TYPE_VIEW_SELECTED -> "selected"
        else -> "other"
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == INTENT_ACTION_REFRESH_UI_HIDER) {
                blockerScope?.launch {
                    clearAfterRun()
                    scheduleCurrentWindowRetries()
                }
            }
        }
    }
}
