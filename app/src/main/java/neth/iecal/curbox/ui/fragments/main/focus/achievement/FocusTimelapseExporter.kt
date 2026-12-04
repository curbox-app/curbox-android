package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * Turns the timelapse photos into a 10 second video in the card's size with the card drawn on top.
 * Frames are decoded, drawn, and encoded one at a time, so memory stays flat however many photos there are.
 */
object FocusTimelapseExporter {
    private const val BIT_RATE = 3_000_000
    private const val I_FRAME_INTERVAL_SECONDS = 1
    private const val DRAIN_TIMEOUT_US = 10_000L
    private const val MAX_EMPTY_DRAINS_AT_END = 200

    /**
     * [card] must not be on screen, because it is drawn from a background thread.
     * [onProgress] gets how much is done, from 0 to 1, after each frame, on that same thread.
     */
    suspend fun export(
        card: FocusAchievementCardView,
        frames: List<FocusTimelapse.Frame>,
        timeline: FocusTimelapse.Timeline,
        target: File,
        onProgress: (Float) -> Unit = {}
    ) {
        require(frames.isNotEmpty())
        // Each size is a multiple of 16 pixels, which every phone's video encoder accepts.
        val width = card.format.videoWidth
        val height = card.format.videoHeight
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FocusTimelapse.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SECONDS)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var surface: Surface? = null
        var muxer: MediaMuxer? = null
        val output = Output()
        val player = FocusTimelapse.FramePlayer(frames, timeline)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val scale = width / FocusAchievementCardView.W
            for (i in 0 until FocusTimelapse.OUTPUT_FRAMES) {
                currentCoroutineContext().ensureActive()
                card.showShot(player.shotAt(i))
                val canvas = surface.lockHardwareCanvas()
                try {
                    canvas.scale(scale, scale)
                    card.drawStory(canvas)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                drain(codec, muxer, output, endOfStream = false)
                onProgress((i + 1).toFloat() / FocusTimelapse.OUTPUT_FRAMES)
            }
            codec.signalEndOfInputStream()
            drain(codec, muxer, output, endOfStream = true)
        } finally {
            card.clearFrames()
            runCatching { codec.stop() }
            codec.release()
            surface?.release()
            if (output.started) runCatching { muxer?.stop() }
            muxer?.release()
        }
    }

    private class Output {
        var track = -1
        var started = false
        var written = 0
    }

    private fun drain(codec: MediaCodec, muxer: MediaMuxer, output: Output, endOfStream: Boolean) {
        val info = MediaCodec.BufferInfo()
        var emptyDrains = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (endOfStream) DRAIN_TIMEOUT_US else 0L)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++emptyDrains > MAX_EMPTY_DRAINS_AT_END) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    output.track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    output.started = true
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && !isConfig && info.size > 0 && output.started) {
                        // Canvas frames carry the wall clock time, so each frame gets its slot in the 10 seconds instead.
                        info.presentationTimeUs = output.written * 1_000_000L / FocusTimelapse.FPS
                        output.written++
                        muxer.writeSampleData(output.track, buffer, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }
}
