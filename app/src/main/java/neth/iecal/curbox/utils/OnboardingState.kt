package neth.iecal.curbox.utils

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object OnboardingState {
    /** Rename this to show onboarding to everyone again. */
    private const val KEY_SEEN = "hasSeenOnboardingV2"

    /**
     * Set the first time someone finishes setup. Never rename it: it also closes the restore
     * window, and reopening that would let people get around the settings change delay.
     */
    private const val KEY_SETUP_COMPLETE = "isFirstLaunchComplete"

    private val gate = OnboardingRestoreGate()
    private fun prefs(context: Context) =
        context.getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)

    fun shouldShow(context: Context): Boolean = !prefs(context).getBoolean(KEY_SEEN, false)

    fun canRestore(context: Context): Boolean =
        !prefs(context).getBoolean(KEY_SETUP_COMPLETE, false)

    // Serialize completion and restore so a file picker cannot outlive the restore window.
    suspend fun restore(context: Context, writeSettings: suspend () -> Unit) =
        gate.restore({ canRestore(context) }, writeSettings)

    suspend fun complete(context: Context) = gate.complete {
        if (!canRestore(context) && !shouldShow(context)) return@complete
        withContext(Dispatchers.IO) {
            check(
                prefs(context).edit()
                    .putBoolean(KEY_SETUP_COMPLETE, true)
                    .putBoolean(KEY_SEEN, true)
                    .commit()
            )
        }
    }
}

internal class OnboardingRestoreGate {
    private val mutex = Mutex()

    suspend fun restore(canRestore: () -> Boolean, write: suspend () -> Unit) = mutex.withLock {
        check(canRestore()) { "Restore is only available during onboarding" }
        write()
    }

    suspend fun complete(finish: suspend () -> Unit) = mutex.withLock { finish() }
}
