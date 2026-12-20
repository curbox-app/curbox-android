package neth.iecal.curbox.utils

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import java.util.concurrent.Executors

/**
 * Uses the rights of the Commitment Lock app (the `:antiuninstall` module) once it is set up, so
 * pausing apps, grayscale and turning the blocker back on work without Shizuku, even after a
 * restart or while its lock turns USB debugging off.
 *
 * Pausing apps: the anti uninstall app lets Curbox pause apps itself (a device owner delegation), so
 * this works even while that app is not running. Android then shows its own "can't open" dialog
 * instead of Curbox's message.
 *
 * Grayscale and accessibility need WRITE_SECURE_SETTINGS, which only the anti uninstall app holds,
 * so Curbox asks its bridge provider. `CurboxBridge.kt` in that module holds the same names, so
 * change both together.
 *
 * The other way round, that app sends [ACTION_LOCK_CHANGED] when its lock opens or closes, so the
 * changes waiting for "After I unlock" start right away.
 *
 * It also takes escape keys, see [EscapeKey]. It checks each key itself before it unlocks.
 */
object AntiUninstallBridge {
    private const val TAG = "AntiUninstallBridge"
    const val PACKAGE = "neth.iecal.curbox.antiuninstall"
    const val DOWNLOAD_URL = "https://curbox.app/anti-uninstall"
    /** Also in the manifest, for `receivers/AntiUninstallLockReceiver`. */
    const val ACTION_LOCK_CHANGED = "$PACKAGE.LOCK_CHANGED"
    private val BRIDGE_URI = Uri.parse("content://$PACKAGE.bridge")
    private const val METHOD_GRAYSCALE = "grayscale"
    private const val METHOD_ACCESSIBILITY = "accessibility"
    private const val METHOD_ESCAPE_REQUEST = "escapeRequest"
    private const val METHOD_ESCAPE = "escape"
    private const val EXTRA_ON = "on"
    private const val EXTRA_REQUEST = "request"
    private const val EXTRA_KEY = "key"
    private const val RESULT_OK = "ok"

    // One thread, so a quick on then off never lands in the wrong order.
    private val executor = Executors.newSingleThreadExecutor()

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    /** True when the anti uninstall app has let Curbox pause apps. */
    fun canPauseApps(context: Context): Boolean = try {
        DevicePolicyManager.DELEGATION_PACKAGE_ACCESS in
            dpm(context).getDelegatedScopes(null, context.packageName)
    } catch (e: Exception) {
        false
    }

    /** Pauses or unpauses apps. Returns the ones Android refused. Needs [canPauseApps]. */
    fun setPaused(context: Context, packages: Collection<String>, paused: Boolean): List<String> {
        if (packages.isEmpty()) return emptyList()
        return dpm(context).setPackagesSuspended(null, packages.toTypedArray(), paused).toList()
    }

    /** Opens the app, or null when it is not installed. */
    fun launchIntent(context: Context): Intent? = context.packageManager.getLaunchIntentForPackage(PACKAGE)

    /**
     * True while the app is locked, since that is when it stops Curbox from being uninstalled.
     * Android does not say which app blocked the uninstall, and any other device owner app can block
     * it too, so the block only counts while the anti uninstall app is the device owner.
     */
    fun isLocked(context: Context): Boolean = try {
        isDeviceOwner(context) && dpm(context).isUninstallBlocked(null, context.packageName)
    } catch (e: Exception) {
        false
    }

    fun isDeviceOwner(context: Context): Boolean = try {
        dpm(context).isDeviceOwnerApp(PACKAGE)
    } catch (e: Exception) {
        false
    }

    /**
     * True for the Commitment Lock app while it is the device owner. Its own screen is where the
     * lock opens, so Curbox never blocks, pauses or hides it: a block there could never be lifted,
     * since "After I unlock" holds that change until the lock opens. Any app can use its package
     * name while it is not installed, so only the device owner counts.
     */
    fun isCommitmentLock(context: Context, packageName: String): Boolean =
        packageName == PACKAGE && isDeviceOwner(context)

    /** True when the anti uninstall app is set up and can change secure settings for Curbox. */
    fun canWriteSettings(context: Context): Boolean = try {
        isDeviceOwner(context) &&
            context.packageManager.checkPermission(Manifest.permission.WRITE_SECURE_SETTINGS, PACKAGE) ==
            PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    /** Turns system grayscale on or off in the background. */
    fun setGrayscale(context: Context, on: Boolean) {
        val app = context.applicationContext
        executor.execute {
            if (!call(app, METHOD_GRAYSCALE, Bundle().apply { putBoolean(EXTRA_ON, on) })) {
                Log.w(TAG, "Anti uninstall app did not change grayscale")
            }
        }
    }

    /** Turns Curbox's blocker back on. Blocking. */
    fun turnOnAccessibility(context: Context): Boolean = call(context, METHOD_ACCESSIBILITY, null)

    /** Blocking. The app's escape request code, or null when it is not set up or too old to take keys. */
    fun escapeRequest(context: Context): String? = try {
        context.contentResolver.call(BRIDGE_URI, METHOD_ESCAPE_REQUEST, null, null)
            ?.takeIf { it.getBoolean(RESULT_OK) }
            ?.getString(EXTRA_REQUEST)
    } catch (e: Exception) {
        null
    }

    /** Blocking. Unlocks the app with an escape key made for [escapeRequest]. */
    fun useEscapeKey(context: Context, key: String): Boolean =
        call(context, METHOD_ESCAPE, Bundle().apply { putString(EXTRA_KEY, key) })

    private fun call(context: Context, method: String, extras: Bundle?): Boolean = try {
        context.contentResolver.call(BRIDGE_URI, method, null, extras)?.getBoolean(RESULT_OK) == true
    } catch (e: Exception) {
        Log.w(TAG, "Anti uninstall app call $method failed", e)
        false
    }
}
