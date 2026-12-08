package neth.iecal.curbox.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.util.AttributeSet
import android.view.View
import android.view.animation.OvershootInterpolator
import com.google.android.material.color.MaterialColors
import kotlin.math.min

/** An empty ring that fills up and draws a check when a step is done. */
class CheckMarkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var isDone = false
    private var progress = 0f
    private var animator: ValueAnimator? = null

    private val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = MaterialColors.getColor(this@CheckMarkView, com.google.android.material.R.attr.colorOutline)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = primary }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = MaterialColors.getColor(this@CheckMarkView, com.google.android.material.R.attr.colorOnPrimary)
    }
    private val check = Path()
    private val drawnCheck = Path()
    private val measure = PathMeasure()
    private val grow = OvershootInterpolator(2.5f)

    fun setDone(done: Boolean, animate: Boolean) {
        if (done == isDone) return
        isDone = done
        animator?.cancel()
        val end = if (done) 1f else 0f
        if (!animate) {
            progress = end
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(progress, end).apply {
            duration = 520L
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val size = min(w, h).toFloat()
        ringPaint.strokeWidth = size * 0.075f
        checkPaint.strokeWidth = size * 0.1f
        check.reset()
        check.moveTo(size * 0.31f, size * 0.52f)
        check.lineTo(size * 0.45f, size * 0.65f)
        check.lineTo(size * 0.7f, size * 0.37f)
        measure.setPath(check, false)
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val center = size / 2f
        // Leaves room for the fill to overshoot.
        val radius = size * 0.42f
        if (progress < 1f) canvas.drawCircle(center, center, radius - ringPaint.strokeWidth / 2f, ringPaint)
        if (progress <= 0f) return
        val filled = grow.getInterpolation((progress / 0.6f).coerceIn(0f, 1f)).coerceIn(0f, 1.18f)
        canvas.drawCircle(center, center, radius * filled, fillPaint)
        val drawn = ((progress - 0.4f) / 0.6f).coerceIn(0f, 1f)
        if (drawn <= 0f) return
        drawnCheck.rewind()
        measure.getSegment(0f, measure.length * drawn, drawnCheck, true)
        canvas.drawPath(drawnCheck, checkPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.end()
        super.onDetachedFromWindow()
    }
}
