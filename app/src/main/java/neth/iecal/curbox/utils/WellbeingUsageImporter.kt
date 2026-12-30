package neth.iecal.curbox.utils

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.AppUsageEntity
import neth.iecal.curbox.data.models.MissedUsageGap
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Rebuilds past app usage from the system usage events that Digital Wellbeing also reads.
 *
 * Past days are filled only when Curbox has no records for them. Today is filled only up to the
 * moment Curbox was installed and added on top of what the tracker measured after that, so no
 * time is counted twice. Android keeps these events for roughly a week or two.
 */
object WellbeingUsageImporter {

    private const val MAX_DAYS_BACK = 28L

    // A gap can start in the middle of a long visit, so look back far enough to see the start of
    // any activity that still counts in full.
    private const val GAP_LOOKBACK_MS = ActivityTimeline.MAX_OPEN_MS

    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Returns the number of days that received imported usage. */
    suspend fun import(context: Context): Int {
        val app = context.applicationContext
        val db = AppDatabase.getInstance(app)
        val dao = db.appUsageDao()
        val dataStore = DataStoreManager(app)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now()
        val todayKey = TimeTools.dayKey(today)
        val rangeStart = today.minusDays(MAX_DAYS_BACK).atStartOfDay(zone).toInstant().toEpochMilli()
        val startOfToday = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val installedAt = app.packageManager.getPackageInfo(app.packageName, 0).firstInstallTime
        // Merging today twice would double it, so only the first import touches today.
        val includeToday = !dataStore.settings.first().wellbeingUsageImported &&
            installedAt > startOfToday
        val rangeEnd = if (includeToday) minOf(installedAt, System.currentTimeMillis()) else startOfToday

        val usage = readUsage(app, rangeStart, rangeStart, rangeEnd, zone)
            ?: return markImported(dataStore, 0)

        val existingDates = dao.getDistinctDates().toSet()
        val importedDates = HashSet<String>()
        for ((key, day) in usage) {
            val date = key.first
            if (date in existingDates && date != todayKey) continue
            if (mergeIntoDatabase(db, key, day)) importedDates += date
        }
        return markImported(dataStore, importedDates.size)
    }

    /** Adds app use inside candidate gaps, excluding time with the phone off or locked. */
    suspend fun importGaps(context: Context, gaps: List<MissedUsageGap>): Boolean {
        val app = context.applicationContext
        check(hasUsageAccess(app)) { "Usage access is unavailable" }
        val usage = gaps.map { gap ->
            checkNotNull(readGap(app, gap)) { "Usage records are unavailable" }
        }
        val db = AppDatabase.getInstance(app)
        return db.withTransaction {
            var imported = false
            for (gapUsage in usage) {
                for ((key, day) in gapUsage) {
                    if (day.hourly.sum() > 0L && mergeIntoDatabase(db, key, day)) imported = true
                }
            }
            imported
        }
    }

    enum class GapUsage { RECOVERABLE, EMPTY, UNKNOWN }

    /** Unknown records keep the permission and recovery entry point available. */
    fun inspectGap(context: Context, gap: MissedUsageGap): GapUsage {
        val app = context.applicationContext
        return try {
            if (!hasUsageAccess(app)) return GapUsage.UNKNOWN
            val usage = readGap(app, gap) ?: return GapUsage.UNKNOWN
            if (usage.values.any { it.hourly.sum() > 0L }) GapUsage.RECOVERABLE else GapUsage.EMPTY
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(app).logNonFatalError(e)
            GapUsage.UNKNOWN
        }
    }

    fun hasUsageIn(context: Context, gap: MissedUsageGap): Boolean =
        inspectGap(context, gap) != GapUsage.EMPTY

    internal fun shouldProcessTimelineEvent(
        eventType: Int,
        packageName: String?,
        screenTimeOnly: Boolean
    ): Boolean =
        // A framework activity can belong to an app's task without being app use.
        !screenTimeOnly || eventType != UsageEvents.Event.ACTIVITY_RESUMED || packageName != "android"

    private fun readGap(app: Context, gap: MissedUsageGap): Map<Pair<String, String>, DayUsage>? {
        if (gap.endMs <= gap.startMs) return emptyMap()
        // Look back a little so an app that was already open when the service stopped is found.
        return readUsage(
            app, gap.startMs - GAP_LOOKBACK_MS, gap.startMs, gap.endMs,
            ZoneId.systemDefault(), screenTimeOnly = true
        )
    }

    /**
     * Rebuilds per day usage from system events between [queryStart] and [rangeEnd]. Time and
     * launches before [countFrom] are only used to know which app was open and are not counted.
     * Activities are followed by [ActivityTimeline].
     */
    private fun readUsage(
        app: Context,
        queryStart: Long,
        countFrom: Long,
        rangeEnd: Long,
        zone: ZoneId,
        screenTimeOnly: Boolean = false
    ): Map<Pair<String, String>, DayUsage>? {
        val usageStatsManager = app.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = usageStatsManager.queryEvents(queryStart, rangeEnd) ?: return null
        // An empty query can also mean Android no longer has records for an old gap.
        if (screenTimeOnly && !events.hasNextEvent()) return null

        val ignored = ActivityTimeline.ignoredPackages(app) + if (screenTimeOnly) setOf("android") else emptySet()
        val timeline = ActivityTimeline(ignored)
        val screenTime = if (screenTimeOnly) ScreenTimeIntervals(queryStart, rangeEnd) else null
        val periods = HashMap<String, MutableList<LongArray>>()
        val onClosed = { span: ActivityTimeline.Span, end: Long ->
            if (end > span.start) periods.getOrPut(span.packageName) { ArrayList() } += longArrayOf(span.start, end)
        }

        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            screenTime?.onEvent(event.eventType, event.timeStamp)
            if (screenTimeOnly && event.eventType == UsageEvents.Event.DEVICE_STARTUP) {
                // Some phones omit shutdown events. A previous boot must not leave an app open.
                timeline.closeAll(event.timeStamp, lost = true, onClosed = onClosed)
            }
            if (shouldProcessTimelineEvent(event.eventType, event.packageName, screenTimeOnly)) {
                timeline.process(event, onClosed)
            }
        }
        timeline.closeAll(rangeEnd, onClosed = onClosed)
        screenTime?.finish()

        val usage = HashMap<Pair<String, String>, DayUsage>()
        fun dayUsage(date: String, packageName: String) =
            usage.getOrPut(date to packageName) { DayUsage() }

        for ((packageName, list) in periods) {
            list.sortBy { it[0] }
            var visitStart = -1L
            var visitEnd = -1L
            fun countVisit() {
                fun count(start: Long, end: Long) {
                    splitIntoHours(start, end, zone) { date, hour, durationMs, endWall ->
                        val day = dayUsage(date, packageName)
                        day.hourly[hour] += durationMs
                        day.lastUsed = maxOf(day.lastUsed, endWall)
                    }
                }
                val start = maxOf(visitStart, countFrom)
                val end = minOf(visitEnd, rangeEnd)
                if (screenTime == null) count(start, end)
                else for (interval in screenTime.clip(start, end)) {
                    count(interval.startMs, interval.endMs)
                }
            }
            for ((start, end) in list) {
                if (visitStart >= 0 && start <= visitEnd + ActivityTimeline.SAME_VISIT_GAP_MS) {
                    // Overlapping activities are one stretch of time, not double counted.
                    if (start > visitEnd) {
                        countVisit()
                        visitStart = start
                    }
                    visitEnd = maxOf(visitEnd, end)
                    continue
                }
                if (visitStart >= 0) countVisit()
                visitStart = start
                visitEnd = end
                if (start >= countFrom && screenTime?.contains(start) != false) {
                    val date = TimeTools.dayKey(Instant.ofEpochMilli(start).atZone(zone).toLocalDate())
                    val day = dayUsage(date, packageName)
                    day.launches++
                    day.lastUsed = maxOf(day.lastUsed, start)
                }
            }
            if (visitStart >= 0) countVisit()
        }
        return usage
    }

    /** Adds [day] on top of the stored row. Returns false when there was nothing to add. */
    private suspend fun mergeIntoDatabase(
        db: AppDatabase,
        key: Pair<String, String>,
        day: DayUsage
    ): Boolean {
        val (date, packageName) = key
        val dao = db.appUsageDao()
        val totalTime = day.hourly.sum()
        if (totalTime <= 0L && day.launches == 0) return false
        // The tracker keeps writing today's rows from the service process, so read and
        // write in one transaction to add on top of its latest value.
        db.withTransaction {
            val existing = dao.get(date, packageName)
            val hourly = parseHourly(existing?.hourlyUsage)
            for (hour in 0 until 24) hourly[hour] += day.hourly[hour]
            dao.upsert(
                AppUsageEntity(
                    date = date,
                    packageName = packageName,
                    totalTime = (existing?.totalTime ?: 0L) + totalTime,
                    hourlyUsage = hourly.joinToString(","),
                    launchCount = (existing?.launchCount ?: 0) + day.launches,
                    lastUsed = maxOf(existing?.lastUsed ?: 0L, day.lastUsed)
                )
            )
        }
        return true
    }

    private suspend fun markImported(dataStore: DataStoreManager, importedDays: Int): Int {
        dataStore.updateWellbeingUsageImported(true)
        return importedDays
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

    private class DayUsage {
        val hourly = LongArray(24)
        var launches = 0
        var lastUsed = 0L
    }

    private inline fun splitIntoHours(
        start: Long,
        end: Long,
        zone: ZoneId,
        onSegment: (date: String, hour: Int, durationMs: Long, endWall: Long) -> Unit
    ) {
        var cursor = start
        while (cursor < end) {
            val zdt = Instant.ofEpochMilli(cursor).atZone(zone)
            val nextHour = zdt.plusHours(1).withMinute(0).withSecond(0).withNano(0)
                .toInstant().toEpochMilli()
            val segmentEnd = minOf(end, nextHour)
            onSegment(TimeTools.dayKey(zdt.toLocalDate()), zdt.hour, segmentEnd - cursor, segmentEnd)
            cursor = segmentEnd
        }
    }
}
