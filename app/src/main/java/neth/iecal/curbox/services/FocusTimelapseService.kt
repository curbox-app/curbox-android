package neth.iecal.curbox.services

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.graphics.SurfaceTexture
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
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
 * Runs the timelapse camera or screen recording. Before focus starts the camera only shows on the focus screen,
 * so the user can aim the phone, and it turns itself off soon after nothing shows it.
 * The screen is only recorded once focus runs, because Android asks the user for each recording.
 * Once focus starts it records the timelapse until the session ends. Photos are spaced so the planned session
 * gives one photo for each frame of the video length the user picked, so longer videos stay smooth.
 * If the session runs longer, every second photo is dropped and the gap doubles, so storage stays capped
 * however long the user focuses. Pomodoro breaks are skipped.
 */
class FocusTimelapseService : Service() {

    companion object {
        private const val CHANNEL_ID = "focus_timelapse_channel"
        private const val NOTIFICATION_ID = 2003
        private const val ACTION_STOP = "neth.iecal.curbox.timelapse.STOP"
        private const val EXTRA_FRONT_CAMERA = "front_camera"
        private const val EXTRA_RECORD_BREAKS = "record_breaks"
        private const val EXTRA_VIDEO_SECONDS = "video_seconds"
        private const val EXTRA_SCREEN_CONSENT = "screen_consent"

        // How long the camera waits unseen for focus to start before it turns off.
        // Also covers focus mode being saved a moment after this service starts.
        private const val UNSEEN_STOP_MS = 5_000L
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

        /**
         * Must be called while Curbox is on screen, or Android will not let the service use the camera.
         * [videoSeconds] is the video length the photos are taken for.
         */
        fun start(context: Context, useFrontCamera: Boolean, recordBreaks: Boolean, videoSeconds: Int) {
            if (!canRecord(context)) return
            try {
                val intent = Intent(context, FocusTimelapseService::class.java)
                    .putExtra(EXTRA_FRONT_CAMERA, useFrontCamera)
                    .putExtra(EXTRA_RECORD_BREAKS, recordBreaks)
                    .putExtra(EXTRA_VIDEO_SECONDS, videoSeconds)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
            }
        }

        /** Android's prompt asking the user to let Curbox record the screen. Its answer goes to [startScreen]. */
        fun screenConsentIntent(context: Context): Intent =
            context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()

        /**
         * Records the screen, using [consent], the data the screen recording prompt returned. It can only be used once.
         * Switches over from the camera when that is already recording.
         */
        fun startScreen(context: Context, consent: Intent, recordBreaks: Boolean, videoSeconds: Int) {
            try {
                val intent = Intent(context, FocusTimelapseService::class.java)
                    .putExtra(EXTRA_SCREEN_CONSENT, consent)
                    .putExtra(EXTRA_RECORD_BREAKS, recordBreaks)
                    .putExtra(EXTRA_VIDEO_SECONDS, videoSeconds)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
            }
        }

        /** Keeps the photos taken so far. The card still shows them when the session ends. */
        fun stop(context: Context) {
            context.stopService(Intent(context, FocusTimelapseService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running: Job? = null
    private val source = MutableStateFlow<TimelapseSource?>(null)
    private var latestStartId = 0

    @Volatile
    private var recording = false

    // Can change while recording, from the setup sheet.
    @Volatile
    private var recordBreaks = false

    @Volatile
    private var videoSeconds = FocusTimelapse.DEFAULT_SECONDS
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (running?.isActive == true) running?.cancel() else stopSelf()
            return START_NOT_STICKY
        }
        val consent = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_SCREEN_CONSENT, Intent::class.java) }
        val isRunning = running?.isActive == true
        // Android only hands over the screen once the service runs as a screen recorder.
        if (!startForegroundNotification(screen = consent != null, recording = consent != null || recording)) {
            if (!isRunning) stopSelf()
            return START_NOT_STICKY
        }
        latestStartId = startId
        recordBreaks = intent?.getBooleanExtra(EXTRA_RECORD_BREAKS, false) ?: false
        videoSeconds = intent?.getIntExtra(EXTRA_VIDEO_SECONDS, FocusTimelapse.DEFAULT_SECONDS) ?: FocusTimelapse.DEFAULT_SECONDS
        val useFront = intent?.getBooleanExtra(EXTRA_FRONT_CAMERA, false) ?: false
        val current = source.value
        if (isRunning && consent == null && current is TimelapseCamera) {
            scope.launch { runCatching { current.setFacing(useFront) } }
            return START_NOT_STICKY
        }
        val next = if (consent != null) openScreen(consent) else TimelapseCamera(applicationContext, useFront)
        if (next == null) {
            if (!isRunning) stopSelf()
            return START_NOT_STICKY
        }
        source.value = next
        if (isRunning) {
            // Switching mid session keeps the pictures taken so far.
            current?.let { scope.launch { runCatching { it.release() } } }
            if (recording) updateWakeLock(next)
        } else {
            running = scope.launch { run() }.also { job ->
                // A start that arrived while this run was ending keeps the service alive.
                job.invokeOnCompletion { Handler(Looper.getMainLooper()).post { stopSelf(latestStartId) } }
            }
        }
        return START_NOT_STICKY
    }

    private fun openScreen(consent: Intent): TimelapseScreen? = try {
        val manager = getSystemService(MediaProjectionManager::class.java)
        manager.getMediaProjection(Activity.RESULT_OK, consent)?.let { TimelapseScreen(applicationContext, it) }
    } catch (e: Exception) {
        CrashLogger(this).logNonFatalError(e)
        null
    }

    private suspend fun run() {
        val context = applicationContext
        val settings = DataStoreManager(context).settings
        var began = false
        try {
            coroutineScope {
                val preview = launch { showPreviewWhileAsked() }
                val first = waitForFocus(settings)
                if (first != null) {
                    FocusTimelapse.begin(context, System.currentTimeMillis())
                    began = true
                    recording = true
                    updateWakeLock(source.value)
                    startForegroundNotification(screen = source.value is TimelapseScreen, recording = true)
                    takePhotos(settings, firstInterval(first))
                }
                preview.cancel()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(context).logNonFatalError(e)
        } finally {
            withContext(NonCancellable) {
                recording = false
                source.value?.let { runCatching { it.release() } }
                source.value = null
                if (began) runCatching { FocusTimelapse.finish(context, System.currentTimeMillis()) }
                releaseWakeLock()
            }
        }
    }

    /** Returns the settings once focus starts, or null when nothing has shown the camera for a while. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun waitForFocus(settings: Flow<Settings>): Settings? {
        val focusStarted = settings.filter { it.isFocusActive() }.map<Settings, Settings?> { it }
        val leftUnseen = TimelapsePreview.texture.transformLatest<SurfaceTexture?, Settings?> { texture ->
            if (texture == null) {
                delay(UNSEEN_STOP_MS)
                emit(null)
            }
        }
        return merge(focusStarted, leftUnseen).first()
    }

    private suspend fun takePhotos(settings: Flow<Settings>, firstInterval: Long) {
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
            // Read each time, as the user can switch between the camera and the screen mid session.
            val current = source.value ?: return
            if (current.hasEnded) return
            val onBreak = settings.first().isOnBreak()
            if ((onBreak && !recordBreaks) || !current.canCaptureNow()) {
                current.closeIfIdle()
                continue
            }
            try {
                current.capture { rotation -> FocusTimelapse.frameFile(context, nextIndex++, rotation, onBreak, System.currentTimeMillis()) }
                stored++
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Another app may hold the camera for a while. Only the first failure is logged.
                if (failures++ == 0) CrashLogger(context).logNonFatalError(e)
                if (failures >= MAX_FAILURES_IN_A_ROW) return
            }
            // A loop, since a shorter length picked mid session can leave several times too many.
            while (stored >= FocusTimelapse.photoLimit(videoSeconds)) {
                stored = FocusTimelapse.thin(context)
                interval *= 2
            }
            if (interval >= KEEP_OPEN_BELOW_MS) current.closeIfIdle()
        }
    }

    // The focus screen hands over its surface while visible, so the user can see what is being recorded.
    private suspend fun showPreviewWhileAsked() {
        var loggedFailure = false
        combine(TimelapsePreview.texture, source) { texture, current -> texture to current }.collect { (texture, current) ->
            try {
                (current as? TimelapseCamera)?.setPreview(texture)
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
            val breaks = if (recordBreaks) pomodoro.breakMinutes * (pomodoro.totalFocusIntervals - 1) else 0
            (pomodoro.focusMinutes * pomodoro.totalFocusIntervals + breaks) * 60_000L
        } else {
            settings.activeManualFocusGroupId.second - System.currentTimeMillis()
        }
        return (plannedMs / FocusTimelapse.photoLimit(videoSeconds)).coerceAtLeast(MIN_INTERVAL_MS)
    }

    private fun Settings.isFocusActive() = activeManualFocusGroupId.first != null

    private fun Settings.isOnBreak() = activePomodoroState.isActive && activePomodoroState.phase == PomodoroPhase.BREAK

    // Without it the phone sleeps with the screen off and the photos stop until it wakes.
    // The screen has nothing to record while it is off, so it does not need one.
    private fun updateWakeLock(current: TimelapseSource?) {
        if (current !is TimelapseCamera) {
            releaseWakeLock()
            return
        }
        if (wakeLock?.isHeld == true) return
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

    private fun startForegroundNotification(screen: Boolean, recording: Boolean): Boolean {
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
        val title = if (recording) R.string.focus_timelapse_notif_title else R.string.focus_timelapse_notif_ready
        val text = if (screen) R.string.focus_timelapse_notif_screen_text else R.string.focus_timelapse_notif_text
        val stop = if (screen) R.string.focus_timelapse_stop_screen else R.string.focus_timelapse_stop
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(title))
            .setContentText(getString(text))
            .setSmallIcon(R.drawable.icon)
            .setContentIntent(openIntent)
            .addAction(0, getString(stop), stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        return try {
            if (screen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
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
