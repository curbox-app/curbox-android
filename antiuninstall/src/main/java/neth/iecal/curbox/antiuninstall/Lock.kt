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

    /** What a lock can keep besides Curbox. Add new ones here. The names are stored, so never rename one. */
    private enum class Option { DNS, APPS }

    private const val KEY_LOCKED = "locked"
    private const val KEY_MODE = "mode"
    private const val KEY_DAYS = "days"
    private const val KEY_PASSWORD = "password_hash"
    private const val KEY_BLOCK_ADB = "block_adb"
    private const val KEY_DNS_HOST = "dns_host"
    private const val KEY_APPS = "apps"
    private const val KEY_KNOWN_OPTIONS = "known_options"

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
            .putStringSet(KEY_KNOWN_OPTIONS, Option.values().map { it.name }.toSet())
            .commit()
        ReleaseTimer(context).cancel()
        Protection.apply(context)
        CurboxBridge.tellCurboxLockChanged(context)
        GuardService.start(context)
    }

    /**
     * Whether an update brought [option] after the phone was locked. People who locked before it
     * existed would otherwise have to unlock first, so they can set it once. One they left out when
     * they locked stays out. Locks from before this was stored count every option as new.
     */
    private fun isNew(context: Context, option: Option) =
        isLocked(context) && option.name !in prefs(context).getStringSet(KEY_KNOWN_OPTIONS, null).orEmpty()

    /** Whether the DNS can be added to a lock that is already on. Once locked, it can't be swapped for another. */
    fun canAddDns(context: Context) =
        PrivateDns.isSupported() && isNew(context, Option.DNS) && dnsHost(context) == null &&
            Protection.isSetUp(context)

    /** Adds the DNS to the lock. How it unlocks, and a wait that is already running, stay the same. */
    fun addDns(context: Context, host: String) {
        if (!canAddDns(context)) return
        prefs(context).edit().putString(KEY_DNS_HOST, host).commit()
        Protection.apply(context)
    }

    /** The other apps the user picked. While locked they are protected like Curbox, see [Protection.apply]. */
    fun apps(context: Context): Set<String> = prefs(context).getStringSet(KEY_APPS, null).orEmpty().toSet()

    /** Whether apps can be added to a lock that is already on. Once some are, the list is final until unlocking. */
    fun canAddApps(context: Context) =
        isNew(context, Option.APPS) && apps(context).isEmpty() && Protection.isDeviceOwner(context)

    /** Picks the apps for the next lock, or adds them to a lock that is already on if [canAddApps]. */
    fun keepApps(context: Context, picked: Set<String>) {
        if (isLocked(context) && !canAddApps(context)) return
        prefs(context).edit().putStringSet(KEY_APPS, picked).commit()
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
