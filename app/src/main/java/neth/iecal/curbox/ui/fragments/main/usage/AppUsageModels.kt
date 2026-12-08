package neth.iecal.curbox.ui.fragments.main.usage

import java.time.LocalDate
import neth.iecal.curbox.data.db.ReelUsageStatsEntity
import neth.iecal.curbox.data.db.WebsiteStatsEntity

data class AppUsageStat(
    val packageName: String,
    val totalTime: Long,
    val sessions: Int = 0,
    val hourlyUsage: LongArray = LongArray(24)
)

enum class AppUsageChartScale {
    DAYS,
    WEEKS
}

data class AppUsagePeriod(
    val start: LocalDate,
    val endInclusive: LocalDate,
    val label: String
)

/** What one app's row shows. Rows that are equal look the same, so only changed ones are redrawn. */
data class AppUsageRow(
    val packageName: String,
    val usage: String,
    val websites: List<String>,
    val hasMoreWebsites: Boolean,
    val reelCount: Int,
    val reelTime: Long
)

/** One website with the time spent on each of its pages, oldest visit first. */
class WebsiteDomainStats(
    val domain: String,
    val totalTime: Long,
    val pages: List<WebsiteStatsEntity>
)

data class AppUsageAnalytics(
    val apps: List<AppUsageStat>,
    val rows: List<AppUsageRow>,
    val websites: List<WebsiteStatsEntity>,
    val reels: List<ReelUsageStatsEntity>,
    val totalTime: Long,
    val totalLabel: String
)
