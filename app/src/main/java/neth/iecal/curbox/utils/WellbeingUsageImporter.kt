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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Rebuilds past app usage from the system usage events that Digital Wellbeing also reads.
 *
 * Past days are filled only when Curbox has no records for them. Today is filled only up to the
 * moment Curbox was installed and added on top of what the tracker measured after that, so no
 * time is counted twice. Android keeps these events for roughly a week or two, and the result is
 * an estimate because the system and Curbox decide app switches differently.
 */
object WellbeingUsageImporter {

    private const val MAX_DAYS_BACK = 28L

    // Same values as UsageEvents.Event constants, several of which need API 28 or 29.
    private const val ACTIVITY_RESUMED = 1
    private const val ACTIVITY_PAUSED = 2
    private const val SCREEN_NON_INTERACTIVE = 16
    private const val KEYGUARD_SHOWN = 17
    private const val ACTIVITY_STOPPED = 23
    private const val DEVICE_SHUTDOWN = 26

    // Moving between two screens of one app pauses one activity and resumes the next.
    // Treat a return within this gap as the same visit instead of a new launch.
    private const val SAME_VISIT_GAP_MS = 2_000L

    private val IGNORED_PACKAGES = setOf("com.android.systemui")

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

        val usageStatsManager = app.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = usageStatsManager.queryEvents(rangeStart, rangeEnd) ?: return markImported(dataStore, 0)

        val usage = HashMap<Pair<String, String>, DayUsage>()
        fun dayUsage(date: String, packageName: String) =
            usage.getOrPut(date to packageName) { DayUsage() }

        var currentPackage: String? = null
        var sessionStart = 0L
        var lastEndedPackage: String? = null
        var lastEndedAt = 0L

        fun closeSession(at: Long) {
            val packageName = currentPackage ?: return
            splitIntoHours(sessionStart, at, zone) { date, hour, durationMs, endWall ->
                val day = dayUsage(date, packageName)
                day.hourly[hour] += durationMs
                day.lastUsed = maxOf(day.lastUsed, endWall)
            }
            lastEndedPackage = packageName
            lastEndedAt = at
            currentPackage = null
        }

        val ownPackage = app.packageName
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val packageName = event.packageName ?: continue
            val timestamp = event.timeStamp
            when (event.eventType) {
                ACTIVITY_RESUMED -> {
                    if (packageName == currentPackage) continue
                    closeSession(timestamp)
                    if (packageName == ownPackage || packageName in IGNORED_PACKAGES) continue
                    currentPackage = packageName
                    sessionStart = timestamp
                    val sameVisit = packageName == lastEndedPackage &&
                        timestamp - lastEndedAt < SAME_VISIT_GAP_MS
                    if (!sameVisit) {
                        val date = TimeTools.dayKey(Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate())
                        val day = dayUsage(date, packageName)
                        day.launches++
                        day.lastUsed = maxOf(day.lastUsed, timestamp)
                    }
                }
                ACTIVITY_PAUSED, ACTIVITY_STOPPED -> {
                    if (packageName == currentPackage) closeSession(timestamp)
                }
                SCREEN_NON_INTERACTIVE, KEYGUARD_SHOWN, DEVICE_SHUTDOWN -> {
                    closeSession(timestamp)
                    lastEndedPackage = null
                }
            }
        }
        closeSession(rangeEnd)

        val existingDates = dao.getDistinctDates().toSet()
        val importedDates = HashSet<String>()
        for ((key, day) in usage) {
            val (date, packageName) = key
            if (date in existingDates && date != todayKey) continue
            val totalTime = day.hourly.sum()
            if (totalTime <= 0L && day.launches == 0) continue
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
            importedDates += date
        }
        return markImported(dataStore, importedDates.size)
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
