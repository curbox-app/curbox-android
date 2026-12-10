package neth.iecal.curbox.utils

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.ContextThemeWrapper
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The color themes. Each palette's colors come from tools/theme-palettes, and its id is stored in
 * Settings.appTheme, so never rename an id.
 */
enum class AppTheme(val id: String, @StyleRes val overlay: Int, @StringRes val label: Int) {
    /** The phone's Material You colors, taken from the wallpaper. Android 12 and newer. */
    WALLPAPER("wallpaper", 0, R.string.theme_wallpaper),
    PAPER("paper", R.style.ThemeOverlay_Curbox_Paper, R.string.theme_paper),
    INK("ink", R.style.ThemeOverlay_Curbox_Ink, R.string.theme_ink),
    SAGE("sage", R.style.ThemeOverlay_Curbox_Sage, R.string.theme_sage),
    SKY("sky", R.style.ThemeOverlay_Curbox_Sky, R.string.theme_sky),
    LAVENDER("lavender", R.style.ThemeOverlay_Curbox_Lavender, R.string.theme_lavender),
    BLUSH("blush", R.style.ThemeOverlay_Curbox_Blush, R.string.theme_blush),
    CLAY("clay", R.style.ThemeOverlay_Curbox_Clay, R.string.theme_clay);

    companion object {
        /**
         * Shown until the user picks a theme. Phones without Material You get Lavender, which
         * Base.Theme.Curbox also uses for anything drawn without a screen.
         */
        fun default(): AppTheme = if (DynamicColors.isDynamicColorAvailable()) WALLPAPER else LAVENDER

        fun fromId(id: String): AppTheme? = values().firstOrNull { it.id == id }
    }
}

/**
 * Lays the picked theme over every screen before it draws. Screens are built on the main thread
 * and cannot wait for settings, so the choice is kept in memory and follows settings from then on.
 */
object AppThemes {

    private const val READ_TIMEOUT_MS = 1_000L

    @Volatile
    private var chosenId: String? = null
    private val watching = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The theme each open screen was built with. Only touched on the main thread. */
    private val applied = WeakHashMap<Activity, AppTheme>()

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                applyTo(activity)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                // Android 9 and older have no step before onCreate. Screens build their
                // views after super.onCreate, so this is still early enough.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) applyTo(activity)
            }

            override fun onActivityResumed(activity: Activity) {
                // A screen left open under another one catches up when it comes back.
                val shown = applied[activity] ?: return
                if (shown != current(activity)) activity.recreate()
            }

            override fun onActivityDestroyed(activity: Activity) {
                applied.remove(activity)
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
    }

    /** The themes this phone can show, in the order the picker lists them. */
    fun available(): List<AppTheme> = AppTheme.values().filter {
        it != AppTheme.WALLPAPER || DynamicColors.isDynamicColorAvailable()
    }

    fun current(context: Context): AppTheme {
        watch(context)
        val id = chosenId ?: readSaved(context)?.also { if (chosenId == null) chosenId = it }
        val theme = AppTheme.fromId(id.orEmpty())
        return if (theme != null && theme in available()) theme else AppTheme.default()
    }

    /** Saves [theme]. The caller rebuilds its screen; other open screens follow when they return. */
    fun choose(context: Context, theme: AppTheme) {
        chosenId = theme.id
        val app = context.applicationContext
        scope.launch {
            try {
                DataStoreManager(app).updateAppTheme(theme.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(app).logNonFatalError(e)
            }
        }
    }

    /** [context] with the colors of [theme], or of the picked theme when null. For drawing outside a screen. */
    fun wrap(context: Context, theme: AppTheme? = null): Context {
        val shown = theme ?: current(context)
        val themed = ContextThemeWrapper(context, R.style.Theme_Curbox)
        if (shown == AppTheme.WALLPAPER) return DynamicColors.wrapContextIfAvailable(themed)
        themed.theme.applyStyle(shown.overlay, true)
        return themed
    }

    private fun applyTo(activity: Activity) {
        val theme = current(activity)
        if (theme == AppTheme.WALLPAPER) {
            DynamicColors.applyToActivityIfAvailable(activity)
        } else {
            activity.theme.applyStyle(theme.overlay, true)
        }
        applied[activity] = theme
        matchTransitionBackground(activity)
    }

    // Android paints this color behind screens while they move. It reads the theme before the
    // picked colors are laid over it, so without this the default palette flashes through.
    private fun matchTransitionBackground(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val surface = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSurface, Color.TRANSPARENT)
        activity.setTaskDescription(
            ActivityManager.TaskDescription.Builder().setBackgroundColor(surface).build()
        )
    }

    private fun readSaved(context: Context): String? = try {
        runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(READ_TIMEOUT_MS) {
                DataStoreManager(context.applicationContext).settings.first().appTheme
            }
        }
    } catch (e: Exception) {
        CrashLogger(context).logNonFatalError(e)
        null
    }

    private fun watch(context: Context) {
        if (!watching.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            try {
                DataStoreManager(app).settings
                    .map { it.appTheme }
                    .distinctUntilChanged()
                    .collect { chosenId = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(app).logNonFatalError(e)
                watching.set(false)
            }
        }
    }
}
