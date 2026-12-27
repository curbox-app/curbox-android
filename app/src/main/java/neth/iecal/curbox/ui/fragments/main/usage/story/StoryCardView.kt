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
import java.text.Bidi
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws a story card: the art, one big number, and the [detail] the user picked under it. What the number is and
 * which days it covers sit right below it, since a story is only looked at for a moment.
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

    /** Says what [number] is, and reads on from it: "3h 7m" "on my phone". */
    private var label = ""

    /** The days [number] covers. */
    private var dateText = ""

    /** How these days went better than the ones before, if they did. */
    private var progress: String? = null

    /** Says what [rows] are, when their names alone do not. */
    private var rowsTitle: String? = null
    private var rows = emptyList<Row>()
    private var bars = emptyList<Bar>()

    /** The bar that stands out, or -1 if they are all alike. */
    private var topBar = -1
    private var topBarNote = ""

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
        val card = c.card
        val start = if (detail.days > 0) card.end.minusDays(detail.days - 1L) else card.start
        val peakHour = card.focus?.hours?.maxByOrNull { it.second }?.first.takeIf { detail == StoryCardDetail.FOCUS_HOURS }
        val isAttention = detail == StoryCardDetail.ATTENTION
        number = when {
            peakHour != null -> peakHour
            isAttention -> attentionSpan(card)
            // A few days add up to a number that says little, while everybody knows what a day is like.
            detail.days > 0 -> duration(card.dailyAverage(detail.days))
            else -> duration(card.totalMs)
        }
        label = when {
            peakHour != null -> context.getString(R.string.story_card_peak_hour_label)
            isAttention && c.appName != null -> context.getString(R.string.story_card_attention_label_on, c.appName)
            isAttention -> context.getString(R.string.story_card_attention_label_phone)
            card.focus != null -> card.focus.label
            c.appName != null ->
                context.getString(if (detail.days > 0) R.string.story_card_on_app_daily else R.string.story_card_on_app, c.appName)
            else -> context.getString(if (detail.days > 0) R.string.story_card_on_phone_daily else R.string.story_card_on_phone)
        }
        dateText = dateText(start, card.end)
        progress = when (detail) {
            StoryCardDetail.WEEK -> card.savedADay(LocalDate.now())
                ?.let { context.getString(R.string.story_card_saved_a_day, duration(it)) }
            StoryCardDetail.FOCUS_CHART -> card.focus?.progress
            else -> null
        }
        rowsTitle = when (detail) {
            StoryCardDetail.TOP_APPS, StoryCardDetail.TOP_SITES, StoryCardDetail.FOCUS_GROUPS -> context.getString(detail.label)
            else -> null
        }
        rows = rowsFor(c)
        bars = barsFor(card)
        topBar = topBarOf(card)
        topBarNote = when {
            // The time in this hour adds up over many days, so on its own it would look wrong.
            topBar < 0 || detail == StoryCardDetail.FOCUS_HOURS -> ""
            !showsBarTimes -> duration(bars[topBar].ms)
            else -> context.getString(if (card.focus != null) R.string.story_card_best_bar else R.string.story_card_lowest_bar)
        }
        summary = when {
            peakHour != null -> context.getString(R.string.story_card_summary, context.getString(R.string.story_card_peak_hour), number)
            isAttention -> context.getString(
                R.string.story_card_summary,
                c.appName?.let { context.getString(R.string.story_card_attention_on, it) } ?: context.getString(R.string.story_card_attention),
                number
            )
            else -> context.getString(R.string.story_card_sentence, number, label)
        }
        contentDescription = context.getString(R.string.story_card_description, summary, dateText)
        invalidate()
    }

    /** Focus is best at its highest. Screen time is best at its lowest, but only among days that are over and have a time. */
    private fun topBarOf(card: StoryCard): Int {
        if (bars.none { it.ms > 0L }) return -1
        if (card.focus != null) return bars.indices.maxByOrNull { bars[it].ms } ?: -1
        val over = if (card.end == LocalDate.now()) bars.dropLast(1) else bars
        if (over.any { it.ms == 0L }) return -1
        return over.indices.minByOrNull { over[it].ms } ?: -1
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
                Row(dayName(c.card.end.minusDays(i.toLong()), weekday), duration(ms))
            }
        }
    }

    private fun barsFor(card: StoryCard): List<Bar> = when (detail) {
        StoryCardDetail.WEEK -> {
            val days = card.days.takeLast(detail.days)
            val weekday = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())
            days.mapIndexed { i, ms -> Bar(dayName(card.end.minusDays((days.lastIndex - i).toLong()), weekday), ms) }
        }
        StoryCardDetail.FOCUS_CHART -> card.focus?.bars.orEmpty().map { (label, ms) -> Bar(label, ms) }
        StoryCardDetail.FOCUS_HOURS -> card.focus?.hours.orEmpty().mapIndexed { hour, (label, ms) ->
            Bar(if (hour % HOUR_LABEL_EVERY == 0) label else "", ms)
        }
        else -> emptyList()
    }

    /** Today is called that, since it is not over yet and looks short next to the other days. */
    private fun dayName(day: LocalDate, weekday: DateTimeFormatter): String =
        if (day == LocalDate.now()) context.getString(R.string.story_card_today) else day.format(weekday)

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
        val isSquare = format == Format.SQUARE
        val brandLine = if (isStory) 1610f else h - 76f
        val titleHeight = if (rowsTitle != null) ROWS_TITLE else 0f
        val noteHeight = if (topBarNote.isNotEmpty()) BAR_NOTE else 0f
        val barsHeight = if (bars.isEmpty()) 0f else noteHeight + barHeight + if (showsBarTimes) BAR_LABELS_WITH_TIME else BAR_LABELS
        val detailHeight = titleHeight + rows.size * rowHeight + barsHeight
        val isAlone = detailHeight == 0f
        val detailTop = brandLine - (if (isSquare) 84f else 110f) - detailHeight

        val numberSize = when {
            isAlone -> if (isSquare) 320f else 380f
            else -> if (isSquare) 220f else 300f
        }
        val labelSize = if (isAlone) 92f else if (isSquare) 60f else 76f
        val lastLine = if (isAlone) brandLine - 130f else detailTop - if (isSquare) 34f else 52f
        val dateY = if (progress != null) lastLine - 54f else lastLine
        val labelY = dateY - 42f - labelSize * 0.34f
        val numberY = labelY - labelSize * 1.22f

        drawArt(canvas, if (isStory) 290f else 64f, numberY - numberSize * 0.77f)
        // The first digit has some room on its left, so it starts a little earlier to line up with the rest.
        drawNumber(canvas, MARGIN - numberSize * 0.027f, numberY, numberSize)
        drawLabel(canvas, c.icon, labelY, labelSize)
        drawText(canvas, dateText, MARGIN, dateY, DATE_SIZE, sans, ColorUtils.setAlphaComponent(palette.ink, QUIET), Paint.Align.LEFT)
        progress?.let { drawText(canvas, it, MARGIN, lastLine, DATE_SIZE, sans, palette.ink, Paint.Align.LEFT) }

        rowsTitle?.let {
            drawText(canvas, it, MARGIN, detailTop + ROWS_TITLE - 24f, 34f, sans,
                ColorUtils.setAlphaComponent(palette.ink, QUIET), Paint.Align.LEFT)
        }
        rows.forEachIndexed { i, row -> drawRow(canvas, detailTop + titleHeight + i * rowHeight, row) }
        if (bars.isNotEmpty()) drawBars(canvas, detailTop + noteHeight)
        drawBrand(canvas, brandLine)
    }

    /** The digits are what people read, so the units next to them are smaller. */
    private fun drawNumber(canvas: Canvas, x: Float, y: Float, size: Float) {
        val maxWidth = W - 2 * MARGIN
        if (Bidi.requiresBidi(number.toCharArray(), 0, number.length)) {
            // These letters reach far below the line, so they sit higher to stay clear of the label.
            drawText(canvas, number, x, y - size * 0.16f, size * 0.62f, display, palette.ink, Paint.Align.LEFT, maxWidth)
            return
        }
        val parts = NUMBER_PARTS.findAll(number).map { it.value }.toList()
        text.typeface = display
        text.color = palette.ink
        text.textAlign = Paint.Align.LEFT
        fun sizeOf(part: String) = if (part.first().isLetter() || part.first().isWhitespace()) size * UNIT_SIZE else size
        val width = parts.sumOf { part ->
            text.textSize = sizeOf(part)
            text.measureText(part).toDouble()
        }.toFloat()
        val shrink = min(1f, maxWidth / width)
        var left = x
        for (part in parts) {
            text.textSize = sizeOf(part) * shrink
            canvas.drawText(part, left, y, text)
            left += text.measureText(part)
        }
    }

    /** What the number is about, with the app's icon in front of it if there is one. */
    private fun drawLabel(canvas: Canvas, icon: Bitmap?, baseline: Float, size: Float) {
        var left = MARGIN
        if (icon != null) {
            val radius = size * 0.44f
            drawRoundIcon(canvas, icon, left + radius, baseline - size * 0.3f, radius)
            left += 2 * radius + size * 0.24f
        }
        val room = W - MARGIN - left
        text.typeface = display
        text.textSize = size
        // A long name first shrinks the line, and is cut off before that gets too small to read.
        val fitted = size * (room / text.measureText(label)).coerceIn(MIN_LABEL_SHRINK, 1f)
        drawText(canvas, label, left, baseline, fitted, display, palette.accent, Paint.Align.LEFT, room, cutOff = true)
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
            val isTop = i == topBar
            val stands = isTop || topBar < 0
            // An empty bar keeps one faint row, so its place is not empty.
            fill.color = when {
                filled == 0 -> ColorUtils.setAlphaComponent(palette.ink, 0x33)
                stands -> palette.accent
                else -> ColorUtils.setAlphaComponent(palette.ink, 0x73)
            }
            for (row in 0 until maxOf(filled, 1)) {
                for (column in 0 until columns) {
                    val x = center + (column - (columns - 1) / 2f) * DOT_STEP
                    canvas.drawCircle(x, ground - (row + 0.5f) * DOT_STEP, radius, fill)
                }
            }
            if (isTop && topBarNote.isNotEmpty()) {
                text.typeface = display
                text.textSize = 32f
                val half = text.measureText(topBarNote) / 2
                drawText(canvas, topBarNote, center.coerceIn(MARGIN + half, W - MARGIN - half), ground - filled * DOT_STEP - 16f,
                    32f, display, palette.accent, Paint.Align.CENTER)
            }
            if (showsBarTimes) {
                val color = if (isTop) palette.accent else palette.ink
                drawText(canvas, bar.label, center, ground + 46f, 30f, sans, color, Paint.Align.CENTER, slot - 12f)
                drawText(canvas, duration(bar.ms), center, ground + 84f, 30f, display, color, Paint.Align.CENTER, slot - 12f)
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

    /**
     * Fits the art between [top] and the number, where it fades out. Art taller than it is wide would get tiny
     * in there, so the lower part of it, such as stems or a reflection, may fall behind the number.
     */
    private fun drawArt(canvas: Canvas, top: Float, numberTop: Float) {
        val picture = art ?: return
        val bottom = numberTop + 20f
        val span = artSpan.endInclusive - artSpan.start
        val shown = if (span > DotPicture.WIDTH * TALL_ART) TALL_ART_SHOWN else 1f
        val scale = min(W / DotPicture.WIDTH * 0.98f, (bottom - top) / (span * shown))
        val artTop = top + max(0f, (bottom - top - span * scale) / 2)
        val fadeFrom = numberTop - 100f
        val fadeTo = numberTop + 60f
        // A little bigger than on the usage screen, so the art holds up on its own.
        val radius = picture.dotSize * scale / 2 * 1.12f
        for (i in 0 until picture.count) {
            val x = CX + (picture.x[i] - DotPicture.CENTER_X) * scale
            val y = artTop + (picture.y[i] - artSpan.start) * scale
            val fade = ((fadeTo - y) / (fadeTo - fadeFrom)).coerceIn(0f, 1f)
            val alpha = (picture.alpha[i].coerceIn(0f, 1f) * fade * 255).toInt()
            if (alpha <= 2) continue
            val color = ColorUtils.blendARGB(palette.ink, palette.accent, picture.tone[i].coerceIn(0f, 1f))
            fill.color = ColorUtils.setAlphaComponent(color, alpha)
            canvas.drawCircle(x, y, radius, fill)
        }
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

    /** Says how long ago the days were where that is quicker to grasp than their dates. */
    private fun dateText(start: LocalDate, end: LocalDate): String {
        val locale = Locale.getDefault()
        val today = LocalDate.now()
        val count = (end.toEpochDay() - start.toEpochDay()).toInt() + 1
        val name = when {
            count == 1 && end == today -> context.getString(R.string.story_card_today)
            count == 1 && end == today.minusDays(1) -> context.getString(R.string.story_card_yesterday)
            count in 2..MAX_NAMED_DAYS && end == today -> context.getString(R.string.focus_stats_last_days, count)
            else -> null
        }
        // The same day can come up twice in more than a year, so those say the year instead.
        val isLong = !end.isBefore(start.plusYears(1))
        val day = DateTimeFormatter.ofPattern(if (isLong) "MMM yyyy" else "MMM d", locale)
        val dates = when {
            count > 1 -> context.getString(R.string.usage_date_range, start.format(day), end.format(day))
            name == null -> end.format(DateTimeFormatter.ofPattern("EEE, MMM d", locale))
            else -> end.format(day)
        }
        return if (name == null) dates else context.getString(R.string.story_card_when, name, dates)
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
        const val MAX_NAMED_DAYS = 31
        const val DATE_SIZE = 38f

        /** How strong text is that only adds to the rest. */
        const val QUIET = 0xB3

        /** The size of the "h" and "m" next to the digits. */
        const val UNIT_SIZE = 0.52f
        val NUMBER_PARTS = Regex("[\\p{L}\\s]+|[^\\p{L}\\s]+")

        const val MIN_LABEL_SHRINK = 0.6f

        /** Art is tall when its height is more than this share of its width, and then this much of it always shows. */
        const val TALL_ART = 0.7f
        const val TALL_ART_SHOWN = 0.72f

        const val ROWS_TITLE = 58f

        /** Room above the bars for the note on the one that stands out. */
        const val BAR_NOTE = 48f

        /** Room under the bars for their labels, and for the time below each label. */
        const val BAR_LABELS = 52f
        const val BAR_LABELS_WITH_TIME = 90f
    }
}
