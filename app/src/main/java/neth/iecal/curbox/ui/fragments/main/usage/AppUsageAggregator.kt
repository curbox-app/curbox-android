package neth.iecal.curbox.ui.fragments.main.usage

import neth.iecal.curbox.data.db.ReelUsageStatsEntity
import neth.iecal.curbox.data.db.WebsiteStatsEntity
import neth.iecal.curbox.utils.TimeTools

object AppUsageAggregator {

    fun appStats(days: List<List<AppUsageStat>>): List<AppUsageStat> {
        val totals = LinkedHashMap<String, MutableAppUsage>()
        days.flatten().forEach { stat ->
            val total = totals.getOrPut(stat.packageName) { MutableAppUsage() }
            total.totalTime += stat.totalTime
            total.sessions += stat.sessions
            stat.hourlyUsage.forEachIndexed { hour, duration ->
                total.hourlyUsage[hour] += duration
            }
        }
        return totals.map { (packageName, total) ->
            AppUsageStat(packageName, total.totalTime, total.sessions, total.hourlyUsage)
        }.sortedByDescending { it.totalTime }
    }

    fun websiteStats(days: List<List<WebsiteStatsEntity>>): List<WebsiteStatsEntity> = days
        .flatten()
        .groupBy { WebsiteKey(it.packageName, it.urlIdentifier, it.domain) }
        .map { (key, stats) ->
            WebsiteStatsEntity(
                date = stats.first().date,
                packageName = key.packageName,
                urlIdentifier = key.urlIdentifier,
                domain = key.domain,
                totalTime = stats.sumOf { it.totalTime },
                lastVisited = stats.maxOf { it.lastVisited }
            )
        }

    fun reelStats(days: List<List<ReelUsageStatsEntity>>): List<ReelUsageStatsEntity> = days
        .flatten()
        .groupBy { it.packageName }
        .map { (packageName, stats) ->
            ReelUsageStatsEntity(
                date = stats.first().date,
                packageName = packageName,
                totalTime = stats.sumOf { it.totalTime },
                reelCount = stats.sumOf { it.reelCount },
                lastUpdated = stats.maxOf { it.lastUpdated }
            )
        }

    /** The text of every row, ready before the list needs it. */
    fun rows(
        apps: List<AppUsageStat>,
        websites: List<WebsiteStatsEntity>,
        reels: List<ReelUsageStatsEntity>
    ): List<AppUsageRow> {
        val websitesByApp = websites.groupBy { it.packageName }
        val reelsByApp = reels.associateBy { it.packageName }
        return apps.map { app ->
            val domains = websitesByApp[app.packageName].orEmpty()
                .groupingBy { it.domain }
                .fold(0L) { total, stat -> total + stat.totalTime }
                .entries
                .sortedByDescending { it.value }
            val reel = reelsByApp[app.packageName]
            AppUsageRow(
                packageName = app.packageName,
                usage = TimeTools.formatTimeForWidget(app.totalTime),
                websites = domains.take(MAX_ROW_WEBSITES)
                    .map { (domain, time) -> "$domain • ${TimeTools.formatDuration(time)}" },
                hasMoreWebsites = domains.size > MAX_ROW_WEBSITES,
                reelCount = reel?.reelCount ?: 0,
                reelTime = reel?.totalTime ?: 0L
            )
        }
    }

    private const val MAX_ROW_WEBSITES = 5

    private data class WebsiteKey(
        val packageName: String,
        val urlIdentifier: String,
        val domain: String
    )

    private class MutableAppUsage(
        var totalTime: Long = 0L,
        var sessions: Int = 0,
        val hourlyUsage: LongArray = LongArray(24)
    )
}
