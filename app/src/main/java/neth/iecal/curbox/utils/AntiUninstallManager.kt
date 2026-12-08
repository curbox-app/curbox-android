package neth.iecal.curbox.utils

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import neth.iecal.curbox.data.models.AntiUninstallConfig
import neth.iecal.curbox.data.models.AntiUninstallMode
import neth.iecal.curbox.data.models.WaitClock
import neth.iecal.curbox.receivers.AdminReceiver
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Wraps the device admin used for uninstall protection and the small bits of timing and
 * password logic that both the settings screen and the blocker need to share.
 */
object AntiUninstallManager {

    /** The fixed wait used by [AntiUninstallMode.COOLDOWN]. */
    private const val COOLDOWN_DAYS = 1

    fun adminComponent(context: Context): ComponentName =
        ComponentName(context.applicationContext, AdminReceiver::class.java)

    private fun dpm(context: Context): DevicePolicyManager =
        context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    fun isAdminActive(context: Context): Boolean =
        dpm(context).isAdminActive(adminComponent(context))

    /** Removes a regular device admin. Device ownership must be cleared separately. */
    fun removeProtection(context: Context) {
        val dpm = dpm(context)
        val component = adminComponent(context)
        // Device ownership is removed separately from the service protection screen.
        if (dpm.isDeviceOwnerApp(context.packageName)) return
        if (dpm.isAdminActive(component)) {
            dpm.removeActiveAdmin(component)
        }
    }

    fun hashPassword(password: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(password.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** How many days the wait lasts before protection lifts for the given config. */
    fun unlockDays(config: AntiUninstallConfig): Int =
        if (config.mode == AntiUninstallMode.TIMED) config.timedUnlockDays else COOLDOWN_DAYS

    /** When a pending unlock finishes on the wait clock, or null if no unlock is pending. */
    fun unlockCompletesAt(config: AntiUninstallConfig): Long? {
        if (config.unlockRequestedAtMs <= 0L) return null
        return config.unlockRequestedAtMs + TimeUnit.DAYS.toMillis(unlockDays(config).toLong())
    }

    fun isUnlockComplete(config: AntiUninstallConfig, waitClock: WaitClock): Boolean {
        val completesAt = unlockCompletesAt(config) ?: return false
        return waitClock.now().timeMs >= completesAt
    }
}
