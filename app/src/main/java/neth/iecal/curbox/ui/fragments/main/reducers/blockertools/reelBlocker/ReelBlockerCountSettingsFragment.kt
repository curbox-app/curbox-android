package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.reelBlocker

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.activityViewModels
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.ReelCountConfig
import neth.iecal.curbox.databinding.FragmentReelBlockerCountSettingsBinding
import neth.iecal.curbox.databinding.ItemDayCountLimitBinding

class ReelBlockerCountSettingsFragment : BottomSheetDialogFragment() {

    private var _binding: FragmentReelBlockerCountSettingsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: ReelBlockerViewModel by activityViewModels()

    private val daysOfWeek: List<String>
        get() = resources.getStringArray(R.array.days_of_week_monday_first).toList()

    private val presetCounts = mapOf(
        R.id.chipCount10 to 10,
        R.id.chipCount25 to 25,
        R.id.chipCount50 to 50,
        R.id.chipCount100 to 100
    )

    private val dayBindings = mutableMapOf<Int, ItemDayCountLimitBinding>()
    private var isDailyUniform = true

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentReelBlockerCountSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupDayViews()
        loadExistingSettings()
        setupUniformInput()
        setupModeToggle()
        showMode()

        binding.btnSave.setOnClickListener {
            saveSettings()
            dismiss()
        }
    }

    private fun setupDayViews() {
        daysOfWeek.forEachIndexed { index, dayName ->
            val dayBinding = ItemDayCountLimitBinding.inflate(layoutInflater, binding.daysListContainer, true)
            dayBinding.dayLabel.text = dayName
            dayBindings[index + 1] = dayBinding // 1 to 7
        }
    }

    private fun setupUniformInput() {
        presetCounts.forEach { (chipId, count) ->
            binding.countPresetChips.findViewById<Chip>(chipId).apply {
                text = count.toString()
                setOnClickListener { binding.etEverydayLimit.setText(count.toString()) }
            }
        }
        syncPresetChips()
        binding.etEverydayLimit.doAfterTextChanged {
            syncPresetChips()
            updateSummary()
        }
    }

    private fun setupModeToggle() {
        binding.countModeToggle.check(if (isDailyUniform) R.id.btnCountSameEveryDay else R.id.btnCountPerDay)
        binding.countModeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            isDailyUniform = checkedId == R.id.btnCountSameEveryDay
            if (!isDailyUniform && dayBindings.values.all { readCount(it.etLimit.text) == 0 }) {
                // Start each day from the shared limit instead of an empty list.
                val uniform = binding.etEverydayLimit.text?.toString().orEmpty()
                dayBindings.values.forEach { it.etLimit.setText(uniform) }
            }
            showMode()
            fadeIn(if (isDailyUniform) binding.everydayContainer else binding.daysListContainer)
        }
    }

    private fun showMode() {
        binding.everydayContainer.visibility = if (isDailyUniform) View.VISIBLE else View.GONE
        binding.daysListContainer.visibility = if (isDailyUniform) View.GONE else View.VISIBLE
        updateSummary()
    }

    private fun fadeIn(view: View) {
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(200).start()
    }

    private fun syncPresetChips() {
        val count = readCount(binding.etEverydayLimit.text)
        val chipId = presetCounts.entries.firstOrNull { it.value == count }?.key
        if (chipId == null) binding.countPresetChips.clearCheck() else binding.countPresetChips.check(chipId)
    }

    private fun updateSummary() {
        val count = readCount(binding.etEverydayLimit.text)
        binding.countLimitSummary.text = when {
            !isDailyUniform -> getString(R.string.video_limit_summary_per_day)
            count <= 0 -> getString(R.string.video_limit_summary_zero)
            else -> resources.getQuantityString(R.plurals.video_limit_summary_uniform, count, count)
        }
    }

    private fun readCount(text: CharSequence?): Int = text?.toString()?.toIntOrNull() ?: 0

    private fun loadExistingSettings() {
        val config = viewModel.getReelCountConfig()
        isDailyUniform = config.isDailyUniform
        binding.etEverydayLimit.setText(config.uniformLimit.toString())

        dayBindings.forEach { (uiDayIndex, dayBinding) ->
            // UI Day Index: 1=Mon... 6=Sat, 7=Sun
            // Model Index: 0=Sun, 1=Mon... 6=Sat
            val modelIndex = if (uiDayIndex == 7) 0 else uiDayIndex
            dayBinding.etLimit.setText(config.dailyLimits[modelIndex].toString())
        }
    }

    private fun saveSettings() {
        val newConfig = ReelCountConfig(
            isDailyUniform = isDailyUniform,
            uniformLimit = readCount(binding.etEverydayLimit.text),
            dailyLimits = IntArray(7) { 0 }
        )

        dayBindings.forEach { (uiDayIndex, dayBinding) ->
            val modelIndex = if (uiDayIndex == 7) 0 else uiDayIndex
            newConfig.dailyLimits[modelIndex] = readCount(dayBinding.etLimit.text)
        }

        viewModel.saveReelCountConfig(newConfig)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Fully open so switching modes changes the height without the sheet jumping between states.
        (dialog as BottomSheetDialog).behavior.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        return dialog
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "ReelBlockerCountSettingsFragment"
    }
}
