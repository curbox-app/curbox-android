package neth.iecal.curbox.ui.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/** A button that fills up while it is held down. */
class HoldButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialButtonStyle
) : MaterialButton(context, attrs, defStyleAttr) {

    var onHoldChanged: ((isHeld: Boolean) -> Unit)? = null

    /** From 0 to 1. */
    var progress = 0f
        set(value) {
            field = value
            invalidate()
        }

    private val outline = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.blendARGB(
            MaterialColors.getColor(this@HoldButton, com.google.android.material.R.attr.colorSurfaceContainerHighest),
            MaterialColors.getColor(this@HoldButton, androidx.appcompat.R.attr.colorPrimary),
            0.38f
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val top = insetTop.toFloat()
        val bottom = (h - insetBottom).toFloat()
        val radius = (bottom - top) / 2f
        outline.reset()
        outline.addRoundRect(0f, top, w.toFloat(), bottom, radius, radius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (progress > 0f) {
            canvas.save()
            // Centered text is drawn by scrolling the view, and the fill must not scroll along.
            canvas.translate(scrollX.toFloat(), scrollY.toFloat())
            canvas.clipPath(outline)
            val filled = width * progress
            if (layoutDirection == LAYOUT_DIRECTION_RTL) {
                canvas.drawRect(width - filled, 0f, width.toFloat(), height.toFloat(), fillPaint)
            } else {
                canvas.drawRect(0f, 0f, filled, height.toFloat(), fillPaint)
            }
            canvas.restore()
        }
        super.onDraw(canvas)
    }

    // A tap does nothing here. Only screen readers and keyboards reach performClick().
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isPressed = true
                onHoldChanged?.invoke(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                onHoldChanged?.invoke(false)
            }
        }
        return true
    }
}
