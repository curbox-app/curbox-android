package neth.iecal.curbox.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusCardMaker

/**
 * Keeps Curbox running while [FocusCardMaker] makes a focus video, so it finishes after the user leaves the app.
 * Its notification shows the progress and can cancel it. It is a short service, which Android ends after
 * a few minutes, far longer than any video takes.
 */
class FocusVideoService : Service() {

    companion object {
        private const val CHANNEL_ID = "focus_video_channel"
        private const val NOTIFICATION_ID = 2005
        private const val READY_NOTIFICATION_ID = 2006
        private const val ACTION_CANCEL = "neth.iecal.curbox.focus_video.CANCEL"

        // Android drops notification updates that come too fast.
        private const val UPDATE_EVERY_MS = 500L

        /** Call while Curbox is on screen, since Android does not let apps start this from the background. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, FocusVideoService::class.java))
            } catch (e: Exception) {
                // The video is still made while Curbox stays open.
                CrashLogger(context).logNonFatalError(e)
            }
        }

        /** Tells the user their video is ready. Tapping it opens [share]. */
        fun notifyReady(context: Context, share: Intent) {
            createChannel(context)
            val open = PendingIntent.getActivity(
                context, 0, share.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.icon)
                .setContentTitle(context.getString(R.string.focus_video_ready))
                .setContentText(context.getString(R.string.focus_video_ready_text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try {
                context.getSystemService(NotificationManager::class.java).notify(READY_NOTIFICATION_ID, notification)
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
            }
        }

        fun cancelReady(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(READY_NOTIFICATION_ID)
        }

        private fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.focus_video_channel), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var following: Job? = null
    private var lastStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL) {
            FocusCardMaker.cancel()
            // Started by the button after the video was done, so there is nothing to follow.
            if (following == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!startForegroundNotification()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (following == null) follow()
        return START_NOT_STICKY
    }

    /** Shows the progress until the video is done, then stops. */
    private fun follow() {
        following = scope.launch {
            var shownAt = 0L
            FocusCardMaker.status.collect { status ->
                if (!status.isMaking) {
                    // A newer start keeps the service for the next video.
                    stopSelf(lastStartId)
                    return@collect
                }
                val now = SystemClock.uptimeMillis()
                if (now - shownAt < UPDATE_EVERY_MS) return@collect
                shownAt = now
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(status.percent))
            }
        }
    }

    private fun buildNotification(percent: Int): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val cancelIntent = PendingIntent.getService(
            this, 0, Intent(this, FocusVideoService::class.java).setAction(ACTION_CANCEL), flags
        )
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, flags)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.icon)
            .setContentTitle(getString(R.string.focus_card_making_video))
            .setContentText(getString(R.string.focus_card_percent, percent))
            .setProgress(100, percent, false)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.cancel), cancelIntent)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            // A short video is done before this would show. The card shows the progress while it is open.
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()
    }

    private fun startForegroundNotification(): Boolean {
        createChannel(this)
        val notification = buildNotification(FocusCardMaker.status.value.percent)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            CrashLogger(this).logNonFatalError(e)
            false
        }
    }

    // A short service must stop when its time is up. The video keeps going while Curbox is open.
    override fun onTimeout(startId: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
