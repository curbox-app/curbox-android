package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.uihider.script.InputKind
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.databinding.FragmentUiHiderEditorBinding
import neth.iecal.curbox.databinding.ItemUiHiderInputBinding
import neth.iecal.curbox.hardcoded.UIHIDER_INPUT_SAMPLES
import neth.iecal.curbox.hardcoded.UIHIDER_PRESET_HINTS
import neth.iecal.curbox.hardcoded.isPresetUiHiderScript
import neth.iecal.curbox.hardcoded.packagesToRunIn
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.views.WaitingChangeText

/** One script's page. A preset only shows its picks, the user's own script can be edited too. */
class UiHiderEditorFragment : Fragment() {

    private var _binding: FragmentUiHiderEditorBinding? = null
    private val binding get() = _binding!!

    private val viewModel: UiHiderEditorViewModel by activityViewModels()
    private val picker = ScriptInputPicker(this) { name, values -> viewModel.pick(name, values) }
    private var isUpdatingUi = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentUiHiderEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val scriptId = arguments?.getString(EXTRA_SCRIPT_ID)
        val isPreset = scriptId != null && isPresetUiHiderScript(scriptId)

        val pickedRule = arguments?.takeIf { it.containsKey(EXTRA_NEW_SOURCE) }?.let {
            UiHiderScript(
                packageName = it.getString(EXTRA_NEW_PACKAGE).orEmpty(),
                label = it.getString(EXTRA_NEW_LABEL).orEmpty(),
                source = it.getString(EXTRA_NEW_SOURCE).orEmpty()
            )
        }

        viewModel.load(scriptId, pickedRule)
        if (isPreset) setupPreset() else setupOwnScript(isNew = scriptId == null)

        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = viewModel.state.filterNotNull().first().script
            binding.editPackage.setText(loaded.packageName, false) // Without opening the suggestions.
            binding.editLabel.setText(loaded.label)
            binding.editSource.setText(loaded.source)
            if (!isPreset) watchEdits()
            viewModel.state.filterNotNull().collect(::render)
        }
    }

    private fun setupPreset() {
        binding.groupOwnScript.isVisible = false
        binding.cardEnabled.isVisible = true
        binding.waitingChange.bindTo(viewLifecycleOwner, GatedSettingsField.UI_HIDER)
        binding.switchEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            val state = viewModel.state.value ?: return@setOnCheckedChangeListener
            // The switch shows what works right now, so it only moves once the change is live.
            renderSwitch(state.script.isEnabled)
            val missing = state.missingInput()
            if (isChecked && missing != null) {
                toast(getString(R.string.ui_hider_pick_first, missing.label))
            } else {
                viewModel.setPresetEnabled(isChecked)
            }
        }

        binding.groupScript.isVisible = false
        binding.btnAddVariable.isVisible = false
        binding.editSource.isFocusable = false
        binding.btnShowScript.isVisible = true
        binding.btnShowScript.setOnClickListener {
            animateChanges()
            val show = !binding.groupScript.isVisible
            binding.groupScript.isVisible = show
            binding.textPresetNote.isVisible = show
            binding.btnShowScript.setText(if (show) R.string.ui_hider_hide_script else R.string.ui_hider_show_script)
        }
    }

    private fun setupOwnScript(isNew: Boolean) {
        binding.textTitle.setText(if (isNew) R.string.ui_hider_new_script else R.string.ui_hider_editor_title)
        binding.btnSave.isVisible = true
        binding.btnSave.setOnClickListener { save() }
        binding.btnDelete.isVisible = !isNew
        binding.btnDelete.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                viewModel.deleteScript()
                requireActivity().finish()
            }
        }
        binding.btnAddVariable.setOnClickListener { pickVariableKind() }
        viewLifecycleOwner.lifecycleScope.launch {
            binding.editPackage.setAdapter(AppSuggestionAdapter(requireContext(), viewModel.installedApps()))
        }
    }

    private fun watchEdits() {
        binding.editPackage.doAfterTextChanged { text ->
            viewModel.edit { it.copy(packageName = text?.toString()?.trim().orEmpty()) }
        }
        binding.editLabel.doAfterTextChanged { text ->
            viewModel.edit { it.copy(label = text?.toString()?.trim().orEmpty()) }
        }
        binding.editSource.doAfterTextChanged { text ->
            binding.textOutput.isVisible = false
            viewModel.edit { it.copy(source = text?.toString().orEmpty()) }
        }
    }

    private fun render(state: UiHiderEditorViewModel.State) {
        if (state.isPreset) {
            binding.textTitle.text = state.script.label
            val hint = UIHIDER_PRESET_HINTS[state.script.id]
            binding.textHint.isVisible = hint != null
            hint?.let(binding.textHint::setText)
            renderSwitch(state.script.isEnabled)
        } else {
            binding.layoutPackage.helperText =
                state.script.packageName.takeIf { it.isNotEmpty() }?.let { requireContext().appName(it) }
        }

        if (binding.groupInputs.isVisible != state.inputs.isNotEmpty()) animateChanges()
        binding.groupInputs.isVisible = state.inputs.isNotEmpty()
        binding.listInputs.removeAllViews()
        val text = WaitingChangeText(requireContext())
        state.inputs.forEach { input ->
            val values = state.valueOf(input)
            val row = ItemUiHiderInputBinding.inflate(layoutInflater, binding.listInputs, true)
            row.textLabel.text = input.label
            val isToggle = input.kind == InputKind.TOGGLE
            row.textValue.isVisible = !isToggle
            row.textValue.text = text.scriptInput(input, values)
            row.iconOpen.isVisible = !isToggle
            row.switchValue.isVisible = isToggle
            row.switchValue.isChecked = isToggle && values.single() == "true"
            row.root.setOnClickListener { picker.open(input, values) }
        }
    }

    private fun renderSwitch(isOn: Boolean) {
        isUpdatingUi = true
        binding.switchEnabled.isChecked = isOn
        isUpdatingUi = false
    }

    private fun pickVariableKind() {
        val kinds = UIHIDER_INPUT_SAMPLES.keys.toList()
        val names = kinds.map {
            getString(
                when (it) {
                    InputKind.APPS -> R.string.ui_hider_variable_apps
                    InputKind.WORDS -> R.string.ui_hider_variable_words
                    InputKind.SCHEDULE -> R.string.ui_hider_variable_schedule
                    InputKind.TIME -> R.string.ui_hider_variable_time
                    InputKind.NUMBER -> R.string.ui_hider_variable_number
                    InputKind.TOGGLE -> R.string.ui_hider_variable_toggle
                    InputKind.CHOICE -> R.string.ui_hider_variable_choice
                    InputKind.TEXT -> R.string.ui_hider_variable_text
                }
            )
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.ui_hider_variable_title)
            .setItems(names.toTypedArray()) { _, which -> addVariable(UIHIDER_INPUT_SAMPLES.getValue(kinds[which])) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Puts [sample] after the script's other variables, under a name that is still free. */
    private fun addVariable(sample: String) {
        val source = binding.editSource.text ?: return
        val name = sample.removePrefix("input ").substringBefore(' ')
        fun isTaken(candidate: String) = Regex("\\b${Regex.escape(candidate)}\\b").containsMatchIn(source)
        val freeName = (sequenceOf(name) + generateSequence(2) { it + 1 }.map { "$name$it" }).first { !isTaken(it) }
        val line = sample.replaceFirst(name, freeName)
        val lastInput = Regex("^input .*$", RegexOption.MULTILINE).findAll(source).lastOrNull()
        if (lastInput != null) {
            source.insert(lastInput.range.last + 1, "\n$line")
        } else {
            source.insert(0, if (source.isEmpty()) "$line\n" else "$line\n\n")
        }
    }

    private fun save() {
        val state = viewModel.state.value ?: return
        val error = viewModel.validate()
        if (error != null) {
            binding.textOutput.text = error
            binding.textOutput.isVisible = true
            return
        }
        val inputs = viewModel.state.value?.inputs.orEmpty()
        if (state.script.packagesToRunIn(inputs, state.picks).isEmpty()) {
            toast(getString(R.string.uihider_enter_package))
            return
        }
        binding.btnSave.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            // Someone who picked a part of an app expects it to be gone after saving.
            val isPickedRule = arguments?.containsKey(EXTRA_NEW_SOURCE) == true
            if (isPickedRule && !viewModel.isUiHiderOn()) askToTurnOn() else saveAndFinish(turnOn = false)
        }
    }

    private fun askToTurnOn() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.ui_hider_turn_on_title)
            .setMessage(R.string.ui_hider_turn_on_message)
            .setPositiveButton(R.string.ui_hider_turn_on) { _, _ -> saveAndFinish(turnOn = true) }
            .setNegativeButton(R.string.ui_hider_turn_on_later) { _, _ -> saveAndFinish(turnOn = false) }
            .setOnCancelListener { _binding?.btnSave?.isEnabled = true }
            .show()
    }

    private fun saveAndFinish(turnOn: Boolean) {
        // Finish only after the write lands; finishing earlier cancels the ViewModel scope
        // and with it the save.
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.saveScript(turnOn)
            requireActivity().finish()
        }
    }

    private fun animateChanges() =
        TransitionManager.beginDelayedTransition(binding.content, AutoTransition().setDuration(200))

    private fun toast(text: String) = Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "ui_hider_editor"
        const val EXTRA_SCRIPT_ID = "scriptId"

        private const val EXTRA_NEW_PACKAGE = "newPackage"
        private const val EXTRA_NEW_LABEL = "newLabel"
        private const val EXTRA_NEW_SOURCE = "newSource"

        /** Opens a new script that is already filled in, for the user to look over and save. */
        fun newRuleIntent(context: Context, packageName: String, label: String, source: String): Intent =
            Intent(context, FragmentActivity::class.java)
                // Android brings an open Curbox forward as it was if the intent looks like the one before.
                .setAction("$FRAGMENT_ID.${SystemClock.uptimeMillis()}")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("fragment", FRAGMENT_ID)
                .putExtra(EXTRA_NEW_PACKAGE, packageName)
                .putExtra(EXTRA_NEW_LABEL, label)
                .putExtra(EXTRA_NEW_SOURCE, source)
    }
}
