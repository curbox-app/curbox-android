package neth.iecal.curbox.deviceowner

import android.content.Context
import android.os.SystemClock

/**
 * Counts how long the user has waited to turn protection off. It adds up time since boot
 * instead of reading the phone's clock, so changing the date does not end the wait.
 */
class ReleaseTimer(context: Context, name: String = "release") {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    val waitMs: Long = if (BuildConfig.DEBUG) 60_000L else 24 * 60 * 60_000L

    val isRequested: Boolean get() = prefs.getBoolean(KEY_REQUESTED, false)

    fun request() {
        prefs.edit()
            .putBoolean(KEY_REQUESTED, true)
            .putLong(KEY_WAITED, 0L)
            .putLong(KEY_LAST_ELAPSED, SystemClock.elapsedRealtime())
            .apply()
    }

    fun cancel() {
        prefs.edit().clear().apply()
    }

    /** Adds the time since the last call and returns how long is left. */
    fun tick(): Long {
        if (!isRequested) return waitMs
        val now = SystemClock.elapsedRealtime()
        val last = prefs.getLong(KEY_LAST_ELAPSED, now)
        // After a restart the boot clock starts again from zero.
        val passed = if (now >= last) now - last else now
        val waited = prefs.getLong(KEY_WAITED, 0L) + passed
        prefs.edit().putLong(KEY_WAITED, waited).putLong(KEY_LAST_ELAPSED, now).apply()
        return (waitMs - waited).coerceAtLeast(0L)
    }

    private companion object {
        const val KEY_REQUESTED = "requested"
        const val KEY_WAITED = "waited"
        const val KEY_LAST_ELAPSED = "last_elapsed"
    }
}
