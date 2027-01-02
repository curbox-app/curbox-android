package neth.iecal.curbox.data.models

/**
 * Which parts of [Settings] the change delay watches. The enum name is stored inside
 * [PendingSettingsChange.field], so renaming an entry silently drops any pending change
 * that was saved under the old name.
 */
enum class GatedSettingsField {
    APP_GROUPS,
    AUTO_DND_GROUPS,
    REEL_BLOCKER,
    KEYWORD_BLOCKER,
    REEL_COUNTER,
    GRAYSCALE_GROUPS,
    MINDFUL_MESSAGES,
    UI_HIDER,
    APP_USAGE_TRACKING,
    WEBSITE_USAGE_TRACKING,
    CHANGE_DELAY,
    SIP_STRETCH,
    SCHEDULED_NOTIFICATIONS,
    GHOST_APPS,
    LAUNCHER_SUSPENSION,
    APP_USAGE_SOURCE
}

/**
 * A settings change that weakens a restriction and is waiting out the delay.
 * [newValueJson] is the Gson form of the field's new value, captured at the moment
 * the user asked for the change. Both times are on [Settings.waitClock], not the phone's clock.
 */
data class PendingSettingsChange(
    val field: String = "",
    val newValueJson: String = "",
    val requestedAtMs: Long = 0L,
    val appliesAtMs: Long = 0L
)

/**
 * The payload stored when the change delay's own settings are reduced. Kept separate from
 * [SettingsChangeDelayConfig] so a pending change never snapshots the pending list itself.
 */
data class SettingsChangeDelayPrefs(
    val isEnabled: Boolean = false,
    val delayMinutes: Int = SettingsChangeDelayConfig.DEFAULT_DELAY_MINUTES,
    val requireTamperProtectionOff: Boolean = false
)

data class SettingsChangeDelayConfig(
    val isEnabled: Boolean = false,
    val delayMinutes: Int = DEFAULT_DELAY_MINUTES,
    val pendingChanges: List<PendingSettingsChange> = emptyList(),
    /**
     * "After I unlock": while the Commitment Lock app is locked, a weaker change waits until
     * it is unlocked, on top of [delayMinutes]. The name is from when Curbox had its own lock, and
     * stays so the choice saved back then still loads.
     */
    val requireTamperProtectionOff: Boolean = false
) {
    companion object {
        /** No wait by default; the gate only defers changes once the user picks a duration. */
        const val DEFAULT_DELAY_MINUTES = 0
        /** Two days. Keeps the user from locking themselves out with an absurd delay. */
        const val MAX_DELAY_MINUTES = 2880
    }

    /** Whether the lock holds every waiting change back right now, however long it has waited. */
    fun isHeldByLock(isLocked: Boolean): Boolean = requireTamperProtectionOff && isLocked

    /**
     * When the next waiting change could start. Changes the lock holds back are left out, since
     * only unlocking can start them, and checking again right away would never end.
     */
    fun nextCheckAtMs(nowMs: Long, isLocked: Boolean): Long? {
        val held = isHeldByLock(isLocked)
        return pendingChanges.asSequence()
            .map { it.appliesAtMs }
            .filter { !held || it > nowMs }
            .minOrNull()?.coerceAtLeast(nowMs)
    }
}

/**
 * Whether a change that weakens a rule would be held back right now, by the delay or by the lock.
 * [isLocked] comes from [neth.iecal.curbox.utils.AntiUninstallBridge.isLocked].
 */
fun Settings.holdsWeakerChanges(isLocked: Boolean): Boolean =
    (settingsChangeDelayConfig2.isEnabled && settingsChangeDelayConfig2.delayMinutes > 0) ||
        settingsChangeDelayConfig2.isHeldByLock(isLocked)
