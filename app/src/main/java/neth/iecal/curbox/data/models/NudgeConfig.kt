package neth.iecal.curbox.data.models

/** Friendly notifications sent when phone use starts to look like autopilot. */
data class NudgeConfig(
    val isEnabled: Boolean = true,
    val intensity: Int = INTENSITY_BALANCED,
    val isLateNightOn: Boolean = true,
    /** Minutes after midnight when late night nudges may start. They stop at [WAKE_UP_MINUTES]. */
    val bedtimeMinutes: Int = 23 * 60,
    /** The user's own words on why they want to cut back. Bolder nudges quote it back to them. */
    val reason: String = "",
    /** Apps that never get nudges, even when Curbox would count them as a time sink. */
    val ignoredApps: List<String> = emptyList()
) {
    companion object {
        const val INTENSITY_CHILL = 0
        const val INTENSITY_BALANCED = 1
        const val INTENSITY_STRICT = 2
        const val WAKE_UP_MINUTES = 5 * 60
    }
}
