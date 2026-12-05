package neth.iecal.curbox.data.models

/** Which screen time recap notifications are shown at the end of a day, week, and month. */
data class UsageRecapConfig(
    val isDailyOn: Boolean = true,
    val isWeeklyOn: Boolean = true,
    val isMonthlyOn: Boolean = true
) {
    val isAnyOn: Boolean get() = isDailyOn || isWeeklyOn || isMonthlyOn
}
