package neth.iecal.curbox.hardcoded

import android.content.Context
import android.content.Intent
import android.os.Build
import neth.iecal.curbox.R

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
    enum class Action { ROW, SWITCH, CONFIRM, MENU, MENU_ITEM }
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

    fun overlay(context: Context): List<GuideStep> {
        val settings = context.getString(R.string.display_over_other_apps)
        val app = appName(context)
        return buildList {
            // Older versions open Curbox's own page.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(
                    GuideStep(
                        GuideStep.Action.ROW, settings, app,
                        context.getString(R.string.guide_find_in_list, app),
                        isCurbox = true,
                        needsScroll = true
                    )
                )
            }
            add(
                GuideStep(
                    GuideStep.Action.SWITCH, settings, context.getString(R.string.guide_allow_overlay),
                    context.getString(R.string.guide_turn_on_switch)
                )
            )
        }
    }

    fun notifications(context: Context): List<GuideStep> {
        val allow = context.getString(R.string.guide_allow)
        return listOf(
            GuideStep(GuideStep.Action.CONFIRM, appName(context), allow, context.getString(R.string.guide_tap, allow))
        )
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
