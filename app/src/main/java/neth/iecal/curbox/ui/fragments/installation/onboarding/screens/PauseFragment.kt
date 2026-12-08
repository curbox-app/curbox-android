package neth.iecal.curbox.ui.fragments.installation.onboarding.screens

import android.animation.ValueAnimator
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.view.isVisible
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.FragmentPauseBinding
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingPage
import neth.iecal.curbox.ui.views.dots.DotStageView
import kotlin.math.abs

/** Shows what Curbox does by letting the user do it: hold down to bring a scrolling feed to rest. */
class PauseFragment : OnboardingPage() {

    private var _binding: FragmentPauseBinding? = null
    private val binding get() = _binding!!

    private var animator: ValueAnimator? = null
    private var progress = 0f
    private var done = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPauseBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        progress = 0f
        done = false
        binding.headline.reveal(150L)
        bindStage(binding.artSlot, binding.scroller) { it.show(DotStageView.Scene.PHONE) }

        binding.btnHold.onHoldChanged = { isHeld -> hold(isHeld) }
        // Screen readers and keyboards cannot hold, so one press does it for them.
        binding.btnHold.setOnClickListener { hold(true) }
        binding.btnAction.setOnClickListener { host?.goToNextPage() }
    }

    private fun hold(isHeld: Boolean) {
        if (done) return
        animator?.cancel()
        if (!isHeld && progress > 0.15f) binding.btnHold.setText(R.string.onboarding_pause_hold_longer)
        val end = if (isHeld) 1f else 0f
        val fullTime = if (isHeld) HOLD_MS else RELEASE_MS
        animator = ValueAnimator.ofFloat(progress, end).apply {
            duration = (fullTime * abs(end - progress)).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { update(it.animatedValue as Float, isHeld) }
            start()
        }
        if (isHeld) tick(binding.btnHold)
    }

    private fun update(value: Float, isHeld: Boolean) {
        if (_binding == null || done) return
        // The ticks come faster as the feed gives in.
        if (isHeld && ticksAt(value) != ticksAt(progress)) tick(binding.btnHold)
        progress = value
        binding.btnHold.progress = value
        stage?.calm = value
        if (value >= 1f) finish()
    }

    private fun ticksAt(value: Float) = (value * value * 16f).toInt()

    private fun finish() {
        done = true
        binding.btnHold.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.LONG_PRESS
        )
        binding.headline.setText(R.string.onboarding_pause_done_title)
        binding.headline.reveal()
        binding.body.isVisible = true
        fadeIn(binding.body, delayMs = 300L)

        binding.btnHold.isVisible = false
        binding.btnAction.isVisible = true
        binding.btnAction.scaleX = 0.94f
        binding.btnAction.scaleY = 0.94f
        binding.btnAction.animate().scaleX(1f).scaleY(1f).setDuration(420L)
            .setInterpolator(OvershootInterpolator(4f)).start()
    }

    override fun onDestroyView() {
        animator?.cancel()
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val HOLD_MS = 2200f
        const val RELEASE_MS = 700f
    }
}
