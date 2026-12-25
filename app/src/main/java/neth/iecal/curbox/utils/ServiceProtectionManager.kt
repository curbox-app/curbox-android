package neth.iecal.curbox.utils

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.receivers.AdminReceiver
import neth.iecal.curbox.services.AppBlockerService

/**
 * The brain behind the Service Protection screen and the watchdog. It checks how well protected the
 * service is and repairs the things an OEM battery manager tends to break: it turns the
 * accessibility service back on through Shizuku or the Commitment Lock app, and with Shizuku
 * also keeps the app out of doze and background limits. The Play Store build does neither through
 * Shizuku, see `BuildConfig.SUPPORTS_SHIZUKU_SELF_HEAL`.
 *
 * Nothing here can make the app truly un killable. A force stop still wins. The goal is only to make
 * the service hard to kill and fast to bring back.
 */
object ServiceProtectionManager {

    private const val TAG = "ServiceProtection"

    fun isAppBlockerEnabled(context: Context): Boolean =
        PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)

    /** Shizuku or the Commitment Lock app can silently turn the service back on, so either allows self healing. */
    fun canSelfHeal(context: Context): Boolean = canHealThroughShizuku() || AntiUninstallBridge.canWriteSettings(context)

    fun hasShizuku(): Boolean =
        PermissionUtils.isShizukuAvailable() && PermissionUtils.hasShizukuPermission()

    private fun canHealThroughShizuku(): Boolean = BuildConfig.SUPPORTS_SHIZUKU_SELF_HEAL && hasShizuku()

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Intent that lets the user drop battery optimization for the app. When we hold the
     * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS permission (full and fdroid flavors) we can show the one
     * tap allow dialog. The playstore flavor ships without that permission, so we open the battery
     * optimization list instead, which needs no permission.
     */
    fun ignoreBatteryOptimizationsIntent(context: Context): Intent =
        if (canRequestIgnoreBatteryOptimizations(context)) {
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }

    /** True only when the permission is declared in the merged manifest (install time grant). */
    fun canRequestIgnoreBatteryOptimizations(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Checks the service and, if it is off and Shizuku or the anti uninstall app can help, turns it
     * back on. With Shizuku it always re applies the doze and background exemptions so they survive
     * system house keeping.
     *
     * Safe to call from anywhere. The repair itself runs on another thread.
     */
    fun healNow(context: Context) {
        try {
            if (!canSelfHeal(context)) return
            reinforceBackgroundExecution(context)
            if (!isAppBlockerEnabled(context)) {
                reEnableAccessibilityServices(context)
            }
        } catch (e: Exception) {
            Log.e(TAG, "healNow failed", e)
        }
    }

    /** Adds the Curbox accessibility service back into the secure settings list. */
    private fun reEnableAccessibilityServices(context: Context) {
        if (!AntiUninstallBridge.canWriteSettings(context)) {
            if (canHealThroughShizuku()) reEnableThroughShizuku(context)
            return
        }
        val app = context.applicationContext
        // Waits for the anti uninstall app's answer, so it runs off the caller's thread.
        Thread {
            if (AntiUninstallBridge.turnOnAccessibility(app)) {
                Log.i(TAG, "Re enabled accessibility service via the anti uninstall app")
            } else if (canHealThroughShizuku()) {
                reEnableThroughShizuku(app)
            }
        }.start()
    }

    private fun reEnableThroughShizuku(context: Context) {
        val wanted = listOf(
            ComponentName(context, AppBlockerService::class.java).flattenToString()
        )

        val current = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )

        val existing = linkedSetOf<String>()
        if (!current.isNullOrEmpty()) {
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(current)
            while (splitter.hasNext()) existing.add(splitter.next())
        }
        existing.addAll(wanted)

        val merged = existing.joinToString(":")
        runShell(
            "settings put secure enabled_accessibility_services '$merged'; " +
                "settings put secure accessibility_enabled 1"
        )
        Log.i(TAG, "Re enabled accessibility service via Shizuku")
    }

    /** Keeps the app out of doze and lets it run freely in the background. Needs Shizuku. */
    fun reinforceBackgroundExecution(context: Context) {
        if (!canHealThroughShizuku()) return
        val pkg = context.packageName
        runShell(
            "dumpsys deviceidle whitelist +$pkg; " +
                "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow; " +
                "cmd appops set $pkg RUN_IN_BACKGROUND allow"
        )
    }

    /**
     * The strongest tier. Makes Curbox a device owner, which survives force stop and blocks uninstall
     * outright. Only works on a device with no added accounts and is hard to undo, so it stays behind
     * a clear warning in the UI. Needs Shizuku.
     */
    fun setDeviceOwner(context: Context) {
        if (!hasShizuku()) return
        val admin = ComponentName(context, AdminReceiver::class.java).flattenToString()
        runShell("dpm set-device-owner '$admin'")
    }

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isDeviceOwnerApp(context.packageName)
    }

    private fun adminComponent(context: Context) =
        ComponentName(context.applicationContext, AdminReceiver::class.java)

    fun isAdminActive(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(adminComponent(context))
    }

    /**
     * Works in every build. Google Play can replace another build with its own, which has no
     * [AdminReceiver]. Curbox is still the device owner after that, and only Curbox can give it up.
     */
    @Suppress("DEPRECATION")
    fun removeDeviceAdmin(context: Context) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (dpm.isDeviceOwnerApp(context.packageName)) {
            dpm.clearDeviceOwnerApp(context.packageName)
        } else if (dpm.isAdminActive(adminComponent(context))) {
            dpm.removeActiveAdmin(adminComponent(context))
        }
    }

    /**
     * Older versions had a lock that made Curbox a device admin. The lock is now the Commitment Lock
     * app, so give that admin back. Device ownership stays, since the user set it up on
     * the service protection screen and removes it there.
     */
    fun releaseOldLock(context: Context) {
        if (!BuildConfig.SUPPORTS_ANTI_UNINSTALL) return
        try {
            if (!isDeviceOwner(context) && isAdminActive(context)) removeDeviceAdmin(context)
        } catch (e: Exception) {
            Log.w(TAG, "Could not release the old lock", e)
        }
    }

    private fun runShell(command: String) {
        ShizukuRunner.executeCommand(command, object : ShizukuRunner.CommandResultListener {
            override fun onCommandError(error: String) {
                Log.e(TAG, "shell error: $error")
            }
        })
    }
}
