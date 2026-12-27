package neth.iecal.curbox.receivers

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.utils.FocusSessions

/**
 * Ends a focus session or Pomodoro round while the phone sleeps, when timers in the app stand
 * still, and while the accessibility service is not running.
 */
class FocusAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val appContext = context.applicationContext
        val pending = goAsync()
        keepAwake(appContext)
        scope.launch {
            try {
                withTimeoutOrNull(MAX_WORK_MS) { FocusSessions.check(appContext) }
            } catch (e: Exception) {
                CrashLogger(appContext).logNonFatalError(e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val HOUR_MS = 60 * 60_000L
        private const val MAX_WORK_MS = 8_000L
        private const val KEEP_AWAKE_MS = 10_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Sets the alarm for the end of the running session, or removes it when none runs. */
        fun schedule(context: Context, settings: Settings) {
            val appContext = context.applicationContext
            try {
                val alarms = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val onAlarm = PendingIntent.getBroadcast(
                    appContext,
                    0,
                    Intent(appContext, FocusAlarmReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val (groupId, endTimeInMillis) = settings.activeManualFocusGroupId
                if (groupId == null) {
                    alarms.cancel(onAlarm)
                    return
                }
                val left = (endTimeInMillis - System.currentTimeMillis()).coerceAtLeast(0L)
                val now = SystemClock.elapsedRealtime()
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + left, onAlarm)
                } else {
                    // Without the exact alarm permission, Android may ring up to 75% of the wait late, but at
                    // most an hour. Asking for less makes the latest moment the real end. When it rings
                    // sooner, checking the session sets the next alarm.
                    val asked = maxOf(left * 4 / 7, left - HOUR_MS)
                    alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + asked, onAlarm)
                }
            } catch (e: Exception) {
                CrashLogger(appContext).logNonFatalError(e)
            }
        }

        /** Holds the phone awake just long enough to save the change, play the sound and block apps again. */
        fun keepAwake(context: Context) {
            val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "curbox:focus_end").acquire(KEEP_AWAKE_MS)
        }
    }
}
