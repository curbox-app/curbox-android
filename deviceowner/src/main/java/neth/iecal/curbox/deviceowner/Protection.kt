package neth.iecal.curbox.deviceowner

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log

object Protection {
    private const val TAG = "CurboxDeviceOwner"

    val CURBOX_PACKAGES = listOf("neth.iecal.curbox", "neth.iecal.curbox.debug")
    private const val BLOCKER_SERVICE = "neth.iecal.curbox.services.AppBlockerService"
    private const val KEY_ADB_LOCKED = "adb_locked"
    const val ADB_TIMER = "adb_release"

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    private fun admin(context: Context) = ComponentName(context, AdminReceiver::class.java)

    fun isDeviceOwner(context: Context) = dpm(context).isDeviceOwnerApp(context.packageName)

    fun canWriteSecureSettings(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun installedCurbox(context: Context): List<String> = CURBOX_PACKAGES.filter {
        try {
            context.packageManager.getPackageInfo(it, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    /** Blocks uninstalling, force stopping and clearing Curbox and this app. Safe to call repeatedly. */
    fun apply(context: Context) {
        if (!isDeviceOwner(context)) return
        val dpm = dpm(context)
        val admin = admin(context)
        val packages = installedCurbox(context) + context.packageName
        packages.forEach { pkg ->
            if (!dpm.isUninstallBlocked(admin, pkg)) dpm.setUninstallBlocked(admin, pkg, true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            dpm.setUserControlDisabledPackages(admin, packages)
        }
        // Safe mode skips downloaded apps, so neither Curbox nor this guard would run there.
        dpm.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
        applyAdbLock(context)
        keepAccessibilityOn(context)
    }

    /**
     * A shell user can undo almost anything an app sets up, for example by revoking this app's
     * WRITE_SECURE_SETTINGS grant, and Android has no way to filter single shell commands.
     * Turning off debugging is the only thing that closes every adb route at once.
     */
    fun isAdbLocked(context: Context) = prefs(context).getBoolean(KEY_ADB_LOCKED, false)

    /** Locking needs the setup grants first, since adb is gone once it is on. */
    fun canLockAdb(context: Context) =
        isDeviceOwner(context) && canWriteSecureSettings(context) && installedCurbox(context).isNotEmpty()

    fun setAdbLocked(context: Context, locked: Boolean) {
        if (locked && !canLockAdb(context)) return
        prefs(context).edit().putBoolean(KEY_ADB_LOCKED, locked).apply()
        applyAdbLock(context)
    }

    private fun applyAdbLock(context: Context) {
        if (!isDeviceOwner(context)) return
        val dpm = dpm(context)
        val admin = admin(context)
        if (isAdbLocked(context)) {
            dpm.addUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
        } else {
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("protection", Context.MODE_PRIVATE)

    /** Puts Curbox's blocker back into the enabled accessibility services if someone removed it. */
    fun keepAccessibilityOn(context: Context) {
        if (!isDeviceOwner(context) || !canWriteSecureSettings(context)) return
        val resolver = context.contentResolver
        val enabled = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty()
            .split(':')
            .filter { it.isNotBlank() }
        val enabledComponents = enabled.mapNotNull { ComponentName.unflattenFromString(it) }
        val missing = installedCurbox(context)
            .map { ComponentName(it, BLOCKER_SERVICE) }
            .filter { it !in enabledComponents }
        try {
            if (missing.isNotEmpty()) {
                val updated = enabled + missing.map { it.flattenToString() }
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    updated.joinToString(":")
                )
                Log.w(TAG, "Turned accessibility back on for $missing")
            }
            if (Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not write accessibility settings", e)
        }
    }

    /** Undoes every protection and gives up device owner, so both apps can be uninstalled again. */
    fun release(context: Context) {
        if (!isDeviceOwner(context)) return
        val dpm = dpm(context)
        val admin = admin(context)
        (CURBOX_PACKAGES + context.packageName).forEach { pkg ->
            runCatching { dpm.setUninstallBlocked(admin, pkg, false) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            dpm.setUserControlDisabledPackages(admin, emptyList())
        }
        dpm.clearUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
        dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
        prefs(context).edit().clear().apply()
        ReleaseTimer(context, ADB_TIMER).cancel()
        GuardService.stop(context)
        @Suppress("DEPRECATION")
        dpm.clearDeviceOwnerApp(context.packageName)
    }
}
