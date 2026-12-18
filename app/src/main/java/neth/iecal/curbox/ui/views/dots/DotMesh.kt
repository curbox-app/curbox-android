package neth.iecal.curbox.ui.views.dots

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build

/**
 * Draws thousands of dots at once.
 *
 * Where it is known to be safe, every dot is a small square with a picture of a circle on it,
 * and all the squares are drawn in one go. Mali graphics drivers on MediaTek phones crash the
 * app on that, so every other phone draws real circles, one call for each color. Those take
 * the graphics side about ten times as long, but nothing else is safe on every phone.
 */
internal class DotMesh(count: Int, largestDot: Float) {

    private interface Way {
        fun draw(canvas: Canvas, points: FloatArray, colors: IntArray, visible: Int, dotSize: Float)
    }

    private val points = FloatArray(count * 2)
    private val colors = IntArray(count)
    private val way: Way = if (canDrawSquares) Squares(count, largestDot) else Circles(count)

    private var visible = 0
    private var dotSize = 0f

    init {
        require(count <= MAX_DOTS) { "Too many dots for one mesh: $count" }
    }

    fun start(dotSize: Float) {
        this.dotSize = dotSize
        visible = 0
    }

    fun add(x: Float, y: Float, color: Int) {
        points[visible * 2] = x
        points[visible * 2 + 1] = y
        colors[visible] = color
        visible++
    }

    fun draw(canvas: Canvas) {
        if (visible > 0) way.draw(canvas, points, colors, visible, dotSize)
    }

    private class Squares(count: Int, largestDot: Float) : Way {
        // A little larger than the largest dot, so it is never scaled up.
        private val circle = createCircle((largestDot * 1.2f).toInt().coerceAtLeast(6))
        private val corners = FloatArray(count * 8)
        private val circleCorners = FloatArray(count * 8)
        private val cornerColors = IntArray(count * 4)
        private val triangles = ShortArray(count * 6)
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(circle, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }

        init {
            val size = circle.width.toFloat()
            for (i in 0 until count) {
                circleCorners[i * 8 + 2] = size
                circleCorners[i * 8 + 5] = size
                circleCorners[i * 8 + 6] = size
                circleCorners[i * 8 + 7] = size
                for (corner in 0 until 6) triangles[i * 6 + corner] = (i * 4 + SQUARE[corner]).toShort()
            }
        }

        private fun createCircle(size: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            Canvas(bitmap).drawCircle(size / 2f, size / 2f, size / 2f - 1f, paint)
            return bitmap
        }

        override fun draw(canvas: Canvas, points: FloatArray, colors: IntArray, visible: Int, dotSize: Float) {
            // The circle leaves a pixel of space on each side of its picture.
            val half = dotSize / 2f * circle.width / (circle.width - 2f)
            for (i in 0 until visible) {
                val x = points[i * 2]
                val y = points[i * 2 + 1]
                val at = i * 8
                corners[at] = x - half
                corners[at + 1] = y - half
                corners[at + 2] = x + half
                corners[at + 3] = y - half
                corners[at + 4] = x - half
                corners[at + 5] = y + half
                corners[at + 6] = x + half
                corners[at + 7] = y + half
                cornerColors.fill(colors[i], i * 4, i * 4 + 4)
            }
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES, visible * 8, corners, 0, circleCorners, 0,
                cornerColors, 0, triangles, 0, visible * 6, paint
            )
        }
    }

    private class Circles(count: Int) : Way {
        /** Color in the upper half and dot number in the lower, so sorting puts each color together. */
        private val keys = LongArray(count)
        private val sorted = FloatArray(count * 2)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

        override fun draw(canvas: Canvas, points: FloatArray, colors: IntArray, visible: Int, dotSize: Float) {
            var shown = 0
            for (i in 0 until visible) {
                // Nearly equal see-through levels share one color, so fewer colors need a call of their own.
                val alpha = ((colors[i] ushr 24) + ALPHA_STEP / 2) / ALPHA_STEP * ALPHA_STEP
                if (alpha == 0) continue
                val color = (colors[i] and 0xFFFFFF) or (alpha shl 24)
                keys[shown++] = (color.toLong() shl 32) or i.toLong()
            }
            keys.sort(0, shown)
            paint.strokeWidth = dotSize
            var start = 0
            while (start < shown) {
                val color = (keys[start] ushr 32).toInt()
                var end = start
                while (end < shown && (keys[end] ushr 32).toInt() == color) {
                    val dot = keys[end].toInt()
                    sorted[end * 2] = points[dot * 2]
                    sorted[end * 2 + 1] = points[dot * 2 + 1]
                    end++
                }
                paint.color = color
                canvas.drawPoints(sorted, start * 2, (end - start) * 2, paint)
                start = end
            }
        }
    }

    companion object {
        /** Corners are numbered with 16 bits, and every dot has four. */
        const val MAX_DOTS = 16384

        /** The two triangles that make up a square. */
        private val SQUARE = intArrayOf(0, 1, 2, 1, 3, 2)

        /** 16 levels of see-through. Finer steps would not show on dots this small. */
        private const val ALPHA_STEP = 17

        /**
         * Only Qualcomm chips have drawn the squares without a crash, and Android 9 and older
         * cannot draw them in one go on the graphics chip at all. An unknown chip gets circles.
         */
        private val canDrawSquares by lazy {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isQualcomm()
        }

        private fun isQualcomm(): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val maker = Build.SOC_MANUFACTURER
                if (maker.equals("QTI", ignoreCase = true) || maker.contains("qualcomm", ignoreCase = true)) return true
            }
            return Build.HARDWARE.equals("qcom", ignoreCase = true)
        }
    }
}
