package neth.iecal.curbox.blockers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import neth.iecal.curbox.Constants
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.db.BlockEventEntity
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppGroupConfig
import neth.iecal.curbox.data.models.AppUsageConfig
import neth.iecal.curbox.data.models.upgradeLegacyAppGroupConfigs
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.trackers.GhostAppDetector
import neth.iecal.curbox.ui.activity.WarningActivity
import neth.iecal.curbox.utils.ActiveUnlocks
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.AppSuspendHelper
import neth.iecal.curbox.utils.CompiledKeywords
import neth.iecal.curbox.utils.GroupUsage
import neth.iecal.curbox.utils.LauncherSuspender
import neth.iecal.curbox.utils.ShizukuRunner
import neth.iecal.curbox.utils.TimerNotification
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.WebsiteLists
import neth.iecal.curbox.utils.activeWindow
import neth.iecal.curbox.utils.getCurrentKeyboardPackageName
import neth.iecal.curbox.utils.nextChangeAfter
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class AppBlocker(private val launcherSuspender: LauncherSuspender? = null) : BaseBlocker() {

    companion object {
        private const val TIMER_NOTIFICATION_ID = 1001
        /**
         * Refreshes information about warning screen, cheat hours and blocked app list
         */
        const val INTENT_ACTION_REFRESH_APP_BLOCKER = "neth.iecal.curbox.refresh.appblocker"

        /**
         * Add cooldown to an app group.
         * This broadcast should always be sent together with the following keys:
         * selected_time: Long -> Duration of cooldown in millis
         * result_id : String -> ID of the app group to be put into cooldown
         * [EXTRA_COVERED_GROUPS] : Array<String> -> optional, other groups the same warning unlocks
         */
        const val INTENT_ACTION_REFRESH_APP_BLOCKER_COOLDOWN = "neth.iecal.curbox.refresh.appblocker.cooldown"
        const val EXTRA_COVERED_GROUPS = "covered_groups"
        /** Ordered broadcast answered with the running unlocks, see [ActiveUnlocks]. */
        const val INTENT_ACTION_REPORT_UNLOCKS = "neth.iecal.curbox.appblocker.report_unlocks"
        /** Ends the unlock of the groups in [ActiveUnlocks.EXTRA_GROUP_IDS]. */
        const val INTENT_ACTION_END_UNLOCK = "neth.iecal.curbox.appblocker.end_unlock"
        const val INTENT_ACTION_WARNING_SCREEN_VISIBILITY =
            "neth.iecal.curbox.appblocker.warning_screen_visibility"
        const val EXTRA_WARNING_SCREEN_VISIBLE = "warning_screen_visible"
        private const val ACTION_REQUEST_PERMISSIONS = "android.content.pm.action.REQUEST_PERMISSIONS"
        private const val BLOCK_COOLDOWN_MS = 1000
        private const val BLOCK_RECHECK_MS = 1200L
        private const val TARGET_EVENTS_MASK = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
    }

    private lateinit var prefs: SharedPreferences

    /**
     * Stores which blocked groups have been allowed by the user and until when.
     * group-id -> end-time-in-real-time-millis
     */
    private var cooldownGroupsList = ConcurrentHashMap<String, Long>()

    private data class AppGroupEntry(
        val groupId: String,
        val groupName: String,
        val config: AppGroupConfig,
        val groupPackages: List<String>,
        val websitePatterns: CompiledKeywords,
        val warningConfig: AppBlockerWarningScreenConfig
    )

    private val blockedAppsList = ConcurrentHashMap<String, MutableList<AppGroupEntry>>()

    private data class UsageDeadline(val packageName: String, val endMs: Long)

    // When the app in use gets blocked, as the remaining usage notification counts it down.
    @Volatile
    private var usageDeadline: UsageDeadline? = null

    // Their cooldown lasts until the user leaves the group's apps, not a real time limit.
    @Volatile
    private var onEachOpenGroupIds: Set<String> = emptySet()
    @Volatile
    private var ghostApps: Set<String> = emptySet()
    // Holds the warning config last shown per group, used for the cooldown intent's default duration.
    private val appBlockerWarningScrnConfgs = ConcurrentHashMap<String, AppBlockerWarningScreenConfig>()

    private lateinit var usageStats : UsageStatsHelper
    private var lastPackage = ""
    private lateinit var service: BaseBlockingService
    private var settingsJob: kotlinx.coroutines.Job? = null
    private var isWarningScreenVisible = false

    private data class ShownWarning(
        val packageName: String,
        val groupId: String,
        val config: AppBlockerWarningScreenConfig,
        val coveredGroupIds: List<String>
    )

    // The warning the user has not left yet. A blocked app can reopen itself on top of it, such as
    // Discord asking for a permission while it starts, and that must not restart the wait.
    private var shownWarning: ShownWarning? = null
    private var hasWarningAppeared = false
    private var permissionDialogPackage: String? = null


    // responsible to trigger a recheck for what app user is currently using even when no event is received. Used in putting the usage recheck logic into
    // cooldown for an app and later when the cooldown duration is over, trigger a recheck
    private val handler = Handler(Looper.getMainLooper())

    private val activeRunnables = ConcurrentHashMap<String, Runnable>()

    private lateinit var notificationManager: TimerNotification

    private val ignoredApps = mutableListOf("com.android.systemui")

    private val suspensionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val suspensionMutex = Mutex()
    private val suspensionRefresh = Runnable { refreshLauncherSuspension() }

    fun doAppBlockerCheck(event: AccessibilityEvent?) {
        if (event == null || (event.eventType and TARGET_EVENTS_MASK) == 0) return

        val packageName = service.webAppResolver.appPackageOf(event) ?: return

        if (packageName == service.packageName &&
            (isWarningScreenVisible || event.className?.toString() == WarningActivity::class.java.name)
        ) {
            isWarningScreenVisible = true
            if (event.className?.toString() == WarningActivity::class.java.name) hasWarningAppeared = true
            return
        }
        forgetWarningIfUserLeft(packageName)

        if (lastPackage == packageName || ignoredApps.contains(packageName)) {
            return
        }
        // A ghost app's blip does not end the app in use, unless the ghost is blocked itself.
        if (packageName in ghostApps && blockedAppsList[packageName] == null) return
        if (service.activeAppPackage() != packageName) return

        clearFinishedOnEachOpenSessions(packageName)

        val now = System.currentTimeMillis()
        usageDeadline = null

        val groupEntries = blockedAppsList[packageName]
            ?.takeUnless { AntiUninstallBridge.isCommitmentLock(service, packageName) }
        groupEntries?.let { entries ->
            for (entry in entries) {
                if (!entry.warningConfig.isOnOpenConfig ||
                    isGroupInCooldown(entry.groupId, now)
                ) {
                    continue
                }
                val activeWindow = entry.config.schedule.activeWindow(now)
                if (activeWindow == null) {
                    entry.config.schedule.nextChangeAfter(now)?.let { nextChange ->
                        setUpForcedRefreshChecker(
                            "schedule:${entry.groupId}:$packageName",
                            nextChange
                        )
                    }
                    continue
                }

                notificationManager.stopTimer()
                showGroupWarning(packageName, entry, now)
                return
            }

            var minRemaining = Long.MAX_VALUE
            for (entry in entries) {
                if (entry.warningConfig.isOnOpenConfig) continue
                if (isGroupInCooldown(entry.groupId, now)) {
                    // This group blocks again once its unlock ends, so the countdown must not
                    // outlast it even if another group still has usage left.
                    val cooldownEnd = cooldownGroupsList[entry.groupId]
                    if (cooldownEnd != null && entry.config.schedule.activeWindow(now) != null) {
                        minRemaining = minOf(minRemaining, cooldownEnd - now)
                    }
                    continue
                }
                val activeWindow = entry.config.schedule.activeWindow(now)
                if (activeWindow == null) {
                    entry.config.schedule.nextChangeAfter(now)?.let { nextChange ->
                        setUpForcedRefreshChecker(
                            "schedule:${entry.groupId}:$packageName",
                            nextChange
                        )
                    }
                    continue
                }

                val currentUsage = runBlocking {
                    GroupUsage.between(
                        service,
                        usageStats,
                        entry.groupPackages.toSet(),
                        entry.websitePatterns,
                        activeWindow.startMs,
                        minOf(now, activeWindow.endMs)
                    )
                }
                val usageLimitMillis = getUsageLimitForToday(entry.config.usage) * 60_000L
                val remainingUsage = usageLimitMillis - currentUsage

                if (remainingUsage <= 0) {
                    notificationManager.stopTimer()
                    showGroupWarning(packageName, entry, now)
                    return
                }
                if (remainingUsage < minRemaining) minRemaining = remainingUsage
                setUpForcedRefreshChecker(
                    "schedule:${entry.groupId}:$packageName",
                    activeWindow.endMs
                )
            }

            if (minRemaining != Long.MAX_VALUE) {
                usageDeadline = UsageDeadline(packageName, now + minRemaining)
                notificationManager.startTimer(
                    totalMillis = minRemaining,
                    timerId = packageName,
                    title = service.getString(R.string.notification_title_remaining_usage)
                )
                setUpForcedRefreshChecker("usage:$packageName", System.currentTimeMillis() + minRemaining)
            } else {
                showNextCooldownNotification()
            }
            lastPackage = packageName
            return
        }

        showNextCooldownNotification()

        lastPackage = packageName
    }

    /** The home screen also shows briefly before the warning appears, which is not leaving it. */
    private fun forgetWarningIfUserLeft(packageName: String) {
        val warning = shownWarning ?: return
        if (!hasWarningAppeared || packageName == warning.packageName ||
            packageName == permissionDialogPackage ||
            packageName in ignoredApps || packageName in ghostApps
        ) return
        if (service.activeAppPackage() == packageName) shownWarning = null
    }

    /**
     * An on-each-open unlock lasts only while the user stays within that group's selected apps.
     */
    private fun clearFinishedOnEachOpenSessions(currentPackage: String) {
        blockedAppsList[lastPackage]
            .orEmpty()
            .asSequence()
            .filter { it.warningConfig.isOnOpenConfig }
            .filter { currentPackage !in it.groupPackages }
            .map(AppGroupEntry::groupId)
            .distinct()
            .filter(cooldownGroupsList::containsKey)
            .forEach(::removeCooldownFrom)
    }

    // All senders are in this app, including its other processes (the same UID).
    fun setupReceivers() {
        val filter = IntentFilter().apply {
            addAction(INTENT_ACTION_REFRESH_APP_BLOCKER)
            addAction(INTENT_ACTION_REFRESH_APP_BLOCKER_COOLDOWN)
            addAction(INTENT_ACTION_REPORT_UNLOCKS)
            addAction(INTENT_ACTION_END_UNLOCK)
            addAction(INTENT_ACTION_WARNING_SCREEN_VISIBILITY)
        }
        ContextCompat.registerReceiver(
            service,
            refreshReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun onDestroy() {
        if (!::service.isInitialized) return
        service.unregisterReceiver(refreshReceiver)
        notificationManager.release()
        handler.removeCallbacksAndMessages(null)
        activeRunnables.clear()
        settingsJob?.cancel()
        suspensionScope.cancel()
    }

    fun setupAppBlocker(service: BaseBlockingService) {
        this.service = service
        if (!this::notificationManager.isInitialized) {
            notificationManager = TimerNotification(service, TIMER_NOTIFICATION_ID)
        }
        prefs = service.getSharedPreferences("app_blocker_prefs", Context.MODE_PRIVATE)
        usageStats = UsageStatsHelper(service)
        loadPersistedData()

        ignoredApps.add(getCurrentKeyboardPackageName(service)?:"com.google.android.inputmethod.latin")
        ignoredApps.add("com.google.android.apps.wellbeing")
        permissionDialogPackage = Intent(ACTION_REQUEST_PERMISSIONS)
            .resolveActivity(service.packageManager)?.packageName

        settingsJob?.cancel()
        settingsJob = CoroutineScope(Dispatchers.IO).launch {
            service.dataStoreManager.settings.collectLatest { settings ->
                Log.d("AppBlocker", "Settings updated, groups count: ${settings.blockedAppGroups.size}")

                val newBlockedAppsList = ConcurrentHashMap<String, MutableList<AppGroupEntry>>()
                val groups = settings.blockedAppGroups.upgradeLegacyAppGroupConfigs()
                groups.forEach { group ->
                    if (!group.isActive) return@forEach

                    try {
                        val config = group.config ?: return@forEach
                        val groupPackages = group.selectedPackages.map(String::trim)
                        // A group with only websites has nothing to block here. KeywordBlocker handles it.
                        if (groupPackages.isEmpty()) return@forEach
                        val entry = AppGroupEntry(
                            group.id,
                            group.name,
                            config,
                            groupPackages,
                            WebsiteLists.compile(service, group),
                            group.warningScreenConfig
                        )
                        groupPackages.forEach { pkg ->
                            newBlockedAppsList.getOrPut(pkg) { mutableListOf() }.add(entry)
                        }
                    } catch (e: Exception) {
                        Log.e("AppBlocker", "Error loading group ${group.name}", e)
                    }
                }

                ghostApps = GhostAppDetector.ignorableGhostApps(service, settings.ghostAppsConfig)
                onEachOpenGroupIds = groups
                    .filter { it.warningScreenConfig.isOnOpenConfig }
                    .map { it.id }
                    .toSet()

                // Atomic-like update of the maps
                blockedAppsList.clear()
                blockedAppsList.putAll(newBlockedAppsList)

                Log.d("AppBlocker", "Loaded ${blockedAppsList.size} scheduled usage apps")
                refreshLauncherSuspension()
                
                // Force a check for the currently open app after settings change
                handler.post {
                    try {
                        val currentPackage = service.activeAppPackage()
                        if (currentPackage != null) {
                            Log.d("AppBlocker", "Forcing re-check for current package: $currentPackage")
                            lastPackage = "" // Reset lastPackage to ensure doAppBlockerCheck doesn't return early
                            // Construct a dummy event to trigger the check
                            val dummyEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
                            dummyEvent.packageName = currentPackage
                            doAppBlockerCheck(dummyEvent)
                            dummyEvent.recycle()
                        }
                    } catch (e: Exception) {
                        Log.e("AppBlocker", "Error in forced re-check", e)
                    }
                }
            }
        }
    }

    private fun handlePutCooldownIntentBroadcast(intent: Intent) {
        val groupId = intent.getStringExtra("result_id") ?: return

        val durationMillis = intent.getLongExtra(
            "selected_time",
            appBlockerWarningScrnConfgs[groupId]?.timeInterval ?: 10L
        )
        if (durationMillis <= 0) return
        Log.d("cooldown for ", durationMillis.toString())
        val currentTimeMillis = System.currentTimeMillis()
        val realTimeEndMillis = if (durationMillis > Long.MAX_VALUE - currentTimeMillis) {
            Long.MAX_VALUE
        } else {
            currentTimeMillis + durationMillis
        }

        putCooldownTo(groupId, realTimeEndMillis)
        setUpForcedRefreshChecker("cooldown:$groupId", realTimeEndMillis, groupId)
        intent.getStringArrayExtra(EXTRA_COVERED_GROUPS)?.forEach { coveredId ->
            putCoveredCooldown(coveredId, groupId in onEachOpenGroupIds, durationMillis, currentTimeMillis)
        }
        showNextCooldownNotification()
    }

    private fun putCoveredCooldown(
        groupId: String,
        leaderIsOnOpen: Boolean,
        unlockMillis: Long,
        now: Long
    ) {
        val entry = blockedAppsList.values.asSequence().flatten()
            .firstOrNull { it.groupId == groupId } ?: return
        val end = now + AppGroupOverlap.coveredUnlockMs(entry.warningConfig, leaderIsOnOpen, unlockMillis)
        if (end <= (cooldownGroupsList[groupId] ?: now)) return
        putCooldownTo(groupId, end)
        setUpForcedRefreshChecker("cooldown:$groupId", end, groupId)
    }

    private fun getUsageLimitForToday(config: AppUsageConfig): Long {
        return if (config.isDailyUniform) {
            config.uniformLimit
        } else {
            val calendar = Calendar.getInstance()
            val dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK) - 1
            config.dailyLimits[dayOfWeek]
        }
    }

    private fun loadPersistedData() {
        val cooldownKeys = prefs.getStringSet("cooldown_keys", setOf()) ?: setOf()
        cooldownKeys.forEach { groupId ->
            val endTime = prefs.getLong("cooldown_$groupId", 0L)
            if (endTime > System.currentTimeMillis()) {
                cooldownGroupsList[groupId] = endTime
                setUpForcedRefreshChecker("cooldown:$groupId", endTime, groupId)
            }
        }
    }

    private fun persistCooldownData() {
        prefs.edit {
            putStringSet("cooldown_keys", cooldownGroupsList.keys.toSet())
            cooldownGroupsList.forEach { (groupId, endTime) ->
                putLong("cooldown_$groupId", endTime)
            }
        }
    }

    private fun putCooldownTo(groupId: String, realTimeEnd: Long) {
        cooldownGroupsList[groupId] = realTimeEnd
        persistCooldownData()
    }

    private fun removeCooldownFrom(groupId: String) {
        cooldownGroupsList.remove(groupId)
        prefs.edit {
            remove("cooldown_$groupId")
            putStringSet("cooldown_keys", cooldownGroupsList.keys.toSet())
        }
        refreshLauncherSuspension()
    }

    private fun endUnlocks(groupIds: Array<String>) {
        groupIds.filter(cooldownGroupsList::containsKey).forEach { groupId ->
            activeRunnables.remove("cooldown:$groupId")?.let(handler::removeCallbacks)
            removeCooldownFrom(groupId)
        }
        showNextCooldownNotification()
    }

    /**
     * True when the group blocks its apps right now: its schedule is on, it is not in cooldown,
     * and it either blocks on every open or its usage limit is used up.
     */
    private suspend fun isEntryBlocked(entry: AppGroupEntry, now: Long): Boolean =
        !isGroupInCooldown(entry.groupId, now) && isEntryRestricting(entry, now)

    /** Like [isEntryBlocked], but also true while the user has unlocked the group for a while. */
    private suspend fun isEntryRestricting(entry: AppGroupEntry, now: Long): Boolean {
        val activeWindow = entry.config.schedule.activeWindow(now) ?: return false
        if (entry.warningConfig.isOnOpenConfig) return true
        val usage = GroupUsage.between(
            service,
            usageStats,
            entry.groupPackages.toSet(),
            entry.websitePatterns,
            activeWindow.startMs,
            minOf(now, activeWindow.endMs)
        )
        return usage >= getUsageLimitForToday(entry.config.usage) * 60_000L
    }

    /**
     * Called when the user taps an app that [LauncherSuspender] paused.
     * Shows the warning screen and returns true when one of the app's groups still blocks it.
     */
    fun onSuspendedAppOpened(packageName: String): Boolean {
        val now = System.currentTimeMillis()
        val entry = blockedAppsList[packageName]?.firstOrNull { entry ->
            runBlocking { isEntryBlocked(entry, now) }
        } ?: return false
        lastPackage = ""
        showGroupWarning(packageName, entry, now)
        return true
    }

    /**
     * Sends the apps of every group that blocks right now to [LauncherSuspender], and plans the
     * next check for when a schedule starts or ends. [onApplied] runs once Android is updated.
     */
    fun refreshLauncherSuspension(onApplied: (() -> Unit)? = null) {
        val suspender = launcherSuspender
        if (suspender == null || !this::service.isInitialized) {
            onApplied?.invoke()
            return
        }
        suspensionScope.launch {
            try {
                suspensionMutex.withLock {
                    val now = System.currentTimeMillis()
                    val packages = mutableSetOf<String>()
                    var nextCheck = Long.MAX_VALUE
                    if (suspender.isEnabled) {
                        val entries = blockedAppsList.values.flatten().distinctBy { it.groupId }
                        for (entry in entries) {
                            val schedule = entry.config.schedule
                            val change = schedule.activeWindow(now)?.endMs ?: schedule.nextChangeAfter(now)
                            if (change != null && change > now) nextCheck = minOf(nextCheck, change)
                            if (isEntryBlocked(entry, now)) packages += entry.groupPackages
                        }
                    }
                    handler.removeCallbacks(suspensionRefresh)
                    if (nextCheck != Long.MAX_VALUE) {
                        handler.postDelayed(suspensionRefresh, nextCheck - now)
                    }
                    suspender.setPackages(LauncherSuspender.Source.APP_BLOCKER, packages)
                        .get(5, TimeUnit.SECONDS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e("AppBlocker", "Launcher suspension refresh failed", t)
                CrashLogger(service).logNonFatalError(Exception(t))
            } finally {
                onApplied?.invoke()
            }
        }
    }

    /**
     * Time [packageName] has left before a group blocks it, the same countdown the remaining
     * usage notification shows. Null when no usage limit or unlock is running out for it.
     */
    fun remainingUsageMillis(packageName: String): Long? {
        val deadline = usageDeadline?.takeIf { it.packageName == packageName } ?: return null
        return (deadline.endMs - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    private fun isGroupInCooldown(groupId: String, now: Long = System.currentTimeMillis()): Boolean {
        val endTime = cooldownGroupsList[groupId] ?: return false
        if (endTime > now) return true
        removeCooldownFrom(groupId)
        return false
    }

    private fun showNextCooldownNotification() {
        val now = System.currentTimeMillis()
        val next = cooldownGroupsList
            .filter { (groupId, endTime) -> endTime > now && groupId !in onEachOpenGroupIds }
            .minByOrNull { it.value }
        if (next == null) {
            notificationManager.stopTimer()
            return
        }
        notificationManager.startTimer(
            totalMillis = next.value - now,
            timerId = "app_cooldown:${next.key}:${next.value}",
            title = service.getString(R.string.notification_remaining_usage_lockdown),
            onFinishCallback = { showNextCooldownNotification() }
        )
    }

    private fun setUpForcedRefreshChecker(
        checkId: String,
        realTimeEndMillis: Long,
        cooldownGroupId: String? = null
    ) {
        activeRunnables[checkId]?.let { handler.removeCallbacks(it) }

        val delayMillis = realTimeEndMillis - System.currentTimeMillis()
        if (delayMillis <= 0) return // Time is already up

        val runnable = Runnable {
            try {
                cooldownGroupId?.let(::removeCooldownFrom)
                val currentPackage = service.activeAppPackage()
                if (currentPackage != null) {
                    lastPackage = ""
                    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
                    event.packageName = currentPackage
                    doAppBlockerCheck(event)
                    event.recycle()
                }
            } catch (e: Exception) {
                Log.e("AppBlocker", "Recheck error: $e")
                // Retry in 1 minute if UI check failed
                setUpForcedRefreshChecker(
                    checkId,
                    System.currentTimeMillis() + 60_000L,
                    cooldownGroupId
                )
            } finally {
                activeRunnables.remove(checkId)
            }
        }

        activeRunnables[checkId] = runnable
        handler.postDelayed(runnable, delayMillis)
    }

    /**
     * Shows one warning for every group that blocks [packageName] now. [blockedEntry] is the
     * group already known to block it.
     */
    private fun showGroupWarning(packageName: String, blockedEntry: AppGroupEntry, now: Long) {
        val restricting = runBlocking {
            blockedAppsList[packageName].orEmpty()
                .distinctBy { it.groupId }
                .filter { it.groupId != blockedEntry.groupId && isEntryRestricting(it, now) }
        }
        val (unlocked, blocked) = restricting.partition { isGroupInCooldown(it.groupId, now) }
        val leader = AppGroupOverlap.leader((blocked + blockedEntry).map { it.toOverlapGroup(now) })
        // An unlock that ends before this one would interrupt it, so it is renewed along with it.
        val endingSoon = unlocked.filter {
            (cooldownGroupsList[it.groupId] ?: now) - now < leader.warning.timeInterval
        }
        val others = (blocked + blockedEntry + endingSoon)
            .filter { it.groupId != leader.id }
            .map { it.toOverlapGroup(now) }
        val warning = AppGroupOverlap.combine(leader, others)
        showWarningScreen(packageName, warning.groupId, warning.config, warning.coveredGroupIds)
    }

    private fun AppGroupEntry.toOverlapGroup(now: Long): AppGroupOverlap.Group {
        val window = config.schedule.activeWindow(now)
        return AppGroupOverlap.Group(
            id = groupId,
            warning = warningConfig,
            windowMs = window?.let { it.endMs - it.startMs } ?: Long.MAX_VALUE
        )
    }

    private fun showWarningScreen(
        packageName: String,
        groupId: String,
        warningConfig: AppBlockerWarningScreenConfig,
        coveredGroupIds: List<String>
    ) {
        // The app may come back during the cooldown and then send no more events.
        setUpForcedRefreshChecker("blocked:$packageName", System.currentTimeMillis() + BLOCK_RECHECK_MS)
        if (service.isDelayOver(BLOCK_COOLDOWN_MS)) {

            // Remember the warning that was shown so the cooldown intent can read its default duration
            appBlockerWarningScrnConfgs[groupId] = warningConfig
            // A usage limit may have just run out, so the group's apps now need pausing.
            refreshLauncherSuspension()

            Log.d("AppBlocker", "Showing warning screen for $packageName")
            notificationManager.stopTimer()
            usageDeadline = null
            service.pressHome()
            lastPackage = ""

            try {
                if (packageName != service.packageName && AppSuspendHelper.isShizukuAvailable()) {
                    ShizukuRunner.executeCommand(
                        "am force-stop $packageName",
                        object : ShizukuRunner.CommandResultListener {})
                }
            } catch (e: Exception) {
                Log.e("AppBlocker", "Shizuku force-stop failed", e)
            }

            val warning = ShownWarning(packageName, groupId, warningConfig, coveredGroupIds)
            // The same warning is still up when the blocked app only reopened itself on top of it.
            if (shownWarning != warning) {
                val groupName = blockedAppsList[packageName]
                    ?.firstOrNull { it.groupId == groupId }?.groupName.orEmpty()
                service.blockLog.record(BlockEventEntity.SOURCE_APP_GROUP, packageName, groupName)
            }

            if (warningConfig.isWarningDialogHidden) return
            isWarningScreenVisible = true

            val launchFlags = if (shownWarning == warning) {
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            } else {
                Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            shownWarning = warning
            hasWarningAppeared = false

            handler.postDelayed({
                val dialogIntent = Intent(service, WarningActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or launchFlags or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                    putExtra("mode", Constants.WARNING_SCREEN_MODE_APP_BLOCKER)
                    putExtra("result_id", groupId)
                    putExtra("launch_package", packageName)
                    putExtra(EXTRA_COVERED_GROUPS, coveredGroupIds.toTypedArray())
                    putExtra(
                        "warning_config",
                        Gson().toJson(warningConfig)
                    )
                }
                service.startActivity(dialogIntent)
            }, 100)
        }
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                INTENT_ACTION_REFRESH_APP_BLOCKER -> setupAppBlocker(service)
                INTENT_ACTION_REFRESH_APP_BLOCKER_COOLDOWN -> {
                    handlePutCooldownIntentBroadcast(intent)
                    // The warning screen opens the app once this broadcast is done, so unpause it first.
                    val pendingResult = goAsync()
                    refreshLauncherSuspension { pendingResult.finish() }
                }
                INTENT_ACTION_REPORT_UNLOCKS -> if (isOrderedBroadcast) {
                    setResultExtras(
                        ActiveUnlocks.toAnswer(cooldownGroupsList.filterKeys { it !in onEachOpenGroupIds })
                    )
                }
                INTENT_ACTION_END_UNLOCK ->
                    intent.getStringArrayExtra(ActiveUnlocks.EXTRA_GROUP_IDS)?.let(::endUnlocks)
                INTENT_ACTION_WARNING_SCREEN_VISIBILITY -> {
                    isWarningScreenVisible = intent.getBooleanExtra(
                        EXTRA_WARNING_SCREEN_VISIBLE,
                        false
                    )
                }
            }
        }
    }
}
