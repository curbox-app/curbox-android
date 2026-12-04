package neth.iecal.curbox.utils

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.room.withTransaction
import kotlinx.coroutines.flow.first
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.AppUsageEntity
import neth.iecal.curbox.data.models.MissedUsageGap
import java.lang.reflect.Method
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

    // Same values as UsageEvents.Event constants, several of which need API 28 or 29.
    private const val ACTIVITY_RESUMED = 1
    private const val ACTIVITY_STOPPED = 23
    private const val DEVICE_SHUTDOWN = 26

    // Digital Wellbeing counts a new launch only when a visit starts after this gap.
    private const val SAME_VISIT_GAP_MS = 250L

    // Digital Wellbeing's guess for an activity it lost track of: one left open for hours,
    // or one still open when the phone shut down, counts only this long.
    private const val LOST_ACTIVITY_MS = 30_000L
    private const val MAX_OPEN_MS = 3 * 60 * 60 * 1000L

    // A gap can start in the middle of a long visit, so look back far enough to see the start of
    // any activity that still counts in full.
    private const val GAP_LOOKBACK_MS = MAX_OPEN_MS

    private val IGNORED_PACKAGES = setOf("com.android.systemui")

    // Hidden from the SDK but not blocked for apps as of Android 14. Digital Wellbeing uses the
    // instance ID to tell two copies of one screen apart, and the task root to give a custom tab
    // or an installed web app's time to the app that opened it instead of to the browser.
    // Both are null when an Android version blocks them, and the import falls back to
    // package and class.
    private val getInstanceId: Method? by lazy { hiddenEventMethod("getInstanceId") }
    private val getTaskRootPackageName: Method? by lazy { hiddenEventMethod("getTaskRootPackageName") }

    private fun hiddenEventMethod(name: String): Method? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            UsageEvents.Event::class.java.getMethod(name)
        } catch (e: Exception) {
            null
        }
    }

    private fun Method.callOn(event: UsageEvents.Event): Any? =
        try {
            invoke(event)
        } catch (e: Exception) {
            null
        }

    private fun taskRootPackage(event: UsageEvents.Event): String? =
        getTaskRootPackageName?.callOn(event) as? String

    private fun activityKey(event: UsageEvents.Event, packageName: String): Any {
        val instanceId = getInstanceId?.callOn(event) as? Int
        return if (instanceId != null && instanceId != 0) instanceId else packageName to event.className
    }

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

    /**
     * Fills stretches of time when the accessibility service was not running, such as after the
     * system killed it or the user turned it off. Only usage inside each gap is added, on top of
     * whatever Curbox already recorded for those days. Returns true when any usage was added.
     */
    suspend fun importGaps(context: Context, gaps: List<MissedUsageGap>): Boolean {
        val app = context.applicationContext
        val db = AppDatabase.getInstance(app)
        var imported = false
        for (gap in gaps) {
            for ((key, day) in readGap(app, gap)) {
                if (mergeIntoDatabase(db, key, day)) imported = true
            }
        }
        return imported
    }

    /** True when the system saw app use during [gap], or when that cannot be checked yet. */
    fun hasUsageIn(context: Context, gap: MissedUsageGap): Boolean {
        val app = context.applicationContext
        if (!hasUsageAccess(app)) return true
        return readGap(app, gap).values.any { it.hourly.sum() > 0L || it.launches > 0 }
    }

    private fun readGap(app: Context, gap: MissedUsageGap): Map<Pair<String, String>, DayUsage> {
        if (gap.endMs <= gap.startMs) return emptyMap()
        // Look back a little so an app that was already open when the service stopped is found.
        return readUsage(app, gap.startMs - GAP_LOOKBACK_MS, gap.startMs, gap.endMs, ZoneId.systemDefault())
            ?: emptyMap()
    }

    /**
     * Rebuilds per day usage from system events between [queryStart] and [rangeEnd]. Time and
     * launches before [countFrom] are only used to know which app was open and are not counted.
     *
     * This follows Digital Wellbeing: each activity counts from when it resumes until it stops.
     * Pauses, the screen turning off, and other apps resuming are ignored, because a swipe home
     * that is let go resumes the launcher without pausing the app, and an app that opens a new
     * screen stops its old one while the user is still in it. The stop event covers the screen
     * turning off. An app's time is the overlap free union of its activities.
     */
    private fun readUsage(
        app: Context,
        queryStart: Long,
        countFrom: Long,
        rangeEnd: Long,
        zone: ZoneId
    ): Map<Pair<String, String>, DayUsage>? {
        val usageStatsManager = app.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = usageStatsManager.queryEvents(queryStart, rangeEnd) ?: return null

        val ignoredPackages = IGNORED_PACKAGES + app.packageName +
            listOfNotNull(getDefaultLauncherPackageName(app.packageManager))

        // Open activities by their key from activityKey(), each with when it resumed and the app
        // its time belongs to.
        val openActivities = HashMap<Any, OpenActivity>()
        val periods = HashMap<String, MutableList<LongArray>>()

        fun close(activity: OpenActivity, at: Long, lost: Boolean) {
            val start = activity.start
            val end = if (lost || at - start > MAX_OPEN_MS) minOf(at, start + LOST_ACTIVITY_MS) else at
            if (end > start) periods.getOrPut(activity.packageName) { ArrayList() } += longArrayOf(start, end)
        }

        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val packageName = event.packageName ?: continue
            val timestamp = event.timeStamp
            when (event.eventType) {
                ACTIVITY_RESUMED -> {
                    val owner = taskRootPackage(event) ?: packageName
                    if (owner in ignoredPackages) continue
                    openActivities.putIfAbsent(activityKey(event, packageName), OpenActivity(timestamp, owner))
                }
                ACTIVITY_STOPPED -> {
                    val activity = openActivities.remove(activityKey(event, packageName)) ?: continue
                    close(activity, timestamp, lost = false)
                }
                DEVICE_SHUTDOWN -> {
                    for (activity in openActivities.values) close(activity, timestamp, lost = true)
                    openActivities.clear()
                }
            }
        }
        for (activity in openActivities.values) close(activity, rangeEnd, lost = false)

        val usage = HashMap<Pair<String, String>, DayUsage>()
        fun dayUsage(date: String, packageName: String) =
            usage.getOrPut(date to packageName) { DayUsage() }

        for ((packageName, list) in periods) {
            list.sortBy { it[0] }
            var visitStart = -1L
            var visitEnd = -1L
            fun countVisit() {
                splitIntoHours(maxOf(visitStart, countFrom), minOf(visitEnd, rangeEnd), zone) { date, hour, durationMs, endWall ->
                    val day = dayUsage(date, packageName)
                    day.hourly[hour] += durationMs
                    day.lastUsed = maxOf(day.lastUsed, endWall)
                }
            }
            for ((start, end) in list) {
                if (visitStart >= 0 && start <= visitEnd + SAME_VISIT_GAP_MS) {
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
                if (start >= countFrom) {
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

    private class OpenActivity(val start: Long, val packageName: String)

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
