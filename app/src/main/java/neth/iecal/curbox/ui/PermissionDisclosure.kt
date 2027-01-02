package neth.iecal.curbox.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogPermissionGuideBinding
import neth.iecal.curbox.hardcoded.GuideStep
import neth.iecal.curbox.hardcoded.PermissionGuides
import neth.iecal.curbox.utils.returnWhen

/**
 * What Curbox says before it asks for access: why it needs it, what happens to the data, and the taps
 * that turn it on. Show one before every permission request or system settings screen.
 */
enum class PermissionDisclosure(
    @StringRes private val title: Int,
    @StringRes private val reason: Int,
    private val finePrint: List<Int>,
    private val steps: (Context) -> List<GuideStep>,
    /** True when it is turned on in system settings, which Curbox comes back from by itself. */
    private val opensSettings: Boolean = false,
    /** Set when Android asks for it with a prompt, which it stops showing after two refusals. */
    private val runtimePermission: String? = null
) {
    OVERLAY(
        R.string.onboarding_perm_overlay_title,
        R.string.onboarding_perm_overlay_rationale,
        listOf(R.string.onboarding_privacy_note, R.string.onboarding_perm_overlay_opensource),
        PermissionGuides::overlay,
        opensSettings = true
    ),
    NOTIFICATIONS(
        R.string.onboarding_perm_notif_title,
        R.string.onboarding_perm_notif_rationale,
        listOf(R.string.onboarding_privacy_note, R.string.onboarding_perm_notif_opensource),
        PermissionGuides::notifications,
        runtimePermission = "android.permission.POST_NOTIFICATIONS"
    ),
    ACCESSIBILITY(
        R.string.onboarding_perm_accessibility_title,
        R.string.onboarding_perm_accessibility_rationale,
        listOf(R.string.onboarding_privacy_note, R.string.onboarding_perm_accessibility_opensource),
        PermissionGuides::accessibility,
        opensSettings = true
    ),
    DO_NOT_DISTURB(
        R.string.dnd_access_dialog_title,
        R.string.disclosure_dnd_reason,
        listOf(R.string.disclosure_dnd_privacy),
        PermissionGuides::doNotDisturb,
        opensSettings = true
    ),
    NOTIFICATION_ACCESS(
        R.string.scheduled_notifications_access_title,
        R.string.disclosure_notification_access_reason,
        listOf(R.string.disclosure_notification_access_privacy),
        PermissionGuides::notificationAccess,
        opensSettings = true
    ),
    USAGE_IMPORT(
        R.string.usage_import_wellbeing_access_title,
        R.string.disclosure_usage_import_reason,
        listOf(R.string.disclosure_usage_privacy),
        PermissionGuides::usageAccess,
        opensSettings = true
    ),
    USAGE_MISSED(
        R.string.usage_import_wellbeing_access_title,
        R.string.disclosure_usage_recovery_reason,
        listOf(R.string.disclosure_usage_privacy),
        PermissionGuides::usageAccess,
        opensSettings = true
    ),
    USAGE_TRACKING(
        R.string.usage_import_wellbeing_access_title,
        R.string.disclosure_usage_tracking_reason,
        listOf(R.string.disclosure_usage_privacy),
        PermissionGuides::usageAccess,
        opensSettings = true
    ),
    BATTERY(
        R.string.disclosure_battery_title,
        R.string.disclosure_battery_reason,
        listOf(R.string.disclosure_battery_privacy),
        PermissionGuides::battery
    ),
    DEVICE_ADMIN(
        R.string.disclosure_admin_title,
        R.string.disclosure_admin_reason,
        listOf(R.string.disclosure_admin_privacy),
        PermissionGuides::deviceAdmin
    ),
    CAMERA_TIMELAPSE(
        R.string.disclosure_camera_title,
        R.string.disclosure_camera_timelapse_reason,
        listOf(R.string.disclosure_camera_timelapse_privacy),
        PermissionGuides::camera,
        runtimePermission = Manifest.permission.CAMERA
    ),
    CAMERA_PHOTO(
        R.string.disclosure_camera_title,
        R.string.disclosure_camera_photo_reason,
        listOf(R.string.disclosure_camera_photo_privacy),
        PermissionGuides::camera,
        runtimePermission = Manifest.permission.CAMERA
    ),
    CAMERA_SCAN(
        R.string.disclosure_camera_title,
        R.string.disclosure_camera_scan_reason,
        listOf(R.string.disclosure_camera_scan_privacy),
        PermissionGuides::camera,
        runtimePermission = Manifest.permission.CAMERA
    ),
    SCREEN_RECORDING(
        R.string.disclosure_screen_title,
        R.string.disclosure_screen_reason,
        listOf(R.string.disclosure_screen_privacy),
        PermissionGuides::screenRecording
    ),
    SAVE_TO_GALLERY(
        R.string.disclosure_storage_title,
        R.string.disclosure_storage_reason,
        listOf(R.string.disclosure_storage_privacy),
        PermissionGuides::storage,
        runtimePermission = Manifest.permission.WRITE_EXTERNAL_STORAGE
    );

    /** [onProceed] asks for the access. [onCancel] runs when the user leaves without being asked. */
    fun show(context: Context, onCancel: () -> Unit = {}, onProceed: () -> Unit) {
        if (runtimePermission != null && context is Activity && isBlocked(context, runtimePermission)) {
            showBlocked(context, runtimePermission, onCancel)
            return
        }
        val text = finePrint.map { context.getString(it).trim() }
        showDialog(
            context,
            context.getString(reason),
            steps(context),
            if (opensSettings) listOf(context.getString(R.string.guide_comes_back)) + text else text,
            onCancel,
            onProceed
        )
    }

    /**
     * Shows only why the access is needed and what happens to the data. For when Curbox turns the
     * access on by itself, such as through Shizuku, so there are no taps to act out.
     */
    fun showReason(context: Context, onCancel: () -> Unit = {}, onProceed: () -> Unit) {
        showDialog(
            context,
            context.getString(reason),
            emptyList(),
            finePrint.map { context.getString(it).trim() },
            onCancel,
            onProceed
        )
    }

    /** Skips the dialog once the user has agreed to it, for access Android asks about every time. */
    fun showOnce(context: Context, onCancel: () -> Unit = {}, onProceed: () -> Unit) {
        val key = "disclosure_accepted_$name"
        if (prefs(context).getBoolean(key, false)) {
            onProceed()
            return
        }
        show(context, onCancel) {
            prefs(context).edit().putBoolean(key, true).apply()
            onProceed()
        }
    }

    /** Runs [action] right away when the permission is already on. */
    fun showIfNeeded(context: Context, action: () -> Unit) {
        val isGranted = runtimePermission != null &&
            ContextCompat.checkSelfPermission(context, runtimePermission) == PackageManager.PERMISSION_GRANTED
        if (isGranted) action() else show(context, onProceed = action)
    }

    /**
     * Android does not say when it has stopped asking. It wants a reason shown after the first refusal
     * and no longer does after the second, so that change is what gives it away.
     */
    private fun isBlocked(activity: Activity, permission: String): Boolean {
        val key = "permission_refused_$permission"
        if (ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)) {
            prefs(activity).edit().putBoolean(key, true).apply()
            return false
        }
        return prefs(activity).getBoolean(key, false)
    }

    private fun showBlocked(activity: Activity, permission: String, onCancel: () -> Unit) {
        val isNotifications = this == NOTIFICATIONS
        showDialog(
            activity,
            activity.getString(R.string.disclosure_blocked, activity.getString(reason)),
            PermissionGuides.blocked(activity, permission),
            listOf(activity.getString(R.string.guide_comes_back)) + finePrint.map { activity.getString(it).trim() },
            onCancel
        ) {
            // The request itself never happens, so the caller goes back to how it was.
            onCancel()
            val intent = if (isNotifications) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))
            }
            try {
                activity.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                return@showDialog
            }
            (activity as? ComponentActivity)?.returnWhen {
                ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED
            }
        }
    }

    private fun showDialog(
        context: Context,
        reason: String,
        steps: List<GuideStep>,
        finePrint: List<String>,
        onCancel: () -> Unit,
        onProceed: () -> Unit
    ) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(createGuide(context, reason, steps, finePrint.joinToString("\n\n")))
            .setPositiveButton(R.string.proceed) { _, _ -> onProceed() }
            .setNegativeButton(R.string.cancel) { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }

    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)

        /** The steps are also written out, and the one being acted out stands out from the rest. */
        fun createGuide(context: Context, reason: String, steps: List<GuideStep>, finePrint: String): View {
            val inflater = LayoutInflater.from(context)
            val guide = DialogPermissionGuideBinding.inflate(inflater)
            guide.rationale.text = reason
            guide.finePrint.text = finePrint
            guide.guide.isVisible = steps.isNotEmpty()
            guide.divider.isVisible = steps.isNotEmpty()
            val rows = steps.mapIndexed { index, step ->
                val row = inflater.inflate(R.layout.item_permission_guide_step, guide.steps, false) as TextView
                row.text =
                    if (steps.size == 1) step.caption else context.getString(R.string.guide_step, index + 1, step.caption)
                guide.steps.addView(row)
                row
            }
            val active = MaterialColors.getColor(guide.root, androidx.appcompat.R.attr.colorPrimary)
            val idle = MaterialColors.getColor(guide.root, com.google.android.material.R.attr.colorOnSurfaceVariant)
            guide.guide.onStepShown = { shown ->
                rows.forEachIndexed { index, row -> row.setTextColor(if (index == shown) active else idle) }
            }
            guide.guide.setSteps(steps)
            return guide.root
        }
    }
}
