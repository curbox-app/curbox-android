package neth.iecal.curbox.blockers

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.google.gson.Gson
import kotlinx.coroutines.withContext
import neth.iecal.curbox.Constants
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.BlockEventEntity
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.FocusBlockMode
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.PomodoroPhase
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.hardcoded.URL_BAR_ID_LIST
import neth.iecal.curbox.receivers.FocusAlarmReceiver
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.ui.activity.WarningActivity
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.AppSuspendHelper
import neth.iecal.curbox.utils.CompiledKeywords
import neth.iecal.curbox.utils.FocusSessions
import neth.iecal.curbox.utils.LauncherSuspender
import neth.iecal.curbox.utils.TimerNotification
import neth.iecal.curbox.utils.getCurrentKeyboardPackageName
import neth.iecal.curbox.utils.getDefaultLauncherPackageName

class FocusModeBlocker : BaseBlocker() {

    private data class ManualFocusModeData(
        val focusGroupData: ManualFocusGroup,
        val endTimeInMillis: Long
    )

    companion object {
        private const val TIMER_NOTIFICATION_ID = 1002
        const val INTENT_ACTION_REFRESH_FOCUS_MODE = "neth.iecal.curbox.refresh.focus_mode"
        const val INTENT_ACTION_UNSUSPEND_ALL = "neth.iecal.curbox.unsuspend_all_apps"
        private const val FIRST_RETRY_MS = 5_000L
        private const val MAX_RETRY_MS = 5 * 60_000L
        private val FOCUS_WARNING_CONFIG = AppBlockerWarningScreenConfig(message = emptyList(), isProceedDisabled = true)
    }

    @Volatile private var focusModeData: ManualFocusModeData? = null
    private var lastPackage = ""
    private var lastBlockTime = 0L
    private var lastWebsiteCheckTime = 0L
    private lateinit var service: AppBlockerService
    private lateinit var notificationManager: TimerNotification
    private lateinit var crashLogger: CrashLogger
    private val keywordBlocker = KeywordBlocker()
    private var focusKeywordsPatterns = CompiledKeywords.EMPTY
    private val blockerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val warningHandler = Handler(Looper.getMainLooper())

    @Volatile private var essentialPackages: Set<String> = emptySet()

    @Volatile private var isDndRequested = false

    private var settingsJob: Job? = null

    // Counts up to make followFocus look at the session again.
    private val wakeUps = MutableStateFlow(0)

    // Android needs no permission for an exact alarm that only a running app hears. It can't ring
    // in deep sleep, which FocusAlarmReceiver covers.
    private val endAlarm = AlarmManager.OnAlarmListener {
        FocusAlarmReceiver.keepAwake(service)
        wakeUp()
    }

    @Synchronized
    private fun updateSuspendedPackages(serviceContext: Context) {
        val newSuspendedPackages = mutableSetOf<String>()
        var shouldDndBeOn = false
        focusModeData?.focusGroupData?.let { group ->
            if (group.autoTurnOnDnd) shouldDndBeOn = true
            newSuspendedPackages.addAll(
                AppSuspendHelper.getPackagesToSuspend(serviceContext, group.blockMode, group.packages, essentialPackages)
            )
        }

        service.launcherSuspender.setPackages(LauncherSuspender.Source.FOCUS_MODE, newSuspendedPackages)

        if (isDndRequested != shouldDndBeOn) {
            isDndRequested = shouldDndBeOn
            service.syncDndState()
        }
    }

    fun isDndRequested(): Boolean = isDndRequested

    private fun wakeUp() = wakeUps.update { it + 1 }

    /**
     * Applies the running session and waits for its end, over and over. Everything about the session
     * happens in here, one at a time, so an outdated change can never undo a newer one. An error
     * must not end it, since nobody would then end the session or start the next Pomodoro round.
     */
    private suspend fun followFocus() {
        var retryMs = FIRST_RETRY_MS
        while (true) {
            try {
                combine(service.dataStoreManager.settings, wakeUps) { settings, _ -> settings }
                    .collectLatest { settings ->
                        applySettings(settings)
                        retryMs = FIRST_RETRY_MS
                        endWhenDue(settings)
                    }
            } catch (t: Throwable) {
                currentCoroutineContext().ensureActive()
                report("follow the session", t)
            }
            delay(retryMs)
            retryMs = (retryMs * 2).coerceAtMost(MAX_RETRY_MS)
        }
    }

    /** Ends the session or Pomodoro phase in time, and keeps trying until it worked. The change it makes cancels it. */
    private suspend fun endWhenDue(settings: Settings) {
        val (groupId, endTimeInMillis) = settings.activeManualFocusGroupId
        if (groupId == null) return
        val isGroupGone = settings.manualFocusGroups.none { it.groupId == groupId }
        var retryMs = FIRST_RETRY_MS
        while (true) {
            val left = endTimeInMillis - System.currentTimeMillis()
            if (left > 0 && !isGroupGone && !service.dataStoreManager.isFocusClockOff(settings)) {
                delay(left)
                continue
            }
            contained("end the session") { FocusSessions.check(service) }
            delay(retryMs)
            retryMs = (retryMs * 2).coerceAtMost(MAX_RETRY_MS)
        }
    }

    /** Keeps one failing step from stopping the steps after it. */
    private inline fun contained(step: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            report(step, t)
        }
    }

    private fun report(step: String, error: Throwable) {
        Log.e("FocusMode", "Focus mode could not $step", error)
        crashLogger.logNonFatalError(Exception("Focus mode could not $step", error))
    }

    private fun CoroutineScope.launchSafely(step: String, block: suspend () -> Unit): Job =
        launch { contained(step) { block() } }

    fun doFocusModeCheck(event: AccessibilityEvent?) {
        val packageName = event?.let(service.webAppResolver::appPackageOf) ?: return
        if (packageName == service.packageName) return
        if (!service.isDelayOver(1000)) return

        val currentFocusModeData = focusModeData ?: return
        if (currentFocusModeData.endTimeInMillis <= System.currentTimeMillis()) return

        val isNewApp = lastPackage != packageName
        lastPackage = packageName
        // A blocked app can reopen itself on top of the warning without another app in between.
        if (isAppBlocked(currentFocusModeData.focusGroupData, packageName) &&
            (isNewApp || service.activeAppPackage() == packageName)
        ) {
            service.pressHome()
            showBlockedScreen(packageName, isPressHome = true)
            Log.d("focus mode","home pressed $packageName")
            return
        }

        if (currentFocusModeData.focusGroupData.keywords.isNotEmpty() &&
            URL_BAR_ID_LIST.containsKey(packageName)) {

            val now = System.currentTimeMillis()
            // Throttle website checks to every 400ms within the same app to preserve performance
            if (now - lastWebsiteCheckTime > 400) {
                lastWebsiteCheckTime = now
                if (keywordBlocker.isFocusWebsiteBlocked(packageName, focusKeywordsPatterns, currentFocusModeData.focusGroupData.blockMode)) {
                    if (now - lastBlockTime > 1500) {
                        service.pressBack()
                        showBlockedScreen(packageName, isPressHome = false)
                        Log.d("focus mode","back pressed")
                        lastBlockTime = now
                    }
                }
            }
        }
    }

    private fun isAppBlocked(group: ManualFocusGroup, packageName: String): Boolean =
        when (group.blockMode) {
            FocusBlockMode.BLOCK_SELECTED -> group.packages.contains(packageName)
            FocusBlockMode.BLOCK_ALL_EXCEPT_SELECTED -> !group.packages.contains(packageName)
        } && !AntiUninstallBridge.isCommitmentLock(service, packageName)

    /**
     * Called when the user taps an app that [LauncherSuspender] paused.
     * Shows the focus screen and returns true when focus mode still blocks the app.
     */
    fun onSuspendedAppOpened(packageName: String): Boolean {
        val currentFocusModeData = focusModeData ?: return false
        if (currentFocusModeData.endTimeInMillis <= System.currentTimeMillis()) return false
        if (!isAppBlocked(currentFocusModeData.focusGroupData, packageName)) return false
        lastPackage = ""
        service.pressHome()
        showBlockedScreen(packageName, isPressHome = true)
        return true
    }

    private fun showBlockedScreen(packageName: String, isPressHome: Boolean) {
        service.blockLog.record(
            BlockEventEntity.SOURCE_FOCUS,
            packageName,
            focusModeData?.focusGroupData?.groupName.orEmpty()
        )
        warningHandler.removeCallbacksAndMessages(null)
        warningHandler.postDelayed({
            try {
                val intent = Intent(service, WarningActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                    putExtra("mode", Constants.WARNING_SCREEN_MODE_FOCUS_MODE)
                    putExtra("is_press_home", isPressHome)
                    putExtra("warning_config", Gson().toJson(FOCUS_WARNING_CONFIG))
                }
                service.startActivity(intent)
            } catch (e: Exception) {
                crashLogger.logNonFatalError(e)
            }
        }, 100)
    }

    fun setupReceivers() {
        val filter = IntentFilter().apply {
            addAction(INTENT_ACTION_REFRESH_FOCUS_MODE)
            addAction(INTENT_ACTION_UNSUSPEND_ALL)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        ContextCompat.registerReceiver(
            service, refreshReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun removeReceivers() {
        if (!::service.isInitialized) return
        service.unregisterReceiver(refreshReceiver)
    }

    fun setupFocusMode(service: BaseBlockingService) {
        if (service !is AppBlockerService) return
        this.service = service
        crashLogger = CrashLogger(service)
        keywordBlocker.setupBlocker(service, watchSettings = false)
        if (!this::notificationManager.isInitialized) {
            notificationManager = TimerNotification(service, TIMER_NOTIFICATION_ID)
        }

        // cache essential packages
        val essential = mutableSetOf("com.android.systemui")
        getDefaultLauncherPackageName(service.packageManager)?.let { essential.add(it) }
        getCurrentKeyboardPackageName(service)?.let { essential.add(it) }
        essentialPackages = essential

        Log.d("essential package", essentialPackages.toString())
        blockerScope.launchSafely("clean up old sessions") {
            // First, so a session that is still running gets an end that fits the phone's clock.
            contained("check the session") { FocusSessions.check(service) }
            val db = AppDatabase.getInstance(service)
            val statsDao = db.focusStatsDao()
            val runningSessions = statsDao.getRunningSessions()
            for (session in runningSessions) {
                if (session.estimatedEndTimeInMillis < System.currentTimeMillis()) {
                     statsDao.update(session.copy(status = 1, actualEndTimeInMillis = session.estimatedEndTimeInMillis))
                }
            }
        }

        settingsJob?.cancel()
        settingsJob = blockerScope.launch { followFocus() }
    }

    /**
     * Applies settings to in-memory state and updates suspended packages.
     * Must be called from a coroutine context.
     */
    private suspend fun applySettings(settings: Settings) {
        val (groupId, endTimeInMillis) = settings.activeManualFocusGroupId
        val remainingTimeInMillis = endTimeInMillis - System.currentTimeMillis()
        val currentFocusingGroup = settings.manualFocusGroups.find { it.groupId == groupId }
            ?.takeIf { remainingTimeInMillis > 0 }
        val isRunning = currentFocusingGroup != null
        if (currentFocusingGroup != null) {
            val pomodoro = settings.activePomodoroState
            val isBreak = pomodoro.isActive && pomodoro.phase == PomodoroPhase.BREAK
            // Fix: copy the packages set instead of mutating the original data object
            val effectiveGroup = if (currentFocusingGroup.blockMode == FocusBlockMode.BLOCK_ALL_EXCEPT_SELECTED) {
                val packagesCopy = HashSet(currentFocusingGroup.packages)
                packagesCopy.addAll(essentialPackages)
                currentFocusingGroup.copy(packages = packagesCopy)
            } else {
                currentFocusingGroup
            }
            focusModeData = if (isBreak) {
                null
            } else {
                ManualFocusModeData(effectiveGroup, endTimeInMillis)
            }
            if (!isBreak) {
                contained("read the websites") {
                    focusKeywordsPatterns = keywordBlocker.compileKeywords(effectiveGroup.keywords)
                }
            }

            contained("show the timer") {
                withContext(Dispatchers.Main) {
                    notificationManager.startTimer(
                        totalMillis = remainingTimeInMillis,
                        timerId = "focus_mode_${pomodoro.phase}_$endTimeInMillis",
                        title = service.getString(
                            if (isBreak) {
                                R.string.notification_title_pomodoro_break
                            } else {
                                R.string.notification_title_focus_mode_on
                            }
                        ),
                        // Notices the end right after the phone slept through it.
                        onFinishCallback = ::wakeUp
                    )
                }
            }
        } else {
            focusModeData = null
            contained("hide the timer") {
                withContext(Dispatchers.Main) { notificationManager.stopTimer() }
            }
        }

        contained("set the alarms") { setEndAlarms(settings, isRunning) }
        contained("pause the apps") { updateSuspendedPackages(service) }
        // Goes last, since it may have to wait for the database.
        if (isRunning) contained("save the stats") { FocusSessions.reconcileStats(service, settings) }
    }

    // The session the alarms were last set for, so the many unrelated settings changes don't set them again.
    private var alarmSetFor: Pair<String?, Long>? = null

    private fun setEndAlarms(settings: Settings, isRunning: Boolean) {
        val session = settings.activeManualFocusGroupId
        if (session == alarmSetFor) return
        val alarms = service.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarms.cancel(endAlarm)
        if (isRunning) {
            // A restart of the phone removes every alarm, so this one is set here too.
            FocusAlarmReceiver.schedule(service, settings)
            alarms.setExact(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + (session.second - System.currentTimeMillis()).coerceAtLeast(0L),
                "curbox:focus_end",
                endAlarm,
                null
            )
        }
        alarmSetFor = session
    }

    fun onDestroy() {
        warningHandler.removeCallbacksAndMessages(null)
        settingsJob?.cancel()
        if (::service.isInitialized) {
            (service.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(endAlarm)
        }
        if (this::notificationManager.isInitialized) {
            notificationManager.release()
        }
        blockerScope.cancel()
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                INTENT_ACTION_REFRESH_FOCUS_MODE -> wakeUp()
                Intent.ACTION_TIME_CHANGED -> {
                    blockerScope.launchSafely("follow the clock") { FocusSessions.check(service) }
                }
                INTENT_ACTION_UNSUSPEND_ALL -> {
                    AppSuspendHelper.unsuspendAllApps(context ?: service)
                }
            }
        }
    }
}
