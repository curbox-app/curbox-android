package neth.iecal.curbox.antiuninstall

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.icu.text.ListFormatter
import android.util.Log
import androidx.annotation.WorkerThread

/** The apps besides Curbox that the user can keep from being uninstalled, see [Lock.apps]. */
object OtherApps {
    private const val TAG = "CurboxAntiUninstall"

    class App(val packageName: String, val label: String, val icon: Drawable?)

    /** Every app with a home screen icon. The manifest lets this app see only those. */
    fun launchable(context: Context): List<String> = try {
        context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.activityInfo.packageName }.distinct()
    } catch (e: Exception) {
        Log.w(TAG, "Could not list apps", e)
        emptyList()
    }

    /** The apps to pick from. Leaves out apps that came with the phone, since those can't be uninstalled. */
    @WorkerThread
    fun load(context: Context): List<App> {
        val packages = context.packageManager
        val iconSize = context.resources.getDimensionPixelSize(R.dimen.app_icon)
        return (launchable(context) - Protection.CURBOX_PACKAGES - context.packageName).mapNotNull { pkg ->
            try {
                val info = packages.getApplicationInfo(pkg, 0)
                if (info.flags and ApplicationInfo.FLAG_SYSTEM != 0) return@mapNotNull null
                val icon = runCatching { info.loadIcon(packages) }.getOrNull()
                icon?.setBounds(0, 0, iconSize, iconSize)
                App(pkg, info.loadLabel(packages).toString(), icon)
            } catch (e: Exception) {
                Log.w(TAG, "Could not read $pkg", e)
                null
            }
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    /** The names of these apps, leaving out any that are no longer installed. */
    fun labels(context: Context, apps: Set<String>): List<String> = apps.mapNotNull { pkg ->
        runCatching {
            context.packageManager.run { getApplicationInfo(pkg, 0).loadLabel(this).toString() }
        }.getOrNull()
    }.sortedWith(String.CASE_INSENSITIVE_ORDER)

    /** Names in a row, like "A, B, and C". */
    fun join(labels: List<String>): String = ListFormatter.getInstance().format(labels)
}
