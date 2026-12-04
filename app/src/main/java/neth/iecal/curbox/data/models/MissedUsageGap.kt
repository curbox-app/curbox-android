package neth.iecal.curbox.data.models

/** A stretch of time when the accessibility service was not running, so no usage was tracked. */
data class MissedUsageGap(
    val startMs: Long = 0L,
    val endMs: Long = 0L
)
