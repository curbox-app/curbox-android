package neth.iecal.curbox.ui.fragments.main.focus

import android.view.LayoutInflater
import android.view.View
import com.google.android.material.chip.Chip
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.ViewFocusBeatsPickerBinding
import neth.iecal.curbox.services.FocusBeatsService
import neth.iecal.curbox.services.FocusBeatsStyle

/**
 * The focus beats switch, style chips and hint, shared by the setup sheet and the focus screen's music button.
 * Each change is saved and played right away, so the user hears every style while picking.
 *
 * [resize] runs a change that may make the picker taller or shorter, so the screen can animate it.
 */
class FocusBeatsPicker(
    private val binding: ViewFocusBeatsPickerBinding,
    private val viewModel: FocusViewModel,
    private val resize: (change: () -> Unit) -> Unit
) {
    init {
        binding.switchBeats.isChecked = viewModel.focusBeatsEnabled.value
        val inflater = LayoutInflater.from(binding.root.context)
        for (style in FocusBeatsStyle.values()) {
            val chip = inflater.inflate(R.layout.item_focus_group_chip, binding.beatsStyleGroup, false) as Chip
            chip.id = View.generateViewId()
            chip.tag = style
            chip.setText(FocusBeatsService.labelOf(style))
            chip.setChipIconResource(FocusBeatsService.iconOf(style))
            chip.isChipIconVisible = true
            chip.chipIconTint = chip.textColors
            // The filled chip already shows the choice, so its icon stays instead of turning into a check.
            chip.isCheckedIconVisible = false
            binding.beatsStyleGroup.addView(chip)
            if (style == viewModel.focusBeatsStyle) binding.beatsStyleGroup.check(chip.id)
        }
        updateHint()
        updateVisibility()

        binding.beatsStyleGroup.setOnCheckedStateChangeListener { group, checkedIds ->
            val style = checkedIds.firstOrNull()?.let { group.findViewById<View>(it)?.tag as? FocusBeatsStyle }
                ?: return@setOnCheckedStateChangeListener
            viewModel.setFocusBeats(binding.switchBeats.isChecked, style)
            resize { updateHint() }
        }
        binding.beatsRow.setOnClickListener { binding.switchBeats.toggle() }
        binding.switchBeats.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setFocusBeats(isChecked)
            resize { updateVisibility() }
        }
    }

    private fun updateHint() {
        binding.beatsStyleHint.setText(FocusBeatsService.hintOf(viewModel.focusBeatsStyle))
    }

    private fun updateVisibility() {
        val visibility = if (binding.switchBeats.isChecked) View.VISIBLE else View.GONE
        binding.beatsStyleGroup.visibility = visibility
        binding.beatsStyleHint.visibility = visibility
    }
}
