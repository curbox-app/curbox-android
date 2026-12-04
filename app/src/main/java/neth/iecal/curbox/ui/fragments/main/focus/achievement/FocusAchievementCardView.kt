package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.annotation.StringRes
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.PathParser
import neth.iecal.curbox.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws the shareable focus card. Everything is laid out on a 1080 by 1920 story canvas
 * and scaled to the view, so the preview and the exported image always match.
 * Content stays between y 300 and 1640, clear of the Instagram story header and reply bar.
 */
class FocusAchievementCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Theme(
        @StringRes val label: Int,
        val background: Int,
        val usesPhoto: Boolean = false,
        val usesTimelapse: Boolean = false
    ) {
        TIMELAPSE(R.string.focus_card_theme_timelapse, 0xFF1E1E1E.toInt(), usesTimelapse = true),
        MONO(R.string.focus_card_theme_mono, 0xFFF4F2EE.toInt()),
        INK(R.string.focus_card_theme_ink, 0xFF111111.toInt()),
        GINGHAM(R.string.focus_card_theme_gingham, 0xFFFFF4D2.toInt()),
        PHOTO(R.string.focus_card_theme_photo, 0xFF2A2A2A.toInt(), usesPhoto = true),
        POLAROID(R.string.focus_card_theme_polaroid, 0xFFEDE8DF.toInt(), usesPhoto = true),
        STAMP(R.string.focus_card_theme_stamp, 0xFFFFFFFF.toInt(), usesPhoto = true)
    }

    private var data: FocusAchievement? = null
    var theme = Theme.MONO
        set(value) {
            field = value
            invalidate()
        }

    /** The user's own picture, used by the photo themes. */
    var photo: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    /** The current photo of the desk timelapse, used by the timelapse theme. */
    var frame: Bitmap? = null
        private set

    /** The photo after [frame], faded in by [frameBlend] so sparse photos change smoothly. */
    private var nextFrame: Bitmap? = null
    private var frameBlend = 0f

    /** When true, the photo themes show the timelapse instead of [photo]. */
    var photoUsesTimelapse = false
        set(value) {
            field = value
            invalidate()
        }

    /** Whether this card plays the timelapse, and so is shared as a video. */
    val isAnimated get() = theme.usesTimelapse || (theme.usesPhoto && photoUsesTimelapse)

    /** The timelapse has break photos, so the card says which part is playing. */
    var hasBreaks = false
        set(value) {
            field = value
            invalidate()
        }
    private var playingBreak = false

    /** How much of the focus time the clock shows on a playing timelapse, from 0 to 1. */
    private var clockProgress = 1f

    fun showShot(shot: FocusTimelapse.FramePlayer.Shot) {
        frame = shot.current
        nextFrame = shot.next
        frameBlend = shot.blend
        playingBreak = shot.isBreak
        clockProgress = shot.clock
        invalidate()
    }

    fun clearFrames() {
        frame = null
        nextFrame = null
        clockProgress = 1f
        invalidate()
    }

    /** 0 to 1. Counts the focus time up when the card first appears. */
    var reveal = 1f
        set(value) {
            field = value
            invalidate()
        }

    /** Corner radius on the story canvas. The exported image is square cornered. */
    var cornerRadius = 56f

    private val display: Typeface = ResourcesCompat.getFont(context, R.font.coolvetica) ?: Typeface.DEFAULT_BOLD
    private val sans: Typeface = ResourcesCompat.getFont(context, R.font.inter) ?: Typeface.DEFAULT
    private val serifItalic: Typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val srcRect = Rect()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val logoPath: Path = PathParser.createPathFromPathData(LOGO_PATH)

    fun bind(achievement: FocusAchievement) {
        data = achievement
        invalidate()
    }

    /** Renders the full story sized image, ready to share. */
    fun renderStory(): Bitmap {
        val bitmap = Bitmap.createBitmap(W.toInt(), H.toInt(), Bitmap.Config.ARGB_8888)
        drawStory(Canvas(bitmap))
        return bitmap
    }

    /** Draws the full story onto a canvas scaled to [W] by [H], the way it is exported. */
    fun drawStory(canvas: Canvas) {
        val savedReveal = reveal
        val savedCorner = cornerRadius
        reveal = 1f
        cornerRadius = 0f
        drawCard(canvas)
        reveal = savedReveal
        cornerRadius = savedCorner
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec)
        val maxH = MeasureSpec.getSize(heightMeasureSpec)
        val width = min(maxW.toFloat(), maxH * W / H)
        setMeasuredDimension(width.roundToInt(), (width * H / W).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        canvas.save()
        val scale = width / W
        canvas.scale(scale, scale)
        drawCard(canvas)
        canvas.restore()
    }

    private fun drawCard(canvas: Canvas) {
        val d = data ?: return
        canvas.save()
        if (cornerRadius > 0f) {
            path.reset()
            path.addRoundRect(0f, 0f, W, H, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.clipPath(path)
        }
        canvas.drawColor(theme.background)
        when (theme) {
            Theme.MONO -> drawMono(canvas, d, 0xFF111111.toInt(), 0xFF8C8A85.toInt())
            Theme.INK -> drawMono(canvas, d, 0xFFF4F2EE.toInt(), 0xFF8A8883.toInt())
            Theme.GINGHAM -> drawGingham(canvas, d)
            Theme.PHOTO, Theme.TIMELAPSE -> drawPhoto(canvas, d)
            Theme.POLAROID -> drawPolaroid(canvas, d)
            Theme.STAMP -> drawStamp(canvas, d)
        }
        canvas.restore()
    }

    // Mono and Ink: one number, centered, nothing else competing with it.
    private fun drawMono(canvas: Canvas, d: FocusAchievement, ink: Int, faint: Int) {
        drawText(canvas, date(d).upper(), CX, 360f, 28f, sans, faint, Paint.Align.CENTER, 0.3f)
        drawText(canvas, durationNumber(d, reveal), CX, 1080f, 400f, display, ink, Paint.Align.CENTER, -0.04f, 900f)
        drawText(canvas, unit(d).upper(), CX, 1190f, 32f, sans, ink, Paint.Align.CENTER, 0.3f)
        drawText(canvas, streak(d), CX, 1250f, 30f, sans, faint, Paint.Align.CENTER, 0f)
        brand(canvas, CX, 1600f, 40f, ink, Paint.Align.CENTER)
    }

    // Photo and Timelapse: the picture full bleed, with the numbers in the corner.
    private fun drawPhoto(canvas: Canvas, d: FocusAchievement) {
        drawPhotoCover(canvas, 0f, 0f, W, H)
        val white = 0xFFFFFFFF.toInt()
        text.setShadowLayer(18f, 0f, 2f, 0x66000000)
        line.setShadowLayer(18f, 0f, 2f, 0x66000000)
        drawText(canvas, date(d).upper(), 96f, 360f, 30f, sans, white, Paint.Align.LEFT, 0.25f)
        drawPhase(canvas, 96f, 1180f)
        if (isAnimated) {
            drawClock(canvas, clock(d), 96f, 1440f, 300f, white, Paint.Align.LEFT, 888f)
            drawText(canvas, unit(d).upper(), 96f, 1520f, 32f, sans, white, Paint.Align.LEFT, 0.3f)
        } else {
            drawText(canvas, durationNumber(d, reveal), 84f, 1440f, 300f, display, white, Paint.Align.LEFT, -0.04f, 900f)
            drawText(canvas, unit(d).upper(), 96f, 1520f, 32f, sans, white, Paint.Align.LEFT, 0.3f)
        }
        brand(canvas, 96f, 1615f, 40f, white, Paint.Align.LEFT)
        text.clearShadowLayer()
        line.clearShadowLayer()
    }

    // Polaroid: the picture as a print, with a plain caption.
    private fun drawPolaroid(canvas: Canvas, d: FocusAchievement) {
        val ink = 0xFF22201C.toInt()
        val faint = 0xFF8F897E.toInt()
        canvas.save()
        canvas.rotate(-2.5f, CX, 900f)
        fill.color = 0xFFD9D2C5.toInt()
        canvas.drawRect(164f, 352f, 944f, 1472f, fill)
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawRect(150f, 336f, 930f, 1456f, fill)
        drawPhotoCover(canvas, 192f, 378f, 888f, 1218f)
        withPhotoShadow { drawPhase(canvas, 230f, 1180f) }
        if (isAnimated) {
            drawClock(canvas, str(R.string.focus_card_caption, clockLabel(d)), CX, 1320f, 60f, ink, Paint.Align.CENTER, 680f)
        } else {
            drawText(canvas, str(R.string.focus_card_caption, duration(d, reveal)),
                CX, 1320f, 60f, display, ink, Paint.Align.CENTER, -0.01f, 680f)
        }
        drawText(canvas, date(d), CX, 1390f, 32f, sans, faint, Paint.Align.CENTER, 0f)
        canvas.restore()
        brand(canvas, CX, 1610f, 40f, ink, Paint.Align.CENTER)
    }

    // Stamp: the picture full bleed, with a small white label like a timestamp.
    private fun drawStamp(canvas: Canvas, d: FocusAchievement) {
        drawPhotoCover(canvas, 0f, 0f, W, H)
        withPhotoShadow { drawPhase(canvas, 100f, 1250f) }
        val ink = 0xFF111111.toInt()
        val faint = 0xFF77736C.toInt()
        rect.set(96f, 1290f, 640f, 1630f)
        fill.color = 0xF2FFFFFF.toInt()
        canvas.drawRoundRect(rect, 40f, 40f, fill)
        brand(canvas, rect.left + 48f, 1372f, 32f, ink, Paint.Align.LEFT)
        if (isAnimated) {
            drawClock(canvas, clockLabel(d), rect.left + 48f, 1510f, 120f, ink, Paint.Align.LEFT, rect.width() - 96f)
        } else {
            drawText(canvas, duration(d, reveal), rect.left + 42f, 1510f, 120f, display, ink, Paint.Align.LEFT, -0.02f, rect.width() - 84f)
        }
        drawText(canvas, str(R.string.focus_card_pair, str(R.string.focus_card_unit_focused), date(d)),
            rect.left + 48f, 1575f, 28f, sans, faint, Paint.Align.LEFT, 0f, rect.width() - 96f)
    }

    /** The user's photo, or the current timelapse frame fading into the next one when the card is animated. */
    private fun drawPhotoCover(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        if (!isAnimated) {
            drawCover(canvas, left, top, right, bottom, photo)
            return
        }
        drawCover(canvas, left, top, right, bottom, frame)
        val next = nextFrame
        if (next != null && frameBlend > 0f) {
            bitmapPaint.alpha = (frameBlend * 255).roundToInt()
            drawCover(canvas, left, top, right, bottom, next)
            bitmapPaint.alpha = 255
        }
    }

    private inline fun withPhotoShadow(block: () -> Unit) {
        text.setShadowLayer(18f, 0f, 2f, 0x66000000)
        line.setShadowLayer(18f, 0f, 2f, 0x66000000)
        block()
        text.clearShadowLayer()
        line.clearShadowLayer()
    }

    /**
     * A soft caption over a playing timelapse that says whether this part was focus or a break.
     * The big focus number never changes, so this is the only thing that does.
     */
    private fun drawPhase(canvas: Canvas, x: Float, baseline: Float) {
        if (!hasBreaks || !isAnimated) return
        val label = str(if (playingBreak) R.string.focus_card_phase_break else R.string.focus_card_phase_focus)
        drawText(canvas, label, x, baseline, 52f, serifItalic, 0xFFFFFFFF.toInt(), Paint.Align.LEFT, 0f)
    }

    private fun drawCover(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, bitmap: Bitmap?) {
        if (bitmap == null) {
            fill.color = 0xFF3A3A3A.toInt()
            canvas.drawRect(left, top, right, bottom, fill)
            return
        }
        val targetW = right - left
        val targetH = bottom - top
        val scale = maxOf(targetW / bitmap.width, targetH / bitmap.height)
        val srcW = targetW / scale
        val srcH = targetH / scale
        val srcLeft = (bitmap.width - srcW) / 2
        val srcTop = (bitmap.height - srcH) / 2
        srcRect.set(srcLeft.toInt(), srcTop.toInt(), (srcLeft + srcW).toInt(), (srcTop + srcH).toInt())
        rect.set(left, top, right, bottom)
        canvas.drawBitmap(bitmap, srcRect, rect, bitmapPaint)
    }

    // Gingham: a picnic cloth with a white note and a few stickers on it.
    private fun drawGingham(canvas: Canvas, d: FocusAchievement) {
        val ink = 0xFF2E2A24.toInt()
        val pink = 0xFFEC7A95.toInt()

        fill.color = 0x66F2CF6B
        var x = 0f
        while (x < W) {
            canvas.drawRect(x, 0f, x + 60f, H, fill)
            x += 120f
        }
        var y = 0f
        while (y < H) {
            canvas.drawRect(0f, y, W, y + 60f, fill)
            y += 120f
        }

        drawText(canvas, date(d).lowercase(Locale.getDefault()), CX, 400f, 56f, serifItalic, ink, Paint.Align.CENTER, 0f)

        rect.set(150f, 500f, 930f, 1400f)
        fill.color = 0xFFEFC95E.toInt()
        canvas.drawRoundRect(rect.left + 16f, rect.top + 18f, rect.right + 16f, rect.bottom + 18f, 56f, 56f, fill)
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(rect, 56f, 56f, fill)

        drawText(canvas, durationNumber(d, reveal), CX, 900f, 320f, display, ink, Paint.Align.CENTER, -0.03f, 680f)
        drawText(canvas, unit(d), CX, 1020f, 72f, serifItalic, pink, Paint.Align.CENTER, 0f, 680f)

        val pill = streak(d)
        text.typeface = sans
        text.textSize = 32f
        text.letterSpacing = 0f
        val pillWidth = text.measureText(pill) + 80f
        rect.set(CX - pillWidth / 2, 1190f, CX + pillWidth / 2, 1268f)
        fill.color = 0xFFFFE3EA.toInt()
        canvas.drawRoundRect(rect, 39f, 39f, fill)
        drawText(canvas, pill, CX, 1240f, 32f, sans, 0xFFC2506B.toInt(), Paint.Align.CENTER, 0f)

        heart(canvas, 190f, 520f, 120f, -14f, pink)
        sparkle(canvas, 905f, 1385f, 100f, 0xFF8DB6FF.toInt())
        star(canvas, 885f, 505f, 70f, 12f, 0xFFFFA94D.toInt())
        sparkle(canvas, 215f, 1340f, 46f, 0xFFFFA94D.toInt())

        brand(canvas, CX, 1560f, 44f, ink, Paint.Align.CENTER)
    }

    private fun drawText(
        canvas: Canvas, value: String, x: Float, y: Float, size: Float, typeface: Typeface,
        color: Int, align: Paint.Align, spacing: Float, maxWidth: Float = W - 160f
    ) {
        text.typeface = typeface
        text.color = color
        text.textAlign = align
        text.letterSpacing = spacing
        text.textSize = size
        val width = text.measureText(value)
        if (width > maxWidth) text.textSize = size * maxWidth / width
        canvas.drawText(value, x, y, text)
    }

    private fun brand(canvas: Canvas, x: Float, baseline: Float, size: Float, color: Int, align: Paint.Align) {
        val label = str(R.string.focus_card_brand)
        text.typeface = display
        text.textSize = size
        text.letterSpacing = 0f
        val textWidth = text.measureText(label)
        // The logo stroke spans x 266 to 533 and y 66 to 733 of its 800 unit box.
        val logoHeight = size * 1.2f
        val logoScale = logoHeight / 667f
        val logoWidth = 267f * logoScale
        val gap = size * 0.4f
        val total = logoWidth + gap + textWidth
        val left = when (align) {
            Paint.Align.LEFT -> x
            Paint.Align.RIGHT -> x - total
            Paint.Align.CENTER -> x - total / 2
        }
        val centerY = baseline - size * 0.35f

        canvas.save()
        canvas.translate(left - 266f * logoScale, centerY - logoHeight / 2 - 66f * logoScale)
        canvas.scale(logoScale, logoScale)
        line.color = color
        line.strokeWidth = 66.7f
        line.pathEffect = null
        canvas.drawPath(logoPath, line)
        canvas.restore()

        drawText(canvas, label, left + logoWidth + gap, baseline, size, display, color, Paint.Align.LEFT, 0f)
    }

    private fun heart(canvas: Canvas, cx: Float, cy: Float, size: Float, rotation: Float, color: Int) {
        val s = size / 2
        path.reset()
        path.moveTo(0f, s * 0.9f)
        path.cubicTo(-s * 1.3f, 0f, -s * 0.7f, -s * 1.1f, 0f, -s * 0.4f)
        path.cubicTo(s * 0.7f, -s * 1.1f, s * 1.3f, 0f, 0f, s * 0.9f)
        path.close()
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rotation)
        fill.color = color
        canvas.drawPath(path, fill)
        canvas.restore()
    }

    private fun star(canvas: Canvas, cx: Float, cy: Float, size: Float, rotation: Float, color: Int) {
        val outer = size / 2
        val inner = outer * 0.45f
        path.reset()
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) outer else inner
            val angle = Math.toRadians(i * 36.0 - 90.0)
            val px = cos(angle).toFloat() * r
            val py = sin(angle).toFloat() * r
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rotation)
        fill.color = color
        line.color = color
        line.strokeWidth = outer * 0.25f
        canvas.drawPath(path, fill)
        canvas.drawPath(path, line)
        canvas.restore()
    }

    private fun sparkle(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val r = size / 2
        val pinch = r * 0.18f
        path.reset()
        path.moveTo(cx, cy - r)
        path.quadTo(cx + pinch, cy - pinch, cx + r, cy)
        path.quadTo(cx + pinch, cy + pinch, cx, cy + r)
        path.quadTo(cx - pinch, cy + pinch, cx - r, cy)
        path.quadTo(cx - pinch, cy - pinch, cx, cy - r)
        path.close()
        fill.color = color
        canvas.drawPath(path, fill)
    }

    /** The running clock on a playing timelapse: hours and minutes, or plain minutes under an hour. */
    private fun clock(d: FocusAchievement): String {
        val totalMinutes = (d.focusMs * clockProgress / 60_000).toLong()
        return if (d.focusMs >= 3_600_000L) {
            String.format(Locale.US, "%d:%02d", totalMinutes / 60, totalMinutes % 60)
        } else {
            totalMinutes.toString()
        }
    }

    /** The clock with its unit, for cards that have no unit line under it. */
    private fun clockLabel(d: FocusAchievement): String =
        if (d.focusMs >= 3_600_000L) clock(d) else str(R.string.focus_card_minutes, clock(d).toInt())

    /**
     * Draws the clock with every digit in a cell of the same width, so the numbers stay still
     * while they change, like a real stopwatch.
     */
    private fun drawClock(
        canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align, maxWidth: Float
    ) {
        text.typeface = display
        text.color = color
        text.letterSpacing = 0f
        text.textSize = size
        val digit = (0..9).maxOf { text.measureText(it.toString()) }
        fun cellOf(char: Char) = if (char.isDigit()) digit else text.measureText(char.toString())
        var cells = value.map(::cellOf)
        var total = cells.sum()
        if (total > maxWidth) {
            val scale = maxWidth / total
            text.textSize = size * scale
            cells = cells.map { it * scale }
            total = maxWidth
        }
        var left = when (align) {
            Paint.Align.LEFT -> x
            Paint.Align.CENTER -> x - total / 2
            Paint.Align.RIGHT -> x - total
        }
        text.textAlign = Paint.Align.CENTER
        value.forEachIndexed { i, char ->
            canvas.drawText(char.toString(), left + cells[i] / 2, y, text)
            left += cells[i]
        }
    }

    private fun minutesOf(d: FocusAchievement) = (d.focusMs / 60_000L).toInt()

    /** The big number. Under an hour it is plain minutes, so the unit word sits below it. */
    private fun durationNumber(d: FocusAchievement, progress: Float): String {
        val total = minutesOf(d)
        val eased = 1f - (1f - progress) * (1f - progress) * (1f - progress)
        val shown = (total * eased).roundToInt()
        return if (total < 60) shown.toString() else hoursMinutes(shown)
    }

    private fun duration(d: FocusAchievement, progress: Float): String {
        val total = minutesOf(d)
        val shown = (total * progress).roundToInt()
        return if (total < 60) str(R.string.focus_card_minutes, shown) else hoursMinutes(shown)
    }

    private fun unit(d: FocusAchievement): String {
        val total = minutesOf(d)
        return if (total < 60) {
            resources.getQuantityString(R.plurals.focus_card_minutes_word, total)
        } else {
            str(R.string.focus_card_unit_focused)
        }
    }

    private fun hoursMinutes(totalMinutes: Int): String {
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (minutes == 0) str(R.string.focus_card_hours, hours) else str(R.string.focus_card_hours_minutes, hours, minutes)
    }

    private fun short(ms: Long): String {
        val totalMinutes = (ms / 60_000L).toInt()
        return when {
            totalMinutes < 60 -> str(R.string.focus_card_minutes, totalMinutes)
            totalMinutes >= 600 -> str(R.string.focus_card_hours, totalMinutes / 60)
            else -> hoursMinutes(totalMinutes)
        }
    }

    private fun streak(d: FocusAchievement) =
        resources.getQuantityString(R.plurals.focus_card_streak, d.streakDays, d.streakDays)

    private fun date(d: FocusAchievement): String = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())
        .format(Instant.ofEpochMilli(d.endMs).atZone(ZoneId.systemDefault()))

    private fun str(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun String.upper() = uppercase(Locale.getDefault())

    companion object {
        const val W = 1080f
        const val H = 1920f
        private const val CX = W / 2

        // The stroke from res/drawable/logo.xml.
        private const val LOGO_PATH =
            "M266.667 605.923C266.667 775.79 533.333 775.79 533.333 605.923C533.333 436.09 266.667 368.157 266.667 181.292C266.667 28.4583 533.333 28.4583 533.333 181.292C533.333 368.157 266.667 436.093 266.667 605.96V605.923Z"
    }
}
