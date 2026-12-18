package neth.iecal.curbox.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.annotation.ColorInt
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.color.MaterialColors
import kotlin.math.abs

/**
 * Bars built from colored parts stacked on each other, such as focus time split by group, over
 * gridlines at the ticks it is given. Tapping a bar only reports its index: the screen decides
 * what is selected. When a bar is selected the others fade back.
 */
class StackedBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Segment(val value: Float, @ColorInt val color: Int)

    /** [label] is drawn under the bar when it is not null. */
    data class Bar(val segments: List<Segment>, val label: String?) {
        val total: Float get() = segments.fold(0f) { sum, segment -> sum + segment.value }
    }

    data class Tick(val value: Float, val label: String)

    private var bars: List<Bar> = emptyList()
    private var ticks: List<Tick> = emptyList()
    private var axisMax = 1f
    private var selectedIndex = -1
    private var onBarTapped: ((Int) -> Unit)? = null

    // Bar heights as a share of the chart, so a new range grows out of the old one.
    private var fromHeights = FloatArray(0)
    private var toHeights = FloatArray(0)
    private var progress = 1f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 350L
        interpolator = FastOutSlowInInterpolator()
        addUpdateListener {
            progress = it.animatedValue as Float
            invalidate()
        }
    }

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    private val segmentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint().apply { strokeWidth = 1f }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val selectedLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val rect = RectF()
    private val topPath = Path()
    private val topRadii = FloatArray(8)
    // Reused by onDraw, which must not allocate.
    private val segmentRects = mutableListOf<RectF>()
    private var segmentColors = IntArray(4)

    init {
        isClickable = true
        isFocusable = true
    }

    /** [ticks] must start at zero; the last one is the top of the chart. */
    fun setData(bars: List<Bar>, ticks: List<Tick>, selected: Int) {
        selectedIndex = selected
        if (bars == this.bars && ticks == this.ticks) {
            invalidate()
            return
        }
        val shown = FloatArray(toHeights.size) { currentHeight(it) }
        this.bars = bars
        this.ticks = ticks
        axisMax = ticks.lastOrNull()?.value?.takeIf { it > 0f } ?: 1f
        toHeights = FloatArray(bars.size) { (bars[it].total / axisMax).coerceIn(0f, 1f) }
        fromHeights = if (shown.size == bars.size) shown else FloatArray(bars.size)
        resolveColors()
        animator.cancel()
        progress = 0f
        animator.start()
    }

    fun setSelectedIndex(index: Int) {
        selectedIndex = index
        invalidate()
    }

    fun setOnBarTappedListener(listener: (Int) -> Unit) {
        onBarTapped = listener
    }

    private fun currentHeight(index: Int): Float {
        val from = fromHeights.getOrElse(index) { 0f }
        val to = toHeights.getOrElse(index) { 0f }
        return from + (to - from) * progress
    }

    private fun resolveColors() {
        emptyPaint.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest)
        gridPaint.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant)
        val textColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
        tickPaint.color = textColor
        tickPaint.textSize = 10f * density
        labelPaint.color = textColor
        labelPaint.textSize = 11f * density
        selectedLabelPaint.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
        selectedLabelPaint.textSize = labelPaint.textSize
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resolveColors()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        progress = 1f
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (180 * density).toInt()
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(resolveSize(desiredHeight, heightMeasureSpec), MeasureSpec.EXACTLY)
        )
    }

    private fun tickAreaWidth(): Float =
        (ticks.maxOfOrNull { tickPaint.measureText(it.label) } ?: 0f) + 10f * density

    private fun chartRight(): Float = width - paddingEnd - tickAreaWidth()

    private fun slotWidth(): Float = (chartRight() - paddingStart) / bars.size.coerceAtLeast(1)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bars.isEmpty()) return

        val labelArea = 22f * density
        val chartLeft = paddingStart.toFloat()
        val chartRight = chartRight()
        val chartTop = paddingTop + 8f * density
        val chartBottom = height - paddingBottom - labelArea
        val chartHeight = chartBottom - chartTop

        val textMiddle = (tickPaint.descent() + tickPaint.ascent()) / 2f
        for (tick in ticks) {
            val y = chartBottom - chartHeight * (tick.value / axisMax)
            canvas.drawLine(chartLeft, y, chartRight, y, gridPaint)
            canvas.drawText(tick.label, chartRight + 8f * density, y - textMiddle, tickPaint)
        }

        val slot = slotWidth()
        val barWidth = (slot * 0.6f).coerceIn(2f * density, 24f * density)
        val radius = (barWidth / 2f).coerceAtMost(4f * density)
        val gap = 2f * density
        val minHeight = 3f * density
        val hasSelection = selectedIndex in bars.indices
        for (i in 0 until 4) topRadii[i] = radius

        for ((index, bar) in bars.withIndex()) {
            val cx = chartLeft + slot * index + slot / 2f
            val left = cx - barWidth / 2f
            val right = cx + barWidth / 2f
            val total = bar.total
            val dim = hasSelection && index != selectedIndex

            if (total <= 0f) {
                rect.set(left, chartBottom - minHeight, right, chartBottom)
                canvas.drawRoundRect(rect, radius, radius, emptyPaint)
                continue
            }

            val barHeight = (chartHeight * currentHeight(index)).coerceAtLeast(minHeight)
            val pxPerValue = barHeight / total
            var count = 0
            var base = chartBottom
            for ((segmentIndex, segment) in bar.segments.withIndex()) {
                val height = segment.value * pxPerValue
                val top = base - height
                // A sliver of surface between parts keeps neighbors apart without an outline.
                val bottom = if (segmentIndex == 0) base else base - gap
                if (bottom - top >= 1f) {
                    if (count == segmentRects.size) segmentRects.add(RectF())
                    if (count == segmentColors.size) segmentColors = segmentColors.copyOf(count * 2)
                    segmentRects[count].set(left, top, right, bottom)
                    segmentColors[count] = segment.color
                    count++
                }
                base = top
            }

            for (i in 0 until count) {
                segmentPaint.color = segmentColors[i]
                if (dim) segmentPaint.alpha = DIMMED_ALPHA
                val segmentRect = segmentRects[i]
                if (i == count - 1) {
                    topPath.reset()
                    topPath.addRoundRect(segmentRect, topRadii, Path.Direction.CW)
                    canvas.drawPath(topPath, segmentPaint)
                } else {
                    canvas.drawRect(segmentRect, segmentPaint)
                }
            }
        }

        val labelY = chartBottom + labelArea * 0.72f
        val labelMax = width - paddingEnd.toFloat()
        for ((index, bar) in bars.withIndex()) {
            val label = bar.label ?: continue
            val paint = if (index == selectedIndex) selectedLabelPaint else labelPaint
            val halfWidth = paint.measureText(label) / 2f
            val minX = chartLeft + halfWidth
            val cx = (chartLeft + slot * index + slot / 2f).coerceIn(minX, (labelMax - halfWidth).coerceAtLeast(minX))
            canvas.drawText(label, cx, labelY, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }

            MotionEvent.ACTION_UP -> {
                val moved = abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop
                if (!moved && bars.isNotEmpty()) {
                    val index = ((event.x - paddingStart) / slotWidth()).toInt().coerceIn(0, bars.lastIndex)
                    onBarTapped?.invoke(index)
                    performClick()
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        const val DIMMED_ALPHA = 80
    }
}
