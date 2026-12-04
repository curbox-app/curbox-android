package neth.iecal.curbox.data.models

/**
 * Ghost apps flash a window for a split second, so the app blocker and grayscale see a fake
 * app switch. Their events are skipped as long as they do not ask for a stricter result.
 */
data class GhostAppsConfig(
    val ghostApps: List<String> = emptyList(),
    /** Apps the user took off the list. Detection never adds them back. */
    val dismissedApps: List<String> = emptyList()
)
