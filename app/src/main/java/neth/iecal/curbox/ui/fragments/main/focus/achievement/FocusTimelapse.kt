package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.FocusStatsEntity
import java.io.File
import java.util.Locale

/**
 * The desk photos taken during one focus session, which become the timelapse video.
 * Only the newest session is kept, and it never holds more than [photoLimit] small JPEGs.
 * The video itself is only made when the user shares it.
 */
object FocusTimelapse {
    const val FPS = 24

    /** The video lengths the user can pick, in seconds. */
    val LENGTHS = listOf(5, 10, 15, 30)
    const val DEFAULT_SECONDS = 10
    private const val PREFS = "AppPreferences"
    private const val KEY_SECONDS = "focusTimelapseSeconds"

    fun frameCount(seconds: Int) = FPS * seconds

    /**
     * The most photos kept for a [seconds] long video: one for each of its frames, so a longer video
     * stays just as smooth. Longer sessions drop every second photo instead of growing.
     */
    fun photoLimit(seconds: Int) = frameCount(seconds)

    /** The video length picked before focus or on the last card. The recorder takes enough photos for it. */
    fun chosenSeconds(context: Context): Int =
        prefs(context).getInt(KEY_SECONDS, DEFAULT_SECONDS).takeIf { it in LENGTHS } ?: DEFAULT_SECONDS

    fun saveSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_SECONDS, seconds).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val MIN_FRAMES = 10
    private const val DIR = "focus_timelapse"
    private const val META = "session"
    private const val SAMPLE = "sample"

    // Photos of a session nobody celebrated are useless after this.
    private const val STALE_MS = 12 * 60 * 60 * 1000L
    private const val UNFINISHED_STALE_MS = 24 * 60 * 60 * 1000L
    private const val END_SLACK_MS = 10 * 60 * 1000L

    // The card can appear a moment before the recorder notices the session ended.
    private const val FINISH_WAIT_TRIES = 20
    private const val FINISH_WAIT_STEP_MS = 300L

    /** [timeMs] is when the photo was taken. [isBreak] is what the recorder saw then, used when no focus stats match. */
    data class Frame(val file: File, val index: Int, val rotation: Int, val isBreak: Boolean, val timeMs: Long)

    // A debug sample is not tied to any real session, so it never reads focus stats.
    private data class Meta(val startMs: Long, val endMs: Long, val isSample: Boolean = false)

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
    fun frameFile(context: Context, index: Int, rotation: Int, isBreak: Boolean, timeMs: Long) =
        File(dir(context), String.format(Locale.US, "%06d_%d_%s_%d.jpg", index, rotation, if (isBreak) "b" else "f", timeMs))

    fun frames(context: Context): List<Frame> =
        dir(context).listFiles().orEmpty().mapNotNull { file ->
            val parts = file.name.removeSuffix(".jpg").split('_')
            if (!file.name.endsWith(".jpg") || parts.size != 4) return@mapNotNull null
            val index = parts[0].toIntOrNull() ?: return@mapNotNull null
            val rotation = parts[1].toIntOrNull() ?: return@mapNotNull null
            val time = parts[3].toLongOrNull() ?: return@mapNotNull null
            Frame(file, index, rotation, isBreak = parts[2] == "b", timeMs = time)
        }.sortedBy { it.index }

    /** Deletes every second photo, keeping the first, and returns how many are left. */
    fun thin(context: Context): Int {
        val frames = frames(context)
        frames.filterIndexed { i, _ -> i % 2 == 1 }.forEach { it.file.delete() }
        return (frames.size + 1) / 2
    }

    /** Deletes the photos of a finished session. Keeps them when a new session is already recording. */
    fun clear(context: Context) {
        val dir = dir(context)
        if (readMeta(dir)?.endMs == 0L) return
        dir.deleteRecursively()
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

    /**
     * Debug builds only. Replaces the saved timelapse with a drawn one: a sky that turns from day to night
     * while a sun crosses it. With [withBreaks], some parts are marked as breaks and drawn cooler.
     */
    fun writeDebugSample(context: Context, startMs: Long, endMs: Long, withBreaks: Boolean) {
        begin(context, startMs)
        // Focus, break, focus, break, focus, as counts of photos.
        val runs = if (withBreaks) listOf(35 to false, 15 to true, 35 to false, 15 to true, 20 to false) else listOf(120 to false)
        val total = runs.sumOf { it.first }
        val bitmap = Bitmap.createBitmap(540, 960, Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var index = 0
        for ((count, isBreak) in runs) {
            repeat(count) {
                val t = index.toFloat() / (total - 1)
                val top = blend(0xFFFFB88C.toInt(), 0xFF1B2A4E.toInt(), t)
                val bottom = blend(0xFFDE6262.toInt(), 0xFF0B1220.toInt(), t)
                paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, 960f, top, bottom, android.graphics.Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, 540f, 960f, paint)
                paint.shader = null
                paint.color = if (isBreak) 0xFFBFE8FF.toInt() else 0xFFFFF1C1.toInt()
                val x = 60f + 420f * t
                val y = 640f - 380f * kotlin.math.sin(Math.PI * t).toFloat()
                canvas.drawCircle(x, y, 46f, paint)
                paint.color = 0xFF151515.toInt()
                canvas.drawRect(0f, 780f, 540f, 960f, paint)
                val time = startMs + (endMs - startMs) * index / (total - 1)
                frameFile(context, index, 0, isBreak, time).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                index++
            }
        }
        bitmap.recycle()
        writeMeta(dir(context), Meta(startMs, endMs, isSample = true))
    }

    private fun blend(from: Int, to: Int, t: Float): Int = androidx.core.graphics.ColorUtils.blendARGB(from, to, t)

    private fun readMeta(dir: File): Meta? {
        val parts = runCatching { File(dir, META).readText().trim().split(' ') }.getOrNull() ?: return null
        val start = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val end = parts.getOrNull(1)?.toLongOrNull() ?: return null
        return Meta(start, end, isSample = parts.getOrNull(2) == SAMPLE)
    }

    private fun writeMeta(dir: File, meta: Meta) {
        File(dir, META).writeText("${meta.startMs} ${meta.endMs}" + if (meta.isSample) " $SAMPLE" else "")
    }

    /**
     * The real times of a session: when each focus round ran, and whether the breaks between them
     * were recorded. The video plays through this time, so the clock and the break caption match
     * what really happened rather than how many photos were taken.
     */
    class Timeline(rounds: List<Pair<Long, Long>>, val includesBreaks: Boolean) {
        private val rounds = rounds.filter { it.second > it.first }.sortedBy { it.first }
        private val totalFocus = this.rounds.sumOf { it.second - it.first }

        // The real time the video plays through: from the first round to the last, or only the rounds
        // themselves when breaks were not recorded, so the video does not sit still through them.
        private val spans = if (includesBreaks && this.rounds.isNotEmpty()) {
            listOf(this.rounds.first().first to this.rounds.last().second)
        } else {
            this.rounds
        }
        private val spanTotal = spans.sumOf { it.second - it.first }

        val isUsable get() = spanTotal > 0

        /** The real time at [progress] through the video, from 0 to 1. */
        fun timeAt(progress: Float): Long {
            var left = (spanTotal * progress).toLong()
            for ((start, end) in spans) {
                if (left <= end - start) return start + left
                left -= end - start
            }
            return spans.last().second
        }

        /** How much of the focus time had passed by [time], from 0 to 1. */
        fun focusShare(time: Long): Float {
            if (totalFocus == 0L) return 1f
            val done = rounds.sumOf { (start, end) -> (minOf(time, end) - start).coerceIn(0L, end - start) }
            return done.toFloat() / totalFocus
        }

        fun isBreak(time: Long) = includesBreaks && rounds.none { time >= it.first && time <= it.second }
    }

    /**
     * The timeline for these photos, from the focus stats rows they were taken during.
     * Falls back to the photos' own focus and break marks when no rows match, as with the debug sample.
     */
    suspend fun timelineFor(context: Context, frames: List<Frame>): Timeline = withContext(Dispatchers.IO) {
        val includesBreaks = frames.any { it.isBreak }
        val first = frames.first().timeMs
        val last = frames.last().timeMs
        val isSample = readMeta(dir(context))?.isSample == true
        val rounds = if (isSample) emptyList() else AppDatabase.getInstance(context).focusStatsDao().getAllSessionsFlow().first()
            .filter {
                it.status != FocusStatsEntity.STATUS_RUNNING &&
                    it.startTimeInMillis <= last && it.actualEndTimeInMillis >= first
            }
            .map { it.startTimeInMillis to it.actualEndTimeInMillis }
        if (rounds.isNotEmpty()) return@withContext Timeline(rounds, includesBreaks)

        val fromPhotos = mutableListOf<Pair<Long, Long>>()
        var roundStart: Long? = null
        for (frame in frames) {
            if (!frame.isBreak && roundStart == null) roundStart = frame.timeMs
            if (frame.isBreak && roundStart != null) {
                fromPhotos.add(roundStart to frame.timeMs)
                roundStart = null
            }
        }
        roundStart?.let { fromPhotos.add(it to last) }
        Timeline(fromPhotos, includesBreaks)
    }

    /**
     * Picks the photos for each of the [frameCount] frames of a [seconds] long video by following the session's real time.
     * Between two photos, the earlier one fades into the later, so sparse photos still look smooth,
     * such as when the user makes the video longer than the one the photos were taken for.
     */
    class FramePlayer(private val frames: List<Frame>, private val timeline: Timeline, seconds: Int) {
        val frameCount = frameCount(seconds)

        // The photos and clock finish a little before the video does, so the full time stays on screen at the end.
        private val playShare = 1f - HOLD_SECONDS / seconds
        private val decoder = FrameDecoder()
        private var currentIndex = -1
        private var current: Bitmap? = null
        private var next: Bitmap? = null

        /** [clock] is how much of the focus time has passed at this frame, from 0 to 1. */
        class Shot(val current: Bitmap?, val next: Bitmap?, val blend: Float, val isBreak: Boolean, val clock: Float)

        /** Played in order, this decodes at most one new photo per call. */
        fun shotAt(position: Int): Shot {
            val played = (position.toFloat() / ((frameCount - 1) * playShare)).coerceAtMost(1f)
            if (!timeline.isUsable) {
                val exact = played * (frames.size - 1)
                val index = exact.toInt().coerceAtMost(frames.size - 1)
                load(index)
                val blend = if (next != null) exact - index else 0f
                return Shot(current, next, blend, frames[index].isBreak, played)
            }
            val time = timeline.timeAt(played)
            val index = frames.indexOfLast { it.timeMs <= time }.coerceAtLeast(0)
            load(index)
            val after = frames.getOrNull(index + 1)
            val blend = if (after != null && next != null && after.timeMs > frames[index].timeMs) {
                ((time - frames[index].timeMs).toFloat() / (after.timeMs - frames[index].timeMs)).coerceIn(0f, 1f)
            } else {
                0f
            }
            return Shot(current, next, blend, timeline.isBreak(time), timeline.focusShare(time))
        }

        private fun load(index: Int) {
            if (index == currentIndex) return
            current = if (index == currentIndex + 1 && next != null) next else decoder.decode(frames[index])
            next = frames.getOrNull(index + 1)?.let { decoder.decode(it) }
            currentIndex = index
        }

        private companion object {
            const val HOLD_SECONDS = 1f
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
