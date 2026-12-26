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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Advanced, scriptable view hider. Each script is bound to an app, or to the apps the user picked
 * for one of its variables, and runs in the background only while one of them is foreground. Scripts
 * read the accessibility tree, compute geometry, and draw overlays / press back / press home.
 *
 * Speed: events only wake a worker of its own, which reads the screen as it is by then. Android
 * reports scrolls and new content up to 100 ms late, so the worker also keeps looking by itself
 * while things move, and less and less often once they stop. See [watchScreen].
 *
 * Robustness: every run is sandboxed with a [Budget] and wrapped in try/catch so a faulty or
 * runaway script can never crash or hang the accessibility service.
 */
class UiHider : BaseBlocker() {

    companion object {
        const val INTENT_ACTION_REFRESH_UI_HIDER = "neth.iecal.curbox.refresh.uihider"
        /**
         * The app in front answers scripts on its main thread, so after each run it gets as long as
         * the run took to do its own work, within these limits.
         */
        private const val MIN_REST_MS = 16L
        private const val MAX_REST_MS = 80L
        /** The longest wait before another look at a screen that stopped changing. */
        private const val LAST_LOOK_MS = 1_024L
        /** Enough to read a whole feed on a slow phone. */
        private const val RUN_BUDGET_MS = 150L
        private const val MINUTE_MS = 60_000L
    }

    private lateinit var service: BaseBlockingService
    private lateinit var overlay: UiHiderOverlayManager
    private var store: ScriptStore? = null

    private var config = UiHiderConfig()
    private var blockerScope: CoroutineScope? = null
    private var settingsJob: Job? = null

    @Volatile private var scriptsByPackage: Map<String, List<CompiledScript>> = emptyMap()

    @Volatile private var lastPackage = ""
    @Volatile private var scrolledPackage: String? = null

    /** Only for [onEvent], which always runs on the main thread. */
    private var lastEventPackage = ""

    /** One waiting signal is enough, since a run reads the screen as it is by then. */
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)
    private val newestEvent = AtomicReference<EventContext?>()
    private val keepLooking = AtomicBoolean()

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
    ) {
        val isWindowChange get() = type == "window_state"
    }

    fun setupBlocker(service: BaseBlockingService) {
        this.service = service
        if (::overlay.isInitialized) overlay.close()
        overlay = UiHiderOverlayManager(service)
        lastCommands = emptyList()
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
        blockerScope?.launch { watchScreen() }
        blockerScope?.launch { runEveryMinute() }
    }

    /** Scripts can depend on the time, and a screen that stays still sends no events. */
    private suspend fun runEveryMinute() {
        while (true) {
            delay(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS)
            if (scriptsFor(lastPackage).isNotEmpty()) wakeUp.trySend(Unit)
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
        blockerScope?.cancel()
        blockerScope = null
        if (::overlay.isInitialized) overlay.close()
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
        if (config.isActive) lookAgain()
    }

    /** Cheap enough to run inline for every event, so the worker starts right away. */
    fun onEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        // Another app's event only matters while covers may have to go.
        if (scriptsFor(pkg).isEmpty() && scriptsFor(lastPackage).isEmpty()) return

        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && hasMovedUpOrDown(event)) scrolledPackage = pkg

        val newest = EventContext(
            type = eventTypeName(event.eventType),
            packageName = pkg,
            text = event.text.joinToString(" ").takeIf { it.isNotEmpty() },
            className = event.className?.toString()
        )
        // A window change is told only once, so the events right behind it must not replace it.
        newestEvent.updateAndGet { waiting ->
            if (waiting?.isWindowChange == true && !newest.isWindowChange) waiting else newest
        }
        // Videos and clocks change their content all the time without moving anything a script covers.
        val isOnlyContent = event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        if (!isOnlyContent || pkg != lastEventPackage) keepLooking.set(true)
        lastEventPackage = pkg
        wakeUp.trySend(Unit)
    }

    /** A list also reports a scroll when it first fills up, and so does a row that moves sideways. */
    private fun hasMovedUpOrDown(event: AccessibilityEvent): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.P || event.scrollDeltaY != 0

    private fun lookAgain() {
        keepLooking.set(true)
        wakeUp.trySend(Unit)
    }

    /**
     * Runs the scripts as soon as something happens. After that it keeps looking without an event:
     * right away while covers change, then after longer and longer waits until the screen is still.
     */
    private suspend fun watchScreen() {
        var event: EventContext? = null
        var nextLookMs: Long? = null
        while (true) {
            val waitMs = nextLookMs
            if (waitMs == null) wakeUp.receive() else withTimeoutOrNull(waitMs) { wakeUp.receive() }
            // This look also answers a signal that came in while the worker was resting.
            wakeUp.tryReceive()

            val newest = newestEvent.getAndSet(null)
            // A new screen is often still loading, so scripts hear about it again on later looks.
            event = newest ?: event?.takeIf { it.isWindowChange && nextLookMs != null }

            val startedAt = SystemClock.uptimeMillis()
            val hasChanged = try {
                runScripts(event, isFollowUp = newest == null)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.e("UiHider", "Error running scripts", t)
                CrashLogger(service).logNonFatalError(Exception(t))
                false
            }
            delay((SystemClock.uptimeMillis() - startedAt).coerceIn(MIN_REST_MS, MAX_REST_MS))

            nextLookMs = when {
                keepLooking.getAndSet(false) || hasChanged -> 0L
                newest != null -> nextLookMs
                else -> nextLookMs?.let { maxOf(it * 2, MIN_REST_MS) }?.takeIf { it <= LAST_LOOK_MS }
            }
        }
    }

    /** Never covers Curbox or Commitment Lock, so the user can always get back to their settings. */
    private fun scriptsFor(pkg: String): List<CompiledScript> {
        val scripts = scriptsByPackage[pkg] ?: return emptyList()
        val isOwnApp = pkg == service.packageName || AntiUninstallBridge.isCommitmentLock(service, pkg)
        return if (isOwnApp) emptyList() else scripts
    }

    /**
     * Runs the scripts of the app in front, which may not be the one that sent [latestEvent]. The app
     * the user just left can send its last events after the new one has opened and gone still.
     * Returns whether the covers changed.
     */
    @Synchronized
    private fun runScripts(latestEvent: EventContext?, isFollowUp: Boolean): Boolean {
        val store = store ?: return false
        // Android only forgets the nodes it handed out before when an event tells it to.
        if (isFollowUp && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
        val root = activeRoot()
        if (root == null) {
            // Between two apps. Once another app shows up, the covers have nothing left to cover.
            val hasLeft = latestEvent != null && scriptsFor(latestEvent.packageName).isEmpty()
            return hasLeft && clearOverlays()
        }
        try {
            val pkg = root.packageName?.toString() ?: return false
            val hasOpened = lastPackage != pkg
            lastPackage = pkg
            val scripts = scriptsFor(pkg)
            // Keyboards, notifications, and Curbox's own overlays send events too, but the app under
            // them is still the one in front, so its covers stay.
            if (scripts.isEmpty()) return clearOverlays()
            if (hasOpened) overlay.prepare()
            val event = latestEvent?.takeIf { it.packageName == pkg } ?: contentEvent(pkg)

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
            if (commands == lastCommands) return false
            overlay.apply(commands)
            lastCommands = commands
            return true
        } finally {
            @Suppress("DEPRECATION") root.recycle()
        }
    }

    private fun activeRoot(): AccessibilityNodeInfo? = try {
        service.rootInActiveWindow
    } catch (t: Throwable) {
        Log.e("UiHider", "Error reading the active window", t)
        null
    }

    private fun contentEvent(pkg: String) = EventContext("content", pkg, text = null, className = null)

    /**
     * Waits for a run that is under way, which could otherwise draw its covers again right after
     * they were cleared. Never call this on the main thread.
     */
    @Synchronized
    private fun clearAfterRun() {
        clearOverlays()
    }

    /**
     * Remove all overlays and invalidate the dedupe cache so the next run re-applies cleanly.
     * Returns whether there were any.
     */
    private fun clearOverlays(): Boolean {
        if (lastCommands.isEmpty()) return false
        overlay.clearAll()
        lastCommands = emptyList()
        return true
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
                    lookAgain()
                }
            }
        }
    }
}
