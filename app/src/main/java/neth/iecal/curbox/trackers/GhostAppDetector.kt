package neth.iecal.curbox.trackers

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.data.models.GhostAppsConfig
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.utils.getCurrentKeyboardPackageName
import neth.iecal.curbox.utils.getDefaultLauncherPackageName
import neth.iecal.curbox.utils.isActivePackage

/**
 * Finds ghost apps: apps that cut into the app in use for a split second and hand it straight
 * back (A, ghost, A). The blocker and grayscale would otherwise treat each blip as leaving A.
 */
class GhostAppDetector {

    companion object {
        private const val TAG = "GhostAppDetector"
        private const val MAX_GHOST_VISIT_MS = 1_000L
        private const val BLIPS_TO_FLAG = 3
        private const val BLIP_WINDOW_MS = 30 * 60_000L
        private const val TARGET_EVENTS_MASK =
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

        /**
         * The ghost apps a feature may skip. Curbox and the home screen are always real app
         * switches, so listing them can never keep an unlock or a color screen going.
         */
        fun ignorableGhostApps(context: Context, config: GhostAppsConfig): Set<String> =
            config.ghostApps.toSet() -
                context.packageName -
                getDefaultLauncherPackageName(context.packageManager).orEmpty()
    }

    private lateinit var service: BaseBlockingService
    private var scope: CoroutineScope? = null
    private val skippedPackages = hashSetOf<String>()
    // Opening these means the user really left the app, so they end any possible blip.
    private val realSwitches = hashSetOf<String>()

    @Volatile
    private var knownPackages: Set<String> = emptySet()

    private var previousPackage: String? = null
    private var currentPackage: String? = null
    private var currentSinceMs = 0L
    private val blips = HashMap<String, MutableList<Long>>()

    fun setup(service: BaseBlockingService) {
        this.service = service
        skippedPackages.clear()
        skippedPackages += listOfNotNull("com.android.systemui", getCurrentKeyboardPackageName(service))
        realSwitches.clear()
        realSwitches += listOfNotNull(
            service.packageName,
            getDefaultLauncherPackageName(service.packageManager)
        )
        scope?.cancel()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scope ->
            scope.launch {
                service.dataStoreManager.settings.collectLatest { settings ->
                    val config = settings.ghostAppsConfig
                    knownPackages = config.ghostApps.toSet() + config.dismissedApps
                }
            }
        }
    }

    fun onEvent(event: AccessibilityEvent) {
        if ((event.eventType and TARGET_EVENTS_MASK) == 0) return
        val packageName = event.packageName?.toString() ?: return
        if (packageName in skippedPackages || packageName == currentPackage) return
        // An app being left keeps sending events for a moment after the next one opens.
        // Counting those would make every normal switch look like a blip.
        if (!service.isActivePackage(packageName)) return

        val now = SystemClock.elapsedRealtime()
        val visited = currentPackage
        if (visited != null && visited !in realSwitches && packageName == previousPackage &&
            now - currentSinceMs <= MAX_GHOST_VISIT_MS && visited !in knownPackages
        ) {
            recordBlip(visited, now)
        }
        previousPackage = if (packageName in realSwitches) null else visited
        currentPackage = packageName
        currentSinceMs = now
    }

    private fun recordBlip(packageName: String, now: Long) {
        val times = blips.getOrPut(packageName) { mutableListOf() }
        times.removeAll { now - it > BLIP_WINDOW_MS }
        times += now
        if (times.size < BLIPS_TO_FLAG) return

        blips.remove(packageName)
        knownPackages = knownPackages + packageName
        Log.i(TAG, "Found ghost app $packageName")
        scope?.launch {
            try {
                service.dataStoreManager.addDetectedGhostApp(packageName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(service).logNonFatalError(e)
            }
        }
    }

    fun onDestroy() {
        scope?.cancel()
        scope = null
        blips.clear()
    }
}
