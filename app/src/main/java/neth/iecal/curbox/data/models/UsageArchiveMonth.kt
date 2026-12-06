package neth.iecal.curbox.data.models

/**
 * One month of usage moved out of Room by UsageArchive. Dates are ISO (yyyy-MM-dd) so the
 * archive stays readable after the device language changes.
 */
data class UsageArchiveMonth(
    val version: Int = 1,
    val apps: List<ArchivedAppUsage> = emptyList(),
    val websites: List<ArchivedWebsiteUsage> = emptyList(),
    val reelCounts: List<ArchivedReelCount> = emptyList(),
    val reelUsage: List<ArchivedReelUsage> = emptyList()
)

data class ArchivedAppUsage(
    val date: String = "",
    val packageName: String = "",
    val totalTime: Long = 0L,
    val hourlyUsage: String = "",
    val launchCount: Int = 0,
    val lastUsed: Long = 0L
)

data class ArchivedWebsiteUsage(
    val date: String = "",
    val packageName: String = "",
    val urlIdentifier: String = "",
    val domain: String = "",
    val totalTime: Long = 0L,
    val lastVisited: Long = 0L,
    val hourlyUsage: List<Int> = emptyList()
)

data class ArchivedReelCount(
    val date: String = "",
    val count: Int = 0
)

data class ArchivedReelUsage(
    val date: String = "",
    val packageName: String = "",
    val totalTime: Long = 0L,
    val reelCount: Int = 0,
    val lastUpdated: Long = 0L
)
