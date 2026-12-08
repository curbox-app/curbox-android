package neth.iecal.curbox.ui.views.dots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.core.graphics.PathParser
import neth.iecal.curbox.ui.views.ContributorCloud
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A picture made of dots, measured in cells.
 *
 * Dots are stored along a space filling curve, so dots that sit together in one picture
 * also travel together when it turns into the next one.
 */
internal class DotShape private constructor(
    val xs: FloatArray,
    val ys: FloatArray,
    /** What each dot belongs to. The meaning depends on the shape. */
    val groups: IntArray,
    val width: Float,
    val height: Float
) {
    val count get() = xs.size

    private class Builder(val width: Float, val height: Float) {
        private val dots = ArrayList<FloatArray>()

        fun add(x: Float, y: Float, group: Int = 0) {
            dots += floatArrayOf(x, y, group.toFloat())
        }

        fun build(): DotShape {
            val minX = dots.minOf { it[0] }
            val minY = dots.minOf { it[1] }
            val span = max(dots.maxOf { it[0] } - minX, dots.maxOf { it[1] } - minY)
            val sorted = dots.sortedBy {
                curveIndex(
                    ((it[0] - minX) / span * (CURVE_SIZE - 1)).toInt(),
                    ((it[1] - minY) / span * (CURVE_SIZE - 1)).toInt()
                )
            }
            return DotShape(
                FloatArray(sorted.size) { sorted[it][0] },
                FloatArray(sorted.size) { sorted[it][1] },
                IntArray(sorted.size) { sorted[it][2].toInt() },
                width,
                height
            )
        }

        /** Position along a Hilbert curve. */
        private fun curveIndex(startX: Int, startY: Int): Int {
            var x = startX
            var y = startY
            var index = 0
            var step = CURVE_SIZE / 2
            while (step > 0) {
                val right = if (x and step > 0) 1 else 0
                val down = if (y and step > 0) 1 else 0
                index += step * step * ((3 * right) xor down)
                if (down == 0) {
                    if (right == 1) {
                        x = CURVE_SIZE - 1 - x
                        y = CURVE_SIZE - 1 - y
                    }
                    val swap = x
                    x = y
                    y = swap
                }
                step /= 2
            }
            return index
        }
    }

    companion object {
        private const val CURVE_SIZE = 256

        const val WEEKS = 52
        private const val WEEK_COLUMNS = 8
        private const val WEEK_DOTS = 8
        private const val WEEK_PITCH = 11

        const val PHONE_FRAME = 0
        const val PHONE_FEED = 1
        const val FEED_TOP = 3
        const val FEED_VISIBLE_ROWS = 98
        const val FEED_ROWS = 124

        const val KEY_COUNT = 3
        const val KEY_RING = KEY_COUNT
        const val KEY_RING_RADIUS = 20f
        const val KEY_LENGTH = 74f

        /** The hole sits below the ring, so the ring does not cut through it. */
        private const val KEY_HEAD_Y = 28f

        const val STEMS = 0

        /** The tulips of [bouquet] in the order they open: center x, center y, half width, half height. */
        private val TULIPS = arrayOf(
            floatArrayOf(30.5f, 13.5f, 15f, 15f),
            floatArrayOf(61.5f, 15f, 15f, 14f),
            floatArrayOf(11f, 34.5f, 13f, 13f),
            floatArrayOf(87f, 29f, 12f, 13.5f)
        )

        /** The dots a braille character is made of, in the order of its bits. */
        private val BRAILLE_X = intArrayOf(0, 0, 0, 1, 1, 1, 0, 1)
        private val BRAILLE_Y = intArrayOf(0, 1, 2, 0, 1, 2, 3, 3)

        /** The app's ASCII art uses braille characters, and each one is a small grid of dots. */
        fun fromBraille(art: String, groupAt: (Float, Float) -> Int = { _, _ -> 0 }): DotShape {
            val xs = ArrayList<Int>()
            val ys = ArrayList<Int>()
            art.lines().forEachIndexed { row, line ->
                line.forEachIndexed { column, char ->
                    val bits = char.code - 0x2800
                    if (bits in 1..255) {
                        for (bit in 0 until 8) {
                            if (bits shr bit and 1 == 1) {
                                xs += column * 2 + BRAILLE_X[bit]
                                ys += row * 4 + BRAILLE_Y[bit]
                            }
                        }
                    }
                }
            }
            // The art file could not be read. One dot keeps the rest of the stage working.
            if (xs.isEmpty()) {
                xs += 0
                ys += 0
            }
            val left = xs.min()
            val top = ys.min()
            val builder = Builder((xs.max() - left + 1).toFloat(), (ys.max() - top + 1).toFloat())
            for (i in xs.indices) {
                val x = (xs[i] - left).toFloat()
                val y = (ys[i] - top).toFloat()
                builder.add(x, y, groupAt(x, y))
            }
            return builder.build()
        }

        /** A bunch of tulips. Group [STEMS] holds everything but the flowers, which count up from 1. */
        fun bouquet(art: String): DotShape =
            // Plain spaces at the start of the file would push its first line out of place.
            fromBraille(art.replace(" ", "")) { x, y ->
                TULIPS.indexOfFirst { abs(x - it[0]) < it[2] && abs(y - it[1]) < it[3] } + 1
            }

        /** Where a tulip sits on its stem. */
        fun tulipBaseX(group: Int) = TULIPS[group - 1][0]
        fun tulipBaseY(group: Int) = TULIPS[group - 1][1] + TULIPS[group - 1][3]

        /** A block for every week of the year. See [weekOf] and [isWeekCorner]. */
        fun year(): DotShape {
            val rows = (WEEKS + WEEK_COLUMNS - 1) / WEEK_COLUMNS
            val gap = WEEK_PITCH - WEEK_DOTS
            val builder = Builder(
                (WEEK_COLUMNS * WEEK_PITCH - gap).toFloat(),
                (rows * WEEK_PITCH - gap).toFloat()
            )
            for (week in 0 until WEEKS) {
                for (row in 0 until WEEK_DOTS) {
                    for (column in 0 until WEEK_DOTS) {
                        val corner = row % (WEEK_DOTS - 1) == 0 && column % (WEEK_DOTS - 1) == 0
                        builder.add(
                            (week % WEEK_COLUMNS * WEEK_PITCH + column).toFloat(),
                            (week / WEEK_COLUMNS * WEEK_PITCH + row).toFloat(),
                            week * 2 + if (corner) 1 else 0
                        )
                    }
                }
            }
            return builder.build()
        }

        fun weekOf(group: Int) = group / 2

        /** Corners stay behind when a week is lost, so the hole it leaves can still be counted. */
        fun isWeekCorner(group: Int) = group % 2 == 1

        /**
         * A phone showing a feed. Feed rows run past the bottom of the screen and repeat
         * every [FEED_ROWS], so the feed never ends.
         */
        fun phone(): DotShape {
            val width = 56
            val height = FEED_VISIBLE_ROWS + FEED_TOP * 2
            val builder = Builder(width.toFloat(), height.toFloat())
            for (y in 0 until height) {
                for (x in 0 until width) {
                    if (insideRounded(x, y, 0, 0, width, height, 9) &&
                        !insideRounded(x, y, 2, 2, width - 2, height - 2, 7)
                    ) {
                        builder.add(x.toFloat(), y.toFloat(), PHONE_FRAME)
                    }
                }
            }
            val left = 5
            for (y in 0 until FEED_ROWS) {
                for (x in 0 until width - left * 2) {
                    if (isFeedDot(x, y)) builder.add((x + left).toFloat(), y.toFloat(), PHONE_FEED)
                }
            }
            return builder.build()
        }

        private fun isFeedDot(x: Int, y: Int): Boolean {
            val post = y / (FEED_ROWS / 2)
            val row = y % (FEED_ROWS / 2)
            return when (row) {
                in 0..6 -> hypot(x - 3f, row - 3f) < 3.6f ||
                    (row in 1..2 && x in 11..(if (post == 0) 29 else 24)) ||
                    (row in 4..5 && x in 11..(if (post == 0) 20 else 32))
                in 10..43 -> {
                    val inner = row - 10
                    val edge = !insideRounded(x, inner, 1, 1, 45, 33, 3)
                    val icon = if (post == 0) isPlayIcon(x - 23f, inner - 16.5f) else isHeartIcon(x - 22.5f, inner - 15f)
                    insideRounded(x, inner, 0, 0, 46, 34, 4) && (edge || icon || (x + inner) % 2 == 0 && inner % 2 == 0)
                }
                in 47..48 -> x in 0..(if (post == 0) 36 else 28)
                in 51..52 -> x in 0..(if (post == 0) 22 else 40)
                else -> false
            }
        }

        private fun isPlayIcon(x: Float, y: Float) = x > -6f && abs(y) < (8f - x) * 0.6f

        private fun isHeartIcon(x: Float, y: Float): Boolean {
            val nx = x / 8f
            val ny = -y / 8f + 0.1f
            val curve = nx * nx + ny * ny - 1f
            return curve * curve * curve - nx * nx * ny * ny * ny < 0f
        }

        private fun insideRounded(x: Int, y: Int, left: Int, top: Int, right: Int, bottom: Int, radius: Int): Boolean {
            if (x < left || y < top || x >= right || y >= bottom) return false
            val dx = max(left + radius - 0.5f - x, x - (right - radius - 0.5f))
            val dy = max(top + radius - 0.5f - y, y - (bottom - radius - 0.5f))
            return dx <= 0f || dy <= 0f || hypot(dx, dy) < radius
        }

        /**
         * A key ring with one key for each permission.
         *
         * Every dot is stored relative to the center of the ring, with its key pointing
         * straight down. The stage turns each key to its place, so keys can swing.
         */
        fun keys(): DotShape {
            val builder = Builder(KEY_LENGTH * 1.85f, KEY_RING_RADIUS + KEY_LENGTH)
            val reach = KEY_RING_RADIUS.toInt() + 2
            for (y in -reach..reach) {
                for (x in -reach..reach) {
                    val distance = hypot(x.toFloat(), y.toFloat())
                    if (abs(distance - KEY_RING_RADIUS) < 1.2f) builder.add(x.toFloat(), y.toFloat(), KEY_RING)
                }
            }
            for (key in 0 until KEY_COUNT) {
                for (y in 10..KEY_LENGTH.toInt()) {
                    for (column in -12..11) {
                        val x = column + 0.5f
                        if (isKeyDot(key, x, y.toFloat())) builder.add(x, y.toFloat(), key)
                    }
                }
            }
            return builder.build()
        }

        private fun isKeyDot(key: Int, x: Float, y: Float): Boolean {
            val dy = y - KEY_HEAD_Y
            if (hypot(x, dy) < 5.2f) return false
            val head = when (key) {
                0 -> hypot(x, dy) < 11f
                1 -> max(abs(x), abs(dy)) < 10f && abs(x) + abs(dy) < 17f
                else -> abs(x) < 9.6f && abs(x) * 0.5f + abs(dy) * 0.87f < 9.8f
            }
            val teeth = when (key) {
                0 -> (y in 60f..63f && x < 7f) || (y in 68f..71f && x < 9f)
                1 -> (y in 57f..60f && x < 8f) || (y in 63f..65f && x < 6f) || (y in 68f..71f && x < 8f)
                else -> y in 60f..71f && x < 8f && !(y in 64f..66f && x > 4f)
            }
            return head || (y > KEY_HEAD_Y && abs(x) < 2f) || (teeth && x > 0f)
        }

        fun logo(): DotShape {
            val size = 88
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(size / 800f, size / 800f)
            val paint = Paint().apply {
                color = Color.BLACK
                style = Paint.Style.STROKE
                strokeWidth = ContributorCloud.LOGO_STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            canvas.drawPath(PathParser.createPathFromPathData(ContributorCloud.LOGO_PATH), paint)
            paint.style = Paint.Style.FILL
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            canvas.drawRect(ContributorCloud.LOGO_GAP, paint)

            val pixels = IntArray(size * size)
            bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
            bitmap.recycle()
            val builder = Builder(size.toFloat(), size.toFloat())
            pixels.forEachIndexed { index, pixel ->
                if (Color.alpha(pixel) > 127) builder.add((index % size).toFloat(), (index / size).toFloat())
            }
            return builder.build()
        }

        // The pictures of DotIdeaView. They are measured from their center.
        const val MAIN = 0
        const val DETAIL = 1
        const val GROUND = 2
        const val HORIZON = 8f
        private const val IDEA_REACH = 24

        /** Keeps the spots of a grid that [groupAt] gives a group. */
        private fun idea(groupAt: (Float, Float) -> Int?): DotShape {
            val size = IDEA_REACH * 2f + 1f
            val builder = Builder(size, size)
            for (row in -IDEA_REACH..IDEA_REACH) {
                for (column in -IDEA_REACH..IDEA_REACH) {
                    val x = column.toFloat()
                    val y = row.toFloat()
                    groupAt(x, y)?.let { builder.add(x, y, it) }
                }
            }
            return builder.build()
        }

        fun dial(): DotShape {
            val size = IDEA_REACH * 2f + 1f
            val builder = Builder(size, size)
            for (ring in 0 until 6) {
                val radius = 15f + ring * 1.3f
                val dots = (2 * PI * radius / 1.3).toInt()
                for (dot in 0 until dots) {
                    val angle = 2 * PI * dot / dots
                    builder.add((sin(angle) * radius).toFloat(), (-cos(angle) * radius).toFloat())
                }
            }
            return builder.build()
        }

        fun disc() = idea { x, y -> if (hypot(x, y) <= 19.5f) MAIN else null }

        fun moon() = idea { x, y ->
            when {
                hypot(x, y) <= 20.5f && hypot(x - 9f, y + 7f) > 17f -> MAIN
                isStar(x - 9f, y + 10f, 4f) || isStar(x - 17f, y - 3f, 2f) || isStar(x - 3f, y, 1f) -> DETAIL
                else -> null
            }
        }

        private fun isStar(x: Float, y: Float, reach: Float) =
            (x == 0f && abs(y) <= reach) || (y == 0f && abs(x) <= reach) || (reach > 2f && abs(x) + abs(y) <= 2f)

        fun sunrise() = idea { x, y ->
            val fromSun = hypot(x, y - HORIZON)
            val turn = atan2(HORIZON - y, x) / PI.toFloat() * 6f
            when {
                y > HORIZON -> if ((y == 11f && abs(x) <= 22f) || (y == 14f && abs(x) <= 14f) ||
                    (y == 17f && abs(x) <= 6f)
                ) GROUND else null
                fromSun <= 11.5f -> MAIN
                // Seven rays, each about two dots wide.
                fromSun in 15f..22f && abs(turn - turn.roundToInt()) * fromSun * PI / 6 <= 1.05 -> DETAIL
                else -> null
            }
        }

        fun pause() = idea { x, y ->
            val cornerX = max(0f, abs(abs(x) - 9f) - 1.5f)
            val cornerY = max(0f, abs(y) - 14.5f)
            if (hypot(cornerX, cornerY) <= 3.6f) MAIN else null
        }

        fun lock() = idea { x, y ->
            val cornerX = max(0f, abs(x) - 11f)
            val cornerY = max(0f, abs(y - 8f) - 7f)
            val shackle = if (y < -8f) hypot(x, y + 8f) else abs(x)
            when {
                hypot(cornerX, cornerY) <= 4f -> if (hypot(x, y - 8f) <= 3f) null else MAIN
                y < -3f && shackle in 7f..10.5f -> DETAIL
                else -> null
            }
        }

        fun bell() = idea { x, y ->
            val halfWidth = when {
                y < -19f || y > 11f -> -1f
                y < -16f -> 1f
                y < -4f -> sqrt(max(0f, 12.5f * 12.5f - (y + 4f) * (y + 4f)))
                y < 5f -> 12.5f
                else -> 12.5f + (y - 4f) * 0.8f
            }
            when {
                abs(x) <= halfWidth -> MAIN
                y >= 13f && hypot(x, y - 13f) <= 4.5f -> DETAIL
                else -> null
            }
        }

        fun check() = idea { x, y ->
            val toCorner = fromLine(x, y, -16f, 1f, -5f, 12f)
            val toTip = fromLine(x, y, -5f, 12f, 16f, -11f)
            if (minOf(toCorner, toTip) <= 3.4f) MAIN else null
        }

        private fun fromLine(x: Float, y: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
            val dx = x2 - x1
            val dy = y2 - y1
            val along = (((x - x1) * dx + (y - y1) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
            return hypot(x - x1 - along * dx, y - y1 - along * dy)
        }
    }
}
