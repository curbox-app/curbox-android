package neth.iecal.curbox.anti_stimulants

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Context.RECEIVER_EXPORTED
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.blockers.BaseBlocker
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.data.models.runningFocusGroup
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.trackers.GhostAppDetector
import neth.iecal.curbox.ui.overlay.GrayscaleOverlayManager
import neth.iecal.curbox.utils.GrayscaleControl
import neth.iecal.curbox.utils.getCurrentKeyboardPackageName
import java.util.Calendar

class GrayScaleFilter : BaseBlocker() {

    companion object {
        const val INTENT_ACTION_REFRESH_GRAYSCALE = "neth.iecal.curbox.refresh.grayscale"
        private const val SHORTCUT_SETTLE_MS = 1_500L
        private const val TARGET_EVENTS_MASK = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
    }

    private lateinit var service: BaseBlockingService
    private val grayscaleControl = GrayscaleControl()
    private var overlayManager: GrayscaleOverlayManager? = null
    private var shortcutPressPending = false
    private var shortcutWorks = true
    private var ignoredGrayScalePackages: List<String> = listOf()
    private var lastPackageName: String? = null
    private var settingsJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var destroyed = false
    private val scheduleChecker = object : Runnable {
        override fun run() {
            if (destroyed) return
            recheckCurrentPackage()
            handler.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L)
        }
    }

    @Volatile
    private var grayscaleGroups: List<GrayscaleGroup> = emptyList()
    // Groups the running focus session turns on, even when paused or outside their schedule.
    @Volatile
    private var focusGroupIds: Set<String> = emptySet()
    @Volatile
    private var ghostApps: Set<String> = emptySet()

    fun doGrayscaleCheck(event: AccessibilityEvent?) {
        if (event == null || (event.eventType and TARGET_EVENTS_MASK) == 0) return

        val currentPackageName = event.packageName?.toString() ?: return
        // Adding or removing the gray overlay sends events from our own package. Only treat
        // them as "Curbox is open" when Curbox really owns the active window, or it flickers.
        if (currentPackageName == service.packageName && overlayManager?.isShowing == true &&
            service.rootInActiveWindow?.packageName?.toString() != service.packageName) return
        applyForPackage(currentPackageName)
    }

    private fun applyForPackage(currentPackageName: String, force: Boolean = false) {
        if (destroyed) return
        // Without an active group grayscale is the user's own setting, so leave it alone.
        if (!hasActiveGroup()) return
        
        // Skip check if it's the same package or system UI or keyboard
        // We don't skip Curbox here because we want to disable grayscale when user is in the app
        if ((!force && currentPackageName == lastPackageName) ||
            currentPackageName == "com.android.systemui" ||
            ignoredGrayScalePackages.contains(currentPackageName)) return

        if (currentPackageName == service.packageName) {
            lastPackageName = currentPackageName
            setGrayscale(false)
            return
        }

        val now = Calendar.getInstance()
        val calDay = now.get(Calendar.DAY_OF_WEEK)
        // Monday=0, ..., Sunday=6 mapping (matches GrayscaleTimeSettingsFragment)
        val currentDay = if (calDay == Calendar.SUNDAY) 6 else calDay - 2
        val currentMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)

        // Groups combine like app blocker groups: the app turns gray when any group asks for it.
        // An exception in an "everywhere except" group only stops that group, so an app another
        // group lists by name, or that another "everywhere except" group does not except, stays gray.
        val shouldGrayscale = grayscaleGroups.any { group ->
            val isOn = (group.isActive && isScheduledNow(group, currentDay, currentMinutes)) ||
                group.groupId in focusGroupIds
            isOn && group.packages.contains(currentPackageName) != group.excludeSelectedApps
        }

        // A ghost app's blip may turn the screen gray but never back to color.
        if (!force && !shouldGrayscale && currentPackageName in ghostApps) return

        lastPackageName = currentPackageName
        setGrayscale(shouldGrayscale)
    }

    private fun hasActiveGroup(): Boolean =
        grayscaleGroups.any { it.isActive || it.groupId in focusGroupIds }

    private fun isScheduledNow(group: GrayscaleGroup, currentDay: Int, currentMinutes: Int): Boolean {
        val config = group.timeConfig
        val intervals = if (config.isEveryday) config.everydayIntervals else config.dailyIntervals[currentDay]
        return intervals.isNullOrEmpty() || intervals.any { isWithinInterval(currentMinutes, it) }
    }

    /** Writes only when the state differs, so app switches don't keep rewriting the setting. */
    private fun setGrayscale(enable: Boolean) {
        if (!GrayscaleControl.canUseSystemGrayscale(service)) {
            val shortcutAction = if (shortcutWorks) GrayscaleControl.shortcutToggleAction(service) else null
            if (shortcutAction != null) {
                setOverlay(false)
                toggleThroughShortcut(enable, shortcutAction)
            } else {
                setOverlay(enable)
            }
            return
        }
        // Access was granted while the overlay was up: hand over to the system filter.
        setOverlay(false)
        if (grayscaleControl.isGrayscaleEnabled(service) == enable) return
        if (enable) {
            Log.d("GrayScaleFilter", "Enabling monochrome for $lastPackageName")
            grayscaleControl.enableGrayscale(service)
        } else {
            Log.d("GrayScaleFilter", "Disabling monochrome for $lastPackageName")
            grayscaleControl.disableGrayscale(service)
        }
    }

    /**
     * Presses the user's accessibility shortcut, which flips system grayscale on or off.
     * The switch lands a moment later, so a second press before then would undo the first.
     */
    private fun toggleThroughShortcut(enable: Boolean, action: Int) {
        if (grayscaleControl.isGrayscaleEnabled(service) == enable) return
        if (shortcutPressPending) return
        shortcutPressPending = true
        Log.d("GrayScaleFilter", "Pressing accessibility shortcut, grayscale=$enable for $lastPackageName")
        service.performGlobalAction(action)
        handler.postDelayed({
            shortcutPressPending = false
            if (destroyed) return@postDelayed
            if (grayscaleControl.isGrayscaleEnabled(service) != enable) {
                // Something like a confirm dialog got in the way. Use the overlay until the
                // next refresh instead of pressing the shortcut over and over.
                Log.w("GrayScaleFilter", "Accessibility shortcut did not switch grayscale, using overlay")
                shortcutWorks = false
            }
            recheckCurrentPackage()
        }, SHORTCUT_SETTLE_MS)
    }

    private fun setOverlay(enable: Boolean) {
        if (enable) {
            val manager = overlayManager ?: GrayscaleOverlayManager(service).also { overlayManager = it }
            if (!manager.isShowing) Log.d("GrayScaleFilter", "Showing gray overlay for $lastPackageName")
            manager.show()
        } else {
            overlayManager?.hide()
        }
    }

    private fun isWithinInterval(currentMinutes: Int, interval: TimeInterval): Boolean {
        val start = interval.startHour * 60 + interval.startMinute
        val end = interval.endHour * 60 + interval.endMinute
        return if (start <= end) {
            currentMinutes in start until end
        } else {
            currentMinutes >= start || currentMinutes < end
        }
    }

    fun setup(service: BaseBlockingService) {
        this.service = service
        destroyed = false
        shortcutWorks = true
        handler.removeCallbacks(scheduleChecker)
        handler.postDelayed(scheduleChecker, 60_000L - System.currentTimeMillis() % 60_000L)
        ignoredGrayScalePackages = listOf(
            getCurrentKeyboardPackageName(service) ?: "com.google.android.inputmethod.latin",
            "com.google.android.apps.wellbeing"
        )
        
        settingsJob?.cancel()
        settingsJob = CoroutineScope(Dispatchers.IO).launch {
            service.dataStoreManager.settings.collectLatest { settings ->
                val hadActiveGroup = hasActiveGroup()
                grayscaleGroups = settings.grayscaleGroups
                focusGroupIds = settings.runningFocusGroup()?.grayscaleGroupIds.orEmpty()
                Log.w("FocusTest", "grayscale phase=${settings.activePomodoroState.phase} pomodoro=${settings.activePomodoroState.isActive} focusIds=$focusGroupIds hasActive=${hasActiveGroup()}")
                ghostApps = GhostAppDetector.ignorableGhostApps(service, settings.ghostAppsConfig)
                Log.d("GrayScaleFilter", "Grayscale Groups loaded: $grayscaleGroups")

                if (hadActiveGroup && !hasActiveGroup()) {
                    // The last active group was removed or paused: undo the grayscale it applied.
                    handler.post { if (!destroyed) clearGrayscale() }
                } else {
                    handler.post { recheckCurrentPackage() }
                }
            }
        }
    }

    private fun clearGrayscale() {
        try {
            setGrayscale(false)
        } catch (error: Exception) {
            CrashLogger(service).logNonFatalError(error)
        }
    }

    private fun recheckCurrentPackage() {
        if (destroyed) return
        try {
            val currentPackage = service.rootInActiveWindow?.packageName?.toString() ?: return
            applyForPackage(currentPackage, force = true)
        } catch (error: Exception) {
            Log.e("GrayScaleFilter", "Error rechecking current package", error)
            CrashLogger(service).logNonFatalError(error)
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun setupReceivers() {
        val filter = IntentFilter().apply {
            addAction(INTENT_ACTION_REFRESH_GRAYSCALE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            service.registerReceiver(refreshReceiver, filter, RECEIVER_EXPORTED)
        } else {
            service.registerReceiver(refreshReceiver, filter)
        }
    }

    fun unregisterReceivers() {
        destroyed = true
        try {
            service.unregisterReceiver(refreshReceiver)
        } catch (e: Exception) {
            // Ignored
        }
        settingsJob?.cancel()
        handler.removeCallbacksAndMessages(null)
        try {
            overlayManager?.hide()
        } catch (error: Exception) {
            CrashLogger(service).logNonFatalError(error)
        }
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                INTENT_ACTION_REFRESH_GRAYSCALE -> setup(service)
            }
        }
    }
}
