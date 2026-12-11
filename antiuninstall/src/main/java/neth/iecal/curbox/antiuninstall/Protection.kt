package neth.iecal.curbox.antiuninstall

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log

/** Turns the device owner powers on while [Lock] is locked, and off again once it is unlocked. */
object Protection {
    private const val TAG = "CurboxAntiUninstall"

    private const val CURBOX = "neth.iecal.curbox"
    private const val CURBOX_DEBUG = "neth.iecal.curbox.debug"
    val CURBOX_PACKAGES = listOf(CURBOX, CURBOX_DEBUG)
    private const val BLOCKER_SERVICE = "neth.iecal.curbox.services.AppBlockerService"

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    private fun admin(context: Context) = ComponentName(context, AdminReceiver::class.java)

    fun isDeviceOwner(context: Context) = dpm(context).isDeviceOwnerApp(context.packageName)

    fun canWriteSecureSettings(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /** Both grants are in place, so the lock can be turned on. */
    fun isSetUp(context: Context) = isDeviceOwner(context) && canWriteSecureSettings(context)

    fun isInstalled(context: Context, pkg: String) = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * Whether this app may lend its rights to [pkg]. Anyone can publish an app named like Debug
     * Curbox, and it would get its accessibility service turned on, so that name only counts when
     * it is signed with the same key as this app, as it is when both are built on one computer.
     */
    fun isTrustedCurbox(context: Context, pkg: String): Boolean = when (pkg) {
        CURBOX -> true
        CURBOX_DEBUG ->
            context.packageManager.checkSignatures(context.packageName, pkg) == PackageManager.SIGNATURE_MATCH
        else -> false
    }

    fun installedCurbox(context: Context): List<String> =
        CURBOX_PACKAGES.filter { isInstalled(context, it) && isTrustedCurbox(context, it) }

    /**
     * While locked, blocks uninstalling, force stopping and clearing Curbox and this app, starting
     * in safe mode, erasing the phone from Settings, other users, and USB debugging if the user
     * chose that.
     * Lifts all of it while unlocked. Lends Curbox this app's rights either way, see [CurboxBridge].
     * Safe to call repeatedly.
     */
    fun apply(context: Context) {
        if (!isDeviceOwner(context)) return
        CurboxBridge.grant(context)
        val curbox = installedCurbox(context)
        // Nothing is left to unpause the apps Curbox paused once it is uninstalled.
        if (curbox.isEmpty()) CurboxBridge.unpauseAll(context)
        val locked = Lock.isLocked(context)
        val dpm = dpm(context)
        val admin = admin(context)
        val protected = if (locked) curbox + context.packageName else emptyList()
        (CURBOX_PACKAGES + context.packageName).forEach { pkg ->
            val block = pkg in protected
            runCatching {
                if (dpm.isUninstallBlocked(admin, pkg) != block) dpm.setUninstallBlocked(admin, pkg, block)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                dpm.setUserControlDisabledPackages(admin, protected)
            } catch (e: Exception) {
                Log.w(TAG, "Could not stop force stopping $protected", e)
            }
        }
        // Safe mode skips downloaded apps, so neither Curbox nor this guard would run there.
        setRestriction(dpm, admin, UserManager.DISALLOW_SAFE_BOOT, locked)
        // An erase wipes Curbox along with everything else. A reset from recovery mode can't be blocked.
        setRestriction(dpm, admin, UserManager.DISALLOW_FACTORY_RESET, locked)
        // Curbox only runs for this user, so a guest or another user gets around it like safe mode.
        setRestriction(dpm, admin, UserManager.DISALLOW_ADD_USER, locked)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            setRestriction(dpm, admin, UserManager.DISALLOW_USER_SWITCH, locked)
        }
        // A shell user can undo almost anything an app sets up, for example by revoking this
        // app's WRITE_SECURE_SETTINGS grant. Turning off debugging closes every adb route at once.
        setRestriction(dpm, admin, UserManager.DISALLOW_DEBUGGING_FEATURES, locked && Lock.blocksAdb(context))
        if (locked) keepAccessibilityOn(context)
    }

    // One that Android refuses must not keep the others, or the lock state, from being set.
    private fun setRestriction(dpm: DevicePolicyManager, admin: ComponentName, key: String, on: Boolean) {
        try {
            if (on) dpm.addUserRestriction(admin, key) else dpm.clearUserRestriction(admin, key)
        } catch (e: Exception) {
            Log.w(TAG, "Could not change $key", e)
        }
    }

    /** Puts Curbox's blocker back into the enabled accessibility services if someone removed it. */
    fun keepAccessibilityOn(context: Context) {
        if (!isSetUp(context) || !Lock.isLocked(context)) return
        turnOnAccessibility(context, installedCurbox(context))
    }

    /** Turns on the blocker of each of these Curbox packages. Returns false if Android refused. */
    fun turnOnAccessibility(context: Context, packages: List<String>): Boolean {
        val resolver = context.contentResolver
        val enabled = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty()
            .split(':')
            .filter { it.isNotBlank() }
        val enabledComponents = enabled.mapNotNull { ComponentName.unflattenFromString(it) }
        val missing = packages
            .map { ComponentName(it, BLOCKER_SERVICE) }
            .filter { it !in enabledComponents }
        return try {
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
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not write accessibility settings", e)
            false
        }
    }

    /**
     * Gives up device owner so this app can be uninstalled. Only allowed while unlocked. Returns
     * false if Android refused.
     */
    fun release(context: Context): Boolean {
        if (!isDeviceOwner(context)) return true
        if (Lock.isLocked(context)) return false
        apply(context)
        GuardService.stop(context)
        CurboxBridge.revoke(context)
        return try {
            @Suppress("DEPRECATION")
            dpm(context).clearDeviceOwnerApp(context.packageName)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not give up device owner", e)
            // Still the device owner, so the guard gives Curbox its rights back.
            GuardService.start(context)
            false
        }
    }
}
