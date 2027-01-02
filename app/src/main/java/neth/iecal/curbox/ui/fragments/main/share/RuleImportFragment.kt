package neth.iecal.curbox.ui.fragments.main.share

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.FragmentRuleImportBinding
import neth.iecal.curbox.databinding.ItemSharedRuleBinding
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.main.focus.FocusFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.AppBlockerGroupsFragment
import neth.iecal.curbox.ui.openScreenOver

/** Lists the rules in a shared file. Nothing is saved until the user taps Add. */
class RuleImportFragment : Fragment() {

    private var _binding: FragmentRuleImportBinding? = null
    private val binding get() = _binding!!
    private val viewModel: RuleImportViewModel by activityViewModels()
    private val adapter = RuleAdapter()
    private val header = HeaderAdapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentRuleImportBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // The title and hint scroll with the rules.
        binding.rvRules.adapter = ConcatAdapter(header, adapter)
        binding.btnClose.setOnClickListener { requireActivity().finish() }
        binding.fabAdd.setOnClickListener { add() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect(::render)
            }
        }
    }

    private fun render(state: RuleImportViewModel.State) {
        val b = _binding ?: return
        val ready = state as? RuleImportViewModel.State.Ready
        b.status.isVisible = ready == null
        b.progress.isVisible = state == RuleImportViewModel.State.Loading
        b.tvError.isVisible = state == RuleImportViewModel.State.Failed
        b.btnClose.isVisible = state == RuleImportViewModel.State.Failed
        b.rvRules.isVisible = ready != null

        when (state) {
            is RuleImportViewModel.State.Ready -> {
                adapter.submitList(state.rules)
                header.showChanges(state.rules.any { it.isChange })
                val count = state.rules.count { it.isIncluded }
                // Saving a change adds nothing, so the button only says Add when every rule is new.
                val label = if (state.rules.any { it.isIncluded && it.isChange }) R.plurals.rule_import_save else R.plurals.rule_import_add
                b.fabAdd.text = resources.getQuantityString(label, count, count)
                b.fabAdd.isEnabled = count > 0 && !state.isSaving
                if (count > 0) b.fabAdd.show() else b.fabAdd.hide()
                if (state.saveFailed) {
                    Toast.makeText(requireContext(), R.string.rule_import_save_failed, Toast.LENGTH_LONG).show()
                    viewModel.dismissSaveError()
                }
            }
            is RuleImportViewModel.State.Added -> finishWith(state)
            else -> b.fabAdd.hide()
        }
    }

    /** Shows the new groups where they live, so the user sees they were added. */
    private fun finishWith(added: RuleImportViewModel.State.Added) {
        val total = added.appGroups + added.focusGroups
        val message = buildList {
            if (total > 0) add(resources.getQuantityString(R.plurals.rule_import_added, total, total))
            if (added.changed > 0) add(resources.getQuantityString(R.plurals.rule_import_changed, added.changed, added.changed))
            if (added.keptFocusGroups > 0) {
                add(resources.getQuantityString(R.plurals.rule_import_kept_focus, added.keptFocusGroups, added.keptFocusGroups))
            }
        }.joinToString(" ")
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        val screen = if (added.appGroups + added.changedAppGroups > 0) AppBlockerGroupsFragment.FRAGMENT_ID else FocusFragment.FRAGMENT_ID
        startActivity(Intent(requireContext(), FragmentActivity::class.java).putExtra("fragment", screen))
        requireActivity().finish()
    }

    /** A rule with an unlock step that is not set up yet could never be unlocked, so it waits. */
    private fun add() {
        val ready = viewModel.state.value as? RuleImportViewModel.State.Ready ?: return
        val unready = ready.rules.firstOrNull { it.isIncluded && it.stepsToSetUp.isNotEmpty() }
        if (unready == null) {
            viewModel.add()
            return
        }
        Toast.makeText(requireContext(), getString(R.string.rule_import_setup_first, unready.name), Toast.LENGTH_LONG).show()
        openRule(unready, showUnlock = true)
    }

    private fun openRule(rule: SharedRule, showUnlock: Boolean = false) {
        parentFragmentManager.openScreenOver(this, SharedRuleEditFragment.newInstance(rule.key, showUnlock))
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class HeaderAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var hasChanges = false

        /** A file that changes the user's own rules is not from someone else, so it says so. */
        fun showChanges(changes: Boolean) {
            if (changes == hasChanges) return
            hasChanges = changes
            notifyItemChanged(0)
        }

        override fun getItemCount() = 1
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            holder.itemView.findViewById<TextView>(R.id.tv_hint)
                .setText(if (hasChanges) R.string.rule_import_hint_changes else R.string.rule_import_hint)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_shared_rule_header, parent, false)
            return object : RecyclerView.ViewHolder(view) {}
        }
    }

    private inner class RuleAdapter : ListAdapter<SharedRule, RuleHolder>(DIFF) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RuleHolder(ItemSharedRuleBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: RuleHolder, position: Int) = holder.bind(getItem(position))
    }

    private inner class RuleHolder(private val row: ItemSharedRuleBinding) : RecyclerView.ViewHolder(row.root) {
        fun bind(rule: SharedRule) {
            val context = row.root.context
            row.tvKind.text = context.sharedRuleKind(rule)
            row.tvName.text = rule.name
            row.tvDetails.text = context.sharedRuleDetails(rule)

            val missing = rule.packages.count { it !in viewModel.installedPackages }
            val warnings = buildList {
                if (rule.stepsToSetUp.isNotEmpty()) add(getString(R.string.rule_import_needs_setup))
                if (rule.cannotUnlock) add(getString(R.string.rule_import_no_unlock))
            }
            row.tvWarning.text = warnings.joinToString("\n")
            row.tvWarning.isVisible = warnings.isNotEmpty()
            val notes = buildList {
                if (missing > 0) add(resources.getQuantityString(R.plurals.rule_import_missing_apps, missing, missing))
                if (rule.lostFocusGoal) add(getString(R.string.rule_import_lost_goal))
            }
            row.tvNotes.text = notes.joinToString("\n")
            row.tvNotes.isVisible = notes.isNotEmpty()

            row.cbInclude.setOnCheckedChangeListener(null)
            row.cbInclude.isChecked = rule.isIncluded
            row.root.alpha = if (rule.isIncluded) 1f else 0.6f
            row.cbInclude.setOnCheckedChangeListener { _, checked ->
                viewModel.update(rule.key) { it.copy(isIncluded = checked) }
            }
            row.root.setOnClickListener { openRule(rule) }
        }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<SharedRule>() {
            override fun areItemsTheSame(oldItem: SharedRule, newItem: SharedRule) = oldItem.key == newItem.key
            override fun areContentsTheSame(oldItem: SharedRule, newItem: SharedRule) = oldItem == newItem
        }
    }
}
