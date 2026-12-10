package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.annotation.StringRes
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import neth.iecal.curbox.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the shareable focus card. Everything is laid out on a canvas [W] wide and as tall as the
 * chosen [Format], then scaled to the view, so the preview and the exported file always match.
 * On a story, content stays between y 300 and 1640, clear of the Instagram story header and reply bar.
 */
class FocusAchievementCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Theme(
        @StringRes val label: Int,
        val background: Int,
        val usesPhoto: Boolean = false
    ) {
        MONO(R.string.focus_card_theme_mono, 0xFFF4F2EE.toInt()),
        INK(R.string.focus_card_theme_ink, 0xFF111111.toInt()),
        PHOTO(R.string.focus_card_theme_photo, 0xFF2A2A2A.toInt(), usesPhoto = true),
        POLAROID(R.string.focus_card_theme_polaroid, 0xFFEDE8DF.toInt(), usesPhoto = true)
    }

    /** The social media size the card is made for. Each one follows that app's recommended size. */
    enum class Format(
        @StringRes val label: Int,
        val height: Float,
        val videoWidth: Int,
        val videoHeight: Int
    ) {
        // Stories, Reels, TikTok and Shorts.
        STORY(R.string.focus_card_format_story, 1920f, 720, 1280),
        // The tallest post Instagram and Facebook feeds show in full.
        POST(R.string.focus_card_format_post, 1350f, 768, 960),
        // Feeds, chats, X and LinkedIn.
        SQUARE(R.string.focus_card_format_square, 1080f, 720, 720)
    }

    private var data: FocusAchievement? = null
    var format = Format.STORY
        set(value) {
            field = value
            shadeFormat = null
            requestLayout()
            invalidate()
        }

    /** The canvas height for the current [format]. */
    private val h get() = format.height
    private val isStory get() = format == Format.STORY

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
    /** Plain themes draw the photo or timelapse behind their design, under a soft layer of their own color. */
    var backgroundEnabled = false
        set(value) {
            field = value
            invalidate()
        }

    private val isPlain get() = !theme.usesPhoto

    /** Whether the card shows the photo or timelapse at all. */
    val showsImage get() = !isPlain || backgroundEnabled

    /**
     * Where the picture sits in its frame, from -1 to 1 on each side, 0 being centered. It is a share of how far
     * the picture can move, so the same position fits the photo and every timelapse frame, at every card size.
     */
    var imagePanX = 0f
    var imagePanY = 0f

    /** How far the picture is zoomed in, from 1 to [MAX_ZOOM]. */
    var imageZoom = 1f

    /** How far the timelapse is turned clockwise, in steps of 90 degrees. The user's own photo is never turned. */
    var timelapseRotation = 0
        set(value) {
            field = (value % 360 + 360) % 360
            invalidate()
        }

    // From the last picture drawn, so a drag moves the picture exactly as far as the finger.
    private var coverScale = 0f
    private var coverSpareX = 0f
    private var coverSpareY = 0f

    /** Moves the picture by a finger drag measured in view pixels. */
    fun panBy(dx: Float, dy: Float) {
        if (!showsImage || width == 0 || coverScale == 0f) return
        val toCanvas = W / width
        // Dragging right shows more of the left side, so the visible window moves left.
        if (coverSpareX > 0f) imagePanX = (imagePanX - 2 * dx * toCanvas / coverScale / coverSpareX).coerceIn(-1f, 1f)
        if (coverSpareY > 0f) imagePanY = (imagePanY - 2 * dy * toCanvas / coverScale / coverSpareY).coerceIn(-1f, 1f)
        invalidate()
    }

    fun zoomBy(factor: Float) {
        if (!showsImage) return
        imageZoom = (imageZoom * factor).coerceIn(1f, MAX_ZOOM)
        invalidate()
    }

    val isAnimated get() = showsImage && photoUsesTimelapse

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
    private val inkBounds = Rect()

    // Soft shade at the top and bottom of the Photo theme, so white text reads on bright photos.
    // Rebuilt only when the format changes.
    private val topShade = Paint()
    private val bottomShade = Paint()
    private var shadeFormat: Format? = null
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val logoPath: Path = PathParser.createPathFromPathData(LOGO_PATH)

    fun bind(achievement: FocusAchievement) {
        data = achievement
        invalidate()
    }

    /** Renders the full story sized image, ready to share. */
    fun renderStory(): Bitmap {
        val bitmap = Bitmap.createBitmap(W.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        drawStory(Canvas(bitmap))
        return bitmap
    }

    /** Draws the full card onto a canvas [W] wide and [Format.height] tall, the way it is exported. */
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
        val width = min(maxW.toFloat(), maxH * W / h)
        setMeasuredDimension(width.roundToInt(), (width * h / W).roundToInt())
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
            path.addRoundRect(0f, 0f, W, h, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.clipPath(path)
        }
        canvas.drawColor(theme.background)
        if (isPlain && backgroundEnabled) drawBackdrop(canvas)
        when (theme) {
            // Over a picture the faint lines need more contrast to stay readable.
            Theme.MONO -> drawMono(canvas, d, 0xFF111111.toInt(),
                if (backgroundEnabled) 0xFF55534F.toInt() else 0xFF8C8A85.toInt())
            Theme.INK -> drawMono(canvas, d, 0xFFF4F2EE.toInt(),
                if (backgroundEnabled) 0xFFC2C0BB.toInt() else 0xFF8A8883.toInt())
            Theme.PHOTO -> drawPhoto(canvas, d)
            Theme.POLAROID -> drawPolaroid(canvas, d)
        }
        canvas.restore()
    }

    // Mono and Ink: one number, centered, nothing else competing with it.
    // The date sits at the top and the brand at the bottom. The number is centered between them.
    private fun drawMono(canvas: Canvas, d: FocusAchievement, ink: Int, faint: Int) {
        val top = if (isStory) 360f else 150f
        val brandY = if (isStory) 1600f else h - 110f
        val numberY = if (isStory) 1080f else (top + brandY) / 2 + 150f
        drawText(canvas, date(d).upper(), CX, top, 26f, sans, faint, Paint.Align.CENTER, 0.35f)
        if (isAnimated) {
            drawPhase(canvas, CX, numberY - 236f, Paint.Align.CENTER, ink)
            drawTimer(canvas, d, CX, numberY, 280f, ink, faint, Paint.Align.CENTER, 760f)
        } else {
            drawText(canvas, durationNumber(d, reveal), CX, numberY, 280f, display, ink, Paint.Align.CENTER, -0.04f, 760f)
        }
        drawRule(canvas, CX - RULE_WIDTH / 2, numberY + 52f, faint)
        drawText(canvas, unit(d).upper(), CX, numberY + 116f, 26f, sans, ink, Paint.Align.CENTER, 0.4f)
        drawText(canvas, streak(d), CX, numberY + 172f, 34f, serifItalic, faint, Paint.Align.CENTER, 0f)
        brand(canvas, CX, brandY, 40f, ink, Paint.Align.CENTER)
    }

    // Photo and Timelapse: the picture full bleed, with the numbers in the corner.
    // Everything sits on one left edge, measured from where each line's ink starts, not its text box.
    // The numbers stack up from the bottom edge, so they keep their spacing at every size.
    private fun drawPhoto(canvas: Canvas, d: FocusAchievement) {
        val brandY = if (isStory) 1615f else h - 100f
        val unitY = brandY - 110f
        val numberY = unitY - 100f
        val topShadeEnd = if (isStory) 560f else 380f
        val bottomShadeStart = numberY - 440f
        if (shadeFormat != format) {
            topShade.shader = LinearGradient(0f, 0f, 0f, topShadeEnd, 0x59000000, 0, Shader.TileMode.CLAMP)
            bottomShade.shader = LinearGradient(0f, bottomShadeStart, 0f, h, 0, 0x8C000000.toInt(), Shader.TileMode.CLAMP)
            shadeFormat = format
        }

        drawPhotoCover(canvas, 0f, 0f, W, h)
        // Timelapse frames are often bright, like a white app on screen, so they sit a little darker under the text.
        if (isAnimated) {
            fill.color = TIMELAPSE_DIM
            canvas.drawRect(0f, 0f, W, h, fill)
        }
        canvas.drawRect(0f, 0f, W, topShadeEnd, topShade)
        canvas.drawRect(0f, bottomShadeStart, W, h, bottomShade)
        val white = 0xFFFFFFFF.toInt()
        val left = PHOTO_MARGIN
        text.setShadowLayer(18f, 0f, 2f, 0x66000000)
        line.setShadowLayer(18f, 0f, 2f, 0x66000000)
        drawText(canvas, date(d).upper(), left, if (isStory) 360f else 140f, 26f, sans, white, Paint.Align.LEFT, 0.35f,
            inkAligned = true)
        drawPhase(canvas, left, numberY - 196f)
        if (isAnimated) {
            drawTimer(canvas, d, left, numberY, 220f, white, PHOTO_FAINT, Paint.Align.LEFT, W - 2 * left)
        } else {
            drawText(canvas, durationNumber(d, reveal), left, numberY, 220f, display, white, Paint.Align.LEFT, -0.04f,
                W - 2 * left, inkAligned = true)
        }
        drawRule(canvas, left, numberY + 40f, PHOTO_FAINT)
        drawText(canvas, unit(d).upper(), left, unitY, 26f, sans, white, Paint.Align.LEFT, 0.4f, inkAligned = true)
        brand(canvas, left, brandY, 40f, white, Paint.Align.LEFT)
        text.clearShadowLayer()
        line.clearShadowLayer()
    }

    // Polaroid: the picture as a print, with a plain caption.
    private fun drawPolaroid(canvas: Canvas, d: FocusAchievement) {
        val ink = 0xFF22201C.toInt()
        val faint = 0xFF8F897E.toInt()
        // The print and brand span y 330 to 1630 on a story. Shorter sizes shrink them to fit and center them.
        canvas.save()
        if (!isStory) {
            val scale = min(1f, (h - 2 * POLAROID_EDGE) / POLAROID_SPAN)
            canvas.translate(CX, h / 2)
            canvas.scale(scale, scale)
            canvas.translate(-CX, POLAROID_CENTER_Y)
        }
        canvas.save()
        canvas.rotate(-2.5f, CX, 900f)
        fill.color = 0xFFD9D2C5.toInt()
        canvas.drawRect(164f, 352f, 944f, 1472f, fill)
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawRect(150f, 336f, 930f, 1456f, fill)
        drawPhotoCover(canvas, 192f, 378f, 888f, 1218f)
        withPhotoShadow { drawPhase(canvas, 230f, 1180f) }
        if (isAnimated) {
            drawSteady(canvas, str(R.string.focus_card_caption, timerLabel(d)), CX, 1320f, 60f, ink, Paint.Align.CENTER, 680f)
        } else {
            drawText(canvas, str(R.string.focus_card_caption, duration(d, reveal)),
                CX, 1320f, 60f, display, ink, Paint.Align.CENTER, -0.01f, 680f)
        }
        drawText(canvas, date(d), CX, 1390f, 32f, sans, faint, Paint.Align.CENTER, 0f)
        canvas.restore()
        brand(canvas, CX, 1610f, 40f, ink, Paint.Align.CENTER)
        canvas.restore()
    }

    /** The user's photo, or the current timelapse frame fading into the next one when the card is animated. */
    private fun drawPhotoCover(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        if (!isAnimated) {
            drawCover(canvas, left, top, right, bottom, photo)
            return
        }
        drawCover(canvas, left, top, right, bottom, frame, timelapseRotation)
        val next = nextFrame
        if (next != null && frameBlend > 0f) {
            bitmapPaint.alpha = (frameBlend * 255).roundToInt()
            drawCover(canvas, left, top, right, bottom, next, timelapseRotation)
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
     * The clock pauses while it says break, and never counts the break.
     */
    private fun drawPhase(
        canvas: Canvas, x: Float, baseline: Float,
        align: Paint.Align = Paint.Align.LEFT, color: Int = 0xFFFFFFFF.toInt()
    ) {
        if (!hasBreaks || !isAnimated) return
        val label = str(if (playingBreak) R.string.focus_card_phase_break else R.string.focus_card_phase_focus)
        drawText(canvas, label, x, baseline, 52f, serifItalic, color, align, 0f, inkAligned = true)
    }

    /** The picture behind a plain theme, softened with the theme's color so its text stays easy to read. */
    private fun drawBackdrop(canvas: Canvas) {
        drawPhotoCover(canvas, 0f, 0f, W, h)
        val strength = when (theme) {
            Theme.MONO -> 0x99
            else -> 0x8C
        }
        fill.color = (theme.background and 0x00FFFFFF) or (strength shl 24)
        canvas.drawRect(0f, 0f, W, h, fill)
    }

    /** Fills the area with [bitmap] turned clockwise by [rotation], cropping what does not fit. */
    private fun drawCover(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, bitmap: Bitmap?, rotation: Int = 0) {
        if (bitmap == null) {
            fill.color = 0xFF3A3A3A.toInt()
            canvas.drawRect(left, top, right, bottom, fill)
            return
        }
        if (rotation == 0) {
            drawCoverUpright(canvas, left, top, right, bottom, bitmap)
            return
        }
        // Measured as the picture looks once turned, so pan and zoom behave the same either way.
        val sideways = rotation % 180 != 0
        val imageW = (if (sideways) bitmap.height else bitmap.width).toFloat()
        val imageH = (if (sideways) bitmap.width else bitmap.height).toFloat()
        val targetW = right - left
        val targetH = bottom - top
        val scale = maxOf(targetW / imageW, targetH / imageH) * imageZoom
        val spareX = imageW - targetW / scale
        val spareY = imageH - targetH / scale
        coverScale = scale
        coverSpareX = spareX
        coverSpareY = spareY
        // The part of the turned picture that lands in the middle of the area.
        val centerX = targetW / scale / 2 + spareX * (0.5f + 0.5f * imagePanX)
        val centerY = targetH / scale / 2 + spareY * (0.5f + 0.5f * imagePanY)
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        canvas.translate((left + right) / 2, (top + bottom) / 2)
        canvas.scale(scale, scale)
        canvas.translate(imageW / 2 - centerX, imageH / 2 - centerY)
        canvas.rotate(rotation.toFloat())
        canvas.drawBitmap(bitmap, -bitmap.width / 2f, -bitmap.height / 2f, bitmapPaint)
        canvas.restore()
    }

    private fun drawCoverUpright(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, bitmap: Bitmap) {
        val targetW = right - left
        val targetH = bottom - top
        val scale = maxOf(targetW / bitmap.width, targetH / bitmap.height) * imageZoom
        val srcW = targetW / scale
        val srcH = targetH / scale
        val spareX = bitmap.width - srcW
        val spareY = bitmap.height - srcH
        val srcLeft = spareX * (0.5f + 0.5f * imagePanX)
        val srcTop = spareY * (0.5f + 0.5f * imagePanY)
        coverScale = scale
        coverSpareX = spareX
        coverSpareY = spareY
        srcRect.set(srcLeft.toInt(), srcTop.toInt(), (srcLeft + srcW).toInt(), (srcTop + srcH).toInt())
        rect.set(left, top, right, bottom)
        canvas.drawBitmap(bitmap, srcRect, rect, bitmapPaint)
    }

    /** With [inkAligned], a left aligned line starts where its first letter's ink starts, so big and small lines line up. */
    private fun drawText(
        canvas: Canvas, value: String, x: Float, y: Float, size: Float, typeface: Typeface,
        color: Int, align: Paint.Align, spacing: Float, maxWidth: Float = W - 160f, inkAligned: Boolean = false
    ) {
        text.typeface = typeface
        text.color = color
        text.textAlign = align
        text.letterSpacing = spacing
        text.textSize = size
        val width = text.measureText(value)
        if (width > maxWidth) text.textSize = size * maxWidth / width
        var drawX = x
        if (inkAligned && align == Paint.Align.LEFT && value.isNotEmpty()) {
            text.getTextBounds(value, 0, value.length, inkBounds)
            drawX -= inkBounds.left
        }
        canvas.drawText(value, drawX, y, text)
    }

    /** A quiet "tracked with" in front of the logo and name, so the lockup itself stays whole. */
    private fun brand(canvas: Canvas, x: Float, baseline: Float, size: Float, color: Int, align: Paint.Align) {
        val lead = str(R.string.card_brand_lead)
        val leadSize = size * BRAND_LEAD_SIZE
        text.typeface = sans
        text.textSize = leadSize
        text.letterSpacing = 0f
        val leadWidth = text.measureText(lead)
        val label = str(R.string.focus_card_brand)
        text.typeface = display
        text.textSize = size
        val textWidth = text.measureText(label)
        // The logo stroke spans x 266 to 533 and y 66 to 733 of its 800 unit box.
        val logoHeight = size * 1.2f
        val logoScale = logoHeight / 667f
        val logoWidth = 267f * logoScale
        val gap = size * 0.4f
        val total = leadWidth + gap + logoWidth + gap + textWidth
        val start = when (align) {
            Paint.Align.LEFT -> x
            Paint.Align.RIGHT -> x - total
            Paint.Align.CENTER -> x - total / 2
        }
        val centerY = baseline - size * 0.35f

        drawText(canvas, lead, start, baseline, leadSize, sans, ColorUtils.setAlphaComponent(color, BRAND_LEAD_ALPHA), Paint.Align.LEFT, 0f)
        val left = start + leadWidth + gap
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

    /** How much focus time a playing timelapse has reached, in whole seconds. Never split into hours. */
    private fun timerSeconds(d: FocusAchievement) = (d.focusMs * clockProgress / 1000).toLong()

    /** The timer with its unit, for cards that have no unit line under it. */
    private fun timerLabel(d: FocusAchievement): String {
        val seconds = timerSeconds(d)
        return str(R.string.focus_card_minutes_seconds, (seconds / 60).toInt(), (seconds % 60).toInt())
    }

    /**
     * The running timer on a playing timelapse: large minutes, then smaller and softer seconds on the same baseline.
     * Every digit sits in a cell of the same width, so the numbers stay still while they change.
     */
    private fun drawTimer(
        canvas: Canvas, d: FocusAchievement, x: Float, y: Float, size: Float, color: Int, secondsColor: Int,
        align: Paint.Align, maxWidth: Float
    ) {
        val seconds = timerSeconds(d)
        val minutes = (seconds / 60).toString()
        val rest = String.format(Locale.US, ":%02d", seconds % 60)
        val secondsRatio = 0.34f
        val gap = 0.03f
        // Measured at the full size first, then shrunk together if the whole timer is too wide.
        val natural = steadyWidth(minutes, size) * (1 + gap) + steadyWidth(rest, size * secondsRatio)
        val scale = min(1f, maxWidth / natural)
        val big = size * scale
        val small = big * secondsRatio
        val total = natural * scale
        val left = when (align) {
            Paint.Align.LEFT -> x - steadyInkOffset(big)
            Paint.Align.CENTER -> x - total / 2
            Paint.Align.RIGHT -> x - total
        }
        val minutesWidth = drawSteadyCells(canvas, minutes, left, y, big, color)
        drawSteadyCells(canvas, rest, left + minutesWidth + big * gap, y, small, secondsColor)
    }

    /** A short hairline that separates the number from its label. */
    private fun drawRule(canvas: Canvas, left: Float, y: Float, color: Int) {
        fill.color = color
        canvas.drawRect(left, y - 1f, left + RULE_WIDTH, y + 1f, fill)
    }

    private fun steadyDigit(size: Float): Float {
        text.typeface = display
        text.letterSpacing = 0f
        text.textSize = size
        return (0..9).maxOf { text.measureText(it.toString()) }
    }

    private fun steadyWidth(value: String, size: Float): Float {
        val digit = steadyDigit(size)
        return value.sumOf { (if (it.isDigit()) digit else text.measureText(it.toString())).toDouble() }.toFloat()
    }

    /** How far a 0 in the first cell starts its ink from the cell's left edge, so left aligned numbers line up. */
    private fun steadyInkOffset(size: Float): Float {
        val digit = steadyDigit(size)
        text.getTextBounds("0", 0, 1, inkBounds)
        return (digit - text.measureText("0")) / 2 + inkBounds.left
    }

    /** Draws [value] from [left] with each digit in a fixed cell, and returns the width it took. */
    private fun drawSteadyCells(canvas: Canvas, value: String, left: Float, y: Float, size: Float, color: Int): Float {
        val digit = steadyDigit(size)
        text.color = color
        text.textAlign = Paint.Align.CENTER
        var x = left
        value.forEach { char ->
            val cell = if (char.isDigit()) digit else text.measureText(char.toString())
            canvas.drawText(char.toString(), x + cell / 2, y, text)
            x += cell
        }
        return x - left
    }

    /**
     * Draws a line with every digit in a cell of the same width, so the numbers stay still
     * while they change, like a real stopwatch.
     */
    private fun drawSteady(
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
            // The grid is placed so a 0 in the first cell starts its ink exactly at x. Using one digit for
            // this keeps the clock still as its first digit changes.
            Paint.Align.LEFT -> {
                text.getTextBounds("0", 0, 1, inkBounds)
                x - ((cells.first() - text.measureText("0")) / 2 + inkBounds.left)
            }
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
        // A playing timer always counts in minutes, however long the session was.
        if (isAnimated) {
            return resources.getQuantityString(R.plurals.focus_card_minutes_word, (timerSeconds(d) / 60).toInt())
        }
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
        private const val PHOTO_MARGIN = 96f
        private const val RULE_WIDTH = 56f
        // White at about 70 percent, for the softer parts of the Photo theme.
        private const val PHOTO_FAINT = 0xB3FFFFFF.toInt()
        private const val MAX_ZOOM = 4f
        // About 15 percent black.
        private const val TIMELAPSE_DIM = 0x26000000
        private const val POLAROID_SPAN = 1300f
        private const val POLAROID_EDGE = 70f
        private const val POLAROID_CENTER_Y = -980f

        const val W = 1080f
        private const val CX = W / 2

        // "tracked with" in front of the brand: a little smaller and softer than the name, so the name still leads.
        const val BRAND_LEAD_SIZE = 0.8f
        const val BRAND_LEAD_ALPHA = 0xB3

        // The stroke from res/drawable/logo.xml.
        const val LOGO_PATH =
            "M266.667 605.923C266.667 775.79 533.333 775.79 533.333 605.923C533.333 436.09 266.667 368.157 266.667 181.292C266.667 28.4583 533.333 28.4583 533.333 181.292C533.333 368.157 266.667 436.093 266.667 605.96V605.923Z"
    }
}
