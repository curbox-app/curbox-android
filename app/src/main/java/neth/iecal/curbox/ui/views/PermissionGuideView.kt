package neth.iecal.curbox.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.hardcoded.GuideStep
import neth.iecal.curbox.hardcoded.GuideStep.Action

/** The top of a small phone that acts out the taps of a permission guide, over and over. */
class PermissionGuideView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** Called with the index of the step being acted out. */
    var onStepShown: ((Int) -> Unit)? = null

    private var steps: List<GuideStep> = emptyList()
    private var shownStep = -1
    private var position = 0f
    private var animator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val ease = PathInterpolator(0.2f, 0f, 0f, 1f)

    private val screenColor = color(com.google.android.material.R.attr.colorSurface)
    private val rowColor = color(com.google.android.material.R.attr.colorSurfaceContainerHighest)
    private val lineColor = color(com.google.android.material.R.attr.colorOutlineVariant)
    private val outlineColor = color(com.google.android.material.R.attr.colorOutline)
    private val textColor = color(com.google.android.material.R.attr.colorOnSurface)
    private val primary = color(androidx.appcompat.R.attr.colorPrimary)
    private val onPrimary = color(com.google.android.material.R.attr.colorOnPrimary)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val appIcon = context.packageManager.getApplicationIcon(context.applicationInfo)

    private val phone = RectF()
    private val phoneClip = Path()
    private val rect = RectF()

    private fun color(attr: Int) = MaterialColors.getColor(this, attr)
    private fun dp(value: Float) = value * density

    fun setSteps(newSteps: List<GuideStep>) {
        steps = newSteps
        shownStep = -1
        restart()
    }

    private fun restart() {
        animator?.cancel()
        animator = null
        if (steps.isEmpty()) return
        // Without animations, hold the first step with the finger on its target.
        moveTo(if (ValueAnimator.areAnimatorsEnabled()) 0f else TAP_AT)
        if (!isAttachedToWindow || !isShown || !ValueAnimator.areAnimatorsEnabled()) return
        animator = ValueAnimator.ofFloat(0f, steps.size.toFloat()).apply {
            duration = STEP_MS * steps.size
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { moveTo(it.animatedValue as Float) }
            start()
        }
    }

    private fun moveTo(newPosition: Float) {
        position = newPosition.coerceIn(0f, steps.size - 0.0001f)
        val step = position.toInt()
        if (step != shownStep) {
            shownStep = step
            onStepShown?.invoke(step)
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restart()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            if (animator == null) restart()
        } else {
            animator?.cancel()
            animator = null
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val phoneWidth = minOf(w - dp(2f), dp(MAX_PHONE_WIDTH_DP))
        val left = (w - phoneWidth) / 2f
        // Runs past the bottom, so only the top of the phone shows.
        phone.set(left, dp(1f), left + phoneWidth, h + dp(40f))
        phoneClip.reset()
        phoneClip.addRoundRect(phone, dp(24f), dp(24f), Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (steps.isEmpty()) return
        val index = position.toInt()
        val time = position - index
        val step = steps[index]
        val previous = steps.getOrNull(index - 1)
        val enter = ease.getInterpolation(part(time, 0f, ENTER_UNTIL))

        canvas.save()
        canvas.clipPath(phoneClip)
        canvas.drawColor(screenColor)
        if (step.action.isOnTopOfScreen || previous == null) {
            // Nothing slides. A prompt or menu appears over the screen that is already there.
            // A prompt that follows another one replaces it.
            val hasPage = previous != null && !previous.action.isOnTopOfScreen
            if (hasPage) previous?.let { drawScreen(canvas, it, 1f) }
            drawScreen(canvas, step, time, appear = enter, overPrevious = hasPage)
        } else {
            canvas.save()
            canvas.translate(-phone.width() * enter, 0f)
            drawScreen(canvas, previous, 1f)
            canvas.translate(phone.width(), 0f)
            drawScreen(canvas, step, time)
            canvas.restore()
        }
        canvas.restore()

        stroke.color = outlineColor
        stroke.strokeWidth = dp(1.5f)
        canvas.drawRoundRect(phone, dp(24f), dp(24f), stroke)
    }

    private val Action.isOnTopOfScreen get() = this == Action.CONFIRM || this == Action.CHOICE || this == Action.MENU_ITEM

    private fun drawScreen(
        canvas: Canvas,
        step: GuideStep,
        time: Float,
        appear: Float = 1f,
        overPrevious: Boolean = false
    ) {
        when (step.action) {
            Action.ROW -> drawList(canvas, step, time)
            Action.SWITCH -> {
                drawSwitchPage(canvas, step, time)
                drawTitle(canvas, step.screen)
            }
            Action.CONFIRM, Action.CHOICE -> {
                if (!overPrevious) drawPlainPage(canvas, step.screen)
                drawDialog(canvas, step, time, appear)
            }
            Action.PAGE_BUTTON -> drawButtonPage(canvas, step, time)
            Action.MENU -> {
                drawPlainPage(canvas, step.screen)
                drawThreeDots(canvas)
                drawFinger(canvas, phone.right - dp(24f), phone.top + dp(30f), time)
            }
            Action.MENU_ITEM -> drawMenu(canvas, step, time, appear)
        }
    }

    private fun drawTitle(canvas: Canvas, title: String) {
        fill.color = screenColor
        canvas.drawRect(phone.left, phone.top, phone.right, phone.top + dp(TITLE_BOTTOM_DP), fill)
        val x = phone.left + dp(20f)
        val y = phone.top + dp(30f)
        stroke.color = textColor
        stroke.strokeWidth = dp(1.6f)
        canvas.drawLine(x + dp(4f), y - dp(4.5f), x, y, stroke)
        canvas.drawLine(x, y, x + dp(4f), y + dp(4.5f), stroke)
        drawText(canvas, title, x + dp(16f), y, phone.right - dp(44f), 14f, textColor, bold = true)
    }

    private fun drawList(canvas: Canvas, step: GuideStep, time: Float) {
        val scrolled = if (step.needsScroll) ease.getInterpolation(part(time, 0.28f, 0.5f)) else 1f
        val rowsAbove = if (step.needsScroll) SCROLLED_ROWS else 0
        var top = phone.top + dp(TITLE_BOTTOM_DP) - dp(ROW_STEP_DP) * (rowsAbove - 1).coerceAtLeast(0) * scrolled
        repeat(rowsAbove) {
            drawFillerRow(canvas, top, it)
            top += dp(ROW_STEP_DP)
        }
        step.section?.let {
            drawText(canvas, it, phone.left + dp(18f), top + dp(8f), phone.right - dp(14f), 11f, primary, bold = true)
            top += dp(22f)
        }
        val targetY = top + dp(ROW_HEIGHT_DP) / 2f
        drawTargetRow(canvas, step, top, part(time, TAP_AT - 0.14f, TAP_AT))
        top += dp(ROW_STEP_DP)
        repeat(3) {
            drawFillerRow(canvas, top, it + 1)
            top += dp(ROW_STEP_DP)
        }
        drawTitle(canvas, step.screen)
        drawFinger(canvas, phone.right - dp(52f), targetY, time)
    }

    private fun setRow(top: Float) {
        rect.set(phone.left + dp(12f), top, phone.right - dp(12f), top + dp(ROW_HEIGHT_DP))
    }

    private fun drawFillerRow(canvas: Canvas, top: Float, seed: Int) {
        setRow(top)
        fill.color = rowColor
        canvas.drawRoundRect(rect, dp(12f), dp(12f), fill)
        fill.color = lineColor
        canvas.drawCircle(rect.left + dp(22f), rect.centerY(), dp(10f), fill)
        drawLine(canvas, rect.left + dp(42f), rect.centerY(), dp(FILLER_WIDTHS_DP[seed % FILLER_WIDTHS_DP.size]))
    }

    private fun drawLine(canvas: Canvas, left: Float, centerY: Float, width: Float) {
        fill.color = lineColor
        canvas.drawRoundRect(left, centerY - dp(3.5f), left + width, centerY + dp(3.5f), dp(3.5f), dp(3.5f), fill)
    }

    private fun drawTargetRow(canvas: Canvas, step: GuideStep, top: Float, highlight: Float) {
        setRow(top)
        fill.color = ColorUtils.blendARGB(rowColor, primary, 0.28f * highlight)
        canvas.drawRoundRect(rect, dp(12f), dp(12f), fill)
        var textLeft = rect.left + dp(14f)
        if (step.isCurbox) {
            val radius = dp(11f)
            val centerX = rect.left + dp(22f)
            appIcon.setBounds(
                (centerX - radius).toInt(), (rect.centerY() - radius).toInt(),
                (centerX + radius).toInt(), (rect.centerY() + radius).toInt()
            )
            appIcon.draw(canvas)
            textLeft = rect.left + dp(42f)
        }
        drawText(canvas, step.target, textLeft, rect.centerY(), rect.right - dp(10f), 13f, textColor)
    }

    private fun drawSwitchPage(canvas: Canvas, step: GuideStep, time: Float) {
        val top = phone.top + dp(TITLE_BOTTOM_DP) + dp(6f)
        setRow(top)
        rect.bottom += dp(6f)
        val on = ease.getInterpolation(part(time, TAP_AT, TAP_AT + 0.12f))
        fill.color = rowColor
        canvas.drawRoundRect(rect, dp(14f), dp(14f), fill)

        val centerY = rect.centerY()
        val trackRight = rect.right - dp(12f)
        val trackLeft = trackRight - dp(34f)
        drawText(canvas, step.target, rect.left + dp(14f), centerY, trackLeft - dp(8f), 13f, textColor)

        fill.color = ColorUtils.blendARGB(lineColor, primary, on)
        canvas.drawRoundRect(trackLeft, centerY - dp(10f), trackRight, centerY + dp(10f), dp(10f), dp(10f), fill)
        val knobX = trackLeft + dp(10f) + dp(14f) * on
        fill.color = ColorUtils.blendARGB(outlineColor, onPrimary, on)
        canvas.drawCircle(knobX, centerY, dp(5.5f + 1.5f * on), fill)

        drawParagraph(canvas, phone.left + dp(26f), rect.bottom + dp(22f), phone.width() - dp(52f))
        drawFinger(canvas, trackRight - dp(17f), centerY, time)
    }

    private fun drawPlainPage(canvas: Canvas, title: String) {
        drawTitle(canvas, title)
        repeat(4) { drawFillerRow(canvas, phone.top + dp(TITLE_BOTTOM_DP) + dp(ROW_STEP_DP) * it, it) }
    }

    private fun drawParagraph(canvas: Canvas, left: Float, top: Float, width: Float) {
        drawLine(canvas, left, top, width)
        drawLine(canvas, left, top + dp(15f), width * 0.85f)
        drawLine(canvas, left, top + dp(30f), width * 0.5f)
    }

    private fun drawDialog(canvas: Canvas, step: GuideStep, time: Float, appear: Float) {
        fill.color = ColorUtils.setAlphaComponent(0xFF000000.toInt(), (90 * appear).toInt())
        canvas.drawRect(phone, fill)

        rect.set(phone.left + dp(22f), phone.top + dp(48f), phone.right - dp(22f), phone.top + dp(172f))
        val saved = canvas.saveLayerAlpha(phone, (255 * appear).toInt())
        canvas.translate(0f, dp(14f) * (1f - appear))
        fill.color = screenColor
        canvas.drawRoundRect(rect, dp(18f), dp(18f), fill)
        // Stacked buttons leave room for one line only.
        if (step.action == Action.CHOICE) {
            drawLine(canvas, rect.left + dp(18f), rect.top + dp(24f), rect.width() - dp(80f))
        } else {
            drawParagraph(canvas, rect.left + dp(18f), rect.top + dp(24f), rect.width() - dp(36f))
        }

        val left = rect.left + dp(18f)
        val right = rect.right - dp(18f)
        if (step.action == Action.CHOICE) {
            drawFillerButton(canvas, left, right, rect.bottom - dp(24f))
            drawTargetButton(canvas, step, left, right, rect.bottom - dp(58f), time)
        } else {
            val middle = rect.centerX()
            drawFillerButton(canvas, left, middle - dp(4f), rect.bottom - dp(30f))
            drawTargetButton(canvas, step, middle + dp(4f), right, rect.bottom - dp(30f), time)
        }
        canvas.restoreToCount(saved)
    }

    private fun drawFillerButton(canvas: Canvas, left: Float, right: Float, centerY: Float) {
        fill.color = rowColor
        canvas.drawRoundRect(left, centerY - dp(15f), right, centerY + dp(15f), dp(15f), dp(15f), fill)
        drawLine(canvas, (left + right) / 2f - dp(16f), centerY, dp(32f))
    }

    private fun drawTargetButton(
        canvas: Canvas, step: GuideStep, left: Float, right: Float, centerY: Float, time: Float
    ) {
        fill.color = primary
        canvas.drawRoundRect(left, centerY - dp(15f), right, centerY + dp(15f), dp(15f), dp(15f), fill)
        drawCenteredText(canvas, step.target, (left + right) / 2f, centerY, right - left - dp(12f), 13f, onPrimary)
        drawFinger(canvas, right - dp(26f), centerY + dp(6f), time)
    }

    private fun drawButtonPage(canvas: Canvas, step: GuideStep, time: Float) {
        drawTitle(canvas, step.screen)
        val left = phone.left + dp(20f)
        val right = phone.right - dp(20f)
        drawParagraph(canvas, left, phone.top + dp(66f), right - left)
        drawTargetButton(canvas, step, left, right, phone.top + dp(140f), time)
    }

    private fun drawThreeDots(canvas: Canvas) {
        fill.color = textColor
        for (i in -1..1) canvas.drawCircle(phone.right - dp(24f), phone.top + dp(30f) + dp(5.5f) * i, dp(1.8f), fill)
    }

    private fun drawMenu(canvas: Canvas, step: GuideStep, time: Float, appear: Float) {
        val right = phone.right - dp(12f)
        val top = phone.top + dp(22f)
        rect.set(right - minOf(dp(196f), phone.width() - dp(24f)), top, right, top + dp(50f))
        val saved = canvas.saveLayerAlpha(phone, (255 * appear).toInt())
        canvas.scale(0.85f + 0.15f * appear, 0.85f + 0.15f * appear, rect.right, rect.top)
        fill.color = ColorUtils.blendARGB(rowColor, primary, 0.28f * part(time, TAP_AT - 0.14f, TAP_AT))
        canvas.drawRoundRect(rect, dp(12f), dp(12f), fill)
        stroke.color = lineColor
        stroke.strokeWidth = dp(1f)
        canvas.drawRoundRect(rect, dp(12f), dp(12f), stroke)
        drawText(canvas, step.target, rect.left + dp(14f), rect.centerY(), rect.right - dp(10f), 13f, textColor)
        drawFinger(canvas, rect.right - dp(40f), rect.centerY() + dp(8f), time)
        canvas.restoreToCount(saved)
    }

    /** Glides in from below, presses at [TAP_AT], and leaves a ring behind. */
    private fun drawFinger(canvas: Canvas, x: Float, y: Float, time: Float) {
        val arrive = ease.getInterpolation(part(time, TAP_AT - 0.22f, TAP_AT - 0.04f))
        val leave = part(time, TAP_AT + 0.08f, TAP_AT + 0.16f)
        val visible = arrive * (1f - leave)
        if (visible <= 0f) return
        val fingerY = y + dp(46f) * (1f - arrive)

        val ring = part(time, TAP_AT, TAP_AT + 0.2f)
        if (ring > 0f && ring < 1f) {
            stroke.color = ColorUtils.setAlphaComponent(primary, (200 * (1f - ring)).toInt())
            stroke.strokeWidth = dp(2f)
            canvas.drawCircle(x, fingerY, dp(11f + 13f * ring), stroke)
        }
        val press = part(time, TAP_AT - 0.04f, TAP_AT) - part(time, TAP_AT, TAP_AT + 0.08f)
        val radius = dp(11f - 2.5f * press)
        fill.color = ColorUtils.setAlphaComponent(primary, (150 * visible).toInt())
        canvas.drawCircle(x, fingerY, radius, fill)
        stroke.color = ColorUtils.setAlphaComponent(onPrimary, (255 * visible).toInt())
        stroke.strokeWidth = dp(2f)
        canvas.drawCircle(x, fingerY, radius, stroke)
    }

    private fun setText(sizeDp: Float, color: Int, bold: Boolean) {
        // The picture has a fixed size, so its labels do not grow with the font setting.
        // The steps written below it do.
        text.textSize = dp(sizeDp)
        text.color = color
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun drawText(
        canvas: Canvas, value: String, left: Float, centerY: Float, right: Float,
        size: Float, color: Int, bold: Boolean = false
    ) {
        setText(size, color, bold)
        val fitted = TextUtils.ellipsize(value, text, right - left, TextUtils.TruncateAt.END).toString()
        canvas.drawText(fitted, left, centerY - (text.ascent() + text.descent()) / 2f, text)
    }

    private fun drawCenteredText(
        canvas: Canvas, value: String, centerX: Float, centerY: Float, maxWidth: Float, size: Float, color: Int
    ) {
        setText(size, color, bold = true)
        val fitted = TextUtils.ellipsize(value, text, maxWidth, TextUtils.TruncateAt.END).toString()
        canvas.drawText(
            fitted, centerX - text.measureText(fitted) / 2f, centerY - (text.ascent() + text.descent()) / 2f, text
        )
    }

    private fun part(time: Float, from: Float, to: Float) = ((time - from) / (to - from)).coerceIn(0f, 1f)

    private companion object {
        const val STEP_MS = 2600L
        const val ENTER_UNTIL = 0.18f
        const val TAP_AT = 0.64f
        const val MAX_PHONE_WIDTH_DP = 260f
        const val TITLE_BOTTOM_DP = 52f
        const val ROW_HEIGHT_DP = 40f
        const val ROW_STEP_DP = 46f
        const val SCROLLED_ROWS = 4
        val FILLER_WIDTHS_DP = floatArrayOf(96f, 70f, 116f, 84f)
    }
}
