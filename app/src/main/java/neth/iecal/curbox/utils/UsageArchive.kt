package neth.iecal.curbox.utils

import android.content.Context
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.AppUsageEntity
import neth.iecal.curbox.data.db.ReelUsageStatsEntity
import neth.iecal.curbox.data.db.WebsiteHourlyUsageCodec
import neth.iecal.curbox.data.db.WebsiteStatsEntity
import neth.iecal.curbox.data.models.ArchivedAppUsage
import neth.iecal.curbox.data.models.ArchivedReelCount
import neth.iecal.curbox.data.models.ArchivedReelUsage
import neth.iecal.curbox.data.models.ArchivedWebsiteUsage
import neth.iecal.curbox.data.models.UsageArchiveMonth
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.io.Writer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Keeps the last [HOT_DAYS] days of usage in Room and moves older days into one zip per month
 * under filesDir. A month is only opened when a screen asks for one of its days.
 *
 * The service process archives and the main process reads, clears and exports, so every change
 * to a month file happens under a file lock and is written to a temp file that replaces the old
 * one in a single rename. Room stays the source of truth: a day found in Room is never read from
 * the archive, which also covers a crash between writing a month and deleting its Room rows.
 */
object UsageArchive {
    const val HOT_DAYS = 28L

    private const val DIR = "usage_archive"
    private const val LOCK_FILE = ".lock"
    private const val ENTRY = "usage.json"
    private const val CHUNK = 500
    private const val CACHED_MONTHS = 6
    private val MONTH_FILE = Regex("""\d{4}-\d{2}\.zip""")

    private val gson = Gson()
    private val englishDayKey = DateTimeFormatter.ofPattern("dd MMMM yyyy", Locale.ENGLISH)
    private val cache = object : LinkedHashMap<YearMonth, CachedMonth>(CACHED_MONTHS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<YearMonth, CachedMonth>?) =
            size > CACHED_MONTHS
    }

    private class CachedMonth(val modified: Long, val length: Long, val data: UsageArchiveMonth)

    /** Moves every day before [cutoff] out of Room. Days whose key cannot be parsed stay in Room. */
    suspend fun archiveBefore(context: Context, cutoff: LocalDate) = withContext(Dispatchers.IO) {
        val db = AppDatabase.getInstance(context)
        fun oldDays(keys: List<String>): Map<String, LocalDate> = keys
            .mapNotNull { key -> parseDayKey(key)?.let { key to it } }
            .filter { it.second.isBefore(cutoff) }
            .toMap()

        val apps = oldDays(db.appUsageDao().getDistinctDates())
        val websites = oldDays(db.websiteStatsDao().getDistinctDates())
        val reelCounts = oldDays(db.reelStatsDao().getDistinctDates())
        val reelUsage = oldDays(db.reelUsageStatsDao().getDistinctDates())
        val months = (apps.values + websites.values + reelCounts.values + reelUsage.values)
            .mapTo(sortedSetOf()) { YearMonth.from(it) }

        for (month in months) {
            fun keysIn(days: Map<String, LocalDate>) =
                days.filterValues { YearMonth.from(it) == month }.keys.toList()
            val appKeys = keysIn(apps)
            val websiteKeys = keysIn(websites)
            val reelCountKeys = keysIn(reelCounts)
            val reelUsageKeys = keysIn(reelUsage)

            val incoming = UsageArchiveMonth(
                apps = appKeys.chunked(CHUNK).flatMap { db.appUsageDao().getForDates(it) }
                    .mapNotNull { it.toArchived() },
                websites = websiteKeys.chunked(CHUNK).flatMap { db.websiteStatsDao().getStatsForDates(it) }
                    .mapNotNull { it.toArchived() },
                reelCounts = reelCountKeys.chunked(CHUNK).flatMap { db.reelStatsDao().getForDates(it) }
                    .mapNotNull { row -> isoDay(row.date)?.let { ArchivedReelCount(it, row.count) } },
                reelUsage = reelUsageKeys.chunked(CHUNK).flatMap { db.reelUsageStatsDao().getForDates(it) }
                    .mapNotNull { it.toArchived() }
            )
            locked(context) {
                val file = monthFile(context, month)
                writeMonth(file, merge(readMonth(file), incoming))
            }
            appKeys.chunked(CHUNK).forEach { db.appUsageDao().deleteByDates(it) }
            websiteKeys.chunked(CHUNK).forEach { db.websiteStatsDao().deleteByDates(it) }
            reelCountKeys.chunked(CHUNK).forEach { db.reelStatsDao().deleteByDates(it) }
            reelUsageKeys.chunked(CHUNK).forEach { db.reelUsageStatsDao().deleteByDates(it) }
        }
    }

    /** Adds archived app usage for the [dates] that have no rows in [rows]. */
    suspend fun withArchivedApps(
        context: Context,
        dates: Collection<LocalDate>,
        rows: List<AppUsageEntity>
    ): List<AppUsageEntity> {
        val missing = missingDates(dates, rows.mapTo(HashSet()) { it.date })
        if (missing.isEmpty()) return rows
        return rows + archivedFor(context, missing) { month, wanted ->
            month.apps.mapNotNull {
                val key = wanted[it.date] ?: return@mapNotNull null
                AppUsageEntity(key, it.packageName, it.totalTime, it.hourlyUsage, it.launchCount, it.lastUsed)
            }
        }
    }

    /** Adds archived website usage for the [dates] that have no rows in [rows]. */
    suspend fun withArchivedWebsites(
        context: Context,
        dates: Collection<LocalDate>,
        rows: List<WebsiteStatsEntity>
    ): List<WebsiteStatsEntity> {
        val missing = missingDates(dates, rows.mapTo(HashSet()) { it.date })
        if (missing.isEmpty()) return rows
        return rows + archivedFor(context, missing) { month, wanted ->
            month.websites.mapNotNull {
                val key = wanted[it.date] ?: return@mapNotNull null
                WebsiteStatsEntity(
                    key, it.packageName, it.urlIdentifier, it.domain, it.totalTime,
                    it.lastVisited, WebsiteHourlyUsageCodec.encode(it.hourlyUsage.toIntArray())
                )
            }
        }
    }

    /** Adds archived short video usage for the [dates] that have no rows in [rows]. */
    suspend fun withArchivedReelUsage(
        context: Context,
        dates: Collection<LocalDate>,
        rows: List<ReelUsageStatsEntity>
    ): List<ReelUsageStatsEntity> {
        val missing = missingDates(dates, rows.mapTo(HashSet()) { it.date })
        if (missing.isEmpty()) return rows
        return rows + archivedFor(context, missing) { month, wanted ->
            month.reelUsage.mapNotNull {
                val key = wanted[it.date] ?: return@mapNotNull null
                ReelUsageStatsEntity(key, it.packageName, it.totalTime, it.reelCount, it.lastUpdated)
            }
        }
    }

    fun hasAny(context: Context): Boolean = monthFiles(context).isNotEmpty()

    /** Removes archived app and/or website usage, matching the "Clear usage history" choices. */
    suspend fun clear(context: Context, apps: Boolean, websites: Boolean) = withContext(Dispatchers.IO) {
        if (!apps && !websites) return@withContext
        locked(context) {
            monthFiles(context).forEach { (_, file) ->
                val month = readMonth(file)
                val cleared = month.copy(
                    apps = if (apps) emptyList() else month.apps,
                    websites = if (websites) emptyList() else month.websites
                )
                if (cleared.isEmpty()) file.delete() else writeMonth(file, cleared)
            }
        }
    }

    /**
     * Writes all usage, archived and recent, as spreadsheet friendly CSV entries into [zip].
     * Rows are built one month at a time in temp files so years of history never sit in memory.
     */
    suspend fun exportCsv(context: Context, zip: ZipOutputStream) = withContext(Dispatchers.IO) {
        val db = AppDatabase.getInstance(context)
        fun byMonth(keys: List<String>) = keys
            .mapNotNull { key -> parseDayKey(key)?.let { key to it } }
            .groupBy({ YearMonth.from(it.second) }, { it.first })
        val roomApps = byMonth(db.appUsageDao().getDistinctDates())
        val roomWebsites = byMonth(db.websiteStatsDao().getDistinctDates())
        val roomReelCounts = byMonth(db.reelStatsDao().getDistinctDates())
        val roomReelUsage = byMonth(db.reelUsageStatsDao().getDistinctDates())
        val archived = monthFiles(context).toMap()
        val months = (archived.keys + roomApps.keys + roomWebsites.keys + roomReelCounts.keys + roomReelUsage.keys)
            .toSortedSet()

        val labels = HashMap<String, String>()
        fun label(packageName: String) = labels.getOrPut(packageName) {
            runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
            }.getOrDefault("")
        }

        val tempDir = File(context.cacheDir, "usage_export").apply { deleteRecursively(); mkdirs() }
        try {
            val tables = listOf("app_usage.csv", "website_usage.csv", "short_video_usage.csv", "short_video_counts.csv")
                .map { File(tempDir, it) }
            val hours = (0 until 24).joinToString(",") { "h%02d_ms".format(Locale.ROOT, it) }
            val writers = tables.map { it.bufferedWriter() }
            try {
                val (appsOut, websitesOut, reelUsageOut, reelCountsOut) = writers
                appsOut.write("date,app_name,package_name,total_ms,total_minutes,launches,last_used,$hours\n")
                websitesOut.write("date,browser_package,url,domain,total_ms,total_minutes,last_visited,$hours\n")
                reelUsageOut.write("date,app_name,package_name,total_ms,total_minutes,short_videos,last_updated\n")
                reelCountsOut.write("date,short_videos\n")

                for (month in months) {
                    val recent = UsageArchiveMonth(
                        apps = roomApps[month].orEmpty().chunked(CHUNK)
                            .flatMap { db.appUsageDao().getForDates(it) }.mapNotNull { it.toArchived() },
                        websites = roomWebsites[month].orEmpty().chunked(CHUNK)
                            .flatMap { db.websiteStatsDao().getStatsForDates(it) }.mapNotNull { it.toArchived() },
                        reelCounts = roomReelCounts[month].orEmpty().chunked(CHUNK)
                            .flatMap { db.reelStatsDao().getForDates(it) }
                            .mapNotNull { row -> isoDay(row.date)?.let { ArchivedReelCount(it, row.count) } },
                        reelUsage = roomReelUsage[month].orEmpty().chunked(CHUNK)
                            .flatMap { db.reelUsageStatsDao().getForDates(it) }.mapNotNull { it.toArchived() }
                    )
                    val data = merge(archived[month]?.let(::readMonth) ?: UsageArchiveMonth(), recent)

                    data.apps.sortedWith(compareBy<ArchivedAppUsage>({ it.date }, { -it.totalTime })).forEach {
                        appsOut.csvRow(
                            listOf(it.date, label(it.packageName), it.packageName, it.totalTime.toString(),
                                (it.totalTime / 60_000).toString(), it.launchCount.toString(), timestamp(it.lastUsed)) +
                                appHourly(it.hourlyUsage)
                        )
                    }
                    data.websites.sortedWith(compareBy<ArchivedWebsiteUsage>({ it.date }, { -it.totalTime })).forEach {
                        val hourly = (0 until 24).map { hour -> it.hourlyUsage.getOrElse(hour) { 0 }.toString() }
                        websitesOut.csvRow(
                            listOf(it.date, it.packageName, it.urlIdentifier, it.domain, it.totalTime.toString(),
                                (it.totalTime / 60_000).toString(), timestamp(it.lastVisited)) + hourly
                        )
                    }
                    data.reelUsage.sortedWith(compareBy<ArchivedReelUsage>({ it.date }, { -it.totalTime })).forEach {
                        reelUsageOut.csvRow(
                            listOf(it.date, label(it.packageName), it.packageName, it.totalTime.toString(),
                                (it.totalTime / 60_000).toString(), it.reelCount.toString(), timestamp(it.lastUpdated))
                        )
                    }
                    data.reelCounts.sortedBy { it.date }.forEach {
                        reelCountsOut.csvRow(listOf(it.date, it.count.toString()))
                    }
                }
            } finally {
                writers.forEach { runCatching { it.close() } }
            }
            tables.forEach { table ->
                zip.putNextEntry(ZipEntry("usage_history/${table.name}"))
                table.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /** [select] gets the wanted days of a month as ISO dates with their Room keys. */
    private suspend fun <T> archivedFor(
        context: Context,
        dates: List<LocalDate>,
        select: (UsageArchiveMonth, Map<String, String>) -> List<T>
    ): List<T> = withContext(Dispatchers.IO) {
        dates.groupBy { YearMonth.from(it) }.flatMap { (month, days) ->
            val data = cachedMonth(context, month) ?: return@flatMap emptyList<T>()
            select(data, days.associate { it.toString() to TimeTools.dayKey(it) })
        }
    }

    private fun cachedMonth(context: Context, month: YearMonth): UsageArchiveMonth? {
        val file = monthFile(context, month)
        if (!file.exists()) return null
        val modified = file.lastModified()
        val length = file.length()
        // Screens ask for apps, websites and short videos at the same time. Reading inside the lock
        // makes the others wait for the first one instead of unpacking the same month again.
        return synchronized(cache) {
            cache[month]?.takeIf { it.modified == modified && it.length == length }?.data
                ?: readMonth(file).also { cache[month] = CachedMonth(modified, length, it) }
        }
    }

    private fun missingDates(dates: Collection<LocalDate>, presentKeys: Set<String>): List<LocalDate> =
        dates.distinct().filter { TimeTools.dayKey(it) !in presentKeys }

    // Replaces whole days: a day in [incoming] wins over the same day already in [existing].
    private fun merge(existing: UsageArchiveMonth, incoming: UsageArchiveMonth): UsageArchiveMonth {
        val appDays = incoming.apps.mapTo(HashSet()) { it.date }
        val websiteDays = incoming.websites.mapTo(HashSet()) { it.date }
        val reelCountDays = incoming.reelCounts.mapTo(HashSet()) { it.date }
        val reelUsageDays = incoming.reelUsage.mapTo(HashSet()) { it.date }
        return UsageArchiveMonth(
            apps = existing.apps.filter { it.date !in appDays } + incoming.apps,
            websites = existing.websites.filter { it.date !in websiteDays } + incoming.websites,
            reelCounts = existing.reelCounts.filter { it.date !in reelCountDays } + incoming.reelCounts,
            reelUsage = existing.reelUsage.filter { it.date !in reelUsageDays } + incoming.reelUsage
        )
    }

    private fun UsageArchiveMonth.isEmpty() =
        apps.isEmpty() && websites.isEmpty() && reelCounts.isEmpty() && reelUsage.isEmpty()

    private fun archiveDir(context: Context) = File(context.applicationContext.filesDir, DIR)

    private fun monthFile(context: Context, month: YearMonth) = File(archiveDir(context), "$month.zip")

    private fun monthFiles(context: Context): List<Pair<YearMonth, File>> =
        archiveDir(context).listFiles().orEmpty()
            .filter { MONTH_FILE.matches(it.name) }
            .mapNotNull { file ->
                runCatching { YearMonth.parse(file.name.removeSuffix(".zip")) }.getOrNull()?.let { it to file }
            }
            .sortedBy { it.first }

    private fun <T> locked(context: Context, block: () -> T): T = synchronized(this) {
        val dir = archiveDir(context).apply { mkdirs() }
        RandomAccessFile(File(dir, LOCK_FILE), "rw").use { file ->
            val lock = file.channel.lock()
            try {
                block()
            } finally {
                lock.release()
            }
        }
    }

    private fun readMonth(file: File): UsageArchiveMonth {
        if (!file.exists()) return UsageArchiveMonth()
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == ENTRY) {
                    return gson.fromJson(zip.reader(Charsets.UTF_8), UsageArchiveMonth::class.java)
                        ?: UsageArchiveMonth()
                }
            }
        }
        throw IOException("Usage archive ${file.name} has no $ENTRY")
    }

    private fun writeMonth(file: File, data: UsageArchiveMonth) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(temp).use { out ->
            val zip = ZipOutputStream(BufferedOutputStream(out))
            zip.putNextEntry(ZipEntry(ENTRY))
            zip.write(gson.toJson(data).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.finish()
            zip.flush()
            out.fd.sync()
        }
        if (!temp.renameTo(file)) {
            temp.delete()
            throw IOException("Could not replace usage archive ${file.name}")
        }
    }

    // Room keys use the device language at the time they were written, so fall back to English.
    private fun parseDayKey(key: String): LocalDate? =
        runCatching { LocalDate.parse(key, TimeTools.dayKeyFormatter()) }.getOrNull()
            ?: runCatching { LocalDate.parse(key, englishDayKey) }.getOrNull()

    private fun isoDay(key: String): String? = parseDayKey(key)?.toString()

    private fun AppUsageEntity.toArchived() = isoDay(date)?.let {
        ArchivedAppUsage(it, packageName, totalTime, hourlyUsage, launchCount, lastUsed)
    }

    private fun WebsiteStatsEntity.toArchived() = isoDay(date)?.let {
        ArchivedWebsiteUsage(
            it, packageName, urlIdentifier, domain, totalTime, lastVisited,
            WebsiteHourlyUsageCodec.decode(hourlyUsage).toList()
        )
    }

    private fun ReelUsageStatsEntity.toArchived() = isoDay(date)?.let {
        ArchivedReelUsage(it, packageName, totalTime, reelCount, lastUpdated)
    }

    private fun appHourly(serialized: String): List<String> {
        val parts = serialized.split(',')
        return (0 until 24).map { parts.getOrNull(it)?.toLongOrNull()?.toString() ?: "0" }
    }

    private fun timestamp(ms: Long): String = if (ms <= 0L) "" else
        LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).withNano(0).toString()

    private fun Writer.csvRow(values: List<String>) {
        write(values.joinToString(",") { value ->
            if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                "\"" + value.replace("\"", "\"\"") + "\""
            } else value
        })
        write("\n")
    }
}
