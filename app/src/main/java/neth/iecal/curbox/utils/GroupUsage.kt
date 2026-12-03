package neth.iecal.curbox.utils

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import neth.iecal.curbox.data.db.AppDatabase
import java.time.Instant
import java.time.ZoneId

/** Usage that counts against an app group's shared limit: its apps plus its websites. */
object GroupUsage {

    suspend fun between(
        context: Context,
        usageStats: UsageStatsHelper,
        packages: Set<String>,
        websitePatterns: Pair<List<Regex>, List<String>>,
        startMs: Long,
        endMs: Long
    ): Long = usageStats.getForegroundUsageBetween(packages, startMs, endMs) +
        websiteUsageBetween(context, websitePatterns, packages, startMs, endMs)

    /**
     * Skips visits made in a browser that the group also lists as an app, because that time
     * is already counted as app usage.
     */
    suspend fun websiteUsageBetween(
        context: Context,
        patterns: Pair<List<Regex>, List<String>>,
        appPackages: Set<String>,
        startMs: Long,
        endMs: Long
    ): Long {
        if (patterns.first.isEmpty() && patterns.second.isEmpty()) return 0L
        if (endMs <= startMs) return 0L
        val zone = ZoneId.systemDefault()
        val startDate = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
        val endDate = Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
        val dates = buildList {
            var date = startDate
            while (!date.isAfter(endDate)) {
                add(TimeTools.dayKey(date))
                date = date.plusDays(1)
            }
        }
        val rows = withContext(Dispatchers.IO) {
            AppDatabase.getInstance(context).websiteStatsDao().getStatsForDates(dates)
        }.filter {
            it.packageName !in appPackages && KeywordMatcher.matchesPatterns(patterns, it.urlIdentifier)
        }
        return WebsiteUsageWindow.sum(rows, startMs, endMs)
    }
}
