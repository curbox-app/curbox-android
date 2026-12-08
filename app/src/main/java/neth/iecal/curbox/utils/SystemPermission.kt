package neth.iecal.curbox.utils

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import neth.iecal.curbox.hardcoded.PermissionGuides
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.services.ScheduledNotificationsService

/**
 * Access the user can only turn on in system settings. [open] lands as close to Curbox's own switch
 * as the phone allows and comes back to Curbox once the switch is on.
 */
enum class SystemPermission {
    OVERLAY,
    ACCESSIBILITY,
    DO_NOT_DISTURB,
    NOTIFICATION_ACCESS,
    USAGE_ACCESS,
    BATTERY;

    fun isGranted(context: Context): Boolean = when (this) {
        OVERLAY -> PermissionUtils.hasOverlayPermission(context)
        ACCESSIBILITY -> PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)
        DO_NOT_DISTURB -> DndHelper.hasDndAccess(context)
        NOTIFICATION_ACCESS ->
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        USAGE_ACCESS -> WellbeingUsageImporter.hasUsageAccess(context)
        BATTERY -> ServiceProtectionManager.isIgnoringBatteryOptimizations(context)
    }

    /** Returns false when the phone has no screen for this. Needs an activity context to come back. */
    fun open(context: Context): Boolean {
        val opened = screens(context).any { intent ->
            try {
                context.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        if (opened && context is ComponentActivity && !isGranted(context)) {
            context.returnWhen { isReadyToReturn(context) }
        }
        return opened
    }

    /** Best screen first. The later ones are for phones that lack it. */
    private fun screens(context: Context): List<Intent> {
        val packageName = context.packageName
        val packageUri = Uri.parse("package:$packageName")
        return when (this) {
            // Android 11 and newer ignore the package and always show the full list.
            OVERLAY -> listOf(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri).highlight(packageName),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            )
            ACCESSIBILITY -> {
                val service = ComponentName(context, AppBlockerService::class.java).flattenToString()
                listOfNotNull(
                    PermissionGuides.installedServicesIntent(context)?.highlight(service),
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).highlight(service)
                )
            }
            DO_NOT_DISTURB -> listOf(
                Intent(ACTION_DND_ACCESS_DETAIL, packageUri),
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).highlight(packageName)
            )
            NOTIFICATION_ACCESS -> {
                val service = ComponentName(context, ScheduledNotificationsService::class.java).flattenToString()
                buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        add(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, service)
                        )
                    }
                    add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).highlight(service))
                }
            }
            USAGE_ACCESS -> listOf(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, packageUri),
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).highlight(packageName)
            )
            BATTERY -> listOf(
                ServiceProtectionManager.ignoreBatteryOptimizationsIntent(context),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            )
        } + Intent(Settings.ACTION_SETTINGS)
    }

    /** Not public API, but the settings app scrolls to the row with this key and flashes it. */
    private fun Intent.highlight(key: String): Intent =
        putExtra(EXTRA_HIGHLIGHT_KEY, key)
            .putExtra(EXTRA_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_HIGHLIGHT_KEY, key) })

    // AppBlockerService asks for the overlay permission itself when it starts without it.
    private fun isReadyToReturn(context: Context): Boolean =
        isGranted(context) && (this != ACCESSIBILITY || OVERLAY.isGranted(context))

    private companion object {
        const val ACTION_DND_ACCESS_DETAIL = "android.settings.NOTIFICATION_POLICY_ACCESS_DETAIL_SETTINGS"
        const val EXTRA_HIGHLIGHT_KEY = ":settings:fragment_args_key"
        const val EXTRA_FRAGMENT_ARGS = ":settings:show_fragment_args"
    }
}

private const val WAIT_LIMIT_MS = 5 * 60_000L
private const val CHECK_EVERY_MS = 300L
private const val SHOW_SWITCH_MS = 450L

/** Call after opening a system screen. Brings this activity back once [isReady], unless the user already came back. */
fun ComponentActivity.returnWhen(isReady: () -> Boolean) {
    lifecycleScope.launch {
        withTimeoutOrNull(WAIT_LIMIT_MS) {
            var hasLeft = false
            while (true) {
                delay(CHECK_EVERY_MS)
                val isInFront = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                if (hasLeft && isInFront) break
                if (!isInFront) hasLeft = true
                if (!isReady()) continue
                // Long enough to see the switch move.
                delay(SHOW_SWITCH_MS)
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    // Closes the settings screens above this activity and keeps its state. Uses the intent it
                    // was opened with, because WarningActivity starts over when it gets a different one.
                    startActivity(
                        Intent(intent).setClass(this@returnWhen, this@returnWhen.javaClass)
                            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }
                break
            }
        }
    }
}
