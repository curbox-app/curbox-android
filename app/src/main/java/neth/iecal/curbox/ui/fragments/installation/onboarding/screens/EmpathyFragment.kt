package neth.iecal.curbox.ui.fragments.installation.onboarding.screens

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.FragmentEmpathyBinding
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingPage
import neth.iecal.curbox.ui.views.dots.DotStageView
import neth.iecal.curbox.utils.LanguageUtils

/** A scrolling phone turns into a brain. */
class EmpathyFragment : OnboardingPage() {

    private var _binding: FragmentEmpathyBinding? = null
    private val binding get() = _binding!!

    private var started = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentEmpathyBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        started = false
        binding.headline.text = onOneLine(getString(R.string.your_phone_is_designed_to_be))
        binding.headline.hold()
        binding.body.alpha = 0f
        binding.btnAction.alpha = 0f
        binding.languageSelector.alpha = 0f
        LanguageUtils.bindLanguageSelector(binding.languageSelector, binding.languageSelector)
        binding.btnAction.setOnClickListener { host?.goToNextPage() }

        bindStage(binding.artSlot, binding.scroller) { stage ->
            whenTermsAreOutOfTheWay(view) { start(stage) }
        }
    }

    private fun start(stage: DotStageView) {
        if (started || _binding == null) return
        started = true
        stage.show(DotStageView.Scene.PHONE)
        binding.headline.reveal(HEADLINE_DELAY_MS)
        fadeIn(binding.body, binding.btnAction, binding.languageSelector, delayMs = HEADLINE_DELAY_MS + 350L)
        viewLifecycleOwner.lifecycleScope.launch {
            delay(PHONE_MS)
            stage.show(DotStageView.Scene.BRAIN)
        }
    }

    /** New users meet the terms dialog first. Nothing moves until they agree. */
    private fun whenTermsAreOutOfTheWay(view: View, action: () -> Unit) {
        val prefs = requireContext().getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)
        if (prefs.getBoolean("hasAcceptedTerms", false)) {
            action()
            return
        }
        val listener = object : ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (!hasFocus || !prefs.getBoolean("hasAcceptedTerms", false)) return
                view.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                action()
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
    }

    /** Older translations break the headline after every word, which leaves no room for the picture. */
    private fun onOneLine(text: String): String {
        val language = LanguageUtils.currentLocale().language
        return text.trim().replace(Regex("\\s*\\n\\s*"), if (language == "ja" || language == "zh") "" else " ")
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val HEADLINE_DELAY_MS = 450L
        const val PHONE_MS = 2700L
    }
}
