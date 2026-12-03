package neth.iecal.curbox.ui.fragments.main.usage

import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.viewModels
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.BottomSheetSmartGroupsBinding
import neth.iecal.curbox.databinding.ItemSmartGroupSuggestionBinding
import neth.iecal.curbox.utils.TimeTools
import java.util.Calendar

class SmartGroupsBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "smart_groups"
        private const val MAX_ICONS = 6
        private const val ICON_SIZE_DP = 28
    }

    private var _binding: BottomSheetSmartGroupsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SmartGroupsViewModel by viewModels()

    private var suggestions: List<SmartGroupSuggestion> = emptyList()
    private val selected = mutableSetOf<SmartGroupSuggestion.Kind>()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetSmartGroupsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        viewModel.state.observe(viewLifecycleOwner) { state ->
            // Grow the sheet smoothly from the loading view to the results.
            (binding.root.parent?.parent as? ViewGroup)?.let { sheetContainer ->
                TransitionManager.beginDelayedTransition(
                    sheetContainer,
                    AutoTransition().setDuration(250)
                )
            }
            binding.loadingState.visibility =
                if (state is SmartGroupsViewModel.State.Loading) View.VISIBLE else View.GONE
            when (state) {
                SmartGroupsViewModel.State.Loading -> Unit
                SmartGroupsViewModel.State.NotEnoughData ->
                    showMessage(R.string.smart_groups_not_enough_data)
                SmartGroupsViewModel.State.NothingToSuggest ->
                    showMessage(R.string.smart_groups_nothing)
                is SmartGroupsViewModel.State.Ready -> showSuggestions(state.suggestions)
            }
        }

        binding.btnAddGroups.setOnClickListener { addSelectedGroups() }
    }

    override fun onStart() {
        super.onStart()
        // Set after the dialog is shown so the sheet opens from the bottom at its real height.
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun showMessage(messageRes: Int) {
        binding.tvMessage.setText(messageRes)
        binding.tvMessage.visibility = View.VISIBLE
    }

    private fun showSuggestions(newSuggestions: List<SmartGroupSuggestion>) {
        // Keep the user's choices when the view is rebuilt.
        if (suggestions != newSuggestions) {
            suggestions = newSuggestions
            selected.clear()
            selected.addAll(newSuggestions.map { it.kind })
        }
        binding.tvSubtitle.visibility = View.VISIBLE
        binding.suggestionsContainer.removeAllViews()
        suggestions.forEach { suggestion ->
            val item = ItemSmartGroupSuggestionBinding.inflate(
                layoutInflater, binding.suggestionsContainer, true
            )
            bindSuggestion(item, suggestion)
        }
        binding.suggestionsContainer.visibility = View.VISIBLE
        binding.btnAddGroups.visibility = View.VISIBLE
        updateAddButton()
    }

    private fun bindSuggestion(item: ItemSmartGroupSuggestionBinding, suggestion: SmartGroupSuggestion) {
        val dailyAverage = TimeTools.formatDuration(suggestion.dailyAverageMs)
        val limit = TimeTools.formatDuration(suggestion.limitMinutes * 60_000L)
        item.tvName.text = nameFor(suggestion.kind)

        if (suggestion.kind == SmartGroupSuggestion.Kind.BEDTIME) {
            val start = formatHour(SmartGroupSuggester.BEDTIME_START_HOUR)
            val end = formatHour(SmartGroupSuggester.BEDTIME_END_HOUR)
            item.tvRule.text = getString(R.string.smart_group_rule_bedtime, start, end)
            item.tvReason.text = getString(R.string.smart_group_reason_bedtime, dailyAverage, start, end)
        } else {
            item.tvRule.text = getString(R.string.smart_group_rule_limit, limit)
            item.tvReason.text = getString(
                if (suggestion.kind == SmartGroupSuggestion.Kind.HABIT) R.string.smart_group_reason_habit
                else R.string.smart_group_reason_limit,
                dailyAverage,
                limit
            )
        }

        bindIcons(item.iconsRow, suggestion.packages)
        if (suggestion.websites.isNotEmpty()) {
            item.tvWebsites.text = suggestion.websites.joinToString(", ")
            item.tvWebsites.visibility = View.VISIBLE
        }

        item.cbSelected.isChecked = suggestion.kind in selected
        item.cbSelected.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) selected.add(suggestion.kind) else selected.remove(suggestion.kind)
            updateAddButton()
        }
        item.root.setOnClickListener { item.cbSelected.toggle() }
    }

    private fun bindIcons(row: LinearLayout, packages: List<String>) {
        if (packages.isEmpty()) {
            row.visibility = View.GONE
            return
        }
        val size = (ICON_SIZE_DP * resources.displayMetrics.density).toInt()
        val gap = size / 4
        packages.take(MAX_ICONS).forEach { packageName ->
            val icon = try {
                requireContext().packageManager.getApplicationIcon(packageName)
            } catch (_: Exception) {
                null
            } ?: return@forEach
            row.addView(ImageView(requireContext()).apply {
                setImageDrawable(icon)
                contentDescription = appLabel(packageName)
                layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = gap }
            })
        }
        val hidden = packages.size - MAX_ICONS
        if (hidden > 0) {
            row.addView(TextView(requireContext()).apply {
                text = getString(R.string.smart_group_more_items, hidden)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            })
        }
    }

    private fun updateAddButton() {
        val count = selected.size
        binding.btnAddGroups.isEnabled = count > 0
        binding.btnAddGroups.text = resources.getQuantityString(R.plurals.smart_groups_add, count, count)
    }

    private fun addSelectedGroups() {
        val chosen = suggestions.filter { it.kind in selected }
        if (chosen.isEmpty()) return
        val now = System.currentTimeMillis()
        val groups = chosen.map { it.toAppGroup(nameFor(it.kind), now) }
        binding.btnAddGroups.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = viewModel.addGroups(groups)
            val context = context ?: return@launch
            if (saved) {
                Toast.makeText(
                    context,
                    resources.getQuantityString(R.plurals.smart_groups_added, groups.size, groups.size),
                    Toast.LENGTH_LONG
                ).show()
                dismiss()
            } else {
                Toast.makeText(context, R.string.settings_save_failed, Toast.LENGTH_SHORT).show()
                _binding?.btnAddGroups?.isEnabled = true
            }
        }
    }

    private fun nameFor(kind: SmartGroupSuggestion.Kind): String = getString(
        when (kind) {
            SmartGroupSuggestion.Kind.SOCIAL -> R.string.smart_group_name_social
            SmartGroupSuggestion.Kind.VIDEO -> R.string.smart_group_name_video
            SmartGroupSuggestion.Kind.GAMES -> R.string.smart_group_name_games
            SmartGroupSuggestion.Kind.NEWS -> R.string.smart_group_name_news
            SmartGroupSuggestion.Kind.HABIT -> R.string.smart_group_name_habit
            SmartGroupSuggestion.Kind.WEBSITES -> R.string.smart_group_name_websites
            SmartGroupSuggestion.Kind.BEDTIME -> R.string.smart_group_name_bedtime
        }
    )

    private fun formatHour(hour: Int): String {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
        }
        return DateFormat.getTimeFormat(requireContext()).format(calendar.time)
    }

    private fun appLabel(packageName: String): String = try {
        val packageManager = requireContext().packageManager
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (_: Exception) {
        packageName
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
