package neth.iecal.curbox.utils

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.services.BaseBlockingService
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Pauses blocked apps through Shizuku (`cmd package suspend`), so the launcher greys them out and
 * Android refuses to open them even while the accessibility service is not running.
 *
 * Each app is paused with its own dialog message. When the user taps a paused app, Android shows
 * that message in a dialog from the `android` package, and [suspendedPackageFor] maps it back to
 * the app so the service can show the normal warning screen instead.
 *
 * The packages Curbox paused are saved, so they can be unpaused after a restart. Suspensions stay
 * in place when the service stops; that is what keeps apps blocked while it is off.
 *
 * Android keeps a shell suspension even after Curbox is uninstalled, and Curbox cannot change
 * one without Shizuku. So the wanted apps are also written to wanted.txt in the external files
 * folder, which the `launcher_suspension_watchdog.sh` asset (a shell user process that outlives
 * Shizuku and Curbox) applies. The watchdog unpauses everything when Android deletes that folder
 * on uninstall, and when the phone shuts down.
 *
 * Once the Commitment Lock app is set up, apps are paused through it instead (see
 * [AntiUninstallBridge]). Android keeps those paused across restarts and the anti uninstall app unpauses
 * them when Curbox is uninstalled, so the watchdog is not needed. Their dialog is Android's own and
 * does not name the app, so [suspendedPackageFor] matches it to the icon the user just tapped.
 *
 * The Play Store build pauses apps only through the anti uninstall app. It has no Shizuku pausing
 * and no watchdog script, see `BuildConfig.SUPPORTS_SHIZUKU_SUSPENSION`.
 */
class LauncherSuspender {

    enum class Source { FOCUS_MODE, APP_BLOCKER }

    companion object {
        private const val TAG = "LauncherSuspender"
        private const val PREFS = "launcher_suspension"
        private const val KEY_SUSPENDED = "suspended_packages"
        private const val KEY_APPLIED_MESSAGES = "applied_dialog_messages"
        private const val KEY_OWNER_SUSPENDED = "owner_suspended_packages"
        private const val KEY_TURNED_ON_FOR_OWNER = "turned_on_for_device_owner"
        private const val SHIZUKU_MANAGER_PACKAGE = "moe.shizuku.privileged.api"
        private const val SYSTEM_DIALOG_PACKAGE = "android"
        private const val COMMANDS_PER_PROCESS = 50
        private const val WANTED_FILE = "wanted.txt"
        private const val WATCHDOG_SCRIPT = "launcher_suspension_watchdog.sh"
        private const val WATCHDOG_WAIT_MS = 4_000L
        private const val WATCHDOG_CHECK_INTERVAL_MS = 60_000L
        private const val SHUTDOWN_WAIT_MS = 8_000L
        private const val CLICK_TO_DIALOG_MS = 3_000L
    }

    private lateinit var service: BaseBlockingService
    private lateinit var prefs: SharedPreferences
    private lateinit var crashLogger: CrashLogger

    // One thread, so suspend and unsuspend commands never interleave.
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var settingsJob: Job? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val requested = ConcurrentHashMap<Source, Set<String>>()

    @Volatile
    var isEnabled = false
        private set

    /** Runs when the user turns the feature on, so features can send their current packages. */
    var onEnabled: (() -> Unit)? = null

    // dialog message -> package, for every package Curbox has paused.
    @Volatile
    private var dialogMessages: Map<String, String> = emptyMap()

    // app label -> package, for every package paused through the anti uninstall app.
    @Volatile
    private var ownerLabels: Map<String, String> = emptyMap()

    @Volatile
    private var settingsPackage: String? = null

    // The paused app whose icon was tapped last. Only touched on the main thread.
    private var clickedPackage: String? = null
    private var clickedAt = 0L

    @Volatile
    private var lastWatchdogCheck = Long.MIN_VALUE / 2

    // Retries changes that were waiting for Shizuku, and restarts the watchdog right away.
    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        lastWatchdogCheck = Long.MIN_VALUE / 2
        reconcile()
    }

    // The anti uninstall app gave or took back the right to pause apps. Anyone may send this, but
    // all it does is bring the paused apps in line again.
    private val delegationReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            reconcile()
        }
    }

    fun setup(service: BaseBlockingService) {
        this.service = service
        crashLogger = CrashLogger(service)
        prefs = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        runSafely {
            settingsPackage = settingsPackageName()
            dialogMessages = buildDialogMessages(savedPackages())
            if (AntiUninstallBridge.canPauseApps(service)) ownerLabels = buildLabels(ownerPackages())
        }
        ContextCompat.registerReceiver(
            service,
            shutdownReceiver,
            IntentFilter(Intent.ACTION_SHUTDOWN),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            service,
            delegationReceiver,
            IntentFilter(DevicePolicyManager.ACTION_APPLICATION_DELEGATION_SCOPES_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )

        settingsJob?.cancel()
        settingsJob = scope.launch {
            service.dataStoreManager.settings
                .map { it.isLauncherSuspensionEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    isEnabled = enabled
                    reconcile()
                    if (enabled) onEnabled?.invoke()
                }
        }
        Shizuku.addBinderReceivedListener(binderReceivedListener)
    }

    fun onDestroy() {
        if (!::service.isInitialized) return
        settingsJob?.cancel()
        scope.cancel()
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        service.unregisterReceiver(shutdownReceiver)
        service.unregisterReceiver(delegationReceiver)
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdown()
    }

    /**
     * Sets the packages one feature wants paused. The returned future completes once Android
     * has been updated, or straight away when Shizuku is not available.
     */
    fun setPackages(source: Source, packages: Set<String>): Future<*> {
        requested[source] = packages
        return reconcile()
    }

    /**
     * Returns the paused app whose dialog this event shows, or null. Cheap: reads only the event.
     * Call it with every event, since it also watches taps.
     */
    fun suspendedPackageFor(event: AccessibilityEvent): String? {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            rememberClick(event)
            return null
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return null
        val source = event.packageName?.toString() ?: return null
        if (source == SYSTEM_DIALOG_PACKAGE) {
            val messages = dialogMessages
            if (messages.isEmpty()) return null
            for (text in event.text) {
                messages[text?.toString()]?.let { return it }
            }
            return null
        }
        // Apps paused through the device owner show Android's admin dialog, which Settings draws.
        if (source != settingsPackage) return null
        val clicked = clickedPackage ?: return null
        clickedPackage = null
        return clicked.takeIf { SystemClock.uptimeMillis() - clickedAt < CLICK_TO_DIALOG_MS }
    }

    /** Remembers which app the user just tapped, if it is one paused through the device owner. */
    private fun rememberClick(event: AccessibilityEvent) {
        val labels = ownerLabels
        if (labels.isEmpty()) return
        // Tapping an app's name inside Settings opens its app info, not the dialog.
        if (event.packageName?.toString() == settingsPackage) {
            clickedPackage = null
            return
        }
        val texts = event.text.mapNotNull { it?.toString() } + listOfNotNull(event.contentDescription?.toString())
        clickedPackage = texts.firstNotNullOfOrNull { labels[it.trim()] }
        clickedAt = SystemClock.uptimeMillis()
    }

    /** Unpauses an app no feature blocks anymore, then opens it, since the user just tapped it. */
    fun releaseAndLaunch(packageName: String) {
        runSafely {
            val throughOwner = AntiUninstallBridge.canPauseApps(service)
            if (throughOwner) {
                AntiUninstallBridge.setPaused(service, listOf(packageName), false)
                saveOwnerPackages(ownerPackages() - packageName)
            }
            // With the device owner, only apps paused through Shizuku before it was set up are left.
            if (BuildConfig.SUPPORTS_SHIZUKU_SUSPENSION && (!throughOwner || packageName in savedPackages())) {
                if (AppSuspendHelper.isShizukuAvailable()) {
                    ShizukuRunner.executeCommandBlocking(unsuspendCommand(packageName))
                    savePackages(savedPackages() - packageName)
                } else {
                    // The watchdog unpauses it once wanted.txt no longer lists it.
                    if (!throughOwner) writeWantedFile(wantedPackages(), dialogMessages)
                    waitUntilUnsuspended(setOf(packageName))
                }
            }
            if (isSuspended(packageName)) return@runSafely
            mainHandler.post {
                try {
                    service.packageManager.getLaunchIntentForPackage(packageName)
                        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ?.let(service::startActivity)
                } catch (e: Exception) {
                    crashLogger.logNonFatalError(e)
                }
            }
        }
    }

    private fun wantedPackages(): Set<String> =
        if (isEnabled) safeToSuspend(requested.values.flatten().toSet()) else emptySet()

    private fun reconcile(): Future<*> = runSafely {
        val wanted = wantedPackages()
        if (AntiUninstallBridge.canPauseApps(service)) {
            turnOnForDeviceOwner()
            reconcileThroughDeviceOwner(wanted)
            return@runSafely
        }
        ownerLabels = emptyMap()
        // So the feature turns on again if the anti uninstall app is set up again later.
        if (prefs.getBoolean(KEY_TURNED_ON_FOR_OWNER, false)) {
            prefs.edit(commit = true) { remove(KEY_TURNED_ON_FOR_OWNER) }
        }
        if (!BuildConfig.SUPPORTS_SHIZUKU_SUSPENSION) {
            dialogMessages = emptyMap()
            return@runSafely
        }
        val saved = savedPackages()
        val messages = buildDialogMessages(saved + wanted)
        dialogMessages = messages
        // Written even without Shizuku: the watchdog applies it while Shizuku is stopped.
        writeWantedFile(wanted, messages)

        if (!AppSuspendHelper.isShizukuAvailable()) {
            // Callers may open an app right after this, so give the watchdog time to unpause it.
            waitUntilUnsuspended(saved - wanted)
            savePackages(saved.filterTo(mutableSetOf()) { it in wanted || isSuspended(it) })
            return@runSafely
        }
        ensureWatchdog()

        val toUnsuspend = saved - wanted
        if (toUnsuspend.isNotEmpty()) {
            if (!runCommands(toUnsuspend.map(::unsuspendCommand))) return@runSafely
        }

        val messageFor = messages.entries.associate { it.value to it.key }
        // An app paused with an older message (after an update or a language change) is paused
        // again, since its dialog would no longer be recognized. Checked against Android, since
        // the watchdog may have unpaused apps while Curbox was off.
        val applied = appliedMessages()
        val alreadyPaused = (saved - toUnsuspend).filterTo(mutableSetOf()) {
            applied[it] == messageFor[it] && isSuspended(it)
        }
        val toSuspend = wanted - alreadyPaused
        // Saved first, so an interrupted run can still be undone later.
        savePackages(wanted)
        val done = toSuspend.isEmpty() || runCommands(toSuspend.map { pkg ->
            "cmd package suspend --dialogMessage ${shellQuote(messageFor.getValue(pkg))} $pkg >/dev/null 2>&1"
        })
        if (done) saveAppliedMessages(wanted.associateWith { messageFor.getValue(it) })
    }

    /**
     * Turns the feature on the first time the anti uninstall app lets Curbox pause apps, since it
     * then needs no setup. Only once, so the user can still turn it off.
     */
    private fun turnOnForDeviceOwner() {
        if (prefs.getBoolean(KEY_TURNED_ON_FOR_OWNER, false)) return
        prefs.edit(commit = true) { putBoolean(KEY_TURNED_ON_FOR_OWNER, true) }
        if (isEnabled) return
        // The settings collector picks up the change and reconciles again.
        scope.launch { service.dataStoreManager.updateLauncherSuspensionEnabled(true) }
    }

    /** Pauses apps through the anti uninstall app, which Android keeps across restarts. */
    private fun reconcileThroughDeviceOwner(wanted: Set<String>) {
        // Apps paused through Shizuku before the device owner was set up. The watchdog unpauses
        // them once wanted.txt no longer lists them, or Shizuku does it right away.
        if (BuildConfig.SUPPORTS_SHIZUKU_SUSPENSION) {
            writeWantedFile(emptySet(), emptyMap())
            val shellPaused = savedPackages()
            if (shellPaused.isNotEmpty() && AppSuspendHelper.isShizukuAvailable() &&
                runCommands(shellPaused.map(::unsuspendCommand))
            ) {
                savePackages(emptySet())
            }
        }
        dialogMessages = buildDialogMessages(savedPackages())

        // With no record of what it paused (the first run, or after its data was cleared), every
        // app Curbox does not want paused is unpaused once. Only Curbox pauses apps this way.
        val paused = if (prefs.contains(KEY_OWNER_SUSPENDED)) ownerPackages() else launchablePackages()
        val stillPaused = AntiUninstallBridge.setPaused(service, paused - wanted, false)
            .filterTo(mutableSetOf(), ::isSuspended)
        // Saved first, so an interrupted run can still be undone later.
        saveOwnerPackages(wanted + stillPaused)
        val refused = AntiUninstallBridge.setPaused(service, wanted, true)
        ownerLabels = buildLabels(wanted - refused.toSet() + stillPaused)
    }

    private fun isSuspended(packageName: String): Boolean = try {
        val info = service.packageManager.getApplicationInfo(packageName, 0)
        info.flags and ApplicationInfo.FLAG_SUSPENDED != 0
    } catch (_: Exception) {
        false
    }

    private fun waitUntilUnsuspended(packages: Set<String>) {
        val deadline = SystemClock.uptimeMillis() + WATCHDOG_WAIT_MS
        while (packages.any(::isSuspended) && SystemClock.uptimeMillis() < deadline) {
            Thread.sleep(200)
        }
    }

    private fun watchdogDir(): File? = service.getExternalFilesDir(null)

    private fun writeWantedFile(wanted: Set<String>, messages: Map<String, String>) {
        val dir = watchdogDir() ?: return
        val messageFor = messages.entries.associate { it.value to it.key }
        val content = wanted.sorted().joinToString("") { pkg -> "$pkg\t${messageFor[pkg].orEmpty()}\n" }
        val target = File(dir, WANTED_FILE)
        if (target.exists() && target.readText() == content) return
        // Renamed into place so the watchdog never reads a half written file.
        val temp = File(dir, "$WANTED_FILE.tmp")
        temp.writeText(content)
        temp.renameTo(target)
    }

    /**
     * Starts the watchdog script as the shell user. It exits at once when one is already running,
     * so this is checked again now and then in case the watchdog was killed.
     */
    private fun ensureWatchdog() {
        val now = SystemClock.uptimeMillis()
        if (now - lastWatchdogCheck < WATCHDOG_CHECK_INTERVAL_MS) return
        if (!isEnabled && savedPackages().isEmpty()) return
        val dir = watchdogDir() ?: return
        val script = File(dir, WATCHDOG_SCRIPT)
        service.assets.open(WATCHDOG_SCRIPT).use { input ->
            val bytes = input.readBytes()
            // A running shell reads its script as it goes, so it is only rewritten when it changed.
            if (!script.exists() || !script.readBytes().contentEquals(bytes)) script.writeBytes(bytes)
        }
        val args = "${shellQuote(script.absolutePath)} ${service.packageName} ${shellQuote(dir.absolutePath)}"
        // Its own session, so it is not stopped together with Shizuku or this command.
        val started = ShizukuRunner.executeCommandBlocking(
            "(if command -v setsid >/dev/null; then setsid sh $args; else nohup sh $args; fi) " +
                "</dev/null >/dev/null 2>&1 &"
        )
        if (started) lastWatchdogCheck = now
    }

    /** Unpauses everything before the phone turns off, in case Shizuku does not run after it starts. */
    private fun releaseAllForShutdown() {
        if (!AppSuspendHelper.isShizukuAvailable()) return
        val saved = savedPackages()
        if (saved.isEmpty()) return
        if (runCommands(saved.map(::unsuspendCommand))) savePackages(emptySet())
    }

    private val shutdownReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val pendingResult = goAsync()
            val task = runSafely(::releaseAllForShutdown)
            Thread {
                try {
                    task.get(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS)
                } catch (_: Exception) {
                } finally {
                    pendingResult.finish()
                }
            }.start()
        }
    }

    private fun runSafely(block: () -> Unit): Future<*> {
        val task = FutureTask<Unit> {
            try {
                block()
            } catch (t: Throwable) {
                Log.e(TAG, "Launcher suspension failed", t)
                crashLogger.logNonFatalError(Exception(t))
            }
        }
        try {
            executor.execute(task)
        } catch (_: RejectedExecutionException) {
            // The service is shutting down; complete the future without doing anything.
            task.cancel(false)
        }
        return task
    }

    // Separate commands, because one uninstalled package fails a combined command.
    private fun runCommands(commands: List<String>): Boolean {
        return commands.chunked(COMMANDS_PER_PROCESS).all { chunk ->
            ShizukuRunner.executeCommandBlocking(chunk.joinToString("; "))
        }
    }

    private fun unsuspendCommand(packageName: String) =
        "cmd package unsuspend $packageName >/dev/null 2>&1"

    /** Only launchable apps, and never the apps the user needs to get back out of a block. */
    private fun safeToSuspend(packages: Set<String>): Set<String> {
        if (packages.isEmpty()) return emptySet()
        val packageManager = service.packageManager
        val launchable = launchablePackages()

        val protected = mutableSetOf(service.packageName, SHIZUKU_MANAGER_PACKAGE, "com.android.systemui")
        getDefaultLauncherPackageName(packageManager)?.let(protected::add)
        getCurrentKeyboardPackageName(service)?.let(protected::add)
        settingsPackageName()?.let(protected::add)
        // Android refuses to pause the device owner anyway. This keeps it from being asked.
        if (AntiUninstallBridge.isDeviceOwner(service)) protected += AntiUninstallBridge.PACKAGE
        try {
            service.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
                ?.let(protected::add)
        } catch (_: Exception) {
        }

        return packages.filterTo(mutableSetOf()) { it in launchable && it !in protected }
    }

    private fun launchablePackages(): Set<String> =
        service.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).mapTo(mutableSetOf()) { it.activityInfo.packageName }

    private fun settingsPackageName(): String? =
        service.packageManager.resolveActivity(Intent(Settings.ACTION_SETTINGS), 0)?.activityInfo?.packageName

    private fun appLabel(packageName: String): String = try {
        val packageManager = service.packageManager
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (_: Exception) {
        packageName
    }

    /**
     * Maps the names a launcher shows for each app back to it: the app's name and the names of its
     * home screen icons, which can differ. A name two apps share is left out.
     */
    private fun buildLabels(packages: Set<String>): Map<String, String> {
        if (packages.isEmpty()) return emptyMap()
        val packageManager = service.packageManager
        val owners = mutableMapOf<String, MutableSet<String>>()
        fun add(name: String, pkg: String) {
            owners.getOrPut(name.trim()) { mutableSetOf() } += pkg
        }
        packages.forEach { add(appLabel(it), it) }
        packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).filter { it.activityInfo.packageName in packages }
            .forEach { add(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
        return owners.filterValues { it.size == 1 }.mapValues { it.value.single() }
    }

    private fun buildDialogMessages(packages: Set<String>): Map<String, String> {
        val messages = mutableMapOf<String, String>()
        for (pkg in packages) {
            val label = appLabel(pkg)
            // Tabs and line breaks would break the watchdog's wanted.txt format.
            val safeLabel = label.replace(Regex("[\\t\\r\\n]+"), " ")
            var message = service.getString(R.string.launcher_suspension_dialog_message, safeLabel)
            // Two apps with the same name still need different messages.
            if (message in messages) message = "$message ($pkg)"
            messages[message] = pkg
        }
        return messages
    }

    private fun savedPackages(): Set<String> =
        prefs.getStringSet(KEY_SUSPENDED, emptySet())?.toSet() ?: emptySet()

    private fun savePackages(packages: Set<String>) {
        prefs.edit(commit = true) { putStringSet(KEY_SUSPENDED, packages) }
    }

    // Stored as "package<TAB>message". Neither holds a tab, see buildDialogMessages.
    private fun appliedMessages(): Map<String, String> =
        prefs.getStringSet(KEY_APPLIED_MESSAGES, emptySet()).orEmpty()
            .mapNotNull { line -> line.split('\t', limit = 2).takeIf { it.size == 2 } }
            .associate { it[0] to it[1] }

    private fun saveAppliedMessages(messages: Map<String, String>) {
        prefs.edit(commit = true) {
            putStringSet(KEY_APPLIED_MESSAGES, messages.mapTo(mutableSetOf()) { "${it.key}\t${it.value}" })
        }
    }

    private fun ownerPackages(): Set<String> =
        prefs.getStringSet(KEY_OWNER_SUSPENDED, emptySet())?.toSet() ?: emptySet()

    private fun saveOwnerPackages(packages: Set<String>) {
        prefs.edit(commit = true) { putStringSet(KEY_OWNER_SUSPENDED, packages) }
    }

    private fun shellQuote(text: String) = "'" + text.replace("'", "'\\''") + "'"
}
