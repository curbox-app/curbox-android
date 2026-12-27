package neth.iecal.curbox.ui.fragments.main.usage.story

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import androidx.core.graphics.withSave
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusAchievementCardView
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusAchievementCardView.Format
import neth.iecal.curbox.ui.views.dots.DotPicture
import neth.iecal.curbox.utils.TimeTools
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws a story card: the art, one big number, and the [detail] the user picked under it.
 * Everything is laid out on a canvas [W] wide and as tall as the chosen [Format], then scaled to the view,
 * so the preview and the shared image always match.
 * On a story, text stays between y 300 and 1640, clear of the header and reply bar of story apps.
 */
class StoryCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var content: StoryCardContent? = null
        set(value) {
            field = value
            refresh()
        }

    var detail = StoryCardDetail.TOTAL
        set(value) {
            field = value
            refresh()
        }

    var palette = StoryCardPalette.NIGHT
        set(value) {
            field = value
            invalidate()
        }

    var format = Format.STORY
        set(value) {
            field = value
            requestLayout()
            invalidate()
        }

    /** The background art, already posed. */
    internal var art: DotPicture? = null
        set(value) {
            field = value
            artSpan = value?.let(::spanOf) ?: 0f..DotPicture.HEIGHT
            invalidate()
        }

    /** From the top to the bottom of the art, without the few stars or specks around it. */
    private var artSpan = 0f..DotPicture.HEIGHT

    /** What the card says in a few words, to go along with the shared image. */
    var summary = ""
        private set

    /** The big number, for the days that [detail] covers. */
    private var number = ""
    private var title = ""
    private var rows = emptyList<Row>()
    private var bars = emptyList<Bar>()
    private var dateText = ""

    /** Says what [number] means when it is not simply the time. */
    private var numberLabel: String? = null

    private val h get() = format.height
    private val isStory get() = format == Format.STORY

    private val display: Typeface = ResourcesCompat.getFont(context, R.font.coolvetica) ?: Typeface.DEFAULT_BOLD
    private val sans: Typeface = ResourcesCompat.getFont(context, R.font.inter) ?: Typeface.DEFAULT
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val iconMatrix = Matrix()
    private val corners = Path()
    private val logoPath: Path = PathParser.createPathFromPathData(FocusAchievementCardView.LOGO_PATH)

    private fun refresh() {
        val c = content ?: return
        val start = if (detail.days > 0) c.card.end.minusDays(detail.days - 1L) else c.card.start
        val card = c.card
        val peakHour = card.focus?.hours?.maxByOrNull { it.second }?.first.takeIf { detail == StoryCardDetail.FOCUS_HOURS }
        number = when {
            peakHour != null -> peakHour
            detail == StoryCardDetail.ATTENTION -> attentionSpan(card)
            detail.days > 0 -> duration(card.days.takeLast(detail.days).sum())
            else -> duration(card.totalMs)
        }
        rows = rowsFor(c)
        bars = barsFor(card)
        dateText = dateText(start, card.end)
        val isAttention = detail == StoryCardDetail.ATTENTION
        val isWholePhone = card.packageName == null
        title = if (isAttention && isWholePhone) context.getString(R.string.story_card_short_videos) else c.title
        numberLabel = when {
            isAttention -> context.getString(R.string.story_card_attention_label)
            peakHour != null -> context.getString(R.string.story_card_peak_hour_label)
            else -> null
        }
        val subject = when {
            peakHour != null -> context.getString(R.string.story_card_peak_hour)
            !isAttention -> c.title
            isWholePhone -> context.getString(R.string.story_card_attention)
            else -> context.getString(R.string.story_card_attention_on, c.title)
        }
        summary = context.getString(R.string.story_card_summary, subject, number)
        contentDescription = context.getString(R.string.story_card_description, summary, dateText)
        invalidate()
    }

    private class Row(val name: String, val value: String, val icon: Bitmap? = null)

    private class Bar(val label: String, val ms: Long)

    private fun rowsFor(c: StoryCardContent): List<Row> = when (detail) {
        StoryCardDetail.TOTAL, StoryCardDetail.WEEK, StoryCardDetail.FOCUS_CHART, StoryCardDetail.FOCUS_HOURS -> emptyList()
        StoryCardDetail.FOCUS_OVERVIEW -> c.card.focus?.stats.orEmpty().map { (name, value) -> Row(name, value) }
        StoryCardDetail.FOCUS_GROUPS -> c.card.focus?.topGroups.orEmpty().map { (name, ms) -> Row(name, duration(ms)) }
        StoryCardDetail.TOP_APPS -> c.topApps.map { Row(it.name, duration(it.ms), it.icon) }
        StoryCardDetail.TOP_SITES -> c.card.topSites.map { (site, ms) -> Row(site, duration(ms)) }
        StoryCardDetail.ATTENTION -> listOf(
            Row(context.getString(R.string.story_card_videos), String.format(Locale.getDefault(), "%,d", c.card.videos)),
            Row(context.getString(R.string.story_card_video_time), duration(c.card.videoMs))
        )
        StoryCardDetail.THREE_DAYS -> {
            val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.getDefault())
            // Newest first, like a list of what just happened.
            c.card.days.takeLast(detail.days).reversed().mapIndexed { i, ms ->
                Row(c.card.end.minusDays(i.toLong()).format(weekday), duration(ms))
            }
        }
    }

    private fun barsFor(card: StoryCard): List<Bar> = when (detail) {
        StoryCardDetail.WEEK -> {
            val days = card.days.takeLast(detail.days)
            val weekday = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())
            days.mapIndexed { i, ms -> Bar(card.end.minusDays((days.lastIndex - i).toLong()).format(weekday), ms) }
        }
        StoryCardDetail.FOCUS_CHART -> card.focus?.bars.orEmpty().map { (label, ms) -> Bar(label, ms) }
        StoryCardDetail.FOCUS_HOURS -> card.focus?.hours.orEmpty().mapIndexed { hour, (label, ms) ->
            Bar(if (hour % HOUR_LABEL_EVERY == 0) label else "", ms)
        }
        else -> emptyList()
    }

    /** The full size image, ready to share. */
    fun render(): Bitmap {
        val bitmap = Bitmap.createBitmap(W.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        drawCard(Canvas(bitmap))
        return bitmap
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec)
        val maxH = MeasureSpec.getSize(heightMeasureSpec)
        val width = min(maxW.toFloat(), maxH * W / h)
        setMeasuredDimension(width.roundToInt(), (width * h / W).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        canvas.withSave {
            scale(width / W, width / W)
            corners.reset()
            corners.addRoundRect(0f, 0f, W, h, CORNER, CORNER, Path.Direction.CW)
            clipPath(corners)
            drawCard(this)
        }
    }

    // The text stacks up from the bottom, and the art gets the room that is left.
    private fun drawCard(canvas: Canvas) {
        val c = content ?: return
        canvas.drawColor(palette.paper)
        val topLine = if (isStory) 350f else 124f
        val brandLine = if (isStory) 1610f else h - 76f
        val detailBottom = brandLine - if (format == Format.SQUARE) 84f else 110f
        val label = numberLabel
        val labelHeight = if (label != null) rowHeight else 0f
        val barsHeight = if (bars.isEmpty()) 0f else barHeight + if (showsBarTimes) BAR_LABELS_WITH_TIME else BAR_LABELS
        val detailHeight = labelHeight + rows.size * rowHeight + barsHeight
        val numberSize = when {
            detail == StoryCardDetail.TOTAL -> 300f
            format == Format.SQUARE -> 190f
            else -> 240f
        }
        val numberY = if (detailHeight == 0f) brandLine - 130f else detailBottom - detailHeight - 34f

        drawArt(canvas, topLine, numberY - numberSize * 0.77f)
        drawHeader(canvas, c, topLine)
        // The first digit has some room on its left, so it starts a little earlier to line up with the rest.
        drawText(canvas, number, MARGIN - numberSize * 0.027f, numberY, numberSize, display, palette.ink, Paint.Align.LEFT)
        val detailTop = detailBottom - detailHeight
        if (label != null) {
            drawText(canvas, label, MARGIN, detailTop + rowHeight / 2 + 15f, 46f, display, palette.accent, Paint.Align.LEFT)
        }
        val rowsTop = detailTop + labelHeight
        rows.forEachIndexed { i, row -> drawRow(canvas, rowsTop + i * rowHeight, row) }
        if (bars.isNotEmpty()) drawBars(canvas, rowsTop)
        drawBrand(canvas, brandLine)
    }

    private val rowHeight get() = if (format == Format.SQUARE) 70f else 88f
    private val barHeight get() = DOT_STEP * if (format == Format.SQUARE) 8 else 12

    /** With a label under every bar there is also room for its time. */
    private val showsBarTimes get() = bars.size <= MAX_BARS_WITH_TIME && bars.all { it.label.isNotEmpty() }

    private fun drawRow(canvas: Canvas, top: Float, row: Row) {
        val center = top + rowHeight / 2
        val baseline = center + 15f
        drawText(canvas, row.value, W - MARGIN, baseline, 46f, display, palette.ink, Paint.Align.RIGHT)
        val valueLeft = W - MARGIN - text.measureText(row.value)
        var left = MARGIN
        if (row.icon != null) {
            val radius = 28f
            drawRoundIcon(canvas, row.icon, left + radius, center, radius)
            left += 2 * radius + 22f
        }
        drawText(canvas, row.name, left, baseline, 42f, sans, palette.ink, Paint.Align.LEFT, valueLeft - left - 40f, cutOff = true)
        // Dots lead the eye from the name to its value.
        val shownName = TextUtils.ellipsize(row.name, text, valueLeft - left - 40f, TextUtils.TruncateAt.END)
        fill.color = ColorUtils.setAlphaComponent(palette.ink, 0x59)
        var x = valueLeft - 26f
        val stop = left + text.measureText(shownName.toString()) + 22f
        while (x > stop) {
            canvas.drawCircle(x, baseline - 4f, 2.6f, fill)
            x -= DOT_STEP
        }
    }

    /** Bars made of the same dots as the art. */
    private fun drawBars(canvas: Canvas, top: Float) {
        val slot = (W - 2 * MARGIN) / bars.size
        val ground = top + barHeight
        val most = bars.maxOf { it.ms }.coerceAtLeast(1L)
        val rows = (barHeight / DOT_STEP).toInt()
        // The more bars there are, the fewer dots fit side by side in each.
        val columns = ((slot - BAR_GAP) / DOT_STEP).toInt().coerceIn(1, BAR_COLUMNS)
        val radius = min(5.4f, slot * 0.36f)
        bars.forEachIndexed { i, bar ->
            val center = MARGIN + (i + 0.5f) * slot
            val filled = if (bar.ms == 0L) 0 else (rows * bar.ms.toFloat() / most).roundToInt().coerceAtLeast(1)
            // An empty bar keeps one faint row, so its place is not empty.
            fill.color = if (filled == 0) ColorUtils.setAlphaComponent(palette.ink, 0x4D) else palette.accent
            for (row in 0 until maxOf(filled, 1)) {
                for (column in 0 until columns) {
                    val x = center + (column - (columns - 1) / 2f) * DOT_STEP
                    canvas.drawCircle(x, ground - (row + 0.5f) * DOT_STEP, radius, fill)
                }
            }
            if (showsBarTimes) {
                drawText(canvas, bar.label, center, ground + 46f, 30f, sans, palette.ink, Paint.Align.CENTER, slot - 12f)
                drawText(canvas, duration(bar.ms), center, ground + 84f, 30f, display, palette.ink, Paint.Align.CENTER, slot - 12f)
            } else if (bar.label.isNotEmpty()) {
                text.typeface = sans
                text.textSize = 30f
                // Wider than its bar, so the outer ones move in to stay in line with the rest of the card.
                val half = text.measureText(bar.label) / 2
                val x = center.coerceIn(MARGIN + half, W - MARGIN - half)
                drawText(canvas, bar.label, x, ground + 46f, 30f, sans, palette.ink, Paint.Align.CENTER)
            }
        }
    }

    private fun spanOf(picture: DotPicture): ClosedFloatingPointRange<Float> {
        val heights = picture.y.sortedArray()
        val specks = if (picture.hasSpecks) (heights.size * 0.015f).toInt() else 0
        return heights[specks]..heights[heights.lastIndex - specks]
    }

    /** Fits the art between the header and the number. It fades out where the number starts. */
    private fun drawArt(canvas: Canvas, topLine: Float, numberTop: Float) {
        val picture = art ?: return
        val top = topLine + 56f
        val bottom = numberTop + 20f
        val scale = min(W / DotPicture.WIDTH * 0.98f, (bottom - top) / (artSpan.endInclusive - artSpan.start))
        val middle = (artSpan.start + artSpan.endInclusive) / 2
        val fadeFrom = numberTop - 100f
        val fadeTo = numberTop + 60f
        // A little bigger than on the usage screen, so the art holds up on its own.
        val radius = picture.dotSize * scale / 2 * 1.12f
        for (i in 0 until picture.count) {
            val x = CX + (picture.x[i] - DotPicture.CENTER_X) * scale
            val y = (top + bottom) / 2 + (picture.y[i] - middle) * scale
            if (y < topLine + 30f) continue
            val fade = ((fadeTo - y) / (fadeTo - fadeFrom)).coerceIn(0f, 1f)
            val alpha = (picture.alpha[i].coerceIn(0f, 1f) * fade * 255).toInt()
            if (alpha <= 2) continue
            val color = ColorUtils.blendARGB(palette.ink, palette.accent, picture.tone[i].coerceIn(0f, 1f))
            fill.color = ColorUtils.setAlphaComponent(color, alpha)
            canvas.drawCircle(x, y, radius, fill)
        }
    }

    /** What the card is about on the left, and its date on the right. */
    private fun drawHeader(canvas: Canvas, c: StoryCardContent, baseline: Float) {
        drawText(canvas, dateText, W - MARGIN, baseline, 34f, sans, palette.ink, Paint.Align.RIGHT)
        val dateLeft = W - MARGIN - text.measureText(dateText)
        var left = MARGIN
        c.icon?.let {
            val radius = 30f
            drawRoundIcon(canvas, it, left + radius, baseline - 16f, radius)
            left += 2 * radius + 17f
        }
        drawText(canvas, title, left, baseline, 46f, display, palette.ink, Paint.Align.LEFT, dateLeft - left - 40f, cutOff = true)
    }

    private fun drawRoundIcon(canvas: Canvas, icon: Bitmap, x: Float, y: Float, radius: Float) {
        val scale = 2 * radius / icon.width
        iconMatrix.setScale(scale, scale)
        iconMatrix.postTranslate(x - radius, y - radius)
        iconPaint.shader = BitmapShader(icon, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(iconMatrix) }
        canvas.drawCircle(x, y, radius, iconPaint)
    }

    /** Text that is too wide shrinks, or ends in dots with [cutOff]. */
    private fun drawText(
        canvas: Canvas, value: String, x: Float, y: Float, size: Float, typeface: Typeface, color: Int, align: Paint.Align,
        maxWidth: Float = W - 2 * MARGIN, cutOff: Boolean = false
    ) {
        text.typeface = typeface
        text.textSize = size
        text.color = color
        text.textAlign = align
        var shown = value
        val width = text.measureText(value)
        if (width > maxWidth) {
            if (cutOff) shown = TextUtils.ellipsize(value, text, maxWidth, TextUtils.TruncateAt.END).toString()
            else text.textSize = size * maxWidth / width
        }
        canvas.drawText(shown, x, y, text)
    }

    /** A quiet "tracked with" in front of the logo and name, like on the focus card. */
    private fun drawBrand(canvas: Canvas, baseline: Float) {
        val size = 36f
        val gap = size * 0.4f
        val lead = context.getString(R.string.card_brand_lead)
        val leadSize = size * FocusAchievementCardView.BRAND_LEAD_SIZE
        drawText(canvas, lead, MARGIN, baseline, leadSize, sans,
            ColorUtils.setAlphaComponent(palette.ink, FocusAchievementCardView.BRAND_LEAD_ALPHA), Paint.Align.LEFT)
        val left = MARGIN + text.measureText(lead) + gap
        // The logo stroke spans x 266 to 533 and y 66 to 733 of its 800 unit box.
        val logoHeight = size * 1.2f
        val scale = logoHeight / 667f
        canvas.withSave {
            translate(left - 266f * scale, baseline - size * 0.35f - logoHeight / 2 - 66f * scale)
            scale(scale, scale)
            line.color = palette.ink
            line.strokeWidth = 66.7f
            drawPath(logoPath, line)
        }
        drawText(canvas, context.getString(R.string.focus_card_brand), left + 267f * scale + gap, baseline, size,
            display, palette.ink, Paint.Align.LEFT)
    }

    /** The average time on one video. It is often a few seconds, so those count here. */
    private fun attentionSpan(card: StoryCard): String {
        if (card.videos == 0) return duration(0L)
        val seconds = card.videoMs / card.videos / 1000
        return if (seconds < 60) context.getString(R.string.story_card_seconds, seconds) else duration(seconds * 1000)
    }

    private fun duration(ms: Long): String =
        if (ms == 0L) context.getString(R.string.story_card_no_time) else TimeTools.formatDuration(ms)

    private fun dateText(start: LocalDate, end: LocalDate): String {
        val locale = Locale.getDefault()
        if (start == end) return end.format(DateTimeFormatter.ofPattern("EEE, MMM d", locale))
        // The same day can come up twice in more than a year, so those say the year instead.
        val isLong = !end.isBefore(start.plusYears(1))
        val day = DateTimeFormatter.ofPattern(if (isLong) "MMM yyyy" else "MMM d", locale)
        return context.getString(R.string.usage_date_range, start.format(day), end.format(day))
    }

    private companion object {
        const val W = FocusAchievementCardView.W
        const val CX = W / 2
        const val CORNER = 56f
        const val MARGIN = 90f
        const val DOT_STEP = 15f
        const val BAR_COLUMNS = 5
        const val BAR_GAP = 7f
        const val MAX_BARS_WITH_TIME = 7
        const val HOUR_LABEL_EVERY = 6

        /** Room under the bars for their labels, and for the time below each label. */
        const val BAR_LABELS = 52f
        const val BAR_LABELS_WITH_TIME = 90f
    }
}
