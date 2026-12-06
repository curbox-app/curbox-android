package neth.iecal.curbox.anti_stimulants

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.anti_stimulants.NudgeNotifier.Kind
import neth.iecal.curbox.anti_stimulants.NudgeNotifier.Win
import neth.iecal.curbox.data.models.NudgeConfig
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.hardcoded.ReelAppConfig
import neth.iecal.curbox.hardcoded.SMART_GROUP_APP_CATEGORIES
import neth.iecal.curbox.hardcoded.SMART_GROUP_NEVER_SUGGEST
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.getCurrentKeyboardPackageName
import neth.iecal.curbox.utils.getDefaultLauncherPackageName
import neth.iecal.curbox.utils.isActivePackage
import java.time.LocalDate
import java.time.LocalTime
import kotlin.random.Random

/**
 * Sends a friendly notification when phone use starts to look like autopilot: a long sitting in
 * a time sink app, a long reel streak, many unlocks in an hour, hopping between apps, a day far
 * past the usual one, or scrolling after bedtime.
 *
 * A few ideas keep nudges useful instead of annoying:
 * - A nudge interrupts the moment, so it names what is happening and asks a question.
 * - Nudges are spaced out and capped per day. Each one that gets ignored doubles the space,
 *   so a tired user is not flooded. Stopping after a nudge resets it.
 * - The tone gets bolder only while the same habit keeps going.
 * - "5 more min" lets the user set their own limit, then holds them to it.
 * - Closing the app after a nudge gets an instant cheer, right when it happens. Opening another
 *   feed within a couple of minutes gets a disappointed reaction instead, like a friend would.
 *   Turning the screen off stays silent, since a ping would only pull the user back.
 * - A stop counts for the backoff only once it proves real: the screen stays off for a while, or
 *   the user stays out of time sink apps for a couple of minutes.
 * - Nudges arrive a little off the clock, so they feel noticed rather than timed.
 *
 * Time sink apps are the apps in the user's block groups, short video apps, and apps Android
 * files as social, video, games, or news. Chat and email apps never count.
 *
 * All state is touched only on the main thread.
 */
class Nudges {

    companion object {
        const val ACTION_DONE = "neth.iecal.curbox.NUDGE_DONE"
        const val ACTION_SNOOZE = "neth.iecal.curbox.NUDGE_SNOOZE"

        private const val MINUTE_MS = 60_000L
        private const val TICK_MS = MINUTE_MS
        private const val USAGE_CHECK_MS = 5 * MINUTE_MS
        /** Leaving within this long after a nudge counts as listening to it. */
        private const val LISTEN_WINDOW_MS = 3 * MINUTE_MS
        /** Staying out of time sinks this long confirms a stop. Coming back sooner is a relapse. */
        private const val STAY_AWAY_MS = 2 * MINUTE_MS
        /** A screen off shorter than this is a glance, not a break. */
        private const val MIN_BREAK_MS = 2 * MINUTE_MS
        private const val MAX_JITTER_MINUTES = 3
        /** A quick trip to another app does not end a sitting. */
        private const val SITTING_GRACE_MS = 2 * MINUTE_MS
        private const val REEL_SITTING_GAP_MS = 10 * MINUTE_MS
        private const val BOUNCE_WINDOW_MS = 10 * MINUTE_MS
        private const val PICKUP_WINDOW_MS = 60 * MINUTE_MS
        private const val SNOOZE_MS = 5 * MINUTE_MS
        private const val UNLOCK_SETTLE_MS = 1_000L
        private const val MAX_BACKOFF = 4

        private const val MIN_BASELINE_DAYS = 3
        private const val MIN_COUNTED_DAY_MS = 30 * MINUTE_MS
        private const val MIN_OVER_USUAL_MS = 60 * MINUTE_MS
        private const val WAY_OVER_RATIO = 1.3

        private const val PREFS = "NudgePrefs"
        private const val KEY_DAY = "day"
        private const val KEY_SENT_TODAY = "sent_today"
    }

    private class Profile(
        val sessionFirstMinutes: Int,
        val sessionRepeatMinutes: Int,
        val reelStreak: Int,
        val pickupsPerHour: Int,
        val bouncesPerWindow: Int,
        val lateNightFirstMinutes: Int,
        val lateNightRepeatMinutes: Int,
        /** Shares of the usual day that each get one nudge. */
        val overUsualSteps: List<Double>,
        val gapMinutes: Int,
        val dailyCap: Int
    )

    private val profiles = mapOf(
        NudgeConfig.INTENSITY_CHILL to Profile(30, 25, 40, 14, 6, 15, 30, listOf(1.25), 20, 5),
        NudgeConfig.INTENSITY_BALANCED to Profile(20, 15, 25, 10, 5, 10, 20, listOf(1.0, 1.5), 12, 8),
        NudgeConfig.INTENSITY_STRICT to Profile(12, 10, 15, 7, 4, 5, 15, listOf(0.8, 1.0, 1.5), 8, 12),
    )

    /** A nudge waiting to see whether the user stops. */
    private class Pending(val at: Long, val isLateNight: Boolean)

    /** The user left after a nudge or a snooze. It counts as listening only if the break lasts. */
    private class Stop(val win: Win, val leftAt: Long)

    private lateinit var service: BaseBlockingService
    private lateinit var crashLogger: CrashLogger
    private lateinit var notifier: NudgeNotifier
    private lateinit var usageStatsHelper: UsageStatsHelper
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var destroyed = false
    private var receiversRegistered = false

    private var config = NudgeConfig(isEnabled = false)
    private var profile = profiles.getValue(NudgeConfig.INTENSITY_BALANCED)
    private var ignoredApps = emptySet<String>()
    private var groupApps = emptySet<String>()
    private var isUsageTrackingOn = true
    private var transientPackages = emptySet<String>()
    private var launcherPackage: String? = null
    private val timeSinkCache = mutableMapOf<String, Boolean>()

    private var currentPkg: String? = null
    private var isScreenOn = false
    private var screenOnSince = 0L

    private var sittingSince = 0L
    private var sittingLeftAt = 0L
    private var sessionLevel = 0
    private var sessionJitter = 0

    private var reelsInSitting = 0
    private var lastReelAt = 0L
    private var reelLevel = 0

    private val sinkOpens = ArrayDeque<Long>()
    private val pickups = ArrayDeque<Long>()
    private var lateNightLevel = 0

    private var usageDay: LocalDate? = null
    private var overUsualLevel = 0
    private var lastUsageCheckAt = 0L

    private var lastNudgeAt = 0L
    private var ignoredStreak = 0
    private var pending: Pending? = null
    private var snoozeUntil = 0L
    private var stop: Stop? = null
    private var screenOffAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            runSafely { onTick() }
            if (!destroyed && config.isEnabled && isScreenOn) handler.postDelayed(this, TICK_MS)
        }
    }

    private val snoozeEnd = Runnable { runSafely { onSnoozeEnd() } }

    private val stayedAway = Runnable { runSafely { onStayedAway() } }

    @Suppress("DEPRECATION")
    private val resumeForegroundApp = Runnable {
        runSafely {
            if (!config.isEnabled || !isScreenOn || currentPkg != null) return@runSafely
            val root = service.rootInActiveWindow ?: return@runSafely
            val pkg = try {
                root.packageName?.toString()
            } finally {
                root.recycle()
            }
            if (pkg != null && pkg !in transientPackages) onForegroundChanged(pkg)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (destroyed) return
            runSafely {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_ON -> onScreenOn()
                    Intent.ACTION_SCREEN_OFF -> onScreenOff()
                    Intent.ACTION_USER_PRESENT -> onUnlock()
                }
            }
        }
    }

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (destroyed) return
            runSafely {
                when (intent?.action) {
                    ACTION_DONE -> onDoneTapped()
                    ACTION_SNOOZE -> onSnoozeTapped()
                }
            }
        }
    }

    fun setup(service: BaseBlockingService) {
        this.service = service
        crashLogger = CrashLogger(service)
        notifier = NudgeNotifier(service)
        usageStatsHelper = UsageStatsHelper(service)
        launcherPackage = getDefaultLauncherPackageName(service.packageManager)
        transientPackages = setOfNotNull(
            "android",
            "com.android.systemui",
            getCurrentKeyboardPackageName(service)
        )
        isScreenOn = (service.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        if (isScreenOn) screenOnSince = SystemClock.elapsedRealtime()

        try {
            ContextCompat.registerReceiver(
                service,
                screenReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            ContextCompat.registerReceiver(
                service,
                actionReceiver,
                IntentFilter().apply {
                    addAction(ACTION_DONE)
                    addAction(ACTION_SNOOZE)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiversRegistered = true
        } catch (e: Exception) {
            crashLogger.logNonFatalError(e)
        }

        scope.launch {
            try {
                service.dataStoreManager.settings.collectLatest { applySettings(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                crashLogger.logNonFatalError(e)
            }
        }
    }

    private fun applySettings(settings: Settings) {
        val wasEnabled = config.isEnabled
        config = settings.nudgeConfig
        profile = profiles[config.intensity] ?: profiles.getValue(NudgeConfig.INTENSITY_BALANCED)
        ignoredApps = settings.usageTrackerIgnoredApps.toSet()
        groupApps = settings.blockedAppGroups.flatMap { it.selectedPackages }.toSet()
        isUsageTrackingOn = settings.isAppUsageTrackingEnabled
        timeSinkCache.clear()

        if (!config.isEnabled) {
            handler.removeCallbacksAndMessages(null)
            resetState()
        } else if (!wasEnabled && isScreenOn) {
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, TICK_MS)
        }
    }

    private fun resetState() {
        currentPkg = null
        sittingSince = 0L
        sittingLeftAt = 0L
        sessionLevel = 0
        reelsInSitting = 0
        reelLevel = 0
        sinkOpens.clear()
        pickups.clear()
        lateNightLevel = 0
        pending = null
        snoozeUntil = 0L
        stop = null
        screenOffAt = 0L
    }

    fun onEvent(event: AccessibilityEvent?) {
        if (destroyed || !config.isEnabled) return
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == currentPkg || pkg in transientPackages) return
        if (!service.isActivePackage(pkg)) return
        onForegroundChanged(pkg)
    }

    /** Called from the background worker, so the work moves to the main thread. */
    fun onReelCounted() {
        if (destroyed) return
        handler.post { runSafely { onReel() } }
    }

    private fun onForegroundChanged(pkg: String) {
        val now = SystemClock.elapsedRealtime()
        val previous = currentPkg
        val wasSink = previous != null && isTimeSink(previous)
        currentPkg = pkg

        // Opening another feed right after leaving is a relapse. At bedtime, any app but home is one.
        stop?.let { if (isTimeSink(pkg) || (it.win == Win.GOODNIGHT && pkg != launcherPackage)) onRelapse(it, pkg, now) }

        if (isTimeSink(pkg)) {
            val sittingEnded = sittingLeftAt != 0L && now - sittingLeftAt > SITTING_GRACE_MS
            if (sittingSince == 0L || sittingEnded) {
                sittingSince = now
                sessionLevel = 0
                sessionJitter = randomJitter()
            }
            sittingLeftAt = 0L
            // Hopping straight from one feed to another right after a nudge is a relapse too.
            if (wasSink && stop == null) stopWin(now)?.let { onRelapse(Stop(it, now), pkg, now) }
            recordSinkOpen(now)
        } else if (wasSink || pkg == launcherPackage) {
            if (wasSink) sittingLeftAt = now
            onLeftTimeSink(now, screenTurnedOff = false)
        }
    }

    private fun recordSinkOpen(now: Long) {
        sinkOpens.addLast(now)
        while (sinkOpens.isNotEmpty() && now - sinkOpens.first() > BOUNCE_WINDOW_MS) sinkOpens.removeFirst()
        if (sinkOpens.size >= profile.bouncesPerWindow &&
            tryNudge(Kind.BOUNCE, 1, count = sinkOpens.size, inApp = true)
        ) {
            sinkOpens.clear()
        }
    }

    private fun onReel() {
        if (!config.isEnabled) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastReelAt > REEL_SITTING_GAP_MS) {
            reelsInSitting = 0
            reelLevel = 0
        }
        lastReelAt = now
        reelsInSitting++
        if (reelsInSitting >= profile.reelStreak * (reelLevel + 1) &&
            tryNudge(Kind.REELS, reelLevel + 1, count = reelsInSitting, inApp = true)
        ) {
            reelLevel++
        }
    }

    private fun onTick() {
        if (!config.isEnabled || !isScreenOn) return
        val now = SystemClock.elapsedRealtime()

        pending?.let {
            if (now - it.at > LISTEN_WINDOW_MS && stop == null) {
                pending = null
                ignoredStreak = (ignoredStreak + 1).coerceAtMost(MAX_BACKOFF)
            }
        }

        if (sittingLeftAt != 0L && now - sittingLeftAt > SITTING_GRACE_MS) {
            sittingSince = 0L
            sittingLeftAt = 0L
            sessionLevel = 0
        }

        if (sittingSince != 0L && sittingLeftAt == 0L) {
            val minutes = ((now - sittingSince) / MINUTE_MS).toInt()
            val due = profile.sessionFirstMinutes + sessionLevel * profile.sessionRepeatMinutes + sessionJitter
            if (minutes >= due && tryNudge(Kind.SESSION, sessionLevel + 1, count = minutes, inApp = true)) {
                sessionLevel++
                sessionJitter = randomJitter()
            }
        }

        if (config.isLateNightOn && isLateNight() && screenOnSince != 0L && currentPkg != launcherPackage) {
            val minutes = ((now - screenOnSince) / MINUTE_MS).toInt()
            val due = profile.lateNightFirstMinutes + lateNightLevel * profile.lateNightRepeatMinutes
            if (minutes >= due &&
                tryNudge(Kind.LATE_NIGHT, lateNightLevel + 1, count = minutes, inApp = true, isLateNight = true)
            ) {
                lateNightLevel++
            }
        }

        if (now - lastUsageCheckAt >= USAGE_CHECK_MS) {
            lastUsageCheckAt = now
            checkUsageAgainstUsual()
        }
    }

    private fun checkUsageAgainstUsual() {
        if (!isUsageTrackingOn) return
        val today = LocalDate.now()
        if (usageDay != today) {
            usageDay = today
            overUsualLevel = 0
        }
        if (overUsualLevel >= profile.overUsualSteps.size) return

        scope.launch {
            try {
                val (todayMs, usualMs) = withContext(Dispatchers.IO) { loadTodayAndUsual(today) }
                    ?: return@launch
                if (destroyed || !config.isEnabled || usageDay != today) return@launch
                val step = profile.overUsualSteps.getOrNull(overUsualLevel) ?: return@launch
                if (todayMs < MIN_OVER_USUAL_MS || todayMs < usualMs * step) return@launch

                val level = if (todayMs >= usualMs * WAY_OVER_RATIO) 2 else 1
                val inApp = currentPkg?.let(::isTimeSink) == true
                if (tryNudge(Kind.OVER_USUAL, level, timeText = TimeTools.formatTimeForWidget(todayMs), inApp = inApp)) {
                    // Skips steps that today has already passed, so one jump sends one nudge.
                    while (overUsualLevel < profile.overUsualSteps.size &&
                        todayMs >= usualMs * profile.overUsualSteps[overUsualLevel]
                    ) {
                        overUsualLevel++
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                crashLogger.logNonFatalError(e)
            }
        }
    }

    /** Today's screen time and the median of recent days. Null until there is a week of history to compare with. */
    private suspend fun loadTodayAndUsual(today: LocalDate): Pair<Long, Long>? {
        val days = (0..7L).map { today.minusDays(it) }
        val usage = usageStatsHelper.getForegroundStatsByDays(days)
        val excluded = ignoredApps + setOfNotNull(launcherPackage)
        fun total(day: LocalDate) =
            usage[day].orEmpty().filter { it.packageName !in excluded }.sumOf { it.totalTime }

        val pastDays = days.drop(1).map(::total).filter { it >= MIN_COUNTED_DAY_MS }.sorted()
        if (pastDays.size < MIN_BASELINE_DAYS) return null
        val median = if (pastDays.size % 2 == 1) {
            pastDays[pastDays.size / 2]
        } else {
            (pastDays[pastDays.size / 2 - 1] + pastDays[pastDays.size / 2]) / 2
        }
        return Pair(total(today), median)
    }

    private fun onScreenOn() {
        isScreenOn = true
        screenOnSince = SystemClock.elapsedRealtime()
        lateNightLevel = 0
        if (config.isEnabled) {
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, TICK_MS)
        }
    }

    private fun onScreenOff() {
        val now = SystemClock.elapsedRealtime()
        isScreenOn = false
        screenOnSince = 0L
        handler.removeCallbacks(tick)
        if (currentPkg?.let(::isTimeSink) == true) sittingLeftAt = now
        currentPkg = null
        onLeftTimeSink(now, screenTurnedOff = true)
        if (stop != null) {
            handler.removeCallbacks(stayedAway)
            if (screenOffAt == 0L) screenOffAt = now
        }
    }

    private fun onUnlock() {
        if (!config.isEnabled) return
        // Unlocking straight back into an app sends no window change, so read it once the lock screen is gone.
        handler.removeCallbacks(resumeForegroundApp)
        handler.postDelayed(resumeForegroundApp, UNLOCK_SETTLE_MS)
        val now = SystemClock.elapsedRealtime()
        onBackFromBreak(now)
        pickups.addLast(now)
        while (pickups.isNotEmpty() && now - pickups.first() > PICKUP_WINDOW_MS) pickups.removeFirst()
        if (pickups.size >= profile.pickupsPerHour &&
            tryNudge(Kind.PICKUPS, 1, count = pickups.size, inApp = false)
        ) {
            // Starts the count over so the next nudge needs a fresh run of pickups.
            pickups.clear()
        }
    }

    /**
     * Cheers when the user closes the app soon after a nudge, or during a snooze, then watches
     * whether the stop lasts. Turning the screen off stays silent.
     */
    private fun onLeftTimeSink(now: Long, screenTurnedOff: Boolean) {
        if (stop != null) return
        val win = stopWin(now) ?: return
        stop = Stop(win, now)
        if (!screenTurnedOff) {
            notifier.postWin(win)
            scheduleStayedAway(STAY_AWAY_MS)
        }
    }

    /** What a stop right now would answer: a recent nudge or a running snooze. */
    private fun stopWin(now: Long): Win? {
        val nudge = pending
        return when {
            nudge != null && now - nudge.at <= LISTEN_WINDOW_MS ->
                if (nudge.isLateNight) Win.GOODNIGHT else Win.LISTENED
            snoozeUntil != 0L -> Win.KEPT_WORD
            else -> null
        }
    }

    private fun scheduleStayedAway(delayMs: Long) {
        handler.removeCallbacks(stayedAway)
        handler.postDelayed(stayedAway, delayMs.coerceAtLeast(0L))
    }

    /** The user stayed away long enough. Listening resets the backoff. */
    private fun onStayedAway() {
        if (stop == null || !isScreenOn) return
        stop = null
        markListened()
    }

    /** The user came back to the phone after turning the screen off during a stop. */
    private fun onBackFromBreak(now: Long) {
        val current = stop ?: return
        if (screenOffAt == 0L) return
        val away = now - screenOffAt
        screenOffAt = 0L
        if (away < MIN_BREAK_MS) {
            // Only a glance at the lock screen. Opening a feed now still counts as a relapse.
            scheduleStayedAway(STAY_AWAY_MS - (now - current.leftAt))
            return
        }
        stop = null
        markListened()
    }

    /** Only one reaction per nudge, so leaving and coming back again cannot loop cheers and groans. */
    private fun onRelapse(current: Stop, pkg: String, now: Long) {
        dropStop()
        pending = null
        snoozeUntil = 0L
        handler.removeCallbacks(snoozeEnd)
        ignoredStreak = (ignoredStreak + 1).coerceAtMost(MAX_BACKOFF)
        if (!notifier.canPost()) return
        notifier.postRelapse(current.win == Win.GOODNIGHT, appLabel(pkg), now - current.leftAt)
    }

    private fun markListened() {
        pending = null
        ignoredStreak = 0
        snoozeUntil = 0L
        handler.removeCallbacks(snoozeEnd)
        notifier.cancelNudge()
    }

    private fun dropStop() {
        stop = null
        screenOffAt = 0L
        handler.removeCallbacks(stayedAway)
    }

    private fun randomJitter() = Random.nextInt(MAX_JITTER_MINUTES + 1)

    private fun onDoneTapped() {
        notifier.cancelNudge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        }
        // Going home counts as closing the app, which cheers and starts watching the stop.
        service.pressHome()
    }

    private fun onSnoozeTapped() {
        notifier.cancelNudge()
        pending = null
        dropStop()
        snoozeUntil = SystemClock.elapsedRealtime() + SNOOZE_MS
        handler.removeCallbacks(snoozeEnd)
        handler.postDelayed(snoozeEnd, SNOOZE_MS)
    }

    private fun onSnoozeEnd() {
        if (snoozeUntil == 0L) return
        snoozeUntil = 0L
        val pkg = currentPkg
        if (!config.isEnabled || !isScreenOn || pkg == null || !isTimeSink(pkg)) return
        tryNudge(Kind.SNOOZE_OVER, 1, inApp = true, ignoreLimits = true)
    }

    /**
     * Posts a nudge unless one went out recently, today's cap is reached, or the user asked for
     * five more minutes. Returns whether it was posted.
     */
    private fun tryNudge(
        kind: Kind,
        level: Int,
        count: Int = 0,
        timeText: String = "",
        inApp: Boolean,
        isLateNight: Boolean = false,
        ignoreLimits: Boolean = false
    ): Boolean {
        if (!config.isEnabled) return false
        val now = SystemClock.elapsedRealtime()
        if (!ignoreLimits) {
            if (snoozeUntil != 0L) return false
            val gapMs = profile.gapMinutes * MINUTE_MS * (1L shl ignoredStreak).coerceAtMost(MAX_BACKOFF.toLong())
            if (lastNudgeAt != 0L && now - lastNudgeAt < gapMs) return false
            if (sentToday() >= profile.dailyCap) return false
        }
        if (!notifier.canPost()) return false

        val pkg = currentPkg
        val showActions = inApp && pkg != null && isTimeSink(pkg)
        notifier.postNudge(kind, level, pkg?.let(::appLabel).orEmpty(), count, timeText, showActions)
        lastNudgeAt = now
        countSent()
        pending = if (inApp) Pending(now, isLateNight) else null
        return true
    }

    private fun isLateNight(): Boolean {
        val now = LocalTime.now()
        val minutes = now.hour * 60 + now.minute
        val bedtime = config.bedtimeMinutes
        val wakeUp = NudgeConfig.WAKE_UP_MINUTES
        return if (bedtime > wakeUp) minutes >= bedtime || minutes < wakeUp
        else minutes in bedtime until wakeUp
    }

    private fun isTimeSink(pkg: String): Boolean = timeSinkCache.getOrPut(pkg) {
        when {
            pkg in ignoredApps || pkg in SMART_GROUP_NEVER_SUGGEST -> false
            pkg == service.packageName || pkg == launcherPackage -> false
            pkg in groupApps || pkg in ReelAppConfig.reelData || pkg in SMART_GROUP_APP_CATEGORIES -> true
            else -> try {
                when (service.packageManager.getApplicationInfo(pkg, 0).category) {
                    ApplicationInfo.CATEGORY_SOCIAL,
                    ApplicationInfo.CATEGORY_VIDEO,
                    ApplicationInfo.CATEGORY_GAME,
                    ApplicationInfo.CATEGORY_NEWS -> true
                    else -> false
                }
            } catch (e: Exception) {
                false
            }
        }
    }

    private fun appLabel(pkg: String): String = try {
        val pm = service.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun prefs() = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun sentToday(): Int {
        val prefs = prefs()
        return if (prefs.getString(KEY_DAY, null) == LocalDate.now().toString()) {
            prefs.getInt(KEY_SENT_TODAY, 0)
        } else 0
    }

    private fun countSent() {
        prefs().edit()
            .putString(KEY_DAY, LocalDate.now().toString())
            .putInt(KEY_SENT_TODAY, sentToday() + 1)
            .apply()
    }

    private inline fun runSafely(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            crashLogger.logNonFatalError(e)
        }
    }

    fun onDestroy() {
        if (destroyed) return
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        if (receiversRegistered) {
            try {
                service.unregisterReceiver(screenReceiver)
                service.unregisterReceiver(actionReceiver)
            } catch (e: Exception) {
                crashLogger.logNonFatalError(e)
            }
            receiversRegistered = false
        }
    }
}
