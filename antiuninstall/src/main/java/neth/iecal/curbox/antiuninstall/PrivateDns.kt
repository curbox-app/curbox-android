package neth.iecal.curbox.antiuninstall

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.annotation.WorkerThread

/**
 * The phone's Private DNS setting. It is written straight to Android's settings rather than through
 * DevicePolicyManager.setGlobalPrivateDnsModeSpecifiedHost, which first connects to the host from
 * this app's own process and so always fails without the internet permission this app never has.
 */
object PrivateDns {
    private const val TAG = "CurboxAntiUninstall"

    // Settings.Global.PRIVATE_DNS_MODE and PRIVATE_DNS_SPECIFIER, which are hidden.
    const val SETTING_MODE = "private_dns_mode"
    const val SETTING_HOST = "private_dns_specifier"
    private const val MODE_HOSTNAME = "hostname"
    private const val MODE_OPPORTUNISTIC = "opportunistic"

    /** Long enough for Android to try the new host and report a failure. */
    private const val CHECK_MS = 20_000L

    private val hostPattern = Regex("([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z]([a-z0-9-]*[a-z0-9])?")

    enum class Check { WORKS, UNREACHABLE, REFUSED }

    /** Below Android 10 the device owner can't stop the setting from being changed. */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    fun isSupported() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** The host the phone sends its DNS to, or null when it picks one by itself or has it off. */
    fun currentHost(context: Context): String? {
        val resolver = context.contentResolver
        if (Settings.Global.getString(resolver, SETTING_MODE) != MODE_HOSTNAME) return null
        return Settings.Global.getString(resolver, SETTING_HOST)?.takeIf { it.isNotBlank() }
    }

    /** The host typed by the user, or null when it is not a host name. Addresses and links are not. */
    fun parseHost(text: CharSequence?): String? {
        val host = text?.toString()?.trim()?.trimEnd('.')?.lowercase() ?: return null
        return host.takeIf { it.length <= 253 && hostPattern.matches(it) }
    }

    /** Points the phone at [host]. The host goes first, so the mode never names a stale one. */
    fun use(context: Context, host: String): Boolean = write(context, MODE_HOSTNAME, host)

    /** A null value makes the setting unset again, the way most phones start. */
    private fun write(context: Context, mode: String?, host: String?): Boolean = try {
        val resolver = context.contentResolver
        Settings.Global.putString(resolver, SETTING_HOST, host) &&
            Settings.Global.putString(resolver, SETTING_MODE, mode)
    } catch (e: Exception) {
        Log.w(TAG, "Could not change the private DNS", e)
        false
    }

    /**
     * Points the phone at [host] and watches whether its internet still works with it. Puts the
     * old setting back if it does not. Blocks for up to [CHECK_MS].
     */
    @WorkerThread
    fun tryHost(context: Context, host: String): Check {
        if (!isSupported()) return Check.REFUSED
        val resolver = context.contentResolver
        val oldMode = Settings.Global.getString(resolver, SETTING_MODE)
        val oldHost = Settings.Global.getString(resolver, SETTING_HOST)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val watcher = Watcher(host)
        try {
            connectivity.registerDefaultNetworkCallback(watcher)
        } catch (e: Exception) {
            Log.w(TAG, "Could not watch the network", e)
            return Check.UNREACHABLE
        }
        try {
            // The callback reports the current network right away. Without one there is nothing to test.
            waitFor(1_000L) { watcher.validated != null }
            if (!use(context, host)) {
                finish(context, false, oldMode, oldHost)
                return Check.REFUSED
            }
            val deadline = SystemClock.elapsedRealtime() + CHECK_MS
            while (SystemClock.elapsedRealtime() < deadline) {
                watcher.result?.let { return finish(context, it, oldMode, oldHost) }
                Thread.sleep(250L)
            }
            // A host that works often changes nothing, so no news by now is good news.
            val works = watcher.hostInUse && watcher.validated == true
            return finish(context, works, oldMode, oldHost)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return finish(context, false, oldMode, oldHost)
        } catch (e: Exception) {
            Log.w(TAG, "Could not check the private DNS", e)
            return finish(context, false, oldMode, oldHost)
        } finally {
            runCatching { connectivity.unregisterNetworkCallback(watcher) }
        }
    }

    private fun finish(context: Context, works: Boolean, oldMode: String?, oldHost: String?): Check {
        if (works) return Check.WORKS
        if (!write(context, oldMode, oldHost)) write(context, MODE_OPPORTUNISTIC, oldHost)
        return Check.UNREACHABLE
    }

    private inline fun waitFor(ms: Long, done: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + ms
        while (!done() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50L)
    }

    /**
     * Follows the phone's main network. Whether the internet works only counts once that network
     * uses the new host, and only when it changes, since an old answer says nothing about the host.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private class Watcher(private val host: String) : ConnectivityManager.NetworkCallback() {
        @Volatile var hostInUse = false
        @Volatile var validated: Boolean? = null
        @Volatile var result: Boolean? = null

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val now = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val before = validated
            if (hostInUse && before != null && before != now) result = now
            validated = now
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            hostInUse = linkProperties.privateDnsServerName.equals(host, ignoreCase = true)
        }

        override fun onLost(network: Network) {
            validated = false
        }
    }
}
