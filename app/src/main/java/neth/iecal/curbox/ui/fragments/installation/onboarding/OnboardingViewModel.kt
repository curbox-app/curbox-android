package neth.iecal.curbox.ui.fragments.installation.onboarding

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel

/** Saved state, because people leave for system settings in the middle of onboarding. */
class OnboardingViewModel(private val state: SavedStateHandle) : ViewModel() {

    var page: Int
        get() = state["page"] ?: 0
        set(value) = state.set("page", value)

    var estimatedHours: Int
        get() = state["estimatedHours"] ?: 4
        set(value) = state.set("estimatedHours", value)
}
