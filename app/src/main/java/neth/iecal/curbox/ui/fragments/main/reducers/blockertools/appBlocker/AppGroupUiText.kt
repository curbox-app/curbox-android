package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker

import android.content.Context
import android.text.format.DateFormat
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.data.models.hasWebsites
import neth.iecal.curbox.data.models.websiteCount
import neth.iecal.curbox.utils.AppGroupScheduleConflict
import neth.iecal.curbox.utils.isAllDaySchedule
import java.util.Calendar

fun Context.appGroupDetails(group: AppGroup): String {
    val contents = if (!group.hasWebsites) {
        getString(R.string.group_details_apps_only, group.selectedPackages.size)
    } else {
        getString(
            R.string.group_details_apps_and_websites,
            group.selectedPackages.size,
            group.websiteCount
        )
    }
    val schedule = group.config?.schedule ?: return contents
    return getString(R.string.group_details_with_schedule, contents, appGroupScheduleSummary(schedule))
}

fun Context.appGroupScheduleSummary(config: AppTimeConfig): String {
    if (config.isAllDaySchedule()) {
        return getString(R.string.schedule_summary_all_day)
    }

    val dailyInterval = config.everydayIntervals.singleOrNull()
    if (config.isEveryday && dailyInterval != null) {
        return getString(
            R.string.schedule_summary_daily,
            formatScheduleTime(dailyInterval.startHour, dailyInterval.startMinute),
            formatScheduleTime(dailyInterval.endHour, dailyInterval.endMinute)
        )
    }

    val weekdayInterval = config.singleWeekdayInterval()
    if (weekdayInterval != null) {
        return getString(
            R.string.schedule_summary_weekdays,
            formatScheduleTime(weekdayInterval.startHour, weekdayInterval.startMinute),
            formatScheduleTime(weekdayInterval.endHour, weekdayInterval.endMinute)
        )
    }

    return getString(R.string.schedule_summary_custom)
}

fun Context.appGroupConflictMessage(conflicts: List<AppGroupScheduleConflict>): String {
    return conflicts.joinToString("\n\n") { conflict ->
        val appNames = conflict.sharedPackages
            .map(::applicationLabel)
            .sorted()
            .joinToString(", ")
        getString(
            R.string.schedule_conflict_item,
            appNames,
            conflict.group.name
        )
    }
}

private fun Context.formatScheduleTime(hour: Int, minute: Int): String {
    val calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour % 24)
        set(Calendar.MINUTE, minute)
    }
    return DateFormat.getTimeFormat(this).format(calendar.time)
}

private fun AppTimeConfig.singleWeekdayInterval(): TimeInterval? {
    if (isEveryday) return null
    val activeDays = dailyIntervals
        .filterValues(List<TimeInterval>::isNotEmpty)
        .keys
    if (activeDays != setOf(1, 2, 3, 4, 5)) return null

    val mondayInterval = dailyIntervals[1]?.singleOrNull() ?: return null
    return if ((2..5).all { dailyIntervals[it]?.singleOrNull() == mondayInterval }) {
        mondayInterval
    } else {
        null
    }
}

private fun Context.applicationLabel(packageName: String): String {
    return try {
        val appInfo = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(appInfo).toString()
    } catch (_: Exception) {
        packageName
    }
}
