package neth.iecal.curbox.ui.fragments.main.reducers

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.BottomSheetAskAiBinding
import neth.iecal.curbox.ui.activity.RuleImportActivity
import neth.iecal.curbox.utils.AskAi
import neth.iecal.curbox.utils.DataStoreManager

/**
 * Lets the user ask an AI app they pick how to use Curbox, or for rules, and open the rules it
 * answers with. It shows one step at a time: the question, then, once it is sent, bringing the
 * answer back. Nothing leaves the phone until the user sends or copies the text, and they can
 * read all of it first. Curbox itself never goes online.
 */
class AskAiSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "ask_ai"
        private const val STATE_ASKED = "asked"

        fun show(fragments: FragmentManager) {
            if (fragments.isStateSaved || fragments.findFragmentByTag(TAG) != null) return
            AskAiSheet().show(fragments, TAG)
        }
    }

    private var _binding: BottomSheetAskAiBinding? = null
    private val binding get() = _binding!!
    private var asked = false

    private val openLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) RuleImportActivity.open(requireContext(), uri)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        super.onCreateDialog(savedInstanceState).apply {
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = BottomSheetAskAiBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        asked = savedInstanceState?.getBoolean(STATE_ASKED) == true
        showStep(animate = false)

        binding.question.doAfterTextChanged { renderQuestion(animate = true) }
        renderQuestion(animate = false)
        listOf(binding.suggestion1, binding.suggestion2, binding.suggestion3).forEach { chip ->
            chip.setOnClickListener { useSuggestion(chip) }
        }
        binding.btnAsk.setOnClickListener { withPrompt(::send) }
        binding.btnMore.setOnClickListener { showMenu(it) }
        binding.btnPasteLater.setOnClickListener { paste() }
        binding.btnPaste.setOnClickListener { paste() }
        binding.btnEdit.setOnClickListener {
            asked = false
            showStep(animate = true)
        }
    }

    override fun onStart() {
        super.onStart()
        // Set after the dialog is shown so the sheet opens from the bottom at its real height.
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ASKED, asked)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun showStep(animate: Boolean) {
        if (animate) TransitionManager.beginDelayedTransition(binding.sheet, AutoTransition().setDuration(200))
        binding.stepAsk.isVisible = !asked
        binding.stepAnswer.isVisible = asked
    }

    /** The examples are only a start, so they go once the user writes their own. */
    private fun renderQuestion(animate: Boolean) {
        val isEmpty = binding.question.text.isNullOrBlank()
        binding.btnAsk.isEnabled = !isEmpty
        if (binding.suggestions.isVisible == isEmpty) return
        if (animate) TransitionManager.beginDelayedTransition(binding.sheet, AutoTransition().setDuration(150))
        binding.suggestions.isVisible = isEmpty
    }

    private fun useSuggestion(chip: Chip) {
        binding.question.setText(chip.text)
        binding.question.setSelection(binding.question.length())
        binding.question.requestFocus()
    }

    private fun showMenu(anchor: View) {
        PopupMenu(requireContext(), anchor).apply {
            inflate(R.menu.menu_ask_ai)
            menu.findItem(R.id.action_copy).isEnabled = !binding.question.text.isNullOrBlank()
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_preview -> withPrompt(::preview)
                    R.id.action_copy -> withPrompt(::copy)
                    // Other apps rarely know the type of a .cbox file, so every file is offered.
                    R.id.action_open_file -> openLauncher.launch(arrayOf("*/*"))
                    R.id.action_hide -> hideButton()
                }
                true
            }
        }.show()
    }

    private fun withPrompt(action: (String) -> Unit) {
        val question = binding.question.text?.toString().orEmpty().trim()
        val context = requireContext().applicationContext
        val shareRules = binding.chipShareRules.isChecked
        binding.btnAsk.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val prompt = AskAi.prompt(context, question, shareRules)
                if (prompt.rulesLeftOut) toast(R.string.ask_ai_rules_too_long)
                action(prompt.text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                toast(R.string.ask_ai_failed)
            } finally {
                _binding?.let { renderQuestion(animate = false) }
            }
        }
    }

    private fun send(prompt: String) {
        try {
            AskAi.send(requireContext(), prompt)
            showAnswerStep()
        } catch (_: ActivityNotFoundException) {
            toast(R.string.ask_ai_no_app)
        }
    }

    private fun copy(prompt: String) {
        requireContext().getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(getString(R.string.ask_ai_title), prompt))
        // Android 13 and up show their own note when something is copied.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast(R.string.ask_ai_copied)
        showAnswerStep()
    }

    /** The question is on its way, so what is left is to bring the answer back. */
    private fun showAnswerStep() {
        if (_binding == null) return
        asked = true
        showStep(animate = true)
    }

    private fun preview(prompt: String) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.ask_ai_preview_title)
            .setMessage(getString(R.string.ask_ai_preview_note) + "\n\n" + prompt)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun paste() {
        val context = requireContext()
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        val answer = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (answer.isNullOrBlank()) return toast(R.string.ask_ai_paste_empty)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val rules = withContext(Dispatchers.Default) { AskAi.rulesIn(answer) }
                    ?: return@launch toast(R.string.ask_ai_paste_no_rules)
                AskAi.openAnswer(context, rules)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                toast(R.string.ask_ai_paste_failed)
            }
        }
    }

    /** For people who would rather not see it. It comes back from the Info tab. */
    private fun hideButton() {
        val activity = requireActivity()
        val dataStore = DataStoreManager(activity.applicationContext)
        // The sheet closes right away, so the save must not be tied to it.
        activity.lifecycleScope.launch { dataStore.updateAskAiHidden(true) }
        toast(R.string.ask_ai_hidden)
        dismiss()
    }

    private fun toast(message: Int) {
        val context = context ?: return
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
