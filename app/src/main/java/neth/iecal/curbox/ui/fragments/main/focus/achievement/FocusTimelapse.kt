package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * The desk photos taken during one focus session, which become the 10 second timelapse.
 * Only the newest session is kept, and it never holds more than [MAX_FRAMES] small JPEGs.
 * The video itself is only made when the user shares it.
 */
object FocusTimelapse {
    const val FPS = 24
    private const val VIDEO_SECONDS = 10
    const val OUTPUT_FRAMES = FPS * VIDEO_SECONDS

    /** One photo per video frame. Longer sessions drop every second photo instead of growing. */
    const val MAX_FRAMES = OUTPUT_FRAMES

    private const val MIN_FRAMES = 10
    private const val DIR = "focus_timelapse"
    private const val META = "session"

    // Photos of a session nobody celebrated are useless after this.
    private const val STALE_MS = 12 * 60 * 60 * 1000L
    private const val UNFINISHED_STALE_MS = 24 * 60 * 60 * 1000L
    private const val END_SLACK_MS = 10 * 60 * 1000L

    // The card can appear a moment before the recorder notices the session ended.
    private const val FINISH_WAIT_TRIES = 20
    private const val FINISH_WAIT_STEP_MS = 300L

    data class Frame(val file: File, val index: Int, val rotation: Int)

    private data class Meta(val startMs: Long, val endMs: Long)

    private fun dir(context: Context) = File(context.filesDir, DIR)

    fun begin(context: Context, startMs: Long) {
        val dir = dir(context)
        dir.deleteRecursively()
        dir.mkdirs()
        writeMeta(dir, Meta(startMs, 0L))
    }

    fun finish(context: Context, endMs: Long) {
        val dir = dir(context)
        val meta = readMeta(dir) ?: return
        writeMeta(dir, meta.copy(endMs = endMs))
    }

    /** [rotation] is how far the photo must turn clockwise to stand upright. */
    fun frameFile(context: Context, index: Int, rotation: Int) =
        File(dir(context), String.format(Locale.US, "%06d_%d.jpg", index, rotation))

    fun frames(context: Context): List<Frame> =
        dir(context).listFiles().orEmpty().mapNotNull { file ->
            val parts = file.name.removeSuffix(".jpg").split('_')
            if (!file.name.endsWith(".jpg") || parts.size != 2) return@mapNotNull null
            val index = parts[0].toIntOrNull() ?: return@mapNotNull null
            val rotation = parts[1].toIntOrNull() ?: return@mapNotNull null
            Frame(file, index, rotation)
        }.sortedBy { it.index }

    /** Deletes every second photo, keeping the first, and returns how many are left. */
    fun thin(context: Context): Int {
        val frames = frames(context)
        frames.filterIndexed { i, _ -> i % 2 == 1 }.forEach { it.file.delete() }
        return (frames.size + 1) / 2
    }

    fun clear(context: Context) {
        dir(context).deleteRecursively()
    }

    fun deleteStale(context: Context, now: Long) {
        val dir = dir(context)
        if (!dir.exists()) return
        val meta = readMeta(dir)
        val stale = when {
            meta == null -> true
            meta.endMs == 0L -> now - meta.startMs > UNFINISHED_STALE_MS
            else -> now - meta.endMs > STALE_MS
        }
        if (stale) dir.deleteRecursively()
    }

    /** The photos recorded during [achievement], or null when that session had no timelapse. */
    suspend fun awaitFor(context: Context, achievement: FocusAchievement): List<Frame>? = withContext(Dispatchers.IO) {
        val dir = dir(context)
        repeat(FINISH_WAIT_TRIES) {
            val meta = readMeta(dir) ?: return@withContext null
            if (meta.startMs > achievement.endMs) return@withContext null
            if (meta.endMs != 0L) {
                val matches = meta.endMs >= achievement.endMs - achievement.focusMs &&
                    meta.endMs <= achievement.endMs + END_SLACK_MS
                return@withContext frames(context).takeIf { matches && it.size >= MIN_FRAMES }
            }
            delay(FINISH_WAIT_STEP_MS)
        }
        null
    }

    private fun readMeta(dir: File): Meta? {
        val parts = runCatching { File(dir, META).readText().trim().split(' ') }.getOrNull() ?: return null
        val start = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val end = parts.getOrNull(1)?.toLongOrNull() ?: return null
        return Meta(start, end)
    }

    private fun writeMeta(dir: File, meta: Meta) {
        File(dir, META).writeText("${meta.startMs} ${meta.endMs}")
    }

    /**
     * Picks the photos for each of the [OUTPUT_FRAMES] video frames. When there are fewer photos than
     * frames, each photo fades into the next instead of jumping, so short sessions still look smooth.
     */
    class FramePlayer(private val frames: List<Frame>) {
        private val decoder = FrameDecoder()
        private var currentIndex = -1
        private var current: Bitmap? = null
        private var next: Bitmap? = null

        class Shot(val current: Bitmap?, val next: Bitmap?, val blend: Float)

        /** Played in order, this decodes at most one new photo per call. */
        fun shotAt(position: Int): Shot {
            val exact = position.toFloat() * frames.size / OUTPUT_FRAMES
            val index = exact.toInt().coerceAtMost(frames.size - 1)
            if (index != currentIndex) {
                current = if (index == currentIndex + 1 && next != null) next else decoder.decode(frames[index])
                next = frames.getOrNull(index + 1)?.let { decoder.decode(it) }
                currentIndex = index
            }
            val blend = if (next != null) exact - index else 0f
            return Shot(current, next, blend)
        }
    }

    /**
     * Decodes photos upright into a few reused bitmaps, so playing or exporting
     * hundreds of frames does not allocate a new bitmap for each one.
     * A returned bitmap stays valid until [SLOTS] more frames are decoded.
     */
    class FrameDecoder {
        private val raw = arrayOfNulls<Bitmap>(SLOTS)
        private val upright = arrayOfNulls<Bitmap>(SLOTS)
        private var slot = 0
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val matrix = Matrix()

        fun decode(frame: Frame): Bitmap? {
            slot = (slot + 1) % SLOTS
            val bitmap = decodeInto(frame.file, raw[slot]) ?: return null
            raw[slot] = bitmap
            if (frame.rotation % 360 == 0) return bitmap

            val sideways = frame.rotation % 180 != 0
            val width = if (sideways) bitmap.height else bitmap.width
            val height = if (sideways) bitmap.width else bitmap.height
            val target = upright[slot]?.takeIf { it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).also { upright[slot] = it }
            matrix.reset()
            matrix.postRotate(frame.rotation.toFloat(), bitmap.width / 2f, bitmap.height / 2f)
            matrix.postTranslate((width - bitmap.width) / 2f, (height - bitmap.height) / 2f)
            Canvas(target).drawBitmap(bitmap, matrix, paint)
            return target
        }

        private fun decodeInto(file: File, reuse: Bitmap?): Bitmap? {
            // RGB_565 halves the memory of each frame. Photos have no transparency to lose.
            val options = BitmapFactory.Options().apply {
                inMutable = true
                inPreferredConfig = Bitmap.Config.RGB_565
                inBitmap = reuse
            }
            return try {
                BitmapFactory.decodeFile(file.path, options)
            } catch (e: IllegalArgumentException) {
                // The reused bitmap did not fit this photo.
                options.inBitmap = null
                BitmapFactory.decodeFile(file.path, options)
            }
        }

        private companion object {
            // The screen may still show the two photos before the two just decoded.
            const val SLOTS = 4
        }
    }
}
