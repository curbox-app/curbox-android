package neth.iecal.curbox.ui.fragments.installation.onboarding.screens

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.FragmentScreenTimeEstimateBinding
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingPage
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingViewModel
import neth.iecal.curbox.ui.views.dots.DotStageView

/** The weeks lost to scrolling fall out of the year, and come back on the way out. */
class ScreenTimeEstimateFragment : OnboardingPage() {

    private var _binding: FragmentScreenTimeEstimateBinding? = null
    private val binding get() = _binding!!

    private val viewModel: OnboardingViewModel by activityViewModels()

    private var firstFall: Job? = null
    private var leaving = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentScreenTimeEstimateBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        leaving = false
        binding.hoursSlider.value = viewModel.estimatedHours.toFloat()
        showHours(viewModel.estimatedHours)
        binding.headline.reveal(HEADLINE_DELAY_MS)
        fadeIn(
            binding.yearCaption, binding.tvHoursDisplay, binding.hoursSlider, binding.tvRealitySubtext,
            delayMs = HEADLINE_DELAY_MS + 300L
        )

        bindStage(binding.artSlot, binding.scroller) { stage ->
            stage.show(DotStageView.Scene.YEAR)
            // Show the whole year first, so the loss is felt.
            firstFall = viewLifecycleOwner.lifecycleScope.launch {
                delay(WHOLE_YEAR_MS)
                stage.setLostWeeks(weeksPerYear(viewModel.estimatedHours))
            }
        }

        binding.hoursSlider.addOnChangeListener { slider, value, _ ->
            val hours = value.toInt()
            if (leaving || hours == viewModel.estimatedHours) return@addOnChangeListener
            val more = hours > viewModel.estimatedHours
            viewModel.estimatedHours = hours
            firstFall?.cancel()
            stage?.setLostWeeks(weeksPerYear(hours))
            showHours(hours)
            bump(binding.tvHoursDisplay, up = more)
            tick(slider)
        }

        binding.btnAction.setOnClickListener {
            if (leaving) return@setOnClickListener
            leaving = true
            firstFall?.cancel()
            stage?.setLostWeeks(0)
            waveFrom(it)
            viewLifecycleOwner.lifecycleScope.launch {
                // Wait until the last week is back in place.
                delay(GIVE_BACK_MS + weeksPerYear(viewModel.estimatedHours) * GIVE_BACK_MS_PER_WEEK)
                host?.goToNextPage()
            }
        }
    }

    private fun showHours(hours: Int) {
        binding.tvHoursDisplay.text = getString(R.string.screen_time_hours, hours)
        binding.tvRealitySubtext.text = getString(R.string.screen_time_reality, weeksPerYear(hours))
    }

    private fun weeksPerYear(hoursPerDay: Int) = hoursPerDay * 365 / 24 / 7

    private fun bump(view: View, up: Boolean) {
        view.translationY = (if (up) 10f else -10f) * resources.displayMetrics.density
        view.animate().translationY(0f).alpha(1f).setStartDelay(0L).setDuration(320L)
            .setInterpolator(OvershootInterpolator(3f)).start()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val HEADLINE_DELAY_MS = 150L
        const val WHOLE_YEAR_MS = 1500L
        const val GIVE_BACK_MS = 800L
        const val GIVE_BACK_MS_PER_WEEK = 17L
    }
}
