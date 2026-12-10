package neth.iecal.curbox.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.PomodoroPhase
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.utils.DataStoreManager

/**
 * Plays focus beats, made live by [FocusBeatsEngine], while a focus session runs. It fades out for Pomodoro
 * breaks and during calls, and stops when focus ends, when another app starts playing, or when headphones
 * are unplugged, so it never suddenly plays out loud.
 */
class FocusBeatsService : Service() {

    companion object {
        private const val CHANNEL_ID = "focus_beats_channel"
        private const val NOTIFICATION_ID = 2004
        private const val ACTION_STOP = "neth.iecal.curbox.beats.STOP"
        private const val PREFS = "AppPreferences"
        private const val KEY_ENABLED = "focusBeatsEnabled"
        private const val KEY_STYLE = "focusBeatsStyle"

        // Covers focus mode being saved a moment after this service starts.
        private const val FOCUS_WAIT_MS = 5_000L
        // Settings are checked this often too, so the music still stops if a finished session is never cleared.
        private const val CHECK_EVERY_MS = 15_000L
        private const val END_GRACE_MS = 30_000L
        private const val FADE_OUT_WAIT_MS = 3_000L
        private const val BLOCK_FRAMES = 2048
        // The music has nothing above 12 kHz, so it is made at half the usual rate and Android's mixer
        // converts it. This halves the work.
        private const val SAMPLE_RATE = 24_000

        @Volatile
        private var running = false

        fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

        fun chosenStyle(context: Context): FocusBeatsStyle =
            prefs(context).getString(KEY_STYLE, null)
                ?.let { name -> FocusBeatsStyle.values().firstOrNull { it.name == name } }
                ?: FocusBeatsStyle.SOFT_BEATS

        fun save(context: Context, enabled: Boolean, style: FocusBeatsStyle) {
            prefs(context).edit()
                .putBoolean(KEY_ENABLED, enabled)
                .putString(KEY_STYLE, style.name)
                .apply()
        }

        fun labelOf(style: FocusBeatsStyle): Int = when (style) {
            FocusBeatsStyle.SOFT_BEATS -> R.string.focus_beats_soft
            FocusBeatsStyle.CALM_DRIFT -> R.string.focus_beats_calm
            FocusBeatsStyle.BROWN_NOISE -> R.string.focus_beats_noise
        }

        /** Plays the chosen beats for the running focus session, when the user turned them on. */
        fun startIfEnabled(context: Context) {
            if (isEnabled(context)) start(context)
        }

        /**
         * Plays the chosen beats, or switches to them when beats already play. Must be called while Curbox is
         * on screen, since Android does not let apps start playing from the background.
         */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, FocusBeatsService::class.java))
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
            }
        }

        /** Fades the music out and stops. */
        fun stop(context: Context) {
            if (!running) return
            try {
                context.startService(Intent(context, FocusBeatsService::class.java).setAction(ACTION_STOP))
            } catch (e: Exception) {
                context.stopService(Intent(context, FocusBeatsService::class.java))
            }
        }

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var following: Job? = null

    @Volatile
    private var player: Player? = null
    private val changed = Semaphore(0)
    private var focusRequest: AudioFocusRequest? = null
    private var noisyRegistered = false

    @Volatile
    private var style = FocusBeatsStyle.SOFT_BEATS

    @Volatile
    private var onBreak = false

    // A call or another app has the speaker for a moment.
    @Volatile
    private var interrupted = false

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    // Headphones were unplugged. Stops at once instead of fading, so nothing plays out loud.
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            player?.stopNow = true
            changed.release()
            following?.cancel()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (following?.isActive == true) following?.cancel() else stopSelf()
            return START_NOT_STICKY
        }
        style = chosenStyle(this)
        if (!startForegroundNotification()) {
            if (following?.isActive != true) stopSelf()
            return START_NOT_STICKY
        }
        changed.release()
        if (following?.isActive != true) {
            running = true
            following = scope.launch { follow() }.also { job ->
                job.invokeOnCompletion { Handler(Looper.getMainLooper()).post { stopSelf() } }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun follow() {
        val settings = DataStoreManager(applicationContext).settings
        try {
            withTimeoutOrNull(FOCUS_WAIT_MS) { settings.first { it.isFocusRunning() } } ?: return
            if (!requestAudioFocus()) return
            withContext(Dispatchers.Main) { registerNoisyReceiver() }
            player = Player().also { it.start() }
            val ticks = flow {
                while (true) {
                    emit(Unit)
                    delay(CHECK_EVERY_MS)
                }
            }
            combine(settings, ticks) { current, _ -> current }
                .takeWhile { it.isFocusRunning() }
                .collect { current ->
                    val breakNow = current.activePomodoroState.isActive &&
                        current.activePomodoroState.phase == PomodoroPhase.BREAK
                    if (breakNow != onBreak) {
                        onBreak = breakNow
                        changed.release()
                        showNotification()
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(applicationContext).logNonFatalError(e)
        } finally {
            withContext(NonCancellable) {
                player?.let { current ->
                    current.finishing = true
                    changed.release()
                    withContext(Dispatchers.IO) { current.join(FADE_OUT_WAIT_MS) }
                }
            }
        }
    }

    private fun Settings.isFocusRunning(): Boolean {
        val (groupId, endTime) = activeManualFocusGroupId
        return groupId != null && endTime + END_GRACE_MS > System.currentTimeMillis()
    }

    /** Streams the engine to the speaker on its own thread, and rests while there is nothing to play. */
    private inner class Player : Thread("FocusBeats") {
        @Volatile
        var finishing = false

        @Volatile
        var stopNow = false

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            var track: AudioTrack? = null
            try {
                val audio = buildTrack(SAMPLE_RATE)
                track = audio
                val buffer = FloatArray(BLOCK_FRAMES * 2)
                var engine = FocusBeatsEngine(style, SAMPLE_RATE)
                while (!stopNow) {
                    val switching = engine.style != style
                    engine.active = !finishing && !onBreak && !interrupted && !switching
                    if (engine.isSilent) {
                        if (audio.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            // Plays out the end of the fade before resting.
                            audio.writeSilence(buffer)
                            audio.pause()
                        }
                        if (finishing) break
                        if (switching) {
                            engine = FocusBeatsEngine(style, SAMPLE_RATE)
                        } else {
                            changed.tryAcquire(1, TimeUnit.SECONDS)
                        }
                        continue
                    }
                    if (audio.playState != AudioTrack.PLAYSTATE_PLAYING) audio.play()
                    engine.render(buffer, BLOCK_FRAMES)
                    if (audio.write(buffer, 0, buffer.size, AudioTrack.WRITE_BLOCKING) < 0) break
                }
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
            } finally {
                track?.let { runCatching { it.release() } }
                // The speaker failed, so the notification should not say beats still play.
                if (!finishing && !stopNow) Handler(Looper.getMainLooper()).post { following?.cancel() }
            }
        }

        private fun AudioTrack.writeSilence(buffer: FloatArray) {
            buffer.fill(0f)
            var frames = bufferSizeInFrames
            while (frames > 0 && !stopNow) {
                val count = minOf(frames, BLOCK_FRAMES)
                if (write(buffer, 0, count * 2, AudioTrack.WRITE_BLOCKING) < 0) return
                frames -= count
            }
        }
    }

    private fun buildTrack(rate: Int): AudioTrack {
        val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBytes, BLOCK_FRAMES * 2 * 4 * 2))
            // Lets Android hand the sound over in large batches, which saves battery.
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
            .build()
    }

    private fun requestAudioFocus(): Boolean {
        val audioManager = getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(::onAudioFocusChange, Handler(Looper.getMainLooper()))
            .build()
        focusRequest = request
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                interrupted = false
                changed.release()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                interrupted = true
                changed.release()
            }
            // The user started something else, so the beats step aside for this session.
            AudioManager.AUDIOFOCUS_LOSS -> following?.cancel()
        }
    }

    private fun registerNoisyReceiver() {
        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        noisyRegistered = true
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val stopIntent = PendingIntent.getService(
            this, 0, Intent(this, FocusBeatsService::class.java).setAction(ACTION_STOP), flags
        )
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, flags)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(if (onBreak) R.string.focus_beats_notif_break else R.string.focus_beats_notif_title))
            .setContentText(getString(labelOf(style)))
            .setSmallIcon(R.drawable.icon)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.focus_beats_stop), stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun showNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun startForegroundNotification(): Boolean {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.focus_beats), NotificationManager.IMPORTANCE_LOW)
        )
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
            true
        } catch (e: Exception) {
            CrashLogger(this).logNonFatalError(e)
            false
        }
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        player?.let {
            it.stopNow = true
            changed.release()
        }
        focusRequest?.let { request ->
            runCatching { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(request) }
        }
        if (noisyRegistered) runCatching { unregisterReceiver(noisyReceiver) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
