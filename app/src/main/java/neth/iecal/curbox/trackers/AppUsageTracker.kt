package neth.iecal.curbox.trackers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.AppUsageDao
import neth.iecal.curbox.data.db.AppUsageEntity
import neth.iecal.curbox.data.models.MissedUsageGap
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.WellbeingUsageImporter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class AppUsageTracker {

    companion object {
        private const val HEARTBEAT_MS = 20_000L
        private const val MAX_GAP_MS = 28L * 24 * 60 * 60 * 1000
        private const val MIN_GAP_MS = 60_000L
        private const val MAX_STORED_GAPS = 20
        private val IGNORED_PACKAGES = setOf("com.android.systemui")
    }

    private lateinit var service: BaseBlockingService
    private lateinit var dao: AppUsageDao

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mainHandler = Handler(Looper.getMainLooper())

    private var settingsJob: Job? = null
    @Volatile private var destroyed = false

    private var ownPackage = ""
    private var currentPackage: String? = null
    private var sessionStartElapsed = 0L
    private var sessionStartWall = 0L
    private var lastCommitElapsed = 0L
    private var screenOn = true
    @Volatile private var trackingEnabled = true

    fun setup(service: BaseBlockingService) {
        this.service = service
        this.ownPackage = service.packageName
        this.dao = AppDatabase.getInstance(service).appUsageDao()
        val powerManager = service.getSystemService(Context.POWER_SERVICE) as PowerManager
        screenOn = powerManager.isInteractive
        registerScreenReceiver()
        fillGapSinceLastRun(System.currentTimeMillis())
        settingsJob = scope.launch {
            service.dataStoreManager.settings.collect { settings ->
                val enabled = settings.isAppUsageTrackingEnabled
                mainHandler.post {
                    if (destroyed) return@post
                    val wasEnabled = trackingEnabled
                    trackingEnabled = enabled
                    when {
                        !enabled -> discardCurrentSession()
                        !wasEnabled -> resumeForegroundApp()
                    }
                }
            }
        }
    }

    /**
     * Remembers the time between the last usage this tracker recorded and now, when the service
     * was killed, crashed, or turned off, so the usage screen can offer to import it. [connectedAt]
     * bounds the range so rows the new tracker writes are never picked as the start.
     */
    private fun fillGapSinceLastRun(connectedAt: Long) {
        scope.launch {
            try {
                if (!service.dataStoreManager.settings.first().isAppUsageTrackingEnabled) return@launch
                val lastRecorded = dao.latestTimestampBefore(connectedAt) ?: return@launch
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

        val activePackage = try {
            service.rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) {
            null
        }
        val foreground = activePackage ?: event.packageName?.toString() ?: return

        if (foreground == ownPackage) {
            endCurrentSession()
            return
        }
        if (foreground.isEmpty() || foreground in IGNORED_PACKAGES) return
        if (foreground == currentPackage) return

        switchTo(foreground)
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
        scope.launch {
            if (!trackingEnabled) return@launch
            segments.forEach { addUsage(it.date, packageName, it.hour, it.durationMs, it.endWall) }
        }
    }

    private fun recordLaunch(packageName: String, wall: Long) {
        val date = TimeTools.dayKey(LocalDate.now())
        scope.launch {
            if (!trackingEnabled) return@launch
            val existing = dao.get(date, packageName)
            dao.upsert(
                existing?.copy(
                    launchCount = existing.launchCount + 1,
                    lastUsed = maxOf(existing.lastUsed, wall)
                ) ?: AppUsageEntity(
                    date = date,
                    packageName = packageName,
                    launchCount = 1,
                    lastUsed = wall
                )
            )
        }
    }

    private suspend fun addUsage(date: String, packageName: String, hour: Int, durationMs: Long, wall: Long) {
        if (durationMs <= 0 || !trackingEnabled) return
        val existing = dao.get(date, packageName)
        val hourly = parseHourly(existing?.hourlyUsage)
        hourly[hour] += durationMs
        dao.upsert(
            AppUsageEntity(
                date = date,
                packageName = packageName,
                totalTime = (existing?.totalTime ?: 0L) + durationMs,
                hourlyUsage = serializeHourly(hourly),
                launchCount = existing?.launchCount ?: 0,
                lastUsed = maxOf(existing?.lastUsed ?: 0L, wall)
            )
        )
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
            commit(SystemClock.elapsedRealtime())
            mainHandler.postDelayed(this, HEARTBEAT_MS)
        }
    }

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
                }
                Intent.ACTION_SCREEN_ON -> screenOn = true
                Intent.ACTION_USER_PRESENT -> {
                    screenOn = true
                    mainHandler.postDelayed({ resumeForegroundApp() }, 300)
                }
            }
        }
    }

    private fun resumeForegroundApp() {
        if (destroyed || !trackingEnabled || !screenOn || currentPackage != null) return
        val active = try {
            service.rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) {
            null
        } ?: return
        if (active.isEmpty() || active == ownPackage || active in IGNORED_PACKAGES) return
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
            }
        } finally {
            scope.cancel()
            service.unregisterReceiver(screenReceiver)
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
