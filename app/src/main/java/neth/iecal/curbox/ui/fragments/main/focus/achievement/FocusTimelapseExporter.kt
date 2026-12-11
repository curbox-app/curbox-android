package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns the timelapse photos into a video in the card's size with the card drawn on top, and music under it when picked.
 * Frames are decoded, drawn, and encoded one at a time, so memory stays flat however many photos there are.
 */
object FocusTimelapseExporter {
    private const val BIT_RATE = 3_000_000
    private const val AUDIO_BIT_RATE = 128_000
    private const val I_FRAME_INTERVAL_SECONDS = 1
    private const val DRAIN_TIMEOUT_US = 10_000L
    // Gives up after this many empty waits in a row. A slow encoder still has time for every frame it holds.
    private const val MAX_EMPTY_DRAINS_AT_END = 200

    /**
     * Makes a [seconds] long video, with [music] when it is not null. It must be just as long.
     * [card] must not be on screen, because it is drawn from a background thread.
     * [onProgress] gets how much is done, from 0 to 1, after each frame, on that same thread.
     */
    suspend fun export(
        card: FocusAchievementCardView,
        frames: List<FocusTimelapse.Frame>,
        timeline: FocusTimelapse.Timeline,
        seconds: Int,
        music: TimelapseMusic?,
        target: File,
        onProgress: (Float) -> Unit = {}
    ) {
        require(frames.isNotEmpty())
        require(music == null || music.seconds == seconds)
        // The music is small, so it is encoded first and waits in memory until the video's track can start.
        val audio = music?.let { encodeMusic(it) }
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
        val output = Output(audio)
        val player = FocusTimelapse.FramePlayer(frames, timeline, seconds)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val scale = width / FocusAchievementCardView.W
            for (i in 0 until player.frameCount) {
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
                onProgress((i + 1).toFloat() / player.frameCount)
            }
            codec.signalEndOfInputStream()
            drain(codec, muxer, output, endOfStream = true)
            if (output.started) writeAudio(muxer, output, untilUs = Long.MAX_VALUE)
        } finally {
            card.clearFrames()
            runCatching { codec.stop() }
            codec.release()
            surface?.release()
            if (output.started) runCatching { muxer?.stop() }
            muxer?.release()
        }
    }

    private class Output(val audio: EncodedAudio?) {
        var track = -1
        var audioTrack = -1
        var started = false
        var written = 0
        var audioWritten = 0
    }

    private class EncodedAudio(val format: MediaFormat, val samples: List<AudioSample>)

    private class AudioSample(val data: ByteArray, val timeUs: Long, val flags: Int)

    private fun drain(codec: MediaCodec, muxer: MediaMuxer, output: Output, endOfStream: Boolean) {
        val info = MediaCodec.BufferInfo()
        var emptyDrains = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (endOfStream) DRAIN_TIMEOUT_US else 0L)
            if (index != MediaCodec.INFO_TRY_AGAIN_LATER) emptyDrains = 0
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++emptyDrains > MAX_EMPTY_DRAINS_AT_END) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    output.track = muxer.addTrack(codec.outputFormat)
                    output.audio?.let { output.audioTrack = muxer.addTrack(it.format) }
                    muxer.start()
                    output.started = true
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && !isConfig && info.size > 0 && output.started) {
                        // Canvas frames carry the wall clock time, so each frame gets its slot in the video instead.
                        info.presentationTimeUs = output.written * 1_000_000L / FocusTimelapse.FPS
                        output.written++
                        // The music goes in alongside the frames, so players do not have to jump around the file.
                        writeAudio(muxer, output, untilUs = info.presentationTimeUs)
                        muxer.writeSampleData(output.track, buffer, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private fun writeAudio(muxer: MediaMuxer, output: Output, untilUs: Long) {
        val audio = output.audio ?: return
        val info = MediaCodec.BufferInfo()
        while (output.audioWritten < audio.samples.size) {
            val sample = audio.samples[output.audioWritten]
            if (sample.timeUs > untilUs) return
            info.set(0, sample.data.size, sample.timeUs, sample.flags)
            muxer.writeSampleData(output.audioTrack, ByteBuffer.wrap(sample.data), info)
            output.audioWritten++
        }
    }

    private suspend fun encodeMusic(music: TimelapseMusic): EncodedAudio {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC, TimelapseMusic.SAMPLE_RATE, TimelapseMusic.CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BIT_RATE)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val samples = ArrayList<AudioSample>()
        var outputFormat: MediaFormat? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val pcm = music.pcm
            val info = MediaCodec.BufferInfo()
            var fed = 0
            var inputDone = false
            var emptyDrains = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(DRAIN_TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index) ?: error("No input buffer")
                        buffer.clear()
                        // Whole frames only, so left and right never swap.
                        val room = buffer.remaining() / 2 / TimelapseMusic.CHANNELS * TimelapseMusic.CHANNELS
                        val count = minOf(room, pcm.size - fed)
                        buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, fed, count)
                        val timeUs = (fed / TimelapseMusic.CHANNELS) * 1_000_000L / TimelapseMusic.SAMPLE_RATE
                        fed += count
                        inputDone = count == 0
                        val flags = if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                        codec.queueInputBuffer(index, 0, count * 2, timeUs, flags)
                    }
                }
                val index = codec.dequeueOutputBuffer(info, DRAIN_TIMEOUT_US)
                if (index != MediaCodec.INFO_TRY_AGAIN_LATER) emptyDrains = 0
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone && ++emptyDrains > MAX_EMPTY_DRAINS_AT_END) break
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                    index >= 0 -> {
                        val buffer = codec.getOutputBuffer(index)
                        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && !isConfig && info.size > 0) {
                            val data = ByteArray(info.size)
                            buffer.position(info.offset)
                            buffer.get(data)
                            val flags = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                            samples.add(AudioSample(data, info.presentationTimeUs, flags))
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return EncodedAudio(outputFormat ?: error("The music could not be encoded"), samples)
    }
}
