package neth.iecal.curbox.ui.views.dots

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build

/**
 * Draws thousands of dots at once. Every dot is a small square with a picture of a circle
 * on it. That many real circles would be too slow, but the squares can be drawn in one go.
 */
internal class DotMesh(count: Int, largestDot: Float) {

    // A little larger than the largest dot, so it is never scaled up.
    private val circle = createCircle((largestDot * 1.2f).toInt().coerceAtLeast(6))
    private val corners = FloatArray(count * 8)
    private val circleCorners = FloatArray(count * 8)
    private val colors = IntArray(count * 4)
    private val triangles = ShortArray(count * 6)
    private val meshPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(circle, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    private val oldPaint = Paint().apply { strokeCap = Paint.Cap.SQUARE }

    private var visible = 0
    private var dotSize = 0f
    private var half = 0f

    init {
        require(count <= MAX_DOTS) { "Too many dots for one mesh: $count" }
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

    fun start(dotSize: Float) {
        this.dotSize = dotSize
        // The circle leaves a pixel of space on each side of its picture.
        half = dotSize / 2f * circle.width / (circle.width - 2f)
        visible = 0
    }

    fun add(x: Float, y: Float, color: Int) {
        val at = visible * 8
        corners[at] = x - half
        corners[at + 1] = y - half
        corners[at + 2] = x + half
        corners[at + 3] = y - half
        corners[at + 4] = x - half
        corners[at + 5] = y + half
        corners[at + 6] = x + half
        corners[at + 7] = y + half
        val colorAt = visible * 4
        colors[colorAt] = color
        colors[colorAt + 1] = color
        colors[colorAt + 2] = color
        colors[colorAt + 3] = color
        visible++
    }

    fun draw(canvas: Canvas) {
        if (visible == 0) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES, visible * 8, corners, 0, circleCorners, 0,
                colors, 0, triangles, 0, visible * 6, meshPaint
            )
        } else {
            drawSeparateDots(canvas)
        }
    }

    /** Older versions of Android cannot draw the squares in one go on the graphics chip. */
    private fun drawSeparateDots(canvas: Canvas) {
        oldPaint.strokeWidth = dotSize
        for (i in 0 until visible) {
            oldPaint.color = colors[i * 4]
            canvas.drawPoint(corners[i * 8] + half, corners[i * 8 + 1] + half, oldPaint)
        }
    }

    companion object {
        /** Corners are numbered with 16 bits, and every dot has four. */
        const val MAX_DOTS = 16384

        /** The two triangles that make up a square. */
        private val SQUARE = intArrayOf(0, 1, 2, 1, 3, 2)
    }
}
