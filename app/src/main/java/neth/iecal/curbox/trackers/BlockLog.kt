package neth.iecal.curbox.trackers

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.BlockEventEntity

/**
 * Writes down each time a blocker stops the user. Blockers call [record] from any thread,
 * including the main thread, so it only queues the write and never throws.
 */
class BlockLog(private val context: Context) {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lastRecorded = HashMap<String, Long>()

    fun record(source: String, packageName: String, detail: String = "") {
        try {
            // One open can trigger a blocker more than once, such as an app that reopens itself.
            val now = SystemClock.elapsedRealtime()
            val key = "$source\u0000$packageName"
            synchronized(lastRecorded) {
                val last = lastRecorded[key]
                if (last != null && now - last < REPEAT_WINDOW_MS) return
                lastRecorded[key] = now
            }
            val event = BlockEventEntity(
                timestamp = System.currentTimeMillis(),
                packageName = packageName,
                source = source,
                detail = detail
            )
            scope.launch {
                try {
                    AppDatabase.getInstance(context).blockEventDao().insert(event)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CrashLogger(context).logNonFatalError(e)
                }
            }
        } catch (e: Exception) {
            CrashLogger(context).logNonFatalError(e)
        }
    }

    fun onDestroy() {
        scope.cancel()
    }

    private companion object {
        const val REPEAT_WINDOW_MS = 3_000L
    }
}
