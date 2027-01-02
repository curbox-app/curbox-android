package neth.iecal.curbox.trackers

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.AppUsageEntity
import neth.iecal.curbox.data.models.MissedUsageGap
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.utils.ActivityTimeline
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.WellbeingUsageImporter
import neth.iecal.curbox.utils.getDefaultLauncherPackageName
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Measures screen time per app.
 *
 * By default the foreground window from accessibility events is timed. When the user picks usage
 * records and usage access is on, time comes from system usage events instead and is counted the
 * way Digital Wellbeing counts it (see [ActivityTimeline]). Accessibility window changes then only
 * tell the tracker when to read new events.
 */
class AppUsageTracker {

    companion object {
        private const val HEARTBEAT_MS = 20_000L
        private const val MAX_GAP_MS = 28L * 24 * 60 * 60 * 1000
        private const val MIN_GAP_MS = 60_000L
        private const val MAX_STORED_GAPS = 20
        private val IGNORED_PACKAGES = setOf("com.android.systemui")

        // Android timestamps a usage event a moment before it can be read, so events newer than
        // this are left for the next read instead of being skipped for good.
        private const val EVENT_SETTLE_MS = 1_000L
        // Activities stop just after the screen turns off, so read once more after that.
        private const val SCREEN_OFF_READ_DELAY_MS = 3_000L
    }

    private lateinit var service: BaseBlockingService
    private lateinit var db: AppDatabase

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mainHandler = Handler(Looper.getMainLooper())

    private var settingsJob: Job? = null
    @Volatile private var destroyed = false

    private var ownPackage = ""
    private var launcherPackage: String? = null
    private var currentPackage: String? = null
    private var sessionStartElapsed = 0L
    private var sessionStartWall = 0L
    private var lastCommitElapsed = 0L
    private var screenOn = true
    // Off until the settings are read, so tracking starts once, in the way the user picked.
    @Volatile private var trackingEnabled = false
    private var usageStatsChosen = false

    // Usage event mode. Only touched from [scope], except the flag.
    @Volatile private var useUsageEvents = false
    private var timeline: ActivityTimeline? = null
    private var eventsReadUntil = 0L
    private var countedUntil = 0L
    private val lastSpanEnd = HashMap<String, Long>()
    private val syncQueued = AtomicBoolean(false)

    fun setup(service: BaseBlockingService) {
        this.service = service
        this.ownPackage = service.packageName
        this.launcherPackage = getDefaultLauncherPackageName(service.packageManager)
        this.db = AppDatabase.getInstance(service)
        val powerManager = service.getSystemService(Context.POWER_SERVICE) as PowerManager
        screenOn = powerManager.isInteractive
        registerScreenReceiver()
        fillGapSinceLastRun(System.currentTimeMillis())
        settingsJob = scope.launch {
            service.dataStoreManager.settings
                .map { it.isAppUsageTrackingEnabled to it.useUsageStatsForAppUsage }
                .distinctUntilChanged()
                .collect { (enabled, usageStats) ->
                    mainHandler.post {
                        if (destroyed) return@post
                        val wasEnabled = trackingEnabled
                        trackingEnabled = enabled
                        usageStatsChosen = usageStats
                        when {
                            !enabled -> stopTracking()
                            !wasEnabled -> startTracking()
                            else -> checkMode()
                        }
                    }
                }
        }
    }

    /**
     * Checks the interval since the last usage record. This can include normal sleep or a phone
     * restart, so it is only a candidate gap, not proof that the service stopped. [connectedAt]
     * bounds the range so rows the new tracker writes are never picked as the start.
     */
    private fun fillGapSinceLastRun(connectedAt: Long) {
        scope.launch {
            try {
                if (!service.dataStoreManager.settings.first().isAppUsageTrackingEnabled) return@launch
                val lastRecorded = db.appUsageDao().latestTimestampBefore(connectedAt) ?: return@launch
                val installedAt = service.packageManager
                    .getPackageInfo(service.packageName, 0).firstInstallTime
                val gap = MissedUsageGap(
                    startMs = maxOf(lastRecorded, installedAt, connectedAt - MAX_GAP_MS),
                    endMs = connectedAt
                )
                if (gap.endMs - gap.startMs < MIN_GAP_MS) return@launch
                if (!WellbeingUsageImporter.hasUsageIn(service, gap)) return@launch
                service.dataStoreManager.addMissedUsageGap(gap, MAX_STORED_GAPS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(service).logNonFatalError(e)
            }
        }
    }

    fun onEvent(event: AccessibilityEvent?) {
        if (destroyed || !trackingEnabled) return
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (!screenOn) return
        if (useUsageEvents) {
            requestSync()
            return
        }

        val activePackage = try {
            service.rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) {
            null
        }
        val foreground = activePackage ?: event.packageName?.toString() ?: return

        if (foreground == ownPackage || foreground == launcherPackage) {
            endCurrentSession()
            return
        }
        if (foreground.isEmpty() || foreground in IGNORED_PACKAGES) return
        if (foreground == currentPackage) return

        switchTo(foreground)
    }

    private fun wantsUsageEvents(): Boolean =
        usageStatsChosen && WellbeingUsageImporter.hasUsageAccess(service)

    private fun startTracking() {
        useUsageEvents = wantsUsageEvents()
        if (useUsageEvents) {
            launchGuarded { startTimeline() }
            if (screenOn) startHeartbeat()
        } else {
            resumeForegroundApp()
        }
    }

    private fun stopTracking() {
        discardCurrentSession()
        launchGuarded { timeline = null }
    }

    /** Switches between usage events and accessibility when the choice or usage access changed. */
    private fun checkMode() {
        if (destroyed || !trackingEnabled) return
        if (wantsUsageEvents() == useUsageEvents) return
        if (useUsageEvents) {
            launchGuarded {
                syncEvents()
                timeline = null
            }
        } else {
            endCurrentSession()
        }
        stopHeartbeat()
        startTracking()
    }

    private fun launchGuarded(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(service).logNonFatalError(e)
            }
        }
    }

    private suspend fun startTimeline() {
        timeline = ActivityTimeline(ActivityTimeline.ignoredPackages(service))
        lastSpanEnd.clear()
        // Read back far enough to find activities that were already open, without counting them.
        eventsReadUntil = System.currentTimeMillis() - ActivityTimeline.MAX_OPEN_MS
        syncEvents(countTime = false)
    }

    private fun requestSync() {
        if (!syncQueued.compareAndSet(false, true)) return
        launchGuarded {
            syncQueued.set(false)
            syncEvents()
        }
    }

    /**
     * Reads the usage events since the last read and stores the time apps were open since the
     * last count. With [countTime] false, the time is skipped, such as while the screen was off.
     */
    private suspend fun syncEvents(countTime: Boolean = true) {
        val timeline = timeline ?: return
        val now = System.currentTimeMillis() - EVENT_SETTLE_MS
        if (now <= eventsReadUntil) return
        val usageStatsManager = service.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = usageStatsManager.queryEvents(eventsReadUntil, now) ?: return

        val periods = HashMap<String, MutableList<LongArray>>()
        fun count(packageName: String, start: Long, end: Long) {
            val from = maxOf(start, countedUntil)
            val to = minOf(end, now)
            if (countTime && to > from) periods.getOrPut(packageName) { ArrayList() } += longArrayOf(from, to)
        }
        val onClosed = { span: ActivityTimeline.Span, end: Long ->
            count(span.packageName, span.start, end)
            if (timeline.openSpans.none { it.packageName == span.packageName }) {
                lastSpanEnd[span.packageName] = end
            }
        }

        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val opened = timeline.process(event, onClosed) ?: continue
            if (!countTime || opened.start < countedUntil) continue
            val packageName = opened.packageName
            val alreadyOpen = timeline.openSpans.any { it !== opened && it.packageName == packageName }
            val lastEnd = lastSpanEnd[packageName]
            if (!alreadyOpen && (lastEnd == null || opened.start - lastEnd > ActivityTimeline.SAME_VISIT_GAP_MS)) {
                recordLaunch(packageName, opened.start)
            }
        }
        for (span in timeline.openSpans) {
            count(span.packageName, span.start, minOf(now, span.start + ActivityTimeline.MAX_OPEN_MS))
        }
        eventsReadUntil = now
        countedUntil = now

        for ((packageName, list) in periods) {
            list.sortBy { it[0] }
            var start = list[0][0]
            var end = list[0][1]
            for (i in 1 until list.size) {
                if (list[i][0] > end) {
                    addSpan(packageName, start, end)
                    start = list[i][0]
                }
                end = maxOf(end, list[i][1])
            }
            addSpan(packageName, start, end)
        }
    }

    private suspend fun addSpan(packageName: String, startWall: Long, endWall: Long) {
        splitIntoHourlySegments(startWall, endWall).forEach {
            addUsage(it.date, packageName, it.hour, it.durationMs, it.endWall)
        }
    }

    private fun switchTo(packageName: String) {
        if (!trackingEnabled) return
        endCurrentSession()

        val nowElapsed = SystemClock.elapsedRealtime()
        currentPackage = packageName
        sessionStartElapsed = nowElapsed
        sessionStartWall = System.currentTimeMillis()
        lastCommitElapsed = nowElapsed

        recordLaunch(packageName, sessionStartWall)
        startHeartbeat()
    }

    private fun endCurrentSession() {
        if (currentPackage == null) return
        commit(SystemClock.elapsedRealtime())
        currentPackage = null
        stopHeartbeat()
    }

    private fun discardCurrentSession() {
        currentPackage = null
        stopHeartbeat()
    }

    private fun commit(nowElapsed: Long) {
        val packageName = currentPackage ?: return
        if (nowElapsed <= lastCommitElapsed) return

        val startWall = sessionStartWall + (lastCommitElapsed - sessionStartElapsed)
        val endWall = sessionStartWall + (nowElapsed - sessionStartElapsed)
        lastCommitElapsed = nowElapsed

        val segments = splitIntoHourlySegments(startWall, endWall)
        launchGuarded {
            if (!trackingEnabled) return@launchGuarded
            segments.forEach { addUsage(it.date, packageName, it.hour, it.durationMs, it.endWall) }
        }
    }

    private fun recordLaunch(packageName: String, wall: Long) {
        val date = TimeTools.dayKey(Instant.ofEpochMilli(wall).atZone(ZoneId.systemDefault()).toLocalDate())
        launchGuarded {
            if (!trackingEnabled) return@launchGuarded
            updateUsage(date, packageName) { row ->
                row.copy(launchCount = row.launchCount + 1, lastUsed = maxOf(row.lastUsed, wall))
            }
        }
    }

    private suspend fun addUsage(date: String, packageName: String, hour: Int, durationMs: Long, wall: Long) {
        if (durationMs <= 0 || !trackingEnabled) return
        updateUsage(date, packageName) { row ->
            val hourly = parseHourly(row.hourlyUsage)
            hourly[hour] += durationMs
            row.copy(
                totalTime = row.totalTime + durationMs,
                hourlyUsage = serializeHourly(hourly),
                lastUsed = maxOf(row.lastUsed, wall)
            )
        }
    }

    // A suspended read can interleave with another tracker write or an import in the UI process.
    private suspend fun updateUsage(
        date: String,
        packageName: String,
        update: (AppUsageEntity) -> AppUsageEntity
    ) {
        db.withTransaction {
            val dao = db.appUsageDao()
            val row = dao.get(date, packageName) ?: AppUsageEntity(date, packageName)
            dao.upsert(update(row))
        }
    }

    private data class Segment(val date: String, val hour: Int, val durationMs: Long, val endWall: Long)

    private fun splitIntoHourlySegments(startWall: Long, endWall: Long): List<Segment> {
        if (endWall <= startWall) return emptyList()
        val zone = ZoneId.systemDefault()
        val segments = ArrayList<Segment>()
        var cursor = startWall
        while (cursor < endWall) {
            val zdt = Instant.ofEpochMilli(cursor).atZone(zone)
            val nextHour = zdt.plusHours(1).withMinute(0).withSecond(0).withNano(0)
                .toInstant().toEpochMilli()
            val segmentEnd = minOf(endWall, nextHour)
            segments.add(
                Segment(
                    date = TimeTools.dayKey(zdt.toLocalDate()),
                    hour = zdt.hour,
                    durationMs = segmentEnd - cursor,
                    endWall = segmentEnd
                )
            )
            cursor = segmentEnd
        }
        return segments
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            if (!trackingEnabled) return
            if (useUsageEvents) requestSync() else commit(SystemClock.elapsedRealtime())
            mainHandler.postDelayed(this, HEARTBEAT_MS)
        }
    }

    private val screenOffSync = Runnable { requestSync() }

    private fun startHeartbeat() {
        mainHandler.removeCallbacks(heartbeat)
        mainHandler.postDelayed(heartbeat, HEARTBEAT_MS)
    }

    private fun stopHeartbeat() {
        mainHandler.removeCallbacks(heartbeat)
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    endCurrentSession()
                    if (useUsageEvents) {
                        stopHeartbeat()
                        mainHandler.postDelayed(screenOffSync, SCREEN_OFF_READ_DELAY_MS)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    if (useUsageEvents && trackingEnabled) {
                        launchGuarded { syncEvents(countTime = false) }
                        startHeartbeat()
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    screenOn = true
                    checkMode()
                    mainHandler.postDelayed({ resumeForegroundApp() }, 300)
                }
            }
        }
    }

    private fun resumeForegroundApp() {
        if (destroyed || !trackingEnabled || useUsageEvents || !screenOn || currentPackage != null) return
        val active = try {
            service.rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) {
            null
        } ?: return
        if (active.isEmpty() || active == ownPackage || active == launcherPackage || active in IGNORED_PACKAGES) return
        switchTo(active)
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        service.registerReceiver(screenReceiver, filter)
    }

    fun onDestroy() {
        if (destroyed) return
        destroyed = true
        settingsJob?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        val packageName = currentPackage.takeIf { trackingEnabled }
        val startWall = sessionStartWall + (lastCommitElapsed - sessionStartElapsed)
        val endWall = sessionStartWall + (SystemClock.elapsedRealtime() - sessionStartElapsed)
        currentPackage = null
        try {
            runBlocking(Dispatchers.IO) {
                // Let queued increments finish before reading the rows for the final flush.
                scope.coroutineContext[Job]?.children?.toList()?.joinAll()
                if (packageName != null) {
                    splitIntoHourlySegments(startWall, endWall).forEach {
                        addUsage(it.date, packageName, it.hour, it.durationMs, it.endWall)
                    }
                }
                if (useUsageEvents && trackingEnabled) {
                    try {
                        syncEvents()
                    } catch (e: Exception) {
                        CrashLogger(service).logNonFatalError(e)
                    }
                }
            }
        } finally {
            scope.cancel()
            if (::service.isInitialized) service.unregisterReceiver(screenReceiver)
        }
    }

    private fun parseHourly(serialized: String?): LongArray {
        val result = LongArray(24)
        if (serialized.isNullOrEmpty()) return result
        val parts = serialized.split(',')
        for (i in 0 until minOf(24, parts.size)) {
            result[i] = parts[i].toLongOrNull() ?: 0L
        }
        return result
    }

    private fun serializeHourly(hourly: LongArray): String = hourly.joinToString(",")
}
