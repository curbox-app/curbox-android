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
import kotlinx.coroutines.flow.MutableStateFlow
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
 *
 * It also plays a sample while the user picks a style before focus starts. When focus then starts, the
 * sample simply carries on as the session's music.
 */
class FocusBeatsService : Service() {

    companion object {
        private const val CHANNEL_ID = "focus_beats_channel"
        private const val NOTIFICATION_ID = 2004
        private const val ACTION_STOP = "neth.iecal.curbox.beats.STOP"
        private const val ACTION_END_PREVIEW = "neth.iecal.curbox.beats.END_PREVIEW"
        private const val EXTRA_PREVIEW = "preview"
        private const val EXTRA_FOCUS_STARTING = "focus_starting"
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
        /**
         * The music has nothing above 12 kHz, so it is made at half the usual rate and Android's mixer
         * converts it. This halves the work. The engine's filters are tuned for this rate.
         */
        const val SAMPLE_RATE = 24_000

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
            FocusBeatsStyle.UPBEAT -> R.string.focus_beats_upbeat
            FocusBeatsStyle.NIGHT_DRIVE -> R.string.focus_beats_night
            FocusBeatsStyle.JAZZ -> R.string.focus_beats_jazz
            FocusBeatsStyle.GUITAR -> R.string.focus_beats_guitar
            FocusBeatsStyle.SOFT_PIANO -> R.string.focus_beats_piano
            FocusBeatsStyle.CALM_DRIFT -> R.string.focus_beats_calm
            FocusBeatsStyle.DEEP_SPACE -> R.string.focus_beats_space
            FocusBeatsStyle.CHOIR -> R.string.focus_beats_choir
            FocusBeatsStyle.NORTHERN_LIGHTS -> R.string.focus_beats_lights
            FocusBeatsStyle.SINGING_BOWLS -> R.string.focus_beats_bowls
            FocusBeatsStyle.UNDERWATER -> R.string.focus_beats_underwater
            FocusBeatsStyle.RAIN -> R.string.focus_beats_rain
            FocusBeatsStyle.OCEAN -> R.string.focus_beats_ocean
            FocusBeatsStyle.FOREST -> R.string.focus_beats_forest
            FocusBeatsStyle.FIREPLACE -> R.string.focus_beats_fire
            FocusBeatsStyle.BROWN_NOISE -> R.string.focus_beats_noise
        }

        fun iconOf(style: FocusBeatsStyle): Int = when (style) {
            FocusBeatsStyle.SOFT_BEATS -> R.drawable.ic_beats_headphones
            FocusBeatsStyle.UPBEAT -> R.drawable.ic_beats_bolt
            FocusBeatsStyle.NIGHT_DRIVE -> R.drawable.ic_beats_moon
            FocusBeatsStyle.JAZZ -> R.drawable.ic_beats_coffee
            FocusBeatsStyle.GUITAR -> R.drawable.ic_beats_guitar
            FocusBeatsStyle.SOFT_PIANO -> R.drawable.ic_beats_piano
            FocusBeatsStyle.CALM_DRIFT -> R.drawable.ic_beats_cloud
            FocusBeatsStyle.DEEP_SPACE -> R.drawable.ic_beats_planet
            FocusBeatsStyle.CHOIR -> R.drawable.ic_beats_choir
            FocusBeatsStyle.NORTHERN_LIGHTS -> R.drawable.ic_beats_aurora
            FocusBeatsStyle.SINGING_BOWLS -> R.drawable.ic_beats_bowl
            FocusBeatsStyle.UNDERWATER -> R.drawable.ic_beats_bubbles
            FocusBeatsStyle.RAIN -> R.drawable.ic_water_drop
            FocusBeatsStyle.OCEAN -> R.drawable.ic_waves
            FocusBeatsStyle.FOREST -> R.drawable.ic_beats_tree
            FocusBeatsStyle.FIREPLACE -> R.drawable.ic_beats_flame
            FocusBeatsStyle.BROWN_NOISE -> R.drawable.ic_beats_noise
        }

        fun hintOf(style: FocusBeatsStyle): Int = when (style) {
            FocusBeatsStyle.SOFT_BEATS -> R.string.focus_beats_soft_hint
            FocusBeatsStyle.UPBEAT -> R.string.focus_beats_upbeat_hint
            FocusBeatsStyle.NIGHT_DRIVE -> R.string.focus_beats_night_hint
            FocusBeatsStyle.JAZZ -> R.string.focus_beats_jazz_hint
            FocusBeatsStyle.GUITAR -> R.string.focus_beats_guitar_hint
            FocusBeatsStyle.SOFT_PIANO -> R.string.focus_beats_piano_hint
            FocusBeatsStyle.CALM_DRIFT -> R.string.focus_beats_calm_hint
            FocusBeatsStyle.DEEP_SPACE -> R.string.focus_beats_space_hint
            FocusBeatsStyle.CHOIR -> R.string.focus_beats_choir_hint
            FocusBeatsStyle.NORTHERN_LIGHTS -> R.string.focus_beats_lights_hint
            FocusBeatsStyle.SINGING_BOWLS -> R.string.focus_beats_bowls_hint
            FocusBeatsStyle.UNDERWATER -> R.string.focus_beats_underwater_hint
            FocusBeatsStyle.RAIN -> R.string.focus_beats_rain_hint
            FocusBeatsStyle.OCEAN -> R.string.focus_beats_ocean_hint
            FocusBeatsStyle.FOREST -> R.string.focus_beats_forest_hint
            FocusBeatsStyle.FIREPLACE -> R.string.focus_beats_fire_hint
            FocusBeatsStyle.BROWN_NOISE -> R.string.focus_beats_noise_hint
        }

        /** Plays the chosen beats for the running focus session, when the user turned them on. */
        fun startIfEnabled(context: Context) {
            if (isEnabled(context)) start(context)
        }

        /**
         * Plays the chosen beats, or switches to them when beats already play. Must be called while Curbox is
         * on screen, since Android does not let apps start playing from the background.
         */
        fun start(context: Context) = start(context, preview = false)

        /**
         * Plays the chosen beats before focus starts, so the user can hear what each style sounds like.
         * Must be called while Curbox is on screen. End it with [endPreview].
         */
        fun preview(context: Context) = start(context, preview = true)

        /**
         * Stops the sample. When [focusStarting], it waits a moment for the session, which then keeps the
         * music going without a gap.
         */
        fun endPreview(context: Context, focusStarting: Boolean) {
            if (!running) return
            try {
                context.startService(
                    Intent(context, FocusBeatsService::class.java)
                        .setAction(ACTION_END_PREVIEW)
                        .putExtra(EXTRA_FOCUS_STARTING, focusStarting)
                )
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
            }
        }

        private fun start(context: Context, preview: Boolean) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, FocusBeatsService::class.java).putExtra(EXTRA_PREVIEW, preview)
                )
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

    // The current music is fading out to stop. A start that comes in meanwhile runs once it has.
    @Volatile
    private var ending = false
    private var restartWanted = false

    // True while the user is trying styles before focus starts.
    private val preview = MutableStateFlow(false)
    private var previewEnding: Job? = null

    // Playing a sample rather than a session's music.
    @Volatile
    private var sampling = false

    @Volatile
    private var player: Player? = null
    private val changed = Semaphore(0)
    @Volatile
    private var focusRequest: AudioFocusRequest? = null
    @Volatile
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
            stopPlaying()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPlaying()
                return START_NOT_STICKY
            }
            ACTION_END_PREVIEW -> {
                previewEnding?.cancel()
                if (intent.getBooleanExtra(EXTRA_FOCUS_STARTING, false)) {
                    previewEnding = scope.launch {
                        delay(FOCUS_WAIT_MS)
                        preview.value = false
                    }
                } else {
                    preview.value = false
                }
                return START_NOT_STICKY
            }
        }
        style = chosenStyle(this)
        if (intent?.getBooleanExtra(EXTRA_PREVIEW, false) == true) {
            previewEnding?.cancel()
            preview.value = true
            sampling = true
        }
        val current = following
        if (!startForegroundNotification()) {
            if (current == null || current.isCompleted) stopSelf()
            return START_NOT_STICKY
        }
        changed.release()
        when {
            current == null || current.isCompleted -> follow()
            ending || current.isCancelled -> restartWanted = true
        }
        return START_NOT_STICKY
    }

    /** Fades the music out and stops, whether it plays for a session or as a sample. */
    private fun stopPlaying() {
        previewEnding?.cancel()
        preview.value = false
        restartWanted = false
        val current = following
        if (current != null && !current.isCompleted) current.cancel() else stopSelf()
    }

    private fun follow() {
        running = true
        ending = false
        val job = scope.launch { followFocus() }
        following = job
        job.invokeOnCompletion {
            Handler(Looper.getMainLooper()).post {
                if (following !== job) return@post
                if (restartWanted || preview.value) {
                    restartWanted = false
                    follow()
                } else {
                    stopSelf()
                }
            }
        }
    }

    private suspend fun followFocus() {
        val settings = DataStoreManager(applicationContext).settings
        try {
            val wanted = combine(settings, preview) { current, sample -> current.isFocusRunning() || sample }
            withTimeoutOrNull(FOCUS_WAIT_MS) { wanted.first { it } } ?: return
            interrupted = false
            onBreak = false
            if (!requestAudioFocus()) return
            if (!noisyRegistered) withContext(Dispatchers.Main) { registerNoisyReceiver() }
            player = Player().also { it.start() }
            val ticks = flow {
                while (true) {
                    emit(Unit)
                    delay(CHECK_EVERY_MS)
                }
            }
            combine(settings, preview, ticks) { current, sample, _ -> current to sample }
                .takeWhile { (current, sample) -> current.isFocusRunning() || sample }
                .collect { (current, sample) ->
                    val focusing = current.isFocusRunning()
                    // Focus started while a sample played, so the sample becomes the session's music.
                    if (focusing && sample) preview.value = false
                    val breakNow = focusing && current.activePomodoroState.isActive &&
                        current.activePomodoroState.phase == PomodoroPhase.BREAK
                    if (breakNow != onBreak || sampling != !focusing) {
                        onBreak = breakNow
                        sampling = !focusing
                        changed.release()
                        showNotification()
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLogger(applicationContext).logNonFatalError(e)
        } finally {
            ending = true
            withContext(NonCancellable) {
                player?.let { current ->
                    current.finishing = true
                    changed.release()
                    withContext(Dispatchers.IO) { current.join(FADE_OUT_WAIT_MS) }
                }
                abandonAudioFocus()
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
                    engine.quickFades = sampling
                    if (engine.isSilent) {
                        if (switching && !finishing) {
                            engine = FocusBeatsEngine(style, SAMPLE_RATE)
                            continue
                        }
                        if (audio.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            // Plays out the end of the fade before resting.
                            audio.writeSilence(buffer)
                            audio.pause()
                        }
                        if (finishing) break
                        changed.tryAcquire(1, TimeUnit.SECONDS)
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
                if (!finishing && !stopNow) Handler(Looper.getMainLooper()).post { stopPlaying() }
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

    private fun abandonAudioFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        runCatching { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(request) }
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
            AudioManager.AUDIOFOCUS_LOSS -> stopPlaying()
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
            .setContentTitle(
                getString(
                    when {
                        sampling -> R.string.focus_beats_notif_preview
                        onBreak -> R.string.focus_beats_notif_break
                        else -> R.string.focus_beats_notif_title
                    }
                )
            )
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
        abandonAudioFocus()
        if (noisyRegistered) runCatching { unregisterReceiver(noisyReceiver) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
