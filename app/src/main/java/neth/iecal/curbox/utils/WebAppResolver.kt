package neth.iecal.curbox.utils

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * Tells an installed web app apart from the browser that draws it.
 *
 * An installed web app (WebAPK) has its own package, but its screen is a browser activity, so
 * accessibility events name the browser. That activity's window is titled with the web app's
 * name, which is also the WebAPK's label, and the WebAPK names its browser in its metadata.
 * Windows are remembered by id because later events from the same window carry no title.
 */
class WebAppResolver(private val context: Context) {

    // Window id -> web app package.
    private val webAppWindows = ConcurrentHashMap<Int, String>()

    // Browser package -> web app name -> web app packages.
    @Volatile
    private var webAppsByBrowser: Map<String, Map<String, List<String>>> = emptyMap()
    private var lastLoadMs = -RELOAD_GAP_MS

    fun onEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val packageName = event.packageName?.toString() ?: return
        val className = event.className?.toString() ?: return
        if (!className.startsWith(WEB_APP_ACTIVITY_PREFIX)) {
            // Only another screen of the same window replaces it; a menu or dialog does not.
            if (className.endsWith("Activity")) webAppWindows.remove(event.windowId)
            return
        }
        val name = event.text.joinToString("").trim()
        val webApp = findWebApp(packageName, name) ?: return
        if (webAppWindows.size > MAX_WINDOWS) webAppWindows.clear()
        webAppWindows[event.windowId] = webApp
    }

    /** The app the user sees in this event's window. */
    fun appPackageOf(event: AccessibilityEvent): String? =
        webAppWindows[event.windowId] ?: event.packageName?.toString()

    /** The app the user sees in this node's window. */
    fun appPackageOf(node: AccessibilityNodeInfo): String? =
        webAppWindows[node.windowId] ?: node.packageName?.toString()

    private fun findWebApp(browserPackage: String, name: String): String? {
        if (name.isEmpty()) return null
        var matches = webAppsByBrowser[browserPackage]?.get(name)
        // The web app may have been installed after the last look.
        if (matches == null && SystemClock.uptimeMillis() - lastLoadMs >= RELOAD_GAP_MS) {
            loadWebApps()
            matches = webAppsByBrowser[browserPackage]?.get(name)
        }
        // Two web apps with the same name cannot be told apart, so both stay the browser.
        return matches?.singleOrNull()
    }

    private fun loadWebApps() {
        lastLoadMs = SystemClock.uptimeMillis()
        val packageManager = context.packageManager
        webAppsByBrowser = packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            .mapNotNull { app ->
                val browser = app.metaData?.getString(WEB_APK_BROWSER_KEY) ?: return@mapNotNull null
                val name = packageManager.getApplicationLabel(app).toString().trim()
                Triple(browser, name, app.packageName)
            }
            .groupBy({ it.first }, { it.second to it.third })
            .mapValues { (_, apps) -> apps.groupBy({ it.first }, { it.second }) }
    }

    companion object {
        // Chromium browsers (Chrome, Edge, Brave and others) show installed web apps here.
        private const val WEB_APP_ACTIVITY_PREFIX = "org.chromium.chrome.browser.webapps."
        private const val WEB_APK_BROWSER_KEY = "org.chromium.webapk.shell_apk.runtimeHost"
        private const val RELOAD_GAP_MS = 60_000L
        private const val MAX_WINDOWS = 32
    }
}
