package neth.iecal.curbox.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.min

/**
 * A round sample of a theme: its main color on top and two helper colors below. The picked one
 * shrinks inside a ring, like the system's own color picker.
 */
class ThemeSwatchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val ringWidth = 2f * density
    private val ringGap = 4f * density

    private val topPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val startPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val endPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ringWidth
        color = MaterialColors.getColor(this@ThemeSwatchView, androidx.appcompat.R.attr.colorPrimary)
    }
    private val oval = RectF()

    private var picked = 0f
    private var animator: ValueAnimator? = null

    fun setColors(top: Int, bottomStart: Int, bottomEnd: Int) {
        topPaint.color = top
        startPaint.color = bottomStart
        endPaint.color = bottomEnd
        invalidate()
    }

    fun setPicked(isPicked: Boolean, animate: Boolean) {
        val end = if (isPicked) 1f else 0f
        animator?.cancel()
        if (!animate) {
            picked = end
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(picked, end).apply {
            duration = 180L
            addUpdateListener {
                picked = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val outer = min(width, height) / 2f
        val radius = outer - (ringWidth + ringGap) * picked

        if (picked > 0f) {
            ringPaint.alpha = (255 * picked).toInt()
            canvas.drawCircle(cx, cy, outer - ringWidth / 2f, ringPaint)
        }

        oval.set(cx - radius, cy - radius, cx + radius, cy + radius)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        canvas.drawArc(oval, 180f, 180f, true, topPaint)
        canvas.drawArc(oval, 90f, 90f, true, if (rtl) endPaint else startPaint)
        canvas.drawArc(oval, 0f, 90f, true, if (rtl) startPaint else endPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
