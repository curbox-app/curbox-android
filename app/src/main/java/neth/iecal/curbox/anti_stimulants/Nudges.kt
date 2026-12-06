package neth.iecal.curbox.anti_stimulants

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.media.AudioManager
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
import neth.iecal.curbox.anti_stimulants.NudgeNotifier.Actions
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
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Sends a friendly notification when phone use starts to look like autopilot: a long sitting in
 * a time sink app, a long reel streak, many unlocks in an hour, hopping between apps, a day far
 * past the usual one, or scrolling near and after bedtime.
 *
 * The design leans on what makes interruptions work instead of annoy:
 * - Timing. A session nudge waits for a natural pause, like a screen change or the next reel,
 *   because an interruption mid video gets swiped away.
 * - Autonomy. Nudges ask questions and offer choices. "5 more min" or "5 more reels" lets the
 *   user set their own limit, then holds them to it with only "I'm done" or "Help me stop".
 * - Their own words. The user can write down why they want to cut back, and hearing that
 *   back persuades better than any line Curbox could write.
 * - Instant feedback. Closing the app after a nudge gets a cheer within seconds, with a count
 *   of today's good stops. Jumping into another feed right after gets a sad reaction. Closing
 *   it again after that slip gets a comeback cheer, since recovering matters more than never slipping.
 *   Turning the screen off stays silent, since a ping would only pull the user back.
 * - No fatigue. Nudges are spaced, capped per day, and arrive a little off the clock. Each one
 *   ignored doubles the space. A kind of nudge that keeps getting ignored also needs more before
 *   it fires again, until the user listens to it once more.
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
        const val ACTION_SNOOZE_REELS = "neth.iecal.curbox.NUDGE_SNOOZE_REELS"

        private const val MINUTE_MS = 60_000L
        private const val TICK_MS = MINUTE_MS
        private const val USAGE_CHECK_MS = 5 * MINUTE_MS
        /** Leaving within this long after a nudge counts as listening to it. */
        private const val LISTEN_WINDOW_MS = 3 * MINUTE_MS
        /** Waits to see where the user lands, so a trip through recents into another feed is not cheered. */
        private const val CHEER_SETTLE_MS = 3_000L
        /** Staying out of time sinks this long confirms a stop. Coming back sooner is a relapse. */
        private const val STAY_AWAY_MS = 2 * MINUTE_MS
        /** A screen off shorter than this is a glance, not a break. */
        private const val MIN_BREAK_MS = 2 * MINUTE_MS
        /** After a relapse, closing the app within this long earns a comeback cheer. */
        private const val COMEBACK_WINDOW_MS = 3 * MINUTE_MS
        /** A due session nudge waits this long for a natural pause before it interrupts anyway. */
        private const val PAUSE_WAIT_MS = 90_000L
        private const val MAX_JITTER_MINUTES = 3
        /** A quick trip to another app does not end a sitting. */
        private const val SITTING_GRACE_MS = 2 * MINUTE_MS
        private const val REEL_SITTING_GAP_MS = 10 * MINUTE_MS
        private const val BOUNCE_WINDOW_MS = 10 * MINUTE_MS
        private const val PICKUP_WINDOW_MS = 60 * MINUTE_MS
        private const val SNOOZE_MS = 5 * MINUTE_MS
        private const val SNOOZE_REELS = 5
        /** A reel snooze ends quietly after this long, in case the user moved on to something else. */
        private const val REEL_SNOOZE_MAX_MS = 10 * MINUTE_MS
        private const val BEDTIME_HEADS_UP_MINUTES = 15
        /** How often a bolder nudge or a relapse quotes the user's own reason instead. */
        private const val REASON_CHANCE = 0.4
        private const val UNLOCK_SETTLE_MS = 1_000L
        private const val MAX_BACKOFF = 4
        private const val MAX_FATIGUE = 4
        private const val FATIGUE_STEP = 0.25

        private const val MIN_BASELINE_DAYS = 3
        private const val MIN_COUNTED_DAY_MS = 30 * MINUTE_MS
        private const val MIN_OVER_USUAL_MS = 60 * MINUTE_MS
        private const val WAY_OVER_RATIO = 1.3

        private const val PREFS = "NudgePrefs"
        private const val KEY_DAY = "day"
        private const val KEY_SENT_TODAY = "sent_today"
        private const val KEY_STOPS_DAY = "stops_day"
        private const val KEY_STOPS_TODAY = "stops_today"
        private const val KEY_STOPS_TOTAL = "stops_total"
        private const val KEY_BEDTIME_WARNED_DAY = "bedtime_warned_day"
        private const val KEY_FATIGUE_PREFIX = "fatigue_"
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
    private class Pending(val kind: Kind, val at: Long, val isLateNight: Boolean)

    /** The user left after a nudge, a snooze, or a relapse. It counts only if the break lasts. */
    private class Stop(val win: Win, val leftAt: Long, val kind: Kind?) {
        var cheered = false
        var counted = false
        var screenWentOff = false
    }

    private lateinit var service: BaseBlockingService
    private lateinit var crashLogger: CrashLogger
    private lateinit var notifier: NudgeNotifier
    private lateinit var usageStatsHelper: UsageStatsHelper
    private lateinit var audioManager: AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var destroyed = false
    private var receiversRegistered = false

    private var config = NudgeConfig(isEnabled = false)
    private var profile = profiles.getValue(NudgeConfig.INTENSITY_BALANCED)
    private var ignoredApps = emptySet<String>()
    private var nudgeIgnoredApps = emptySet<String>()
    private var groupApps = emptySet<String>()
    private var isUsageTrackingOn = true
    private var transientPackages = emptySet<String>()
    private var launcherPackage: String? = null
    private val timeSinkCache = mutableMapOf<String, Boolean>()
    private val fatigue = mutableMapOf<Kind, Int>()

    private var currentPkg: String? = null
    private var isScreenOn = false
    private var screenOnSince = 0L

    private var sittingSince = 0L
    private var sittingLeftAt = 0L
    private var sessionLevel = 0
    private var sessionJitter = 0
    /** When a session nudge became due. It waits for a pause, up to [PAUSE_WAIT_MS]. */
    private var sessionDueAt = 0L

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
    /** Reels left in a "5 more reels" snooze. Zero for a timed snooze. */
    private var snoozeReelsLeft = 0
    private var stop: Stop? = null
    private var screenOffAt = 0L
    private var comebackUntil = 0L

    private val tick = object : Runnable {
        override fun run() {
            runSafely { onTick() }
            if (!destroyed && config.isEnabled && isScreenOn) handler.postDelayed(this, TICK_MS)
        }
    }

    private val snoozeTimeUp = Runnable { runSafely { onSnoozeTimeUp() } }

    private val stayedAway = Runnable { runSafely { onStayedAway() } }

    private val cheer = Runnable { runSafely { onCheer() } }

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
                    ACTION_SNOOZE -> onSnoozeTapped(reels = false)
                    ACTION_SNOOZE_REELS -> onSnoozeTapped(reels = true)
                }
            }
        }
    }

    fun setup(service: BaseBlockingService) {
        this.service = service
        crashLogger = CrashLogger(service)
        notifier = NudgeNotifier(service)
        usageStatsHelper = UsageStatsHelper(service)
        audioManager = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        launcherPackage = getDefaultLauncherPackageName(service.packageManager)
        transientPackages = setOfNotNull(
            "android",
            "com.android.systemui",
            getCurrentKeyboardPackageName(service)
        )
        isScreenOn = (service.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        if (isScreenOn) screenOnSince = SystemClock.elapsedRealtime()
        val prefs = prefs()
        Kind.values().forEach { fatigue[it] = prefs.getInt(KEY_FATIGUE_PREFIX + it.name, 0) }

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
                    addAction(ACTION_SNOOZE_REELS)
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
        nudgeIgnoredApps = config.ignoredApps.toSet()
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
        sessionDueAt = 0L
        reelsInSitting = 0
        reelLevel = 0
        sinkOpens.clear()
        pickups.clear()
        lateNightLevel = 0
        pending = null
        snoozeUntil = 0L
        snoozeReelsLeft = 0
        stop = null
        screenOffAt = 0L
        comebackUntil = 0L
    }

    fun onEvent(event: AccessibilityEvent?) {
        if (destroyed || !config.isEnabled) return
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg in transientPackages) return
        if (pkg == currentPkg) {
            onPause()
            return
        }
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
        val isSink = isTimeSink(pkg)
        currentPkg = pkg
        // Opening Curbox itself, for example from "Help me stop", should clear the nudge.
        if (pkg == service.packageName) notifier.cancelNudge()

        val current = stop
        if (isSink && current != null) {
            onRelapse(current, pkg, now)
        } else if (isSink && wasSink) {
            // Hopping straight from one feed to another right after a nudge is a relapse too.
            stopWin(now)?.let { onRelapse(Stop(it, now, pending?.kind), pkg, now) }
        }

        if (isSink) {
            val sittingEnded = sittingLeftAt != 0L && now - sittingLeftAt > SITTING_GRACE_MS
            if (sittingSince == 0L || sittingEnded) {
                sittingSince = now
                sessionLevel = 0
                sessionDueAt = 0L
                sessionJitter = randomJitter()
            }
            sittingLeftAt = 0L
            recordSinkOpen(now)
        } else if (wasSink || pkg == launcherPackage) {
            if (wasSink) sittingLeftAt = now
            onLeftTimeSink(now, screenTurnedOff = false, quiet = pkg == service.packageName)
        }
    }

    private fun recordSinkOpen(now: Long) {
        sinkOpens.addLast(now)
        while (sinkOpens.isNotEmpty() && now - sinkOpens.first() > BOUNCE_WINDOW_MS) sinkOpens.removeFirst()
        if (sinkOpens.size >= scaled(profile.bouncesPerWindow, Kind.BOUNCE) &&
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

        if (snoozeReelsLeft > 0) {
            snoozeReelsLeft--
            if (snoozeReelsLeft == 0) {
                endSnooze()
                remindSnoozeOver(Kind.SNOOZE_OVER_REELS)
            }
            return
        }

        if (reelsInSitting >= scaled(profile.reelStreak, Kind.REELS) * (reelLevel + 1) &&
            tryNudge(Kind.REELS, reelLevel + 1, count = reelsInSitting, inApp = true)
        ) {
            reelLevel++
            return
        }
        // Swiping to the next reel is a natural pause.
        onPause()
    }

    /** A screen change inside the app, or the next reel. A good moment for a waiting session nudge. */
    private fun onPause() {
        if (sessionDueAt != 0L) sendSessionNudge(SystemClock.elapsedRealtime())
    }

    private fun sendSessionNudge(now: Long) {
        sessionDueAt = 0L
        if (sittingSince == 0L || sittingLeftAt != 0L) return
        val minutes = ((now - sittingSince) / MINUTE_MS).toInt()
        if (tryNudge(Kind.SESSION, sessionLevel + 1, count = minutes, inApp = true)) {
            sessionLevel++
            sessionJitter = randomJitter()
        }
    }

    private fun onTick() {
        if (!config.isEnabled || !isScreenOn) return
        val now = SystemClock.elapsedRealtime()

        pending?.let {
            if (now - it.at > LISTEN_WINDOW_MS && stop == null) {
                pending = null
                ignoredStreak = (ignoredStreak + 1).coerceAtMost(MAX_BACKOFF)
                addFatigue(it.kind)
            }
        }

        if (sittingLeftAt != 0L && now - sittingLeftAt > SITTING_GRACE_MS) {
            sittingSince = 0L
            sittingLeftAt = 0L
            sessionLevel = 0
            sessionDueAt = 0L
        }

        if (sittingSince != 0L && sittingLeftAt == 0L) {
            val minutes = ((now - sittingSince) / MINUTE_MS).toInt()
            val due = scaled(
                profile.sessionFirstMinutes + sessionLevel * profile.sessionRepeatMinutes,
                Kind.SESSION
            ) + sessionJitter
            if (minutes >= due) {
                if (sessionDueAt == 0L) sessionDueAt = now
                else if (now - sessionDueAt >= PAUSE_WAIT_MS) sendSessionNudge(now)
            }
        }

        checkBedtimeSoon()

        if (config.isLateNightOn && isLateNight() && screenOnSince != 0L &&
            currentPkg != launcherPackage && currentPkg !in nudgeIgnoredApps
        ) {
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

    /** A heads up shortly before bedtime gives the user time to find a stopping point on their own. */
    private fun checkBedtimeSoon() {
        if (!config.isLateNightOn || isLateNight()) return
        if (currentPkg?.let(::isTimeSink) != true) return
        val now = LocalTime.now()
        val minutesLeft = (config.bedtimeMinutes - (now.hour * 60 + now.minute) + 24 * 60) % (24 * 60)
        if (minutesLeft !in 1..BEDTIME_HEADS_UP_MINUTES) return
        val today = LocalDate.now().toString()
        if (prefs().getString(KEY_BEDTIME_WARNED_DAY, null) == today) return
        if (tryNudge(Kind.BEDTIME_SOON, 1, count = minutesLeft, inApp = false)) {
            prefs().edit().putString(KEY_BEDTIME_WARNED_DAY, today).apply()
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
        sessionDueAt = 0L
        handler.removeCallbacks(tick)
        if (currentPkg?.let(::isTimeSink) == true) sittingLeftAt = now
        currentPkg = null
        onLeftTimeSink(now, screenTurnedOff = true, quiet = true)
        if (stop != null) {
            // Locking the phone is the best kind of stop. A cheer now would only light the screen back up.
            handler.removeCallbacks(cheer)
            handler.removeCallbacks(stayedAway)
            stop?.screenWentOff = true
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
        if (pickups.size >= scaled(profile.pickupsPerHour, Kind.PICKUPS) &&
            tryNudge(Kind.PICKUPS, 1, count = pickups.size, inApp = false)
        ) {
            // Starts the count over so the next nudge needs a fresh run of pickups.
            pickups.clear()
        }
    }

    /** What leaving right now would answer: a recent nudge, a running snooze, or a recent relapse. */
    private fun stopWin(now: Long): Win? {
        val nudge = pending
        return when {
            nudge != null && now - nudge.at <= LISTEN_WINDOW_MS -> when {
                nudge.kind == Kind.SNOOZE_OVER || nudge.kind == Kind.SNOOZE_OVER_REELS -> Win.KEPT_WORD
                nudge.isLateNight -> Win.GOODNIGHT
                else -> Win.LISTENED
            }
            snoozeUntil != 0L -> Win.KEPT_WORD
            comebackUntil > now -> Win.COMEBACK
            else -> null
        }
    }

    /**
     * Starts watching a stop, and cheers once the user lands somewhere that is not a feed.
     * [quiet] skips the cheer, for a screen turning off or the user opening Curbox for help.
     */
    private fun onLeftTimeSink(now: Long, screenTurnedOff: Boolean, quiet: Boolean) {
        if (stop != null) return
        val win = stopWin(now) ?: return
        stop = Stop(win, now, pending?.kind)
        comebackUntil = 0L
        if (screenTurnedOff) return
        if (!quiet) {
            handler.removeCallbacks(cheer)
            handler.postDelayed(cheer, CHEER_SETTLE_MS)
        }
        scheduleStayedAway(STAY_AWAY_MS)
    }

    private fun onCheer() {
        val current = stop ?: return
        if (!isScreenOn || current.cheered) return
        current.cheered = true
        countStop(current)
        val prefs = prefs()
        notifier.postWin(current.win, prefs.getInt(KEY_STOPS_TODAY, 0), prefs.getInt(KEY_STOPS_TOTAL, 0))
    }

    private fun scheduleStayedAway(delayMs: Long) {
        handler.removeCallbacks(stayedAway)
        handler.postDelayed(stayedAway, delayMs.coerceAtLeast(0L))
    }

    private fun onStayedAway() {
        val current = stop ?: return
        if (!isScreenOn) return
        stop = null
        markListened(current)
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
        markListened(current)
    }

    /**
     * The user opened a feed right after leaving. Reacts once per nudge, so leaving and coming back
     * cannot loop cheers and groans. A slip after a comeback stays silent.
     */
    private fun onRelapse(current: Stop, pkg: String, now: Long) {
        dropStop()
        uncountStop(current)
        pending = null
        endSnooze()
        if (current.win == Win.COMEBACK) {
            comebackUntil = 0L
            return
        }
        ignoredStreak = (ignoredStreak + 1).coerceAtMost(MAX_BACKOFF)
        current.kind?.let(::addFatigue)
        comebackUntil = now + COMEBACK_WINDOW_MS
        if (!notifier.canPost() || isInCall()) return
        notifier.postRelapse(
            isLateNight = current.win == Win.GOODNIGHT,
            isHop = !current.cheered && !current.screenWentOff,
            appName = appLabel(pkg),
            appPkg = pkg,
            awayMs = now - current.leftAt,
            reason = maybeReason()
        )
    }

    private fun markListened(current: Stop) {
        countStop(current)
        current.kind?.let(::clearFatigue)
        pending = null
        ignoredStreak = 0
        comebackUntil = 0L
        endSnooze()
        notifier.cancelNudge()
    }

    private fun dropStop() {
        stop = null
        screenOffAt = 0L
        handler.removeCallbacks(stayedAway)
        handler.removeCallbacks(cheer)
    }

    private fun onDoneTapped() {
        notifier.cancelNudge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        }
        // Going home counts as closing the app, which cheers and starts watching the stop.
        service.pressHome()
    }

    private fun onSnoozeTapped(reels: Boolean) {
        notifier.cancelNudge()
        pending = null
        dropStop()
        comebackUntil = 0L
        val length = if (reels) REEL_SNOOZE_MAX_MS else SNOOZE_MS
        snoozeUntil = SystemClock.elapsedRealtime() + length
        // The reel counter fires when a reel starts, so the reminder waits for the one after the fifth.
        snoozeReelsLeft = if (reels) SNOOZE_REELS + 1 else 0
        handler.removeCallbacks(snoozeTimeUp)
        handler.postDelayed(snoozeTimeUp, length)
    }

    private fun onSnoozeTimeUp() {
        if (snoozeUntil == 0L) return
        val wasReels = snoozeReelsLeft > 0
        endSnooze()
        // A reel snooze that runs out of time means the user drifted off reels, so there is nothing to hold.
        if (!wasReels) remindSnoozeOver(Kind.SNOOZE_OVER)
    }

    private fun remindSnoozeOver(kind: Kind) {
        val pkg = currentPkg
        if (!config.isEnabled || !isScreenOn || pkg == null || !isTimeSink(pkg)) return
        tryNudge(kind, 1, count = SNOOZE_REELS, inApp = true, ignoreLimits = true)
    }

    private fun endSnooze() {
        snoozeUntil = 0L
        snoozeReelsLeft = 0
        handler.removeCallbacks(snoozeTimeUp)
    }

    /**
     * Posts a nudge unless one went out recently, today's cap is reached, the user asked for
     * more time, or a call is going on. Returns whether it was posted.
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
        if (!config.isEnabled || isInCall()) return false
        val now = SystemClock.elapsedRealtime()
        if (!ignoreLimits) {
            if (snoozeUntil != 0L) return false
            val gapMs = profile.gapMinutes * MINUTE_MS * (1L shl ignoredStreak).coerceAtMost(MAX_BACKOFF.toLong())
            if (lastNudgeAt != 0L && now - lastNudgeAt < gapMs) return false
            if (sentToday() >= profile.dailyCap) return false
        }
        if (!notifier.canPost()) return false

        val pkg = currentPkg
        val inSink = inApp && pkg != null && isTimeSink(pkg)
        val actions = when {
            !inSink -> Actions.NONE
            kind == Kind.SNOOZE_OVER || kind == Kind.SNOOZE_OVER_REELS -> Actions.STOP_OR_HELP
            kind == Kind.REELS -> Actions.STOP_OR_MORE_REELS
            else -> Actions.STOP_OR_MORE_TIME
        }
        // Once the gentle lines have not worked, the user's own reason speaks louder than ours.
        val reason = if (level >= 2 && (kind == Kind.SESSION || kind == Kind.REELS)) maybeReason() else ""
        val shownKind = if (reason.isNotEmpty()) Kind.REASON else kind
        notifier.postNudge(shownKind, level, pkg?.let(::appLabel).orEmpty(), pkg, count, timeText, actions, reason)
        lastNudgeAt = now
        countSent()
        pending = if (inApp) Pending(kind, now, isLateNight) else null
        return true
    }

    private fun maybeReason(): String {
        val reason = config.reason.trim()
        return if (reason.isNotEmpty() && Random.nextDouble() < REASON_CHANCE) reason else ""
    }

    private fun isInCall(): Boolean = audioManager.mode == AudioManager.MODE_IN_CALL ||
        audioManager.mode == AudioManager.MODE_IN_COMMUNICATION

    private fun isLateNight(): Boolean {
        val now = LocalTime.now()
        val minutes = now.hour * 60 + now.minute
        val bedtime = config.bedtimeMinutes
        val wakeUp = NudgeConfig.WAKE_UP_MINUTES
        return if (bedtime > wakeUp) minutes >= bedtime || minutes < wakeUp
        else minutes in bedtime until wakeUp
    }

    private fun randomJitter() = Random.nextInt(MAX_JITTER_MINUTES + 1)

    /** Raises a threshold for a kind of nudge the user keeps ignoring, up to double. */
    private fun scaled(threshold: Int, kind: Kind): Int =
        (threshold * (1 + FATIGUE_STEP * (fatigue[kind] ?: 0))).roundToInt()

    private fun addFatigue(kind: Kind) = setFatigue(kind, ((fatigue[kind] ?: 0) + 1).coerceAtMost(MAX_FATIGUE))

    private fun clearFatigue(kind: Kind) = setFatigue(kind, 0)

    private fun setFatigue(kind: Kind, value: Int) {
        if (fatigue[kind] == value) return
        fatigue[kind] = value
        prefs().edit().putInt(KEY_FATIGUE_PREFIX + kind.name, value).apply()
    }

    private fun isTimeSink(pkg: String): Boolean = timeSinkCache.getOrPut(pkg) {
        when {
            pkg in ignoredApps || pkg in nudgeIgnoredApps || pkg in SMART_GROUP_NEVER_SUGGEST -> false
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

    /** Good stops feed the "3 today" and milestone cheers. A stop undone by a relapse is taken back. */
    private fun countStop(current: Stop) {
        if (current.counted) return
        current.counted = true
        changeStops(+1)
    }

    private fun uncountStop(current: Stop) {
        if (!current.counted) return
        current.counted = false
        changeStops(-1)
    }

    private fun changeStops(delta: Int) {
        val prefs = prefs()
        val today = LocalDate.now().toString()
        val todayCount = if (prefs.getString(KEY_STOPS_DAY, null) == today) prefs.getInt(KEY_STOPS_TODAY, 0) else 0
        prefs.edit()
            .putString(KEY_STOPS_DAY, today)
            .putInt(KEY_STOPS_TODAY, (todayCount + delta).coerceAtLeast(0))
            .putInt(KEY_STOPS_TOTAL, (prefs.getInt(KEY_STOPS_TOTAL, 0) + delta).coerceAtLeast(0))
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
