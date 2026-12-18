package neth.iecal.curbox.utils

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import neth.iecal.curbox.R

/**
 * The home screen icons. Each one is an activity-alias in the manifest, and Android remembers which
 * alias is turned on by its name, so never rename one.
 */
enum class AppIcon(private val alias: String, @StringRes val label: Int, @DrawableRes val icon: Int) {
    BUTTER("Butter", R.string.app_icon_butter, R.mipmap.ic_launcher),
    CLASSIC("Classic", R.string.app_icon_classic, R.mipmap.ic_launcher_classic),
    NIGHT("Night", R.string.app_icon_night, R.mipmap.ic_launcher_night),
    SAGE("Sage", R.string.theme_sage, R.mipmap.ic_launcher_sage),
    SKY("Sky", R.string.theme_sky, R.mipmap.ic_launcher_sky),
    LAVENDER("Lavender", R.string.theme_lavender, R.mipmap.ic_launcher_lavender),
    BLUSH("Blush", R.string.theme_blush, R.mipmap.ic_launcher_blush),
    CLAY("Clay", R.string.theme_clay, R.mipmap.ic_launcher_clay);

    // Alias names come from the manifest's namespace, which stays the same in debug builds.
    fun component(context: Context) = ComponentName(context.packageName, "neth.iecal.curbox.icon.$alias")
}

object AppIcons {

    /** Turned on in the manifest, so it shows until the user picks another. */
    private val DEFAULT = AppIcon.BUTTER

    fun current(context: Context): AppIcon =
        AppIcon.values().firstOrNull { isOn(context, it) } ?: DEFAULT

    /**
     * Turns the new icon on before the old one off, so the phone always has a way to open Curbox.
     * Without DONT_KILL_APP, Android would stop every Curbox process, the blocker included.
     */
    fun choose(context: Context, icon: AppIcon) {
        val packageManager = context.packageManager
        packageManager.setComponentEnabledSetting(
            icon.component(context),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
        AppIcon.values().filter { it != icon && isOn(context, it) }.forEach {
            packageManager.setComponentEnabledSetting(
                it.component(context),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    private fun isOn(context: Context, icon: AppIcon): Boolean =
        when (context.packageManager.getComponentEnabledSetting(icon.component(context))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon == DEFAULT
            else -> false
        }
}
