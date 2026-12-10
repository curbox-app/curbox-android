package neth.iecal.curbox.ui.widgets

import android.content.Context
import kotlinx.coroutines.flow.first
import neth.iecal.curbox.ui.fragments.main.usage.AppUsageStat
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.getDefaultLauncherPackageName

/** Today's usage as the widgets show it. */
internal object WidgetUsage {

    /** Apps used today, most used first, without the launcher and the apps the user ignores. */
    suspend fun today(context: Context): List<AppUsageStat> {
        val ignoredPackages = mutableSetOf<String>()
        getDefaultLauncherPackageName(context.packageManager)?.let { ignoredPackages.add(it) }
        ignoredPackages.addAll(DataStoreManager(context).settings.first().usageTrackerIgnoredApps)

        return UsageStatsHelper(context).getForegroundStatsByRelativeDay(0)
            .filter { it.totalTime >= 1_000 && it.packageName !in ignoredPackages }
            .sortedByDescending { it.totalTime }
    }

    /** Today's screen time, ready to show. */
    suspend fun todayTotal(context: Context): String = formatTotal(today(context).sumOf { it.totalTime })

    fun formatTotal(timeInMillis: Long): String {
        val hours = timeInMillis / (1000 * 60 * 60)
        val minutes = (timeInMillis % (1000 * 60 * 60)) / (1000 * 60)

        if (hours == 0L && minutes == 0L) return "0m"

        return buildString {
            if (hours > 0) append("${hours}h")
            if (minutes > 0) append(" ${minutes}m")
        }.trim()
    }
}
