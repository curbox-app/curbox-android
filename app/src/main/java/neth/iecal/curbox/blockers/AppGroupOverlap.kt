package neth.iecal.curbox.blockers

import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.MAX_PICKED_UNLOCK_MINUTES
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.data.models.taskTypes

/**
 * Picks the one warning to show when several groups block the same app, such as a daily limit,
 * a pause, and a bedtime block. The strictest group leads. Its warning also asks for what the
 * simpler groups need, so passing it unlocks them too instead of showing their warnings next.
 */
object AppGroupOverlap {

    data class Group(
        val id: String,
        val warning: AppBlockerWarningScreenConfig,
        /** Length of the schedule window that is on now. */
        val windowMs: Long
    )

    data class Warning(
        val groupId: String,
        val config: AppBlockerWarningScreenConfig,
        val coveredGroupIds: List<String>
    )

    private const val ON_OPEN_UNLOCK_MS = 24 * 60 * 60_000L

    // A group that cannot be unlocked goes first, so no one passes a challenge for nothing. The
    // unlock count goes next because it may already be used up. Among simple groups, a short
    // window like bedtime says more about why the app is blocked than an all day rule.
    private val strictestFirst = compareBy<Group>(
        { !neverUnlocks(it.warning) },
        { it.warning.isWarningDialogHidden },
        { !it.warning.proceedLimitEnabled },
        { isSimple(it.warning) },
        { it.warning.isOnOpenConfig },
        { it.windowMs },
        { it.warning.isDynamicIntervalSettingAllowed }
    )

    fun leader(blocking: List<Group>): Group = blocking.minWithOrNull(strictestFirst)!!

    /** [others] are the groups besides [leader] that block now or would again very soon. */
    fun combine(leader: Group, others: List<Group>): Warning {
        val base = leader.warning
        // The external check only accepts the group's own unchanged warning.
        val covered = if (neverUnlocks(base) || UnlockTask.EXTERNAL in base.taskTypes) emptyList()
        else others.filter { isSimple(it.warning) && canStandInFor(base, it.warning) }
        if (covered.isEmpty()) return Warning(leader.id, base, emptyList())

        val all = (covered + leader).map { it.warning }
        var config = base.copy(
            proceedDelayInSecs = all.maxOf { it.proceedDelayInSecs },
            vibrateAndIncBrightness = all.any { it.vibrateAndIncBrightness }
        )
        // A harder challenge stands in for typing a reason, so it is not asked for on top. Each
        // group gets as many reasons as it asks for, each at least as long as its own.
        val reasons = all.map { reasonLengths(it).sortedDescending() }.filter { it.isNotEmpty() }
        if (!hasHardChallenge(base) && reasons.isNotEmpty()) {
            val lengths = (0 until reasons.maxOf { it.size }).map { place ->
                reasons.maxOf { it.getOrElse(place) { 0 } }
            }
            config = config.copy(
                unlockTasks = lengths.map { UnlockTaskSetup(UnlockTask.INTENT, minIntentLength = it) }
            )
        }
        // Simple groups unlock together for the shortest time any of them allows. A harder
        // leader keeps its own time, so its challenge or unlock count is not spent early.
        if (isSimple(base) && !base.isOnOpenConfig) {
            val timed = all.filter { !it.isOnOpenConfig }
            val fixed = timed.filter { !it.isDynamicIntervalSettingAllowed }
            config = config.copy(
                isDynamicIntervalSettingAllowed = fixed.isEmpty(),
                timeInterval = fixed.ifEmpty { timed }.minOf { it.timeInterval }
            )
        }
        return Warning(leader.id, config, covered.map { it.id })
    }

    /** How long a covered group stays unlocked. It never gets more time than its own rule allows. */
    fun coveredUnlockMs(
        covered: AppBlockerWarningScreenConfig,
        leaderIsOnOpen: Boolean,
        unlockMs: Long
    ): Long = when {
        covered.isOnOpenConfig -> ON_OPEN_UNLOCK_MS
        covered.isDynamicIntervalSettingAllowed && !leaderIsOnOpen ->
            minOf(unlockMs, MAX_PICKED_UNLOCK_MINUTES * 60_000L)
        else -> minOf(unlockMs, covered.timeInterval)
    }

    /** Typing a short sentence is less work than a long reason, so on its own it cannot replace one. */
    private fun canStandInFor(leader: AppBlockerWarningScreenConfig, covered: AppBlockerWarningScreenConfig): Boolean {
        val coveredLength = reasonLengths(covered).maxOrNull() ?: return true
        val hardTasks = leader.unlockTasks.filter { it.task != UnlockTask.INTENT }
        return hardTasks.map { it.task } != listOf(UnlockTask.TYPING) ||
            hardTasks.single().typingSentence.trim().length >= coveredLength ||
            (reasonLengths(leader).maxOrNull() ?: 0) >= coveredLength
    }

    private fun reasonLengths(config: AppBlockerWarningScreenConfig) =
        config.unlockTasks.filter { it.task == UnlockTask.INTENT }.map { it.minIntentLength }

    private fun neverUnlocks(config: AppBlockerWarningScreenConfig) =
        config.isProceedDisabled || config.isWarningDialogHidden

    private fun hasHardChallenge(config: AppBlockerWarningScreenConfig) =
        config.unlockTasks.any { it.task != UnlockTask.INTENT }

    /** Only asks to wait or to type a reason, so another group's warning can ask for it too. */
    private fun isSimple(config: AppBlockerWarningScreenConfig) =
        !neverUnlocks(config) &&
            !hasHardChallenge(config) &&
            !config.proceedLimitEnabled &&
            !config.isFocusGoalRequirementEnabled
}
