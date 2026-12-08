package neth.iecal.curbox.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.animation.LinearInterpolator
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.animation.PathInterpolatorCompat

/** A headline whose lines rise one after the other, each from behind its own edge. */
class RevealTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private var animator: ValueAnimator? = null

    /** Milliseconds into the reveal. Null once the text stands still. */
    private var elapsed: Float? = null

    /** Keeps the text out of sight until [reveal]. */
    fun hold() {
        animator?.cancel()
        elapsed = 0f
        invalidate()
    }

    fun reveal(delayMs: Long = 0L) {
        hold()
        // More lines than any headline has, so the last one always gets to finish.
        val total = LINE_MS + LINE_GAP_MS * 10
        animator = ValueAnimator.ofFloat(0f, total).apply {
            duration = total.toLong()
            startDelay = delayMs
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = it.animatedValue as Float
                elapsed = if (now >= total) null else now
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val now = elapsed
        val lines = layout
        if (now == null || lines == null) {
            super.onDraw(canvas)
            return
        }
        for (line in 0 until lines.lineCount) {
            val progress = ((now - line * LINE_GAP_MS) / LINE_MS).coerceIn(0f, 1f)
            if (progress == 0f) continue
            val top = (totalPaddingTop + lines.getLineTop(line)).toFloat()
            // Tight line spacing lets letters like g reach below their line.
            val bottom = totalPaddingTop + lines.getLineBaseline(line) + paint.fontMetrics.bottom
            val hidden = 1f - EASE.getInterpolation(progress)
            canvas.save()
            canvas.clipRect(0f, top, width.toFloat(), bottom)
            canvas.translate(0f, hidden * (bottom - top))
            canvas.rotate(hidden * 5f, 0f, bottom)
            // The other lines move along, so cut them off here, including letters that hang down from above.
            val ownTop = if (line == 0) top else {
                maxOf(top, totalPaddingTop + lines.getLineBaseline(line - 1) + paint.fontMetrics.descent)
            }
            canvas.clipRect(0f, ownTop, width.toFloat(), bottom)
            super.onDraw(canvas)
            canvas.restore()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        elapsed = null
        super.onDetachedFromWindow()
    }

    private companion object {
        const val LINE_MS = 620f
        const val LINE_GAP_MS = 95f
        val EASE = PathInterpolatorCompat.create(0.16f, 1f, 0.3f, 1f)
    }
}
