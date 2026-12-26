package neth.iecal.curbox.ui.views.dots

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.min

/**
 * A still of a [DotArt] picture, for places where it cannot move, like a home screen widget.
 *
 * It comes as two layers of white dots: [ink] for the text color, and [accent] to lay on top of
 * it for the accent color. Whoever shows them tints them, so the colors follow the theme.
 * On a dark theme, [night] takes their place. It is null unless the art is shaded.
 */
class DotArtStill(val ink: Bitmap, val accent: Bitmap, val night: DotArtStill? = null) {

    companion object {
        /** The moment of the moving art that the still holds, in seconds. Same as the story card. */
        private const val MOMENT = 2.4f

        // A little stronger than behind the usage stats, since the picture stands on its own here.
        private const val INK_STRENGTH = 0.85f
        private const val ACCENT_STRENGTH = 1f

        /** How much of the picture is left behind the text. */
        private const val FADED = 0.16f

        /**
         * Draws [art] on [width] by [height] pixels, inside [padding]. With [textTop], the picture
         * sinks a little behind the text that starts there and fades out, so the text stays easy to read.
         * Reads the picture, so it is too slow for the main thread.
         */
        fun draw(context: Context, art: DotArt, width: Int, height: Int, padding: Float, textTop: Float?): DotArtStill {
            val picture = art.load(context, lightDots = false).apply { pose(MOMENT) }

            val textZone = textTop?.let { height - it } ?: 0f
            val boxBottom = textTop?.let { it + textZone * 0.3f } ?: (height - padding)
            val span = spanOf(picture)
            val scale = min(
                (width - 2 * padding) / (span[2] - span[0]),
                (boxBottom - padding) / (span[3] - span[1])
            )
            val centerX = width / 2f
            val centerY = (padding + boxBottom) / 2f
            val middleX = (span[0] + span[2]) / 2f
            val middleY = (span[1] + span[3]) / 2f
            val fadeFrom = (textTop ?: 0f) - textZone * 0.35f
            val fadeTo = (textTop ?: 0f) + textZone * 0.45f
            // A little bigger than on the usage screen, so the picture holds up when it is small.
            val radius = max(0.6f, picture.dotSize * scale / 2f * 1.2f)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            fun drawLayers(picture: DotPicture, night: DotArtStill? = null): DotArtStill {
                val ink = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val accent = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val inkCanvas = Canvas(ink)
                val accentCanvas = Canvas(accent)
                for (i in 0 until picture.count) {
                    val x = centerX + (picture.x[i] - middleX) * scale
                    val y = centerY + (picture.y[i] - middleY) * scale
                    if (x < -radius || x > width + radius || y < -radius || y > height + radius) continue
                    val fade = if (textTop == null) 1f else 1f - (1f - FADED) * ((y - fadeFrom) / (fadeTo - fadeFrom)).coerceIn(0f, 1f)
                    val tone = picture.tone[i].coerceIn(0f, 1f)
                    val strength = INK_STRENGTH + (ACCENT_STRENGTH - INK_STRENGTH) * tone
                    val alpha = (picture.alpha[i].coerceIn(0f, 1f) * strength * fade).coerceIn(0f, 1f)
                    // Split so that the accent dot over the ink dot looks like one dot of the blended color.
                    val accentAlpha = alpha * tone
                    val inkAlpha = if (accentAlpha >= 0.999f) 0f else alpha * (1f - tone) / (1f - accentAlpha)
                    drawDot(inkCanvas, paint, x, y, radius, inkAlpha)
                    drawDot(accentCanvas, paint, x, y, radius, accentAlpha)
                }
                return DotArtStill(ink, accent, night)
            }
            val night = if (art.isShaded) drawLayers(art.load(context, lightDots = true).apply { pose(MOMENT) }) else null
            return drawLayers(picture, night)
        }

        private fun drawDot(canvas: Canvas, paint: Paint, x: Float, y: Float, radius: Float, alpha: Float) {
            val value = (alpha * 255f).toInt()
            if (value <= 2) return
            paint.color = Color.argb(value, 255, 255, 255)
            canvas.drawCircle(x, y, radius, paint)
        }

        /** Left, top, right and bottom of the visible dots, without the few stars or specks around them. */
        private fun spanOf(picture: DotPicture): FloatArray {
            val shown = (0 until picture.count).filter { picture.alpha[it] > 0.05f }
            if (shown.isEmpty()) return floatArrayOf(0f, 0f, DotPicture.WIDTH, DotPicture.HEIGHT)
            val xs = FloatArray(shown.size) { picture.x[shown[it]] }.apply { sort() }
            val ys = FloatArray(shown.size) { picture.y[shown[it]] }.apply { sort() }
            val specks = (shown.size * 0.006f).toInt()
            val last = shown.size - 1 - specks
            return floatArrayOf(xs[specks], ys[specks], max(xs[last], xs[specks] + 1f), max(ys[last], ys[specks] + 1f))
        }
    }
}
