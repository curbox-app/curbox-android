package neth.iecal.curbox.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.min

/**
 * A round sample of a theme: its main color on top and two helper colors below. It can show an app
 * icon instead. The picked one shrinks inside a ring, like the system's own color picker.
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

    private var icon: Drawable? = null
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val iconMatrix = Matrix()
    // Keeps a white icon from melting into a light card.
    private val iconOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = MaterialColors.getColor(this@ThemeSwatchView, com.google.android.material.R.attr.colorOutlineVariant)
    }

    private var picked = 0f
    private var animator: ValueAnimator? = null

    fun setColors(top: Int, bottomStart: Int, bottomEnd: Int) {
        topPaint.color = top
        startPaint.color = bottomStart
        endPaint.color = bottomEnd
        invalidate()
    }

    fun setIcon(drawable: Drawable) {
        icon = drawable
        makeIconShader()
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        makeIconShader()
    }

    /**
     * Draws the icon's layers without the phone's icon shape, so every phone shows the same circle.
     * The phone shows only the middle two thirds of each layer, so they spill past the edges here.
     */
    private fun makeIconShader() {
        val icon = icon ?: return
        val size = min(width, height)
        if (size <= 0) return
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val bitmapCanvas = Canvas(bitmap)
        val layers = (icon as? AdaptiveIconDrawable)?.let { listOfNotNull(it.background, it.foreground) }
        if (layers != null) {
            val spill = size / 4
            for (layer in layers) {
                layer.setBounds(-spill, -spill, size + spill, size + spill)
                layer.draw(bitmapCanvas)
            }
        } else {
            icon.setBounds(0, 0, size, size)
            icon.draw(bitmapCanvas)
        }
        iconPaint.shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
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

        val iconShader = iconPaint.shader
        if (iconShader != null) {
            val scale = 2f * radius / min(width, height)
            iconMatrix.setScale(scale, scale)
            iconMatrix.postTranslate(cx - radius, cy - radius)
            iconShader.setLocalMatrix(iconMatrix)
            canvas.drawCircle(cx, cy, radius, iconPaint)
            canvas.drawCircle(cx, cy, radius - iconOutlinePaint.strokeWidth / 2f, iconOutlinePaint)
            return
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
