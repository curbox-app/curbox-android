package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import neth.iecal.curbox.blockers.uihider.script.ScriptInput
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.databinding.FragmentAppBlockerTimeRangeSettingsBinding
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.BaseTimeSettingsFragment

/** Picks the value of a script's `schedule` variable. */
class UiHiderScheduleSheet : BaseTimeSettingsFragment() {

    companion object {
        const val TAG = "ui_hider_schedule"
        private const val ARG_NAME = "name"

        fun newInstance(inputName: String) = UiHiderScheduleSheet().apply {
            arguments = bundleOf(ARG_NAME to inputName)
        }
    }

    private val viewModel: UiHiderEditorViewModel by activityViewModels()
    private val inputName get() = requireArguments().getString(ARG_NAME).orEmpty()
    private val input get() = viewModel.state.value?.inputs?.find { it.name == inputName }

    override fun inflateView(inflater: LayoutInflater, container: ViewGroup?): View =
        FragmentAppBlockerTimeRangeSettingsBinding.inflate(inflater, container, false).apply {
            // The script may use its hours for anything, so its own label says what they are for.
            input?.let { scheduleTitle.text = it.label }
            scheduleDescription.isVisible = false
        }.root

    override fun getTimeConfig(): AppTimeConfig =
        input?.let { ScriptInput.parseSchedule(viewModel.state.value!!.valueOf(it)) } ?: AppTimeConfig.allDay()

    override fun saveTimeConfig(config: AppTimeConfig) = viewModel.pick(inputName, ScriptInput.scheduleValues(config))
}
