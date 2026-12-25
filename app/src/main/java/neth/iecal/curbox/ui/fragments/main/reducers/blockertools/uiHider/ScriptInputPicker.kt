package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.content.Intent
import android.text.InputType
import android.text.format.DateFormat
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.uihider.script.InputKind
import neth.iecal.curbox.blockers.uihider.script.ScriptInput
import neth.iecal.curbox.databinding.DialogUiHiderTextBinding
import neth.iecal.curbox.databinding.DialogUiHiderWordsBinding
import neth.iecal.curbox.ui.activity.SelectAppsActivity

/** Opens the right picker for each kind of script variable. Create it together with [fragment]. */
class ScriptInputPicker(
    private val fragment: Fragment,
    private val onPicked: (name: String, values: List<String>) -> Unit
) {

    private var appsInputName: String? = null

    private val selectApps = fragment.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val name = appsInputName ?: return@registerForActivityResult
        val apps = result.data?.getStringArrayListExtra("SELECTED_APPS")
        // The picker returns them in any order, which would look like a change.
        if (result.resultCode == AppCompatActivity.RESULT_OK && apps != null) onPicked(name, apps.sorted())
    }

    fun open(input: ScriptInput, values: List<String>) {
        when (input.kind) {
            InputKind.APPS -> pickApps(input, values)
            InputKind.WORDS -> pickWords(input, values)
            InputKind.SCHEDULE -> UiHiderScheduleSheet.newInstance(input.name)
                .show(fragment.childFragmentManager, UiHiderScheduleSheet.TAG)
            InputKind.TIME -> pickTime(input, values.single())
            InputKind.NUMBER -> typeNumber(input, values.single())
            InputKind.TOGGLE -> onPicked(input.name, listOf((values.single() != "true").toString()))
            InputKind.CHOICE -> pickChoice(input, values.single())
            InputKind.TEXT -> typeText(input, values.single())
        }
    }

    private fun pickApps(input: ScriptInput, values: List<String>) {
        appsInputName = input.name
        selectApps.launch(
            Intent(fragment.requireContext(), SelectAppsActivity::class.java)
                .putStringArrayListExtra("PRE_SELECTED_APPS", ArrayList(values))
        )
    }

    private fun pickWords(input: ScriptInput, values: List<String>) {
        val context = fragment.requireContext()
        val binding = DialogUiHiderWordsBinding.inflate(fragment.layoutInflater)
        val words = values.toMutableList()

        fun showWords() {
            binding.chipsWords.removeAllViews()
            binding.scrollWords.isVisible = words.isNotEmpty()
            words.forEach { word ->
                binding.chipsWords.addView(Chip(context).apply {
                    text = word
                    isCloseIconVisible = true
                    setOnCloseIconClickListener {
                        words.remove(word)
                        showWords()
                    }
                })
            }
        }

        /** False when there are too many, which leaves what was typed in the field. */
        fun addTyped(): Boolean {
            val typed = binding.editWord.text?.toString().orEmpty().split(',', '\n')
                .map(String::trim).filter { it.isNotEmpty() }
            val new = typed.filter { word -> words.none { it.equals(word, ignoreCase = true) } }
                .distinctBy { it.lowercase() }
            val fits = words.size + new.size <= MAX_WORDS
            binding.layoutWord.error =
                if (fits) null else context.getString(R.string.ui_hider_words_full, MAX_WORDS)
            if (!fits) return false
            words += new
            binding.editWord.setText("")
            if (new.isNotEmpty()) showWords()
            return true
        }

        binding.btnAdd.setOnClickListener { addTyped() }
        binding.editWord.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) addTyped()
            true
        }
        showWords()
        MaterialAlertDialogBuilder(context)
            .setTitle(input.label)
            .setView(binding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .showWithSave {
                // Someone who types a word and goes straight to Save means to add it.
                addTyped().also { added -> if (added) onPicked(input.name, words.toList()) }
            }
    }

    private fun pickTime(input: ScriptInput, value: String) {
        val minutes = ScriptInput.parseMinutes(value) ?: 0
        val is24Hour = DateFormat.is24HourFormat(fragment.requireContext())
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(if (is24Hour) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
            .setHour(minutes / 60)
            .setMinute(minutes % 60)
            .setTitleText(input.label)
            .build()
        picker.addOnPositiveButtonClickListener {
            onPicked(input.name, listOf(ScriptInput.clock(picker.hour, picker.minute)))
        }
        picker.show(fragment.childFragmentManager, "ui_hider_time")
    }

    private fun pickChoice(input: ScriptInput, value: String) {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(input.label)
            .setSingleChoiceItems(input.options.toTypedArray(), input.options.indexOf(value)) { dialog, which ->
                onPicked(input.name, listOf(input.options[which]))
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun typeNumber(input: ScriptInput, value: String) {
        val hint = if (input.max == Int.MAX_VALUE) {
            fragment.getString(R.string.ui_hider_number_from, input.min)
        } else {
            fragment.getString(R.string.ui_hider_number_range, input.min, input.max)
        }
        typeInField(input, value, hint, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED) { typed ->
            typed.toIntOrNull()?.takeIf { it in input.min..input.max }?.toString()
        }
    }

    private fun typeText(input: ScriptInput, value: String) =
        typeInField(input, value, hint = null, InputType.TYPE_CLASS_TEXT) { it }

    /** [read] turns what was typed into a value, or null when it does not fit [hint]. */
    private fun typeInField(
        input: ScriptInput,
        value: String,
        hint: String?,
        inputType: Int,
        read: (String) -> String?
    ) {
        val binding = DialogUiHiderTextBinding.inflate(fragment.layoutInflater)
        binding.layoutText.helperText = hint
        binding.editText.inputType = inputType
        binding.editText.setText(value)
        binding.editText.setSelection(binding.editText.length())
        binding.editText.requestFocus()
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(input.label)
            .setView(binding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .showWithSave {
                val typed = read(binding.editText.text?.toString().orEmpty().trim())
                if (typed == null) binding.layoutText.error = hint else onPicked(input.name, listOf(typed))
                typed != null
            }
    }

    /** Keeps the dialog open when [save] returns false, so the user can fix what they typed. */
    private fun MaterialAlertDialogBuilder.showWithSave(save: () -> Boolean) {
        val dialog = create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (save()) dialog.dismiss() }
    }

    private companion object {
        // Settings keep them, and every run of the script looks for each one.
        const val MAX_WORDS = 200
    }
}
