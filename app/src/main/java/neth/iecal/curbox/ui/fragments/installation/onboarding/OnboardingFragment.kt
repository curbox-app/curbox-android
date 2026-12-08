package neth.iecal.curbox.ui.fragments.installation.onboarding

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.commit
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.FragmentOnboardingBinding
import neth.iecal.curbox.ui.fragments.installation.onboarding.screens.EmpathyFragment
import neth.iecal.curbox.ui.fragments.installation.onboarding.screens.OnboardingPermissionsFragment
import neth.iecal.curbox.ui.fragments.installation.onboarding.screens.PauseFragment
import neth.iecal.curbox.ui.fragments.installation.onboarding.screens.ScreenTimeEstimateFragment
import neth.iecal.curbox.ui.views.dots.DotStageView
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.OnboardingState

/**
 * Hosts the onboarding pages. The dots live here, behind the pages, so the picture of one
 * page can turn into the picture of the next.
 */
class OnboardingFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "onboarding_fragment"
        private const val LAST_PAGE = 3
    }

    private var _binding: FragmentOnboardingBinding? = null
    private val binding get() = _binding!!

    private val viewModel: OnboardingViewModel by activityViewModels()

    val stage: DotStageView get() = binding.stage

    // Onboarding finished earlier, so a missing permission is the only reason to be here.
    private val onlyPermissions by lazy { !OnboardingState.shouldShow(requireContext()) }

    private val backToPreviousPage = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showPage(viewModel.page - 1)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentOnboardingBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        letDotsLeaveTheScreen()
        viewLifecycleOwner.lifecycleScope.launch {
            val settings = DataStoreManager(requireContext()).settings.first()
            _binding?.stage?.setMotion(settings.artAnimationsChoice)
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backToPreviousPage)
        if (childFragmentManager.findFragmentById(R.id.page_holder) == null) {
            showPage(if (onlyPermissions) LAST_PAGE else viewModel.page)
        } else {
            updateBack()
        }
    }

    fun goToNextPage() {
        if (viewModel.page < LAST_PAGE) showPage(viewModel.page + 1)
    }

    private fun showPage(page: Int) {
        if (childFragmentManager.isStateSaved) return
        viewModel.page = page
        updateBack()
        childFragmentManager.commit {
            // The new page brings itself in, so only the old one needs to go.
            setCustomAnimations(0, R.anim.onboarding_page_exit)
            replace(
                R.id.page_holder,
                when (page) {
                    0 -> EmpathyFragment()
                    1 -> ScreenTimeEstimateFragment()
                    2 -> PauseFragment()
                    else -> OnboardingPermissionsFragment()
                }
            )
        }
    }

    private fun updateBack() {
        backToPreviousPage.isEnabled = viewModel.page > 0 && !onlyPermissions
    }

    /** The activity keeps its content clear of the system bars, but falling dots should not stop there. */
    private fun letDotsLeaveTheScreen() {
        var parent: ViewGroup? = binding.root
        while (parent != null && parent.id != android.R.id.content) {
            parent.clipChildren = false
            parent.clipToPadding = false
            parent = parent.parent as? ViewGroup
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
