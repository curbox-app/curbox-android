package neth.iecal.curbox.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.DataStoreManager

/**
 * The Curbox Anti Uninstall app sends this when its lock opens or closes, so changes that waited
 * for "After I unlock" start right away instead of at the next heartbeat. Any app could send it, so
 * it only makes Curbox check again: whether the lock is on always comes from Android itself.
 */
class AntiUninstallLockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != AntiUninstallBridge.ACTION_LOCK_CHANGED) return
        val appContext = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                DataStoreManager(appContext).applyDuePendingChanges()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(appContext).logNonFatalError(e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
