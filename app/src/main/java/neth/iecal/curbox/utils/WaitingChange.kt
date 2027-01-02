package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AutoDndGroup
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.WaitClock

/** What a weaker change will do to a rule that keeps working until the wait is over. */
data class WaitingChange(
    val effect: Effect,
    val appliesAtMs: Long,
    /** True while "After I unlock" holds it until the Commitment Lock app is unlocked. */
    val heldByLock: Boolean,
    private val clock: WaitClock
) {
    enum class Effect { TURN_OFF, DELETE, EDIT }

    fun remainingMs(): Long = appliesAtMs - clock.now().timeMs
}

/**
 * A group as it works right now, with the change that is waiting for it, if any. [next] is the
 * group once that change is live, or null when it will be deleted.
 */
data class ListedGroup<T>(val group: T, val next: T?, val waiting: WaitingChange?)

/**
 * The settings that are enforced right now next to the ones the user asked for. Switches and lists
 * show [live], so they never claim a rule is off while it still blocks.
 */
class LiveAndRequested(val live: Settings, val requested: Settings, val isLocked: Boolean) {

    fun waitingChange(field: GatedSettingsField): WaitingChange? = waitingChange(
        field,
        if (live.isOn(field) && !requested.isOn(field)) WaitingChange.Effect.TURN_OFF
        else WaitingChange.Effect.EDIT
    )

    fun appGroups() =
        listGroups(GatedSettingsField.APP_GROUPS, { it.blockedAppGroups }, AppGroup::id, AppGroup::isActive)

    fun grayscaleGroups() = listGroups(
        GatedSettingsField.GRAYSCALE_GROUPS, { it.grayscaleGroups }, GrayscaleGroup::groupId, GrayscaleGroup::isActive
    )

    fun autoDndGroups() = listGroups(
        GatedSettingsField.AUTO_DND_GROUPS, { it.autoDndGroups }, AutoDndGroup::groupId, AutoDndGroup::autoTurnOnDnd
    )

    private fun <T> listGroups(
        field: GatedSettingsField,
        groupsOf: (Settings) -> List<T>,
        idOf: (T) -> String,
        isOn: (T) -> Boolean
    ): List<ListedGroup<T>> {
        val liveGroups = groupsOf(live)
        val liveIds = liveGroups.map(idOf).toSet()
        val requestedById = groupsOf(requested).associateBy(idOf)
        return liveGroups.map { group ->
            val next = requestedById[idOf(group)]
            val effect = when {
                next == group -> null
                next == null -> WaitingChange.Effect.DELETE
                isOn(group) && !isOn(next) -> WaitingChange.Effect.TURN_OFF
                else -> WaitingChange.Effect.EDIT
            }
            ListedGroup(group, next, effect?.let { waitingChange(field, it) })
        } + groupsOf(requested)
            // Only changes saved by older versions can hold back a whole new group.
            .filter { idOf(it) !in liveIds }
            .map { ListedGroup(it, it, waitingChange(field, WaitingChange.Effect.EDIT)) }
    }

    private fun waitingChange(field: GatedSettingsField, effect: WaitingChange.Effect): WaitingChange? {
        val config = live.settingsChangeDelayConfig2
        val pending = config.pendingChanges.find { it.field == field.name } ?: return null
        return WaitingChange(effect, pending.appliesAtMs, config.isHeldByLock(isLocked), live.waitClock)
    }

    private fun Settings.isOn(field: GatedSettingsField): Boolean = when (field) {
        GatedSettingsField.REEL_BLOCKER -> reelBlockerConfig.isActive
        GatedSettingsField.REEL_COUNTER -> isReelCounterOn
        GatedSettingsField.MINDFUL_MESSAGES -> mindfulMessageConfig.isActive
        GatedSettingsField.SIP_STRETCH -> sipStretchConfig.isActive
        GatedSettingsField.SCHEDULED_NOTIFICATIONS -> scheduledNotificationsConfig.isActive
        GatedSettingsField.UI_HIDER -> uiHiderConfig.isActive
        GatedSettingsField.APP_USAGE_TRACKING -> isAppUsageTrackingEnabled
        GatedSettingsField.APP_USAGE_SOURCE -> useUsageStatsForAppUsage
        GatedSettingsField.WEBSITE_USAGE_TRACKING -> isWebsiteUsageTrackingEnabled
        GatedSettingsField.LAUNCHER_SUSPENSION -> isLauncherSuspensionEnabled
        // These have no single switch, so a waiting change to them is always an edit.
        GatedSettingsField.APP_GROUPS,
        GatedSettingsField.AUTO_DND_GROUPS,
        GatedSettingsField.GRAYSCALE_GROUPS,
        GatedSettingsField.KEYWORD_BLOCKER,
        GatedSettingsField.GHOST_APPS,
        GatedSettingsField.CHANGE_DELAY -> true
    }
}

/** Puts the [live] version of one group back into a requested list, which drops its waiting change. */
internal fun <T> List<T>.withLiveGroup(live: List<T>, id: String, idOf: (T) -> String): List<T> {
    val index = live.indexOfFirst { idOf(it) == id }
    return when {
        index == -1 -> filterNot { idOf(it) == id }
        any { idOf(it) == id } -> map { if (idOf(it) == id) live[index] else it }
        else -> toMutableList().apply { add(index.coerceAtMost(size), live[index]) }
    }
}
