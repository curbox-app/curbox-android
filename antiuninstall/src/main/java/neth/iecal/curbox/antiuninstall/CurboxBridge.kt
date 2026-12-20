package neth.iecal.curbox.antiuninstall

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log

/**
 * Lends Curbox the rights this app holds, so features that would otherwise need Shizuku keep
 * working after a restart and while USB debugging is off. Unlike the lock, this is on for as long
 * as this app is the device owner.
 *
 * Pausing apps is handed to Curbox itself (a device owner delegation), so it works even while this
 * app is not running. Anything that needs WRITE_SECURE_SETTINGS goes through [CurboxBridgeProvider].
 */
object CurboxBridge {
    private const val TAG = "CurboxAntiUninstall"
    private const val ACTION_LOCK_CHANGED = "neth.iecal.curbox.antiuninstall.LOCK_CHANGED"
    private val SCOPES = listOf(DevicePolicyManager.DELEGATION_PACKAGE_ACCESS)

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    private fun admin(context: Context) = ComponentName(context, AdminReceiver::class.java)

    /** Lets every installed Curbox pause apps, and explains the dialog Android shows for them. */
    fun grant(context: Context) {
        val dpm = dpm(context)
        val admin = admin(context)
        Protection.CURBOX_PACKAGES.filter { Protection.isInstalled(context, it) }.forEach { pkg ->
            // An app only named like Curbox gets nothing, and loses what an older version gave it.
            val scopes = if (Protection.isTrustedCurbox(context, pkg)) SCOPES else emptyList()
            try {
                if (dpm.getDelegatedScopes(admin, pkg).toSet() != scopes.toSet()) {
                    dpm.setDelegatedScopes(admin, pkg, scopes)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not set what $pkg may do", e)
            }
        }
        // Shown in Android's dialog for apps Curbox paused and for everything the lock turns off.
        val message = context.getString(R.string.admin_support_message)
        runCatching {
            if (dpm.getShortSupportMessage(admin)?.toString() != message) {
                dpm.setShortSupportMessage(admin, message)
            }
        }
    }

    /**
     * Tells every installed Curbox that the lock opened or closed, so the changes it holds for
     * "After I unlock" start right away. Curbox checks the lock itself, so this carries nothing.
     * Curbox's `utils/AntiUninstallBridge.kt` holds the same action, so change both together.
     */
    fun tellCurboxLockChanged(context: Context) {
        Protection.installedCurbox(context).forEach { pkg ->
            try {
                context.sendBroadcast(
                    Intent(ACTION_LOCK_CHANGED)
                        .setPackage(pkg)
                        // Curbox may be stopped while unlocked, and would miss it otherwise.
                        .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Could not tell $pkg the lock changed", e)
            }
        }
    }

    /** Takes the rights back and unpauses every app Curbox paused, since it could no longer do it. */
    fun revoke(context: Context) {
        val dpm = dpm(context)
        val admin = admin(context)
        Protection.CURBOX_PACKAGES.forEach { pkg ->
            runCatching { dpm.setDelegatedScopes(admin, pkg, emptyList()) }
        }
        unpauseAll(context)
    }

    /**
     * Unpauses every app paused through the device owner. Only Curbox pauses apps that way, and only
     * apps with a home screen icon, so those are the ones to check.
     */
    fun unpauseAll(context: Context) {
        val launchable = context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.activityInfo.packageName }.distinct()
        if (launchable.isEmpty()) return
        try {
            dpm(context).setPackagesSuspended(admin(context), launchable.toTypedArray(), false)
        } catch (e: Exception) {
            Log.w(TAG, "Could not unpause apps", e)
        }
    }
}

/**
 * Does the few jobs Curbox asks of this app. Only Curbox can call it, see
 * [Protection.isTrustedCurbox]. Curbox's
 * `utils/AntiUninstallBridge.kt` holds the same names, so change both together.
 */
class CurboxBridgeProvider : ContentProvider() {

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = context ?: return result(false)
        val caller = callingPackage
        if (caller == null || !Protection.isTrustedCurbox(context, caller) || !Protection.isDeviceOwner(context)) {
            return result(false)
        }
        // Escape keys need only the lock, so they still work if the WRITE_SECURE_SETTINGS grant was
        // taken back while locked.
        val canWrite = Protection.canWriteSecureSettings(context)
        val ok = when (method) {
            METHOD_GRAYSCALE -> canWrite && setGrayscale(context, extras?.getBoolean(EXTRA_ON) == true)
            // Only the caller's own blocker, never another app's service.
            METHOD_ACCESSIBILITY -> canWrite && Protection.turnOnAccessibility(context, listOf(caller))
            METHOD_ESCAPE_REQUEST ->
                return result(true).apply { putString(EXTRA_REQUEST, EscapeKey.requestCode(context)) }
            METHOD_ESCAPE -> EscapeKey.unlock(context, extras?.getString(EXTRA_KEY).orEmpty()) == EscapeKey.Check.VALID
            else -> false
        }
        return result(ok)
    }

    private fun setGrayscale(context: Context, on: Boolean): Boolean = try {
        val resolver = context.contentResolver
        if (on) Settings.Secure.putInt(resolver, DALTONIZER, MONOCHROME)
        Settings.Secure.putInt(resolver, DALTONIZER_ENABLED, if (on) 1 else 0)
        true
    } catch (e: SecurityException) {
        false
    }

    private fun result(ok: Boolean) = Bundle().apply { putBoolean(RESULT_OK, ok) }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    private companion object {
        const val METHOD_GRAYSCALE = "grayscale"
        const val METHOD_ACCESSIBILITY = "accessibility"
        const val METHOD_ESCAPE_REQUEST = "escapeRequest"
        const val METHOD_ESCAPE = "escape"
        const val EXTRA_ON = "on"
        const val EXTRA_REQUEST = "request"
        const val EXTRA_KEY = "key"
        const val RESULT_OK = "ok"

        const val DALTONIZER = "accessibility_display_daltonizer"
        const val DALTONIZER_ENABLED = "accessibility_display_daltonizer_enabled"
        const val MONOCHROME = 0
    }
}
