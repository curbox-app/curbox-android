package neth.iecal.curbox.data.models

/** A candidate recording gap. Its length does not measure service downtime or missed screen time. */
data class MissedUsageGap(
    val startMs: Long = 0L,
    val endMs: Long = 0L
)
