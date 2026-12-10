package neth.iecal.curbox.antiuninstall

import android.content.Context
import android.os.SystemClock

/**
 * Counts how long the user has waited to unlock. It adds up time since boot instead of reading
 * the phone's clock, so changing the date does not end the wait.
 */
class ReleaseTimer(context: Context) {
    private val prefs = context.getSharedPreferences("release", Context.MODE_PRIVATE)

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

    /** Adds the time since the last call and returns how long has been waited in total. */
    fun tick(): Long {
        if (!isRequested) return 0L
        val now = SystemClock.elapsedRealtime()
        val last = prefs.getLong(KEY_LAST_ELAPSED, now)
        // After a restart the boot clock starts again from zero.
        val passed = if (now >= last) now - last else now
        val waited = prefs.getLong(KEY_WAITED, 0L) + passed
        prefs.edit().putLong(KEY_WAITED, waited).putLong(KEY_LAST_ELAPSED, now).apply()
        return waited
    }

    private companion object {
        const val KEY_REQUESTED = "requested"
        const val KEY_WAITED = "waited"
        const val KEY_LAST_ELAPSED = "last_elapsed"
    }
}
