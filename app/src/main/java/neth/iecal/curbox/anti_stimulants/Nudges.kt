package neth.iecal.curbox.anti_stimulants

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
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
import neth.iecal.curbox.anti_stimulants.NudgeNotifier.Facts
import neth.iecal.curbox.anti_stimulants.NudgeNotifier.Kind
import neth.iecal.curbox.anti_stimulants.NudgeNotifier.Win
import neth.iecal.curbox.data.models.NudgeConfig
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.hardcoded.ReelAppConfig
import neth.iecal.curbox.hardcoded.SMART_GROUP_APP_CATEGORIES
import neth.iecal.curbox.hardcoded.SMART_GROUP_NEVER_SUGGEST
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.ui.fragments.main.usage.AppUsageStat
import neth.iecal.curbox.ui.fragments.main.usage.SmartAppCategory
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.getCurrentKeyboardPackageName
import neth.iecal.curbox.utils.getDefaultLauncherPackageName
import neth.iecal.curbox.utils.isActivePackage
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.random.Random

/**
 * Sends a friendly notification when phone use starts to look like autopilot: a long sitting in
 * a time sink app, a long run of short videos, opening the same apps again and again, a day far
 * past the usual one, or scrolling near and after bedtime.
 *
 * A nudge only helps when it is true and comes at a good moment, so these rules apply to all:
 * - Only time sinks count. Those are social, video, game, and news apps, short video apps, and
 *   apps in the user's active block groups. Chat, email, maps, and the rest never cause a nudge.
 * - Only drifting counts. Time spent typing is talking to people or looking something up.
 * - A sitting survives short trips to other apps, and ends after a real break.
 * - A due nudge waits for a natural pause: a scroll, a new screen, or the next short video. How
 *   long it may wait depends on the app, since a movie or a match deserves more patience.
 * - Nothing is sent during calls, while typing, in Do Not Disturb, or right after opening an app.
 * - Nudges are spaced and capped per day. Each one ignored doubles the space, and a kind that keeps
 *   getting ignored needs more before it fires again, until the user listens to it once more.
 *
 * "5 more min" or "5 more videos" lets the user set their own limit, then holds them to it.
 * Going to the home screen after a nudge gets a cheer. Only a user who saw that cheer can get a
 * "back already?" nudge, since anyone else just stepped out, like to answer a message.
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
        const val LISTEN_WINDOW_MS = 3 * MINUTE_MS
        /** Staying out of time sinks this long ends a sitting. */
        private const val BREAK_MS = 5 * MINUTE_MS
        /** Nothing is sent this soon after opening an app, when the user likely came for something. */
        private const val MIN_VISIT_MS = MINUTE_MS
        /** Time this close to the last key press counts as typing, not drifting. */
        private const val CHAT_WINDOW_MS = MINUTE_MS
        /** A nudge waits until the user has not typed for this long. */
        private const val TYPING_HOLD_MS = 20_000L

        /** Leaving an app sooner than this does not count as opening it. */
        private const val OPEN_SETTLE_MS = 5_000L
        /** Coming back to the same app within this long continues the last visit. */
        private const val SAME_VISIT_MS = MINUTE_MS
        private const val OPENS_WINDOW_MS = 60 * MINUTE_MS

        /** Waits to see where the user goes, so a trip through the home screen to another app is not cheered. */
        private const val CHEER_SETTLE_MS = 3_000L
        /** Staying out of time sinks this long confirms a stop. */
        private const val STAY_AWAY_MS = 2 * MINUTE_MS
        /** Opening an app by accident right after a stop is not a relapse. */
        private const val RELAPSE_SETTLE_MS = 10_000L

        private const val SNOOZE_MS = 5 * MINUTE_MS
        private const val SNOOZE_REELS = 5
        /** A reel snooze ends quietly after this long, in case the user moved on to something else. */
        private const val REEL_SNOOZE_MAX_MS = 10 * MINUTE_MS

        private const val DAY_MINUTES = 24 * 60
        private const val BEDTIME_HEADS_UP_MINUTES = 15
        /** Not using the phone this long after bedtime means the user slept, so the night is over. */
        private const val SLEEP_MS = 4 * 60 * MINUTE_MS

        /** How often a repeated nudge quotes the user's own reason instead. */
        private const val REASON_CHANCE = 0.4
        /** Apps with a smaller share of the sitting than this are not named. */
        private const val MIN_NAMED_SHARE = 0.15
        private const val FOREGROUND_RECHECK_MS = 500L
        private const val UNLOCK_SETTLE_MS = 1_000L
        private const val TABLET_WIDTH_DP = 600
        private const val MAX_BACKOFF = 4
        private const val MAX_FATIGUE = 4
        private const val FATIGUE_STEP = 0.25

        private const val MIN_BASELINE_DAYS = 3
        private const val MIN_COUNTED_DAY_MS = 30 * MINUTE_MS
        private const val MIN_USUAL_MS = 15 * MINUTE_MS
        private const val MIN_OVER_USUAL_MS = 20 * MINUTE_MS

        private const val PREFS = "NudgePrefs"
        private const val KEY_DAY = "day"
        private const val KEY_SENT_TODAY = "sent_today"
        private const val KEY_STOPS_DAY = "stops_day"
        private const val KEY_STOPS_TODAY = "stops_today"
        private const val KEY_STOPS_TOTAL = "stops_total"
        private const val KEY_BEDTIME_WARNED_DAY = "bedtime_warned_day"
        private const val KEY_OVER_USUAL_DAY = "over_usual_day"
        private const val KEY_OVER_USUAL_STEPS = "over_usual_steps"
        private const val KEY_FATIGUE_PREFIX = "fatigue_"
    }

    /**
     * [patience] stretches how long a sitting may run before a nudge. [maxWaitMs] is how long a
     * due nudge waits for a natural pause before it interrupts anyway.
     */
    private enum class SinkType(val patience: Double, val maxWaitMs: Long) {
        /** Endless feeds, and any other app in the user's block groups. */
        FEED(1.0, 90_000L),
        GAME(1.5, 10 * MINUTE_MS),
        VIDEO(2.0, 30 * MINUTE_MS)
    }

    private class Profile(
        val sessionFirstMinutes: Int,
        val sessionRepeatMinutes: Int,
        val reelStreak: Int,
        val opensPerHour: Int,
        val lateNightFirstMinutes: Int,
        val lateNightRepeatMinutes: Int,
        /** Multiples of the usual day that each get one nudge. */
        val overUsualSteps: List<Double>,
        val gapMinutes: Int,
        val dailyCap: Int
    )

    private val profiles = mapOf(
        NudgeConfig.INTENSITY_CHILL to Profile(30, 30, 40, 10, 15, 30, listOf(1.5), 30, 4),
        NudgeConfig.INTENSITY_BALANCED to Profile(20, 20, 25, 7, 10, 20, listOf(1.25, 2.0), 20, 6),
        NudgeConfig.INTENSITY_STRICT to Profile(12, 12, 15, 5, 5, 15, listOf(1.1, 1.5, 2.0), 10, 10),
    )

    /** A nudge that is ready to go. [onSent] runs only once it is posted. */
    private class Due(val kind: Kind, val level: Int, val facts: Facts, val onSent: () -> Unit = {})

    /** A sent nudge waiting to see whether the user stops, which would earn them [win]. */
    private class Pending(val kind: Kind, val win: Win, val at: Long)

    /** The user left [pkg] after a nudge. It counts only if the break lasts. */
    private class Stop(val kind: Kind, val win: Win, val pkg: String, val leftAt: Long) {
        var cheered = false
        var counted = false
    }

    private class Open(val pkg: String, val at: Long)

    private class DayUsage(val day: LocalDate, val todayMs: Long, val usualMs: Long)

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
    private var groupApps = emptySet<String>()
    private var isUsageTrackingOn = true
    private var transientPackages = emptySet<String>()
    private var keyboardPackage: String? = null
    private var launcherPackage: String? = null
    private val sinkTypes = mutableMapOf<String, SinkType?>()
    private val fatigue = mutableMapOf<Kind, Int>()

    private var currentPkg: String? = null
    private var isScreenOn = false
    /** When the user last turned the screen off after using an app. */
    private var lastUsedAt = 0L
    private var lastTypedAt = 0L

    /** When the user last came into a time sink from somewhere else. */
    private var enteredSinkAt = 0L
    private var leftSinkAt = 0L
    private var leftSinkPkg: String? = null

    // The current sitting. Time is only counted while a time sink is on screen.
    private var countedUntil = 0L
    private val appMs = mutableMapOf<String, Long>()
    private var driftSinceNudgeMs = 0L
    private var reelsInSitting = 0
    private var reelsSinceNudge = 0
    private var nudgesInSitting = 0

    private val opens = ArrayDeque<Open>()

    private var night: LocalDate? = null
    private var sleptNight: LocalDate? = null
    private var nightDriftSinceNudgeMs = 0L
    private var nightNudges = 0

    private var dayUsage: DayUsage? = null
    private var lastUsageCheckAt = 0L

    /** When the waiting nudge became due, or zero when none is. */
    private var dueSince = 0L
    private var lastNudgeAt = 0L
    private var ignoredStreak = 0
    private var pending: Pending? = null
    private var stop: Stop? = null
    private var relapse: Stop? = null
    private var snoozeUntil = 0L
    /** Reels left in a "5 more videos" snooze. Zero for a timed snooze. */
    private var snoozeReelsLeft = 0

    private val tick = object : Runnable {
        override fun run() {
            runSafely { onTick() }
            if (!destroyed && config.isEnabled && isScreenOn) handler.postDelayed(this, TICK_MS)
        }
    }

    private val recheckForeground = Runnable { runSafely { readForeground() } }
    private val openSettled = Runnable { runSafely { onOpenSettled() } }
    private val snoozeTimeUp = Runnable { runSafely { onSnoozeTimeUp() } }
    private val stayedAway = Runnable { runSafely { stop?.let(::confirmStop) } }
    private val cheer = Runnable { runSafely { onCheer() } }
    private val relapseSettled = Runnable { runSafely { onRelapseSettled() } }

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
        keyboardPackage = getCurrentKeyboardPackageName(service)
        transientPackages = setOfNotNull("android", "com.android.systemui", keyboardPackage)
        isScreenOn = (service.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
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
        // Counts the time so far under the old rules, before an app can become a time sink or stop being one.
        countSinkTime(SystemClock.elapsedRealtime())
        val wasEnabled = config.isEnabled
        config = settings.nudgeConfig
        profile = profiles[config.intensity] ?: profiles.getValue(NudgeConfig.INTENSITY_BALANCED)
        ignoredApps = (settings.usageTrackerIgnoredApps + config.ignoredApps).toSet()
        groupApps = settings.blockedAppGroups.filter { it.isActive }.flatMap { it.selectedPackages }.toSet()
        isUsageTrackingOn = settings.isAppUsageTrackingEnabled
        sinkTypes.clear()

        if (!config.isEnabled) {
            handler.removeCallbacksAndMessages(null)
            if (wasEnabled) notifier.cancelAll()
            resetState()
        } else if (!wasEnabled && isScreenOn) {
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, TICK_MS)
        }
    }

    private fun resetState() {
        currentPkg = null
        leftSinkAt = 0L
        leftSinkPkg = null
        resetSitting()
        opens.clear()
        nightDriftSinceNudgeMs = 0L
        nightNudges = 0
        dueSince = 0L
        pending = null
        stop = null
        relapse = null
        snoozeUntil = 0L
        snoozeReelsLeft = 0
    }

    private fun resetSitting() {
        appMs.clear()
        driftSinceNudgeMs = 0L
        reelsInSitting = 0
        reelsSinceNudge = 0
        nudgesInSitting = 0
    }

    fun onEvent(event: AccessibilityEvent?) {
        if (destroyed || !config.isEnabled || event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> event.packageName?.toString()?.let(::onWindowChanged)
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> if (event.packageName?.toString() == currentPkg) onTyped()
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> if (event.packageName?.toString() == currentPkg) onPause()
        }
    }

    /** Called from the background worker, so the work moves to the main thread. */
    fun onReelCounted(packageName: String) {
        if (destroyed) return
        handler.post { runSafely { onReel(packageName) } }
    }

    // Where the user is

    private fun onWindowChanged(pkg: String) {
        // Some text boxes hide what is typed in them, but the keyboard still shows up.
        if (pkg == keyboardPackage) onTyped()
        if (pkg in transientPackages) return
        if (pkg == currentPkg) {
            onPause()
        } else if (service.isActivePackage(pkg)) {
            onForegroundChanged(pkg)
        } else {
            // A new window can be announced just before it becomes the active one.
            handler.removeCallbacks(recheckForeground)
            handler.postDelayed(recheckForeground, FOREGROUND_RECHECK_MS)
        }
    }

    /** Reads the app on screen, for moments that send no window change, like unlocking into an open app. */
    @Suppress("DEPRECATION")
    private fun readForeground() {
        if (!config.isEnabled || !isScreenOn) return
        val root = service.rootInActiveWindow ?: return
        val pkg = try {
            root.packageName?.toString()
        } finally {
            root.recycle()
        }
        if (pkg != null && pkg != currentPkg && pkg !in transientPackages) onForegroundChanged(pkg)
    }

    private fun onForegroundChanged(pkg: String) {
        val now = SystemClock.elapsedRealtime()
        countSinkTime(now)
        val previous = currentPkg
        currentPkg = pkg
        if (previous == null) checkIfSlept(now)

        val previousSink = previous?.takeIf { sinkType(it) != null }
        if (sinkType(pkg) != null) {
            onSinkOpened(previous, cameFromSink = previousSink != null, now = now)
        } else if (previousSink != null) {
            onSinkLeft(previousSink, now)
            if (pkg == launcherPackage && stop != null) handler.postDelayed(cheer, CHEER_SETTLE_MS)
        }
    }

    private fun onSinkOpened(previous: String?, cameFromSink: Boolean, now: Long) {
        dueSince = 0L
        if (!cameFromSink) {
            if (now - leftSinkAt >= BREAK_MS) resetSitting()
            enteredSinkAt = now
            onBackInSink(now)
        }
        // Coming from the home or lock screen is a choice. A link or a switch back from a chat is not.
        handler.removeCallbacks(openSettled)
        if (previous == null || previous == launcherPackage) handler.postDelayed(openSettled, OPEN_SETTLE_MS)
    }

    private fun onSinkLeft(pkg: String, now: Long) {
        leftSinkAt = now
        leftSinkPkg = pkg
        dueSince = 0L
        handler.removeCallbacks(openSettled)
        handler.removeCallbacks(relapseSettled)
        relapse = null
        // A nudge talks about the app on screen, so it makes no sense anywhere else.
        notifier.cancelNudge()

        val nudge = pending ?: return
        if (stop != null || now - nudge.at > LISTEN_WINDOW_MS) return
        stop = Stop(nudge.kind, nudge.win, pkg, now)
        handler.postDelayed(stayedAway, STAY_AWAY_MS)
    }

    private fun countSinkTime(now: Long) {
        val elapsed = now - countedUntil
        countedUntil = now
        val pkg = currentPkg ?: return
        if (sinkType(pkg) == null) return
        appMs[pkg] = (appMs[pkg] ?: 0L) + elapsed
        if (now - lastTypedAt < CHAT_WINDOW_MS) return
        driftSinceNudgeMs += elapsed
        if (isLateNight()) nightDriftSinceNudgeMs += elapsed
    }

    private fun onTyped() {
        lastTypedAt = SystemClock.elapsedRealtime()
        if (currentSink() == null) return
        // Opening an app to write to someone or search for something is not a habit.
        val lastOpen = opens.lastOrNull() ?: return
        if (lastOpen.at >= enteredSinkAt) opens.removeLast()
    }

    private fun onScreenOn() {
        isScreenOn = true
        if (config.isEnabled) {
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, TICK_MS)
        }
    }

    private fun onScreenOff() {
        isScreenOn = false
        if (!config.isEnabled) return
        val now = SystemClock.elapsedRealtime()
        countSinkTime(now)
        val pkg = currentPkg
        currentPkg = null
        handler.removeCallbacks(tick)
        handler.removeCallbacks(recheckForeground)
        if (pkg != null) {
            lastUsedAt = now
            if (sinkType(pkg) != null) onSinkLeft(pkg, now)
        }
        // Locking the phone is the best kind of stop. Anything shown now would only light the screen back up.
        handler.removeCallbacks(cheer)
        handler.removeCallbacks(stayedAway)
        endSnooze()
        notifier.cancelAll()
    }

    private fun onUnlock() {
        if (!config.isEnabled) return
        // Timers stop while the phone sleeps, so a stop is picked up again here.
        stop?.let {
            val left = STAY_AWAY_MS - (SystemClock.elapsedRealtime() - it.leftAt)
            if (left <= 0L) confirmStop(it) else handler.postDelayed(stayedAway, left)
        }
        handler.removeCallbacks(recheckForeground)
        handler.postDelayed(recheckForeground, UNLOCK_SETTLE_MS)
    }

    // Deciding when to nudge

    private fun onTick() {
        if (!config.isEnabled || !isScreenOn) return
        readForeground()
        val now = SystemClock.elapsedRealtime()
        countSinkTime(now)

        pending?.let {
            if (stop == null && now - it.at > LISTEN_WINDOW_MS) {
                pending = null
                // A relapse was already counted, and a bedtime heads up does not ask to stop right away.
                if (it.win != Win.COMEBACK && it.kind != Kind.BEDTIME_SOON) countIgnored(it.kind)
            }
        }

        if (currentSink() == null) return
        refreshDayUsage(now)
        sendDueNudge(now, atPause = false)
    }

    /** A scroll or a new screen inside the app. A good moment for a nudge that is waiting. */
    private fun onPause() {
        if (dueSince == 0L || isWatchingFullScreen()) return
        val now = SystemClock.elapsedRealtime()
        countSinkTime(now)
        sendDueNudge(now, atPause = true)
    }

    private fun onReel(pkg: String) {
        if (!config.isEnabled || pkg != currentPkg || sinkType(pkg) == null) return
        reelsInSitting++
        reelsSinceNudge++

        if (snoozeReelsLeft > 0) {
            snoozeReelsLeft--
            if (snoozeReelsLeft == 0) {
                endSnooze()
                remindSnoozeOver(Kind.SNOOZE_OVER_REELS)
            }
            return
        }

        // Swiping to the next reel is a natural pause for every kind of nudge.
        val now = SystemClock.elapsedRealtime()
        countSinkTime(now)
        sendDueNudge(now, atPause = true)
    }

    private fun sendDueNudge(now: Long, atPause: Boolean) {
        val due = if (now - enteredSinkAt >= MIN_VISIT_MS && canNudge(now)) findDueNudge() else null
        if (due == null) {
            dueSince = 0L
            return
        }
        if (dueSince == 0L) dueSince = now
        if (!atPause && now - dueSince < maxWaitMs()) return
        if (now - lastTypedAt < TYPING_HOLD_MS) return
        send(due, now)
    }

    /** The most useful nudge right now. At most one is sent, since the others would say much the same. */
    private fun findDueNudge(): Due? {
        val type = currentSink() ?: return null
        return dueBedtimeSoon() ?: dueLateNight() ?: dueReels() ?: dueSession(type) ?: dueOverUsual()
    }

    /** A heads up shortly before bedtime gives the user time to find a stopping point on their own. */
    private fun dueBedtimeSoon(): Due? {
        if (!config.isLateNightOn) return null
        val minutesLeft = DAY_MINUTES - minutesSinceBedtime()
        if (minutesLeft !in 1..BEDTIME_HEADS_UP_MINUTES) return null
        val bedtimeDay = LocalDateTime.now().plusMinutes(minutesLeft.toLong()).toLocalDate().toString()
        if (prefs().getString(KEY_BEDTIME_WARNED_DAY, null) == bedtimeDay) return null
        val facts = Facts(currentLabel(), time = notifier.formatLength(minutesLeft * MINUTE_MS))
        return Due(Kind.BEDTIME_SOON, 1, facts) {
            prefs().edit().putString(KEY_BEDTIME_WARNED_DAY, bedtimeDay).apply()
        }
    }

    private fun dueLateNight(): Due? {
        if (!isLateNight()) return null
        val minutes = if (nightNudges == 0) profile.lateNightFirstMinutes else profile.lateNightRepeatMinutes
        if (nightDriftSinceNudgeMs < minutes * MINUTE_MS * fatigueFactor(Kind.LATE_NIGHT)) return null
        val facts = Facts(currentLabel(), extra = notifier.formatClock(config.bedtimeMinutes))
        return Due(Kind.LATE_NIGHT, nightNudges + 1, facts) {
            nightNudges++
            nightDriftSinceNudgeMs = 0L
        }
    }

    private fun dueReels(): Due? {
        if (reelsSinceNudge < profile.reelStreak * fatigueFactor(Kind.REELS)) return null
        return Due(Kind.REELS, nudgesInSitting + 1, sittingFacts(reelsInSitting))
    }

    private fun dueSession(type: SinkType): Due? {
        val kind = when (type) {
            SinkType.FEED -> Kind.SESSION
            SinkType.GAME -> Kind.SESSION_GAME
            SinkType.VIDEO -> Kind.SESSION_VIDEO
        }
        val minutes = if (nudgesInSitting == 0) profile.sessionFirstMinutes else profile.sessionRepeatMinutes
        if (driftSinceNudgeMs < minutes * MINUTE_MS * type.patience * fatigueFactor(kind)) return null
        return Due(kind, nudgesInSitting + 1, sittingFacts())
    }

    private fun dueOverUsual(): Due? {
        val today = LocalDate.now()
        val usage = dayUsage?.takeIf { it.day == today } ?: return null
        val step = profile.overUsualSteps.getOrNull(overUsualStepsSent(today)) ?: return null
        if (usage.todayMs < usage.usualMs * step || usage.todayMs - usage.usualMs < MIN_OVER_USUAL_MS) return null
        val facts = Facts(
            currentLabel(),
            time = notifier.formatLength(usage.todayMs),
            extra = notifier.formatLength(usage.usualMs)
        )
        return Due(Kind.OVER_USUAL, 1, facts) {
            // Skips steps that today has already passed, so one jump sends one nudge.
            prefs().edit()
                .putString(KEY_OVER_USUAL_DAY, today.toString())
                .putInt(KEY_OVER_USUAL_STEPS, profile.overUsualSteps.count { usage.todayMs >= usage.usualMs * it })
                .apply()
        }
    }

    /** The user opened a time sink from the home or lock screen, and stayed. */
    private fun onOpenSettled() {
        val pkg = currentPkg ?: return
        if (sinkType(pkg) == null || lastTypedAt >= enteredSinkAt) return
        if (pkg == leftSinkPkg && enteredSinkAt - leftSinkAt < SAME_VISIT_MS) return
        val now = SystemClock.elapsedRealtime()
        opens.addLast(Open(pkg, now))
        while (now - opens.first().at > OPENS_WINDOW_MS) opens.removeFirst()
        if (opens.size < profile.opensPerHour * fatigueFactor(Kind.REOPEN) || !canNudge(now)) return

        val byCount = opens.groupingBy { it.pkg }.eachCount().entries.sortedByDescending { it.value }
        val facts = Facts(notifier.joinNames(byCount.map { appLabel(it.key) }), count = opens.size)
        // Starts the count over so the next nudge needs a fresh run of opens.
        send(Due(Kind.REOPEN, 1, facts) { opens.clear() }, now)
    }

    private fun refreshDayUsage(now: Long) {
        if (!isUsageTrackingOn) {
            dayUsage = null
            return
        }
        if (lastUsageCheckAt != 0L && now - lastUsageCheckAt < USAGE_CHECK_MS) return
        lastUsageCheckAt = now
        val today = LocalDate.now()
        if (overUsualStepsSent(today) >= profile.overUsualSteps.size) return

        scope.launch {
            try {
                val days = (0..7L).map { today.minusDays(it) }
                val usage = withContext(Dispatchers.IO) { usageStatsHelper.getForegroundStatsByDays(days) }
                dayUsage = compareWithUsual(days, usage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                crashLogger.logNonFatalError(e)
            }
        }
    }

    /** Time in time sinks today and on a usual day. Null until there is enough history to compare with. */
    private fun compareWithUsual(days: List<LocalDate>, usage: Map<LocalDate, List<AppUsageStat>>): DayUsage? {
        fun sinkTime(day: LocalDate) =
            usage[day].orEmpty().filter { sinkType(it.packageName) != null }.sumOf { it.totalTime }

        val pastDays = days.drop(1)
            .filter { day -> usage[day].orEmpty().sumOf { it.totalTime } >= MIN_COUNTED_DAY_MS }
            .map(::sinkTime)
            .sorted()
        if (pastDays.size < MIN_BASELINE_DAYS) return null
        val median = (pastDays[(pastDays.size - 1) / 2] + pastDays[pastDays.size / 2]) / 2
        if (median < MIN_USUAL_MS) return null
        return DayUsage(days.first(), sinkTime(days.first()), median)
    }

    /** False when a nudge went out recently, today's cap is reached, or the user asked for more time. */
    private fun canNudge(now: Long): Boolean {
        if (snoozeUntil != 0L || relapse != null) return false
        val gapMs = profile.gapMinutes * MINUTE_MS * (1L shl ignoredStreak).coerceAtMost(MAX_BACKOFF.toLong())
        if (lastNudgeAt != 0L && now - lastNudgeAt < gapMs) return false
        return sentToday() < profile.dailyCap && canInterrupt()
    }

    private fun canInterrupt(): Boolean = config.isEnabled && isScreenOn && !isInCall() &&
        notifier.canPost() && !notifier.isDoNotDisturbOn()

    private fun isInCall(): Boolean = audioManager.mode == AudioManager.MODE_IN_CALL ||
        audioManager.mode == AudioManager.MODE_IN_COMMUNICATION

    private fun maxWaitMs(): Long {
        val type = if (isWatchingFullScreen()) SinkType.VIDEO else currentSink()
        return type?.maxWaitMs ?: 0L
    }

    /** On a phone held sideways, anything but a game is a full screen video. */
    private fun isWatchingFullScreen(): Boolean {
        val type = currentSink() ?: return false
        val configuration = service.resources.configuration
        return type != SinkType.GAME &&
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            configuration.smallestScreenWidthDp < TABLET_WIDTH_DP
    }

    private fun send(due: Due, now: Long) {
        val pkg = currentPkg ?: return
        val isSnoozeOver = due.kind == Kind.SNOOZE_OVER || due.kind == Kind.SNOOZE_OVER_REELS
        val canQuoteReason = due.level >= 2 && due.kind != Kind.LATE_NIGHT
        val reason = config.reason.trim()
        // Once the gentle lines have not worked, the user's own reason speaks louder than ours.
        if (canQuoteReason && reason.isNotEmpty() && Random.nextDouble() < REASON_CHANCE) {
            notifier.postNudge(Kind.REASON, due.level, sittingFacts(extra = reason), actionsFor(due.kind), pkg)
        } else {
            notifier.postNudge(due.kind, due.level, due.facts, actionsFor(due.kind), pkg)
        }
        val win = when {
            isSnoozeOver -> Win.KEPT_WORD
            due.kind == Kind.LATE_NIGHT -> Win.GOODNIGHT
            else -> Win.LISTENED
        }
        pending = Pending(due.kind, win, now)
        onSent(now)
        due.onSent()
    }

    private fun onSent(now: Long) {
        dueSince = 0L
        lastNudgeAt = now
        nudgesInSitting++
        driftSinceNudgeMs = 0L
        reelsSinceNudge = 0
        countSent()
    }

    private fun actionsFor(kind: Kind): Actions = when (kind) {
        Kind.SNOOZE_OVER, Kind.SNOOZE_OVER_REELS -> Actions.STOP_OR_HELP
        Kind.REELS -> Actions.STOP_OR_MORE_REELS
        else -> Actions.STOP_OR_MORE_TIME
    }

    /** Names the apps that fill this sitting, with the time spent on exactly those apps. */
    private fun sittingFacts(count: Int = 0, extra: String = ""): Facts {
        val total = appMs.values.sum()
        val main = appMs.entries.filter { it.value >= total * MIN_NAMED_SHARE }.sortedByDescending { it.value }
        return Facts(
            apps = notifier.joinNames(main.map { appLabel(it.key) }),
            count = count,
            time = notifier.formatLength(main.sumOf { it.value }),
            extra = extra
        )
    }

    // After a nudge

    /** Cheers only a user who is still on the home screen, since others were just passing through. */
    private fun onCheer() {
        val current = stop ?: return
        if (currentPkg != launcherPackage || !canInterrupt()) return
        current.cheered = true
        countStop(current)
        val prefs = prefs()
        notifier.postWin(
            current.win, appLabel(current.pkg), prefs.getInt(KEY_STOPS_TODAY, 0), prefs.getInt(KEY_STOPS_TOTAL, 0)
        )
    }

    /** The user stayed out of time sinks, so the nudge worked. */
    private fun confirmStop(current: Stop) {
        dropStop()
        countStop(current)
        setFatigue(current.kind, 0)
        pending = null
        ignoredStreak = 0
    }

    private fun onBackInSink(now: Long) {
        val current = stop ?: return
        if (now - current.leftAt >= STAY_AWAY_MS) {
            confirmStop(current)
            return
        }
        dropStop()
        // Without a cheer the user only stepped out for a moment, and the nudge still stands.
        if (!current.cheered) return
        uncountStop(current)
        pending = null
        // Reacts once per nudge, so leaving and coming back cannot loop cheers and reminders.
        if (current.win == Win.COMEBACK) return
        countIgnored(current.kind)
        relapse = current
        handler.postDelayed(relapseSettled, RELAPSE_SETTLE_MS)
    }

    private fun onRelapseSettled() {
        val current = relapse ?: return
        relapse = null
        val pkg = currentPkg ?: return
        if (sinkType(pkg) == null || !canInterrupt() || sentToday() >= profile.dailyCap) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTypedAt < TYPING_HOLD_MS) return
        notifier.postRelapse(
            isLateNight = current.win == Win.GOODNIGHT,
            appPkg = pkg,
            appName = appLabel(pkg),
            closedAppName = appLabel(current.pkg).takeIf { pkg != current.pkg },
            breakMs = enteredSinkAt - current.leftAt
        )
        pending = Pending(current.kind, Win.COMEBACK, now)
        onSent(now)
    }

    private fun dropStop() {
        stop = null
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

    /** The user asked for this one, so it skips the usual limits. */
    private fun remindSnoozeOver(kind: Kind) {
        if (currentSink() == null || !canInterrupt()) return
        send(Due(kind, 1, Facts(currentLabel(), count = SNOOZE_REELS)), SystemClock.elapsedRealtime())
    }

    private fun endSnooze() {
        snoozeUntil = 0L
        snoozeReelsLeft = 0
        handler.removeCallbacks(snoozeTimeUp)
    }

    // Night time

    private fun minutesSinceBedtime(): Int {
        val now = LocalDateTime.now()
        return (now.hour * 60 + now.minute - config.bedtimeMinutes + DAY_MINUTES) % DAY_MINUTES
    }

    private fun currentNight(): LocalDate? {
        val minutes = minutesSinceBedtime()
        if (minutes >= NudgeConfig.NIGHT_MINUTES) return null
        return LocalDateTime.now().minusMinutes(minutes.toLong()).toLocalDate()
    }

    private fun isLateNight(): Boolean {
        if (!config.isLateNightOn) return false
        val current = currentNight()
        if (current != null && current != night) {
            night = current
            nightNudges = 0
            nightDriftSinceNudgeMs = 0L
        }
        return current != null && current != sleptNight
    }

    /** Someone who wakes up early is starting the day, not staying up late. */
    private fun checkIfSlept(now: Long) {
        val night = currentNight() ?: return
        val restedMs = minOf(now - lastUsedAt, minutesSinceBedtime() * MINUTE_MS)
        if (lastUsedAt != 0L && restedMs >= SLEEP_MS) sleptNight = night
    }

    // Time sinks

    private fun currentSink(): SinkType? = currentPkg?.let(::sinkType)

    private fun sinkType(pkg: String): SinkType? {
        if (pkg !in sinkTypes) sinkTypes[pkg] = findSinkType(pkg)
        return sinkTypes[pkg]
    }

    private fun findSinkType(pkg: String): SinkType? {
        if (pkg in ignoredApps || pkg in SMART_GROUP_NEVER_SUGGEST) return null
        if (pkg == service.packageName || pkg == launcherPackage) return null
        SMART_GROUP_APP_CATEGORIES[pkg]?.let {
            return when (it) {
                SmartAppCategory.VIDEO -> SinkType.VIDEO
                SmartAppCategory.GAME -> SinkType.GAME
                else -> SinkType.FEED
            }
        }
        val category = try {
            service.packageManager.getApplicationInfo(pkg, 0).category
        } catch (e: Exception) {
            ApplicationInfo.CATEGORY_UNDEFINED
        }
        return when (category) {
            ApplicationInfo.CATEGORY_VIDEO -> SinkType.VIDEO
            ApplicationInfo.CATEGORY_GAME -> SinkType.GAME
            ApplicationInfo.CATEGORY_SOCIAL, ApplicationInfo.CATEGORY_NEWS -> SinkType.FEED
            else -> if (pkg in groupApps || pkg in ReelAppConfig.reelData) SinkType.FEED else null
        }
    }

    private fun currentLabel(): String = currentPkg?.let(::appLabel).orEmpty()

    private fun appLabel(pkg: String): String = try {
        val pm = service.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    // Counts that survive a restart

    /** Raises a threshold for a kind of nudge the user keeps ignoring, up to double. */
    private fun fatigueFactor(kind: Kind): Double = 1 + FATIGUE_STEP * (fatigue[kind] ?: 0)

    private fun countIgnored(kind: Kind) {
        ignoredStreak = (ignoredStreak + 1).coerceAtMost(MAX_BACKOFF)
        setFatigue(kind, ((fatigue[kind] ?: 0) + 1).coerceAtMost(MAX_FATIGUE))
    }

    private fun setFatigue(kind: Kind, value: Int) {
        if (fatigue[kind] == value) return
        fatigue[kind] = value
        prefs().edit().putInt(KEY_FATIGUE_PREFIX + kind.name, value).apply()
    }

    private fun prefs() = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun overUsualStepsSent(today: LocalDate): Int {
        val prefs = prefs()
        return if (prefs.getString(KEY_OVER_USUAL_DAY, null) == today.toString()) {
            prefs.getInt(KEY_OVER_USUAL_STEPS, 0)
        } else 0
    }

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
