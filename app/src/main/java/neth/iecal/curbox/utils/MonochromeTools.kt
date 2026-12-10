package neth.iecal.curbox.utils

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import neth.iecal.curbox.BuildConfig

class GrayscaleControl {

    companion object {
        private const val DALTONIZER = "accessibility_display_daltonizer"
        private const val DALTONIZER_ENABLED = "accessibility_display_daltonizer_enabled"
        // 0 = full monochrome
        private const val MONOCHROME_MODE = 0
        private const val BUTTON_TARGETS = "accessibility_button_targets"
        private const val SHORTCUT_TARGETS = "accessibility_shortcut_target_service"
        private val DALTONIZER_COMPONENT =
            ComponentName("com.android.server.accessibility", "Daltonizer")

        /**
         * Grants WRITE_SECURE_SETTINGS to the app through Shizuku. Needed only once;
         * after that grayscale toggles work without Shizuku, even across reboots.
         */
        fun grantWriteSecureSettings(context: Context, onDone: (success: Boolean) -> Unit) {
            ShizukuRunner.executeCommand(
                "pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS",
                object : ShizukuRunner.CommandResultListener {
                    override fun onCommandResult(output: String, done: Boolean) {
                        if (done) onDone(true)
                    }

                    override fun onCommandError(error: String) {
                        Log.e("GrayscaleControl", "pm grant failed: $error")
                        onDone(false)
                    }
                }
            )
        }

        /**
         * True when Curbox can turn on the system monochrome filter, by writing the setting
         * itself, through the Curbox Anti Uninstall app, or through Shizuku. Without it, the gray
         * overlay is used.
         */
        fun canUseSystemGrayscale(context: Context): Boolean {
            if (BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS &&
                PermissionUtils.hasWriteSecureSettings(context)) return true
            if (AntiUninstallBridge.canWriteSettings(context)) return true
            return PermissionUtils.hasShizukuPermission()
        }

        /**
         * The global action that toggles system grayscale through the user's own
         * accessibility button or volume key shortcut, or null when neither is set up for it.
         * The shortcut must hold only Color correction, or Android asks which feature to run,
         * and Color correction must be in grayscale mode, or it would tint the screen instead.
         */
        fun shortcutToggleAction(context: Context): Int? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            val resolver = context.contentResolver
            if (Settings.Secure.getInt(resolver, DALTONIZER, -1) != MONOCHROME_MODE) return null
            return when {
                targetsOnlyDaltonizer(Settings.Secure.getString(resolver, BUTTON_TARGETS)) ->
                    AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_BUTTON
                targetsOnlyDaltonizer(Settings.Secure.getString(resolver, SHORTCUT_TARGETS)) ->
                    AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT
                else -> null
            }
        }

        private fun targetsOnlyDaltonizer(targets: String?): Boolean {
            val parts = targets?.split(':')?.filter { it.isNotBlank() } ?: return false
            return parts.size == 1 && ComponentName.unflattenFromString(parts[0]) == DALTONIZER_COMPONENT
        }
    }

    private val commandListener = object : ShizukuRunner.CommandResultListener {
        override fun onCommandResult(output: String, done: Boolean) {
            Log.d("monochrome output: ", output)
        }

        override fun onCommandError(error: String) {
            Log.d("monochrome error: ", error)
        }
    }

    /**
     * Enable grayscale mode
     */
    fun enableGrayscale(context: Context) {
        if (writeDaltonizer(context, enable = true)) return
        if (AntiUninstallBridge.canWriteSettings(context)) {
            AntiUninstallBridge.setGrayscale(context, on = true)
            return
        }
        ShizukuRunner.executeCommand(
            withSelfGrant(
                context,
                "settings put secure $DALTONIZER $MONOCHROME_MODE && " +
                        "settings put secure $DALTONIZER_ENABLED 1"
            ),
            commandListener
        )
    }

    /**
     * Disable grayscale mode
     */
    fun disableGrayscale(context: Context) {
        if (writeDaltonizer(context, enable = false)) return
        if (AntiUninstallBridge.canWriteSettings(context)) {
            AntiUninstallBridge.setGrayscale(context, on = false)
            return
        }
        ShizukuRunner.executeCommand(
            withSelfGrant(context, "settings put secure $DALTONIZER_ENABLED 0"),
            commandListener
        )
    }

    /**
     * Toggle grayscale mode based on current state
     */
    fun toggleGrayscale(context: Context) {
        if (isGrayscaleEnabled(context)) {
            disableGrayscale(context)
        } else {
            enableGrayscale(context)
        }
    }

    /**
     * Get current grayscale state (reading secure settings needs no permission)
     */
    fun isGrayscaleEnabled(context: Context): Boolean {
        return Settings.Secure.getInt(context.contentResolver, DALTONIZER_ENABLED, 0) == 1
    }

    /**
     * Writes the daltonizer settings directly when the build holds
     * WRITE_SECURE_SETTINGS (full and fdroid, granted once via Shizuku).
     * Returns false when the Shizuku shell fallback should run instead.
     */
    private fun writeDaltonizer(context: Context, enable: Boolean): Boolean {
        if (!BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS) return false
        if (!PermissionUtils.hasWriteSecureSettings(context)) return false
        return try {
            val resolver = context.contentResolver
            if (enable) {
                Settings.Secure.putInt(resolver, DALTONIZER, MONOCHROME_MODE)
                Settings.Secure.putInt(resolver, DALTONIZER_ENABLED, 1)
            } else {
                Settings.Secure.putInt(resolver, DALTONIZER_ENABLED, 0)
            }
            true
        } catch (e: Exception) {
            Log.e("GrayscaleControl", "Direct secure settings write failed", e)
            false
        }
    }

    /**
     * While we still have to shell out through Shizuku, grant ourselves
     * WRITE_SECURE_SETTINGS in the same command so later toggles no longer need it.
     */
    private fun withSelfGrant(context: Context, command: String): String {
        if (!BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS) return command
        return "pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS; $command"
    }
}
