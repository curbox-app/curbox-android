package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import neth.iecal.curbox.services.FocusBeatsEngine
import neth.iecal.curbox.services.FocusBeatsService
import neth.iecal.curbox.services.FocusBeatsStyle
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The focus beats under a timelapse video. They are made once ahead of time, so the card's preview
 * and the shared video play exactly the same notes. [pcm] holds 16 bit samples, left and right taking turns.
 */
class TimelapseMusic private constructor(val style: FocusBeatsStyle, val seconds: Int, val pcm: ShortArray) {

    companion object {
        // The engine's filters are tuned for this rate, so the video sounds like the beats played during focus.
        const val SAMPLE_RATE = FocusBeatsService.SAMPLE_RATE
        const val CHANNELS = 2

        private const val BLOCK_FRAMES = 2048

        // Ends softly instead of cutting off when the video loops or stops.
        private const val FADE_OUT_SECONDS = 1.5f

        /** [seed] picks the key, tempo and tune, so the same seed always makes the same music. */
        suspend fun render(style: FocusBeatsStyle, seconds: Int, seed: Long): TimelapseMusic {
            val engine = FocusBeatsEngine(style, SAMPLE_RATE, seed).apply {
                // The usual slow fade in would take up half of a short video.
                quickFades = true
            }
            val total = SAMPLE_RATE * seconds
            val fadeFrames = min(FADE_OUT_SECONDS * SAMPLE_RATE, total / 5f)
            val pcm = ShortArray(total * CHANNELS)
            val block = FloatArray(BLOCK_FRAMES * CHANNELS)
            var done = 0
            while (done < total) {
                currentCoroutineContext().ensureActive()
                val count = min(BLOCK_FRAMES, total - done)
                engine.render(block, count)
                for (i in 0 until count * CHANNELS) {
                    val fade = ((total - done - i / CHANNELS) / fadeFrames).coerceAtMost(1f)
                    pcm[done * CHANNELS + i] = (block[i] * fade * Short.MAX_VALUE).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                }
                done += count
            }
            return TimelapseMusic(style, seconds, pcm)
        }
    }
}

/**
 * Plays [TimelapseMusic] on the card while the user picks it, from the start each time the timelapse loops.
 * It pauses for calls and short sounds, and calls [onSoundTaken] when another app starts playing,
 * so it never takes the sound back by itself. Use it from the main thread only.
 */
class TimelapseMusicPreview(context: Context, private val onSoundTaken: () -> Unit) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener(::onFocusChange, Handler(Looper.getMainLooper()))
        .build()
    private var track: AudioTrack? = null
    private var loaded: TimelapseMusic? = null
    private var hasFocus = false
    private var interrupted = false

    fun playFromStart(music: TimelapseMusic) {
        if (!hasFocus) {
            hasFocus = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) return
        }
        if (interrupted) return
        val current = if (loaded === music) track else load(music)
        current ?: return
        // A static track rewinds only while stopped.
        current.stop()
        current.reloadStaticData()
        current.play()
    }

    fun stop() {
        track?.pause()
        if (hasFocus) audioManager.abandonAudioFocusRequest(focusRequest)
        hasFocus = false
        interrupted = false
    }

    fun release() {
        stop()
        track?.release()
        track = null
        loaded = null
    }

    private fun load(music: TimelapseMusic): AudioTrack? {
        track?.release()
        track = null
        loaded = null
        val bytes = music.pcm.size * 2
        val next = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(TimelapseMusic.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(bytes)
            .build()
        if (next.write(music.pcm, 0, music.pcm.size) < 0) {
            next.release()
            return null
        }
        track = next
        loaded = music
        return next
    }

    private fun onFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> interrupted = false
            AudioManager.AUDIOFOCUS_LOSS -> {
                stop()
                onSoundTaken()
            }
            else -> if (change < 0) {
                interrupted = true
                track?.pause()
            }
        }
    }
}
