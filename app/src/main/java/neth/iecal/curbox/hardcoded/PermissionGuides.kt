package neth.iecal.curbox.hardcoded

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import neth.iecal.curbox.R
import neth.iecal.curbox.utils.ServiceProtectionManager

/** One tap in system settings, as shown by PermissionGuideView. */
data class GuideStep(
    val action: Action,
    /** Title of the settings screen the tap happens on. */
    val screen: String,
    /** The words on the thing to tap. */
    val target: String,
    /** What to do, in a sentence. */
    val caption: String,
    /** Heading above the row to tap, if the screen has one. */
    val section: String? = null,
    /** True when the row is Curbox's own, so it carries the app icon. */
    val isCurbox: Boolean = false,
    /** True when the row is usually out of sight at first. */
    val needsScroll: Boolean = false
) {
    enum class Action {
        /** A row in a list. */
        ROW,
        SWITCH,
        /** A button in a prompt, next to the one that says no. */
        CONFIRM,
        /** A button in a prompt, above the ones that say no. */
        CHOICE,
        /** A button at the end of a full page. */
        PAGE_BUTTON,
        /** The three dots in the corner. */
        MENU,
        MENU_ITEM
    }
}

/**
 * The taps that turn each permission on. Phone makers rename and move these screens, so what differs
 * for a maker belongs here.
 */
object PermissionGuides {

    private const val SAMSUNG_INSTALLED_SERVICES = "com.samsung.accessibility.installed_service"

    private val maker = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()

    private fun isMadeBy(vararg names: String) = names.any { it in maker }

    /**
     * Samsung keeps downloaded services one screen deeper than the accessibility settings. This opens
     * that screen, or is null when the phone does not have it.
     */
    fun installedServicesIntent(context: Context): Intent? {
        if (!isMadeBy("samsung")) return null
        return Intent(SAMSUNG_INSTALLED_SERVICES)
            .takeIf { context.packageManager.resolveActivity(it, 0) != null }
    }

    fun accessibility(context: Context): List<GuideStep> {
        val settings = context.getString(R.string.guide_screen_accessibility)
        val service = context.getString(R.string.app_blocker_service_label)
        val downloadedApps = context.getString(R.string.guide_downloaded_apps)

        // Where the maker lists downloaded services, and whether that is a screen of its own.
        val (list, isOwnScreen) = when {
            isMadeBy("samsung") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                context.getString(R.string.guide_installed_apps) to true
            isMadeBy("samsung", "huawei") -> context.getString(R.string.guide_installed_services) to true
            isMadeBy("xiaomi", "redmi", "poco") -> downloadedApps to true
            isMadeBy("vivo", "iqoo", "honor") -> context.getString(R.string.guide_downloaded_services) to false
            else -> downloadedApps to false
        }

        return buildList {
            if (isOwnScreen && installedServicesIntent(context) == null) {
                add(
                    GuideStep(
                        GuideStep.Action.ROW, settings, list,
                        context.getString(R.string.guide_scroll_and_tap, list),
                        needsScroll = true
                    )
                )
            }
            add(
                GuideStep(
                    GuideStep.Action.ROW,
                    screen = if (isOwnScreen) list else settings,
                    target = service,
                    caption = if (isOwnScreen) {
                        context.getString(R.string.guide_tap, service)
                    } else {
                        context.getString(R.string.guide_tap_in_section, list, service)
                    },
                    section = list.takeUnless { isOwnScreen },
                    isCurbox = true
                )
            )
            add(
                GuideStep(
                    GuideStep.Action.SWITCH, service, context.getString(R.string.guide_use_service, service),
                    context.getString(R.string.guide_turn_on_switch)
                )
            )
            // Xiaomi locks the button behind a countdown.
            val hasCountdown = isMadeBy("xiaomi", "redmi", "poco")
            val confirm = context.getString(if (hasCountdown) android.R.string.ok else R.string.guide_allow)
            add(
                GuideStep(
                    GuideStep.Action.CONFIRM, service, confirm,
                    context.getString(if (hasCountdown) R.string.guide_wait_and_tap else R.string.guide_tap, confirm)
                )
            )
        }
    }

    // Older versions open Curbox's own page.
    fun overlay(context: Context) = curboxPage(
        context, context.getString(R.string.display_over_other_apps), context.getString(R.string.guide_allow_overlay),
        opensList = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    )

    fun notifications(context: Context) = prompt(context, context.getString(R.string.guide_allow))

    fun camera(context: Context) = prompt(
        context,
        context.getString(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) R.string.guide_while_using else R.string.guide_allow
        )
    )

    fun storage(context: Context) = prompt(context, context.getString(R.string.guide_allow))

    private fun prompt(context: Context, allow: String) = listOf(
        GuideStep(GuideStep.Action.CHOICE, appName(context), allow, context.getString(R.string.guide_tap, allow))
    )

    /** Where to turn on a permission that Android no longer asks about. */
    fun blocked(context: Context, permission: String): List<GuideStep> {
        val app = appName(context)
        if (permission != Manifest.permission.CAMERA && permission != Manifest.permission.WRITE_EXTERNAL_STORAGE) {
            return listOf(switch(context, app, context.getString(R.string.guide_all_notifications, app)))
        }
        val permissions = context.getString(R.string.guide_permissions)
        val name = context.getString(
            if (permission == Manifest.permission.CAMERA) R.string.disclosure_camera_title
            else R.string.disclosure_storage_title
        )
        val open = row(context, context.getString(R.string.guide_screen_app_info), permissions)
        // Older versions have a switch for each permission instead of a page.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return listOf(open, switch(context, permissions, name))
        val allow = context.getString(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) R.string.guide_only_while_using else R.string.guide_allow
        )
        return listOf(open, row(context, permissions, name), row(context, name, allow))
    }

    fun doNotDisturb(context: Context): List<GuideStep> {
        val screen = context.getString(R.string.dnd_access_dialog_title)
        return curboxPage(
            context, screen, context.getString(R.string.guide_allow_dnd),
            opensList = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        ) + confirmAllow(context, screen)
    }

    fun notificationAccess(context: Context): List<GuideStep> {
        val screen = context.getString(R.string.guide_screen_notification_access)
        return curboxPage(
            context, screen, context.getString(R.string.guide_allow_notification_access),
            opensList = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
        ) + confirmAllow(context, screen)
    }

    fun usageAccess(context: Context) = curboxPage(
        context, context.getString(R.string.guide_screen_usage), context.getString(R.string.guide_allow_usage),
        opensList = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
    )

    fun battery(context: Context): List<GuideStep> {
        val app = appName(context)
        if (ServiceProtectionManager.canRequestIgnoreBatteryOptimizations(context)) {
            return listOf(confirmAllow(context, app))
        }
        // Without that permission Android only offers the full list.
        val background = context.getString(R.string.guide_background_usage)
        return listOfNotNull(
            findCurbox(context, context.getString(R.string.guide_screen_battery)),
            row(context, app, background).takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE },
            row(
                context, background,
                context.getString(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) R.string.guide_unrestricted
                    else R.string.guide_do_not_optimize
                )
            )
        )
    }

    fun deviceAdmin(context: Context): List<GuideStep> {
        val activate = context.getString(R.string.guide_activate_admin)
        return listOf(
            GuideStep(
                GuideStep.Action.PAGE_BUTTON, context.getString(R.string.disclosure_admin_title), activate,
                context.getString(R.string.guide_tap, activate)
            )
        )
    }

    fun screenRecording(context: Context): List<GuideStep> {
        val app = appName(context)
        // Android 14 added a choice between one app and the whole screen, and offers one app first.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val start = context.getString(R.string.guide_start_now)
            return listOf(GuideStep(GuideStep.Action.CONFIRM, app, start, context.getString(R.string.guide_tap, start)))
        }
        val isAndroid14 = Build.VERSION.SDK_INT == Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val oneApp = context.getString(if (isAndroid14) R.string.guide_single_app else R.string.guide_share_one_app)
        val entire = context.getString(if (isAndroid14) R.string.guide_entire_screen else R.string.guide_share_entire_screen)
        val share = context.getString(if (isAndroid14) R.string.guide_start else R.string.guide_share_screen)
        return listOf(
            GuideStep(GuideStep.Action.CHOICE, app, oneApp, context.getString(R.string.guide_open_choices, oneApp)),
            GuideStep(GuideStep.Action.CHOICE, app, entire, context.getString(R.string.guide_pick, entire)),
            GuideStep(GuideStep.Action.CONFIRM, app, share, context.getString(R.string.guide_tap, share))
        )
    }

    private fun curboxPage(context: Context, screen: String, switch: String, opensList: Boolean) =
        listOfNotNull(findCurbox(context, screen).takeIf { opensList }, switch(context, screen, switch))

    private fun findCurbox(context: Context, screen: String): GuideStep {
        val app = appName(context)
        return GuideStep(
            GuideStep.Action.ROW, screen, app, context.getString(R.string.guide_find_in_list, app),
            isCurbox = true, needsScroll = true
        )
    }

    private fun row(context: Context, screen: String, target: String) =
        GuideStep(GuideStep.Action.ROW, screen, target, context.getString(R.string.guide_tap, target))

    private fun switch(context: Context, screen: String, target: String) =
        GuideStep(GuideStep.Action.SWITCH, screen, target, context.getString(R.string.guide_turn_on_switch))

    private fun confirmAllow(context: Context, screen: String): GuideStep {
        val allow = context.getString(R.string.guide_allow)
        return GuideStep(GuideStep.Action.CONFIRM, screen, allow, context.getString(R.string.guide_tap, allow))
    }

    /** Android hides accessibility from apps installed outside a store until this is allowed. */
    fun restrictedSettings(context: Context): List<GuideStep> {
        val screen = context.getString(R.string.guide_screen_app_info)
        val item = context.getString(R.string.guide_allow_restricted)
        return listOf(
            GuideStep(GuideStep.Action.MENU, screen, item, context.getString(R.string.guide_tap_three_dots)),
            GuideStep(GuideStep.Action.MENU_ITEM, screen, item, context.getString(R.string.guide_tap, item))
        )
    }

    private fun appName(context: Context) = context.applicationInfo.loadLabel(context.packageManager).toString()
}
