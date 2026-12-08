package neth.iecal.curbox.ui.fragments.installation.onboarding

import android.annotation.SuppressLint
import android.graphics.Rect
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.fragment.app.Fragment
import neth.iecal.curbox.ui.views.dots.DotStageView
import kotlin.math.hypot

/** A page that leaves a gap in its layout for the dots behind it. */
abstract class OnboardingPage : Fragment() {

    protected val host get() = parentFragment as? OnboardingFragment
    protected val stage: DotStageView? get() = if (host?.view == null) null else host?.stage

    /** Runs [onReady] once the stage knows where [slot] is. Touches on the slot reach the dots. */
    @SuppressLint("ClickableViewAccessibility")
    protected fun bindStage(slot: View, scroller: ScrollView, onReady: (DotStageView) -> Unit) {
        var ready = false
        slot.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val stage = stage ?: return@addOnLayoutChangeListener
            if (right <= left || bottom <= top) return@addOnLayoutChangeListener
            // A page that was replaced is still on screen for a moment while it fades out.
            if (isRemoving) return@addOnLayoutChangeListener
            val area = Rect(0, 0, right - left, bottom - top)
            (stage.parent as ViewGroup).offsetDescendantRectToMyCoords(slot, area)
            area.offset(0, scroller.scrollY)
            stage.setSlot(RectF(area))
            if (!ready) {
                ready = true
                onReady(stage)
            }
        }
        // Small screens scroll. The picture moves with the text, and fades before it reaches the status bar.
        stage?.translationY = 0f
        stage?.alpha = 1f
        scroller.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            val stage = stage
            if (stage != null && !isRemoving) {
                stage.translationY = -scrollY.toFloat()
                stage.alpha = (1f - scrollY / (slot.height * 0.6f)).coerceIn(0f, 1f)
            }
        }

        var tickX = 0f
        var tickY = 0f
        slot.setOnTouchListener { _, event ->
            val stage = stage ?: return@setOnTouchListener false
            val area = Rect()
            (stage.parent as ViewGroup).offsetDescendantRectToMyCoords(slot, area)
            val x = area.left + event.x
            val y = area.top + scroller.scrollY + event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    slot.parent.requestDisallowInterceptTouchEvent(true)
                    stage.touch(x, y)
                    tick(slot)
                    tickX = x
                    tickY = y
                }
                MotionEvent.ACTION_MOVE -> {
                    stage.touch(x, y)
                    val step = TICK_EVERY_DP * resources.displayMetrics.density
                    if (hypot(x - tickX, y - tickY) > step) {
                        tick(slot)
                        tickX = x
                        tickY = y
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stage.release()
            }
            true
        }
    }

    protected fun tick(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Sends a ring through the dots from a button that was just pressed. */
    protected fun waveFrom(button: View) {
        val stage = stage ?: return
        val area = Rect(0, 0, button.width, button.height)
        (stage.parent as ViewGroup).offsetDescendantRectToMyCoords(button, area)
        stage.wave(area.exactCenterX(), area.exactCenterY(), 0.35f)
    }

    protected fun fadeIn(vararg views: View, delayMs: Long) {
        for (view in views) {
            view.alpha = 0f
            view.animate().alpha(1f).setStartDelay(delayMs).setDuration(FADE_MS).start()
        }
    }

    private companion object {
        const val TICK_EVERY_DP = 22f
        const val FADE_MS = 380L
    }
}
