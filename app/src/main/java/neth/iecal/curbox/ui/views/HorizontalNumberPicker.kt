package neth.iecal.curbox.ui.views

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.MAX_PICKED_UNLOCK_MINUTES
import kotlin.math.sin

/**
 * Minutes picker where adding time takes effort and removing it does not.
 * Plus must be held for every minute. The hold grows with the number and with [setRecentUnlocks].
 */
class HorizontalNumberPicker @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    var minValue: Int = 2
    var maxValue: Int = MAX_PICKED_UNLOCK_MINUTES

    private var currentValue = minValue
    private var baseHoldMs = LIGHTEST_HOLD_MS
    private var holdStartedAt = 0L
    private var lastStrainTick = 0

    private val valueText: TextView
    private val hintText: TextView
    private val incrementButton: MaterialButton
    private val decrementButton: MaterialButton
    private val holdProgress: CircularProgressIndicator

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    // Runs on the clock, not an Animator, so turning off system animations cannot skip the hold.
    private val holdFrame = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val holdMs = holdDurationMs()
            val progress = ((now - holdStartedAt).toFloat() / holdMs).coerceIn(0f, 1f)
            if (progress >= 1f) {
                changeValue(1)
                vibrate(STEP_TICK_MS, 0.35f + 0.65f * heaviness(holdMs))
                holdStartedAt = now
                lastStrainTick = 0
                if (currentValue >= maxValue) {
                    stopAdding()
                    return
                }
            } else {
                showStrain(progress, heaviness(holdMs), now)
            }
            postOnAnimation(this)
        }
    }

    private val removeRepeat = object : Runnable {
        override fun run() {
            changeValue(-1)
            if (currentValue > minValue) postDelayed(this, REMOVE_REPEAT_MS)
        }
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        LayoutInflater.from(context).inflate(R.layout.horizontal_number_picker, this, true)
        valueText = findViewById(R.id.valueTxt)
        hintText = findViewById(R.id.pickerHint)
        incrementButton = findViewById(R.id.incrementButton)
        decrementButton = findViewById(R.id.decrementButton)
        holdProgress = findViewById(R.id.holdProgress)
        setValue(minValue)
        setRecentUnlocks(0)
        setupButtons()
    }

    // Touch is handled here. Clicks only come from screen readers, switches, and keyboards,
    // which cannot hold a button, so they add one minute each.
    @SuppressLint("ClickableViewAccessibility")
    private fun setupButtons() {
        incrementButton.setOnClickListener { changeValue(1) }
        decrementButton.setOnClickListener { changeValue(-1) }
        incrementButton.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // A long hold drifts a little, which must not turn into a scroll.
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    startAdding()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopAdding()
            }
            true
        }
        decrementButton.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    view.isPressed = true
                    stopAdding()
                    removeCallbacks(removeRepeat)
                    changeValue(-1)
                    if (currentValue > minValue) postDelayed(removeRepeat, REMOVE_REPEAT_DELAY_MS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    removeCallbacks(removeRepeat)
                }
            }
            true
        }
    }

    /** A single earlier unlock is normal use, so the weight only builds from the second one. */
    fun setRecentUnlocks(count: Int) {
        val repeats = (count - 1).coerceIn(0, MAX_WEIGHTED_REPEATS)
        baseHoldMs = LIGHTEST_HOLD_MS + repeats * HOLD_PER_REPEAT_MS
        hintText.text = if (repeats > 0) {
            context.getString(R.string.warning_picker_hint_heavy, count)
        } else {
            context.getString(R.string.warning_picker_hint)
        }
    }

    fun setValue(value: Int) {
        currentValue = value
        valueText.text = String.format("%d", value)
        valueText.contentDescription =
            resources.getQuantityString(R.plurals.usage_limit_minutes, value, value)
        incrementButton.isEnabled = value < maxValue
        decrementButton.isEnabled = value > minValue
    }

    fun getValue(): Int = currentValue

    private fun changeValue(delta: Int) {
        val next = currentValue + delta
        if (next in minValue..maxValue) setValue(next)
    }

    private fun holdDurationMs(): Long {
        val growth = 1f + (currentValue - minValue).coerceAtLeast(0) / MINUTES_PER_EXTRA_WEIGHT
        return (baseHoldMs * growth).toLong().coerceAtMost(HEAVIEST_HOLD_MS)
    }

    private fun heaviness(holdMs: Long): Float =
        ((holdMs - LIGHTEST_HOLD_MS).toFloat() / FULL_STRAIN_HOLD_MS).coerceIn(0f, 1f)

    private fun startAdding() {
        if (!incrementButton.isEnabled) return
        removeCallbacks(holdFrame)
        removeCallbacks(removeRepeat)
        incrementButton.animate().cancel()
        valueText.animate().cancel()
        incrementButton.isPressed = true
        holdStartedAt = SystemClock.uptimeMillis()
        lastStrainTick = 0
        postOnAnimation(holdFrame)
    }

    private fun stopAdding() {
        removeCallbacks(holdFrame)
        incrementButton.isPressed = false
        holdProgress.progress = 0
        springBack(incrementButton)
        springBack(valueText)
    }

    private fun showStrain(progress: Float, heaviness: Float, now: Long) {
        holdProgress.progress = (progress * holdProgress.max).toInt()

        val sink = 1f - (0.06f + 0.14f * heaviness) * progress
        incrementButton.scaleX = sink
        incrementButton.scaleY = sink

        val density = resources.displayMetrics.density
        valueText.scaleY = 1f + (0.04f + 0.12f * heaviness) * progress
        valueText.translationX = sin(now / 18f) * 2f * density * heaviness * progress

        val strainTick = (progress * STRAIN_TICKS).toInt()
        if (strainTick > lastStrainTick) {
            lastStrainTick = strainTick
            if (heaviness > 0.1f) vibrate(STRAIN_TICK_MS, 0.6f * heaviness * progress)
        }
    }

    private fun springBack(view: View) {
        view.animate().scaleX(1f).scaleY(1f).translationX(0f)
            .setDuration(250L)
            .setInterpolator(OvershootInterpolator(2f))
            .start()
    }

    // The touch feedback usage keeps this quiet when the user has turned touch vibration off.
    @Suppress("DEPRECATION")
    private fun vibrate(durationMs: Long, strength: Float) {
        val device = vibrator?.takeIf { it.hasVibrator() } ?: return
        val amplitude = if (device.hasAmplitudeControl()) {
            (strength * 255).toInt().coerceIn(1, 255)
        } else {
            VibrationEffect.DEFAULT_AMPLITUDE
        }
        device.vibrate(VibrationEffect.createOneShot(durationMs, amplitude), TOUCH_FEEDBACK)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(holdFrame)
        removeCallbacks(removeRepeat)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val LIGHTEST_HOLD_MS = 300L
        const val HOLD_PER_REPEAT_MS = 240L
        const val MAX_WEIGHTED_REPEATS = 5
        const val HEAVIEST_HOLD_MS = 6_000L
        const val FULL_STRAIN_HOLD_MS = 2_000f
        const val MINUTES_PER_EXTRA_WEIGHT = 10f
        const val REMOVE_REPEAT_DELAY_MS = 350L
        const val REMOVE_REPEAT_MS = 80L
        const val STRAIN_TICKS = 4
        const val STRAIN_TICK_MS = 12L
        const val STEP_TICK_MS = 25L
        val TOUCH_FEEDBACK: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
}
