package neth.iecal.curbox.antiuninstall

import android.content.Context
import java.security.MessageDigest

/**
 * The same lock Curbox uses for tamper protection: unlocking needs either a password or a wait of
 * some days that the user can take back at any time. USB debugging follows the lock too, so there
 * is only one thing to unlock.
 */
object Lock {
    enum class Mode { WAIT, PASSWORD }

    private const val KEY_LOCKED = "locked"
    private const val KEY_MODE = "mode"
    private const val KEY_DAYS = "days"
    private const val KEY_PASSWORD = "password_hash"
    private const val KEY_BLOCK_ADB = "block_adb"
    private const val KEY_DNS_HOST = "dns_host"
    private const val KEY_APPS = "apps"

    private const val DAY_MS = 24 * 60 * 60_000L

    /** About three months. Only time with the phone on counts, so the real wait is longer still. */
    const val MAX_WAIT_DAYS = 90

    /** A lost password can still unlock it by waiting this long, so no lock lasts forever. */
    const val FORGOT_PASSWORD_DAYS = 90

    private fun prefs(context: Context) = context.getSharedPreferences("lock", Context.MODE_PRIVATE)

    fun isLocked(context: Context) = prefs(context).getBoolean(KEY_LOCKED, false)

    fun mode(context: Context): Mode =
        runCatching { Mode.valueOf(prefs(context).getString(KEY_MODE, null)!!) }.getOrDefault(Mode.WAIT)

    // Older versions took up to 999 days, so locks made then are held to the cap too.
    fun waitDays(context: Context) = prefs(context).getInt(KEY_DAYS, 1).coerceIn(1, MAX_WAIT_DAYS)

    fun blocksAdb(context: Context) = prefs(context).getBoolean(KEY_BLOCK_ADB, false)

    /** The Private DNS host kept in place while locked, or null when the DNS is left alone. */
    fun dnsHost(context: Context): String? =
        prefs(context).getString(KEY_DNS_HOST, null)?.takeIf { it.isNotEmpty() && PrivateDns.isSupported() }

    /** Debug builds count a day as one minute, so the wait can be tested. */
    private fun waitMs(context: Context): Long {
        val days = if (mode(context) == Mode.PASSWORD) FORGOT_PASSWORD_DAYS else waitDays(context)
        return days * if (BuildConfig.DEBUG) 60_000L else DAY_MS
    }

    fun lock(context: Context, mode: Mode, days: Int, password: String, blockAdb: Boolean, dnsHost: String?) {
        if (!Protection.isSetUp(context)) return
        prefs(context).edit()
            .putBoolean(KEY_LOCKED, true)
            .putString(KEY_MODE, mode.name)
            .putInt(KEY_DAYS, days.coerceIn(1, MAX_WAIT_DAYS))
            .putString(KEY_PASSWORD, if (mode == Mode.PASSWORD) hash(password) else "")
            .putBoolean(KEY_BLOCK_ADB, blockAdb)
            .putString(KEY_DNS_HOST, dnsHost.orEmpty())
            .commit()
        ReleaseTimer(context).cancel()
        Protection.apply(context)
        CurboxBridge.tellCurboxLockChanged(context)
        GuardService.start(context)
    }

    /**
     * Whether the DNS can be added to a lock that is already on. People who locked before this app
     * could lock the DNS would otherwise have to unlock first. It only makes the lock stricter, so
     * a DNS that is already locked can't be swapped for another one.
     */
    fun canAddDns(context: Context) =
        PrivateDns.isSupported() && isLocked(context) && dnsHost(context) == null && Protection.isSetUp(context)

    /** Adds the DNS to the lock. How it unlocks, and a wait that is already running, stay the same. */
    fun addDns(context: Context, host: String) {
        if (!canAddDns(context)) return
        prefs(context).edit().putString(KEY_DNS_HOST, host).commit()
        Protection.apply(context)
    }

    /** The other apps the user picked. They can't be uninstalled while locked. */
    fun apps(context: Context): Set<String> = prefs(context).getStringSet(KEY_APPS, null).orEmpty().toSet()

    /** Picks the apps for the next lock. A lock that is already on only takes more apps, and lets none go. */
    fun keepApps(context: Context, picked: Set<String>) {
        val apps = if (isLocked(context)) apps(context) + picked else picked
        prefs(context).edit().putStringSet(KEY_APPS, apps).commit()
        Protection.apply(context)
    }

    fun checkPassword(context: Context, password: String) =
        mode(context) == Mode.PASSWORD && hash(password) == prefs(context).getString(KEY_PASSWORD, "")

    /** With a password, this is the way out when the password is lost. The password still works meanwhile. */
    fun startUnlockWait(context: Context) {
        if (isLocked(context)) ReleaseTimer(context).request()
    }

    fun keepLocked(context: Context) = ReleaseTimer(context).cancel()

    /** How long until the lock opens, or null when no unlock has been asked for. */
    fun timeLeft(context: Context): Long? {
        val timer = ReleaseTimer(context)
        if (!isLocked(context) || !timer.isRequested) return null
        return (waitMs(context) - timer.tick()).coerceAtLeast(0L)
    }

    /** Opens the lock once its wait is over. Called by the heartbeat and the screen. */
    fun tick(context: Context) {
        if (timeLeft(context) == 0L) unlock(context)
    }

    fun unlock(context: Context) {
        prefs(context).edit().putBoolean(KEY_LOCKED, false).commit()
        ReleaseTimer(context).cancel()
        Protection.apply(context)
        CurboxBridge.tellCurboxLockChanged(context)
        GuardService.start(context)
    }

    private fun hash(password: String): String =
        MessageDigest.getInstance("SHA-256").digest(password.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
