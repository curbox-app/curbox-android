package neth.iecal.curbox.services

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.PomodoroPhase
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusTimelapse
import neth.iecal.curbox.utils.DataStoreManager

/**
 * Records the desk timelapse while a focus session runs. Photos are spaced so the planned session
 * fills [FocusTimelapse.MAX_FRAMES]. If the session runs longer, every second photo is dropped and the
 * gap doubles, so storage stays capped however long the user focuses. Pomodoro breaks are skipped.
 */
class FocusTimelapseService : Service() {

    companion object {
        private const val CHANNEL_ID = "focus_timelapse_channel"
        private const val NOTIFICATION_ID = 2003
        private const val ACTION_STOP = "neth.iecal.curbox.timelapse.STOP"
        private const val EXTRA_FRONT_CAMERA = "front_camera"

        // Focus mode is saved a moment after this service starts.
        private const val START_TIMEOUT_MS = 15_000L
        // Short sessions take photos this often, so even a 1 minute timer fills most of the video.
        private const val MIN_INTERVAL_MS = 250L

        // Gives the user time to stand the phone up before the first photo.
        private const val FIRST_PHOTO_DELAY_MS = 3_000L

        // Opening the camera takes about a second, so it only stays open when photos come this often.
        private const val KEEP_OPEN_BELOW_MS = 8_000L
        private const val MAX_FAILURES_IN_A_ROW = 10
        private const val WAKE_LOCK_MAX_MS = 12 * 60 * 60 * 1000L

        fun canRecord(context: Context): Boolean =
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        /** Must be called while Curbox is on screen, or Android will not let the service use the camera. */
        fun start(context: Context, useFrontCamera: Boolean) {
            if (!canRecord(context)) return
            try {
                val intent = Intent(context, FocusTimelapseService::class.java)
                    .putExtra(EXTRA_FRONT_CAMERA, useFrontCamera)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var recording: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Keeps the photos taken so far. The card still shows them when the session ends.
            if (recording?.isActive == true) recording?.cancel() else stopSelf()
            return START_NOT_STICKY
        }
        if (!startForegroundNotification()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (recording?.isActive != true) {
            val useFront = intent?.getBooleanExtra(EXTRA_FRONT_CAMERA, false) ?: false
            recording = scope.launch { record(useFront) }.also { job ->
                job.invokeOnCompletion { Handler(Looper.getMainLooper()).post { stopSelf() } }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun record(useFront: Boolean) {
        val context = applicationContext
        val settings = DataStoreManager(context).settings
        val camera = TimelapseCamera(context, useFront)
        FocusTimelapse.begin(context, System.currentTimeMillis())
        acquireWakeLock()
        try {
            val first = withTimeoutOrNull(START_TIMEOUT_MS) { settings.first { it.isFocusActive() } } ?: return
            coroutineScope {
                val preview = launch { showPreviewWhileAsked(camera) }
                takePhotos(camera, settings, firstInterval(first))
                preview.cancel()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(context).logNonFatalError(e)
        } finally {
            withContext(NonCancellable) {
                camera.release()
                runCatching { FocusTimelapse.finish(context, System.currentTimeMillis()) }
                releaseWakeLock()
            }
        }
    }

    private suspend fun takePhotos(camera: TimelapseCamera, settings: Flow<Settings>, firstInterval: Long) {
        val context = applicationContext
        var interval = firstInterval
        var nextIndex = 0
        var stored = 0
        var failures = 0
        var nextShotAt = SystemClock.elapsedRealtime() + maxOf(interval, FIRST_PHOTO_DELAY_MS)
        while (true) {
            // Photos are scheduled from when the last one was due, so the time a capture takes is not added to the gap.
            val wait = nextShotAt - SystemClock.elapsedRealtime()
            val ended = if (wait > 0) {
                withTimeoutOrNull(wait) { settings.first { !it.isFocusActive() } } != null
            } else {
                !settings.first().isFocusActive()
            }
            if (ended) return
            nextShotAt = maxOf(nextShotAt + interval, SystemClock.elapsedRealtime())
            if (settings.first().isOnBreak()) {
                camera.closeIfIdle()
                continue
            }
            try {
                camera.capture { rotation -> FocusTimelapse.frameFile(context, nextIndex++, rotation) }
                stored++
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Another app may hold the camera for a while. Only the first failure is logged.
                if (failures++ == 0) CrashLogger(context).logNonFatalError(e)
                if (failures >= MAX_FAILURES_IN_A_ROW) return
            }
            if (stored >= FocusTimelapse.MAX_FRAMES) {
                stored = FocusTimelapse.thin(context)
                interval *= 2
            }
            if (interval >= KEEP_OPEN_BELOW_MS) camera.closeIfIdle()
        }
    }

    // The focus screen hands over its surface while visible, so the user can see what is being recorded.
    private suspend fun showPreviewWhileAsked(camera: TimelapseCamera) {
        var loggedFailure = false
        TimelapsePreview.texture.collect { texture ->
            try {
                camera.setPreview(texture)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!loggedFailure) CrashLogger(applicationContext).logNonFatalError(e)
                loggedFailure = true
            }
        }
    }

    private fun firstInterval(settings: Settings): Long {
        val pomodoro = settings.activePomodoroState
        val plannedMs = if (pomodoro.isActive) {
            pomodoro.focusMinutes * pomodoro.totalFocusIntervals * 60_000L
        } else {
            settings.activeManualFocusGroupId.second - System.currentTimeMillis()
        }
        return (plannedMs / FocusTimelapse.MAX_FRAMES).coerceAtLeast(MIN_INTERVAL_MS)
    }

    private fun Settings.isFocusActive() = activeManualFocusGroupId.first != null

    private fun Settings.isOnBreak() = activePomodoroState.isActive && activePomodoroState.phase == PomodoroPhase.BREAK

    // Without it the phone sleeps with the screen off and the photos stop until it wakes.
    private fun acquireWakeLock() {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "curbox:focus_timelapse").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_MAX_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun startForegroundNotification(): Boolean {
        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.focus_timelapse_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val stopIntent = PendingIntent.getService(
            this, 0, Intent(this, FocusTimelapseService::class.java).setAction(ACTION_STOP), flags
        )
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, flags)
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.focus_timelapse_notif_title))
            .setContentText(getString(R.string.focus_timelapse_notif_text))
            .setSmallIcon(R.drawable.icon)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.focus_timelapse_stop), stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            CrashLogger(this).logNonFatalError(e)
            false
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
