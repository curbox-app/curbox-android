package neth.iecal.curbox.ui.fragments.main.share

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.gson.Gson
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.databinding.FragmentSharedRuleEditBinding
import neth.iecal.curbox.databinding.ItemSharedRuleAppBinding
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.AppBlockerSettingViewModel
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.GroupWebsitesFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.WarningConfigFragment
import neth.iecal.curbox.ui.openScreenOver
import neth.iecal.curbox.utils.RuleShare

/** Changes the name, apps, websites, and unlock steps of one rule from a shared file before it is added. */
class SharedRuleEditFragment : Fragment() {

    companion object {
        private const val ARG_KEY = "rule_key"
        private const val ARG_SHOW_UNLOCK = "show_unlock"
        private const val UNLOCK_REQUEST = "shared_rule_unlock"

        /** [showUnlock] scrolls to how the rule unlocks, for a rule that can't be added until it is set up. */
        fun newInstance(key: String, showUnlock: Boolean = false) = SharedRuleEditFragment().apply {
            arguments = bundleOf(ARG_KEY to key, ARG_SHOW_UNLOCK to showUnlock)
        }
    }

    private var _binding: FragmentSharedRuleEditBinding? = null
    private val binding get() = _binding!!
    private val viewModel: RuleImportViewModel by activityViewModels()
    // The website editor works on this model, so it is filled in before the editor opens.
    private val websitesModel: AppBlockerSettingViewModel by activityViewModels()
    private val key get() = requireArguments().getString(ARG_KEY).orEmpty()

    private var nameFilled = false
    private var leaving = false
    private var editingWebsites = false
    private var renderedPackages: List<String>? = null
    private var appsJob: Job? = null

    private val selectAppsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != AppCompatActivity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val apps = data.getStringArrayListExtra("SELECTED_APPS") ?: return@registerForActivityResult
        viewModel.update(key) { rule ->
            rule.withApps(apps, data.getBooleanExtra(SelectAppsActivity.EXTRA_AUTO_ADD_NEW_APPS, rule.autoAddNewApps))
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSharedRuleEditBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // The field keeps its own text when the screen is rebuilt.
        nameFilled = savedInstanceState != null
        binding.etName.doAfterTextChanged { text ->
            val name = text?.toString()?.trim().orEmpty()
            binding.nameLayout.error = null
            // A cleared field keeps the last name, so the list never shows a rule without one.
            if (name.isNotEmpty()) viewModel.update(key) { it.withName(name) }
        }
        binding.btnSelectApps.setOnClickListener { openAppPicker() }
        binding.btnSelectWebsites.setOnClickListener { openWebsites() }
        binding.btnUnlock.setOnClickListener { openUnlockEditor() }
        parentFragmentManager.setFragmentResultListener(UNLOCK_REQUEST, viewLifecycleOwner) { _, result ->
            val json = result.getString(WarningConfigFragment.RESULT_CONFIG) ?: return@setFragmentResultListener
            val config = Gson().fromJson(json, AppBlockerWarningScreenConfig::class.java)
            viewModel.update(key) { it.withWarning(config) }
        }
        if (savedInstanceState == null && requireArguments().getBoolean(ARG_SHOW_UNLOCK)) {
            binding.unlockSection.post { _binding?.let { it.scroll.smoothScrollTo(0, it.unlockSection.top) } }
        }
        binding.fabDone.setOnClickListener {
            if (binding.etName.text.isNullOrBlank()) {
                binding.nameLayout.error = getString(R.string.group_name_required)
            } else {
                parentFragmentManager.popBackStack()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    if (state !is RuleImportViewModel.State.Ready) return@collect
                    val rule = state.rules.find { it.key == key }
                    if (rule != null) render(rule)
                    else if (!leaving) {
                        leaving = true
                        parentFragmentManager.popBackStack()
                    }
                }
            }
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden || !editingWebsites) return
        editingWebsites = false
        val keywords = websitesModel.selectedKeywords.toList()
        val lists = websitesModel.websiteLists.toList()
        viewModel.update(key) { it.withWebsites(keywords, lists) }
    }

    private fun render(rule: SharedRule) {
        val b = _binding ?: return
        val context = requireContext()
        b.tvKind.text = context.sharedRuleKind(rule)
        if (!nameFilled) {
            nameFilled = true
            b.etName.setText(rule.name)
        }
        b.btnSelectApps.text = getString(
            if (rule.autoAddNewApps) R.string.select_apps_count_plus_new else R.string.select_apps_count,
            rule.packages.size
        )
        b.btnSelectWebsites.text = if (rule.websiteCount == 0) {
            getString(R.string.add_websites_and_keywords)
        } else {
            getString(R.string.websites_and_keywords_count, rule.websiteCount)
        }
        b.tvDetails.text = context.sharedRuleDetails(rule)
        // Focus groups have no warning screen. Whether they can be quit is in the details.
        b.unlockSection.isVisible = rule.appGroup != null
        val setupLines = context.sharedRuleSetupLines(rule)
        b.tvSetup.text = setupLines.joinToString("\n")
        b.tvSetup.isVisible = setupLines.isNotEmpty()
        b.tvWarning.isVisible = rule.cannotUnlock
        b.tvNotes.isVisible = rule.lostFocusGoal
        renderApps(rule.packages)
    }

    private class AppRow(val packageName: String, val label: String, val icon: Drawable?, val installed: Boolean)

    /** Lists the apps with the ones missing on this phone last, each with a way to remove it. */
    private fun renderApps(packages: List<String>) {
        if (packages == renderedPackages) return
        renderedPackages = packages
        appsJob?.cancel()
        appsJob = viewLifecycleOwner.lifecycleScope.launch {
            val context = requireContext().applicationContext
            val installed = viewModel.installedPackages
            val senderNames = viewModel.senderAppNames
            val rows = withContext(Dispatchers.IO) {
                packages.map { pkg ->
                    val isInstalled = pkg in installed
                    AppRow(
                        packageName = pkg,
                        label = RuleShare.appLabel(context, pkg) ?: senderNames[pkg] ?: pkg,
                        icon = if (isInstalled) runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull() else null,
                        installed = isInstalled
                    )
                }.sortedWith(compareBy<AppRow>({ !it.installed }, { it.label.lowercase() }))
            }
            val list = _binding?.appsList ?: return@launch
            list.removeAllViews()
            val inflater = LayoutInflater.from(list.context)
            rows.forEach { app ->
                val row = ItemSharedRuleAppBinding.inflate(inflater, list, false)
                row.tvName.text = app.label
                row.tvMissing.isVisible = !app.installed
                if (app.icon != null) row.ivIcon.setImageDrawable(app.icon)
                else row.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon)
                row.ivIcon.alpha = if (app.installed) 1f else 0.5f
                row.btnRemove.contentDescription = getString(R.string.rule_import_remove_app, app.label)
                row.btnRemove.setOnClickListener {
                    // Only this row goes, so the list does not jump while the user removes several.
                    renderedPackages = renderedPackages.orEmpty() - app.packageName
                    list.removeView(row.root)
                    viewModel.update(key) { rule -> rule.withApps(rule.packages - app.packageName) }
                }
                list.addView(row.root)
            }
        }
    }

    private fun openAppPicker() {
        val rule = viewModel.rule(key) ?: return
        val intent = Intent(requireContext(), SelectAppsActivity::class.java).apply {
            putStringArrayListExtra("PRE_SELECTED_APPS", ArrayList(rule.packages))
            // The same choices the editor of each kind of group offers.
            if (rule.appGroup != null) {
                putExtra(SelectAppsActivity.EXTRA_ALLOW_CURBOX, true)
                putExtra(SelectAppsActivity.EXTRA_AUTO_ADD_NEW_APPS, rule.autoAddNewApps)
            }
        }
        selectAppsLauncher.launch(intent)
    }

    private fun openWebsites() {
        val rule = viewModel.rule(key) ?: return
        websitesModel.selectedKeywords = rule.keywords.toCollection(LinkedHashSet())
        websitesModel.websiteLists = rule.websiteLists.toMutableList()
        editingWebsites = true
        // Focus groups keep their websites in settings, so they can't take a list from a file.
        parentFragmentManager.openScreenOver(this, GroupWebsitesFragment.newInstance(typedOnly = rule.focusGroup != null))
    }

    private fun openUnlockEditor() {
        val group = viewModel.rule(key)?.appGroup ?: return
        // Its focus goal can be for a focus group in the file, which is not saved yet.
        val fileFocusGroups = viewModel.fileFocusGroups().associate {
            it.groupId to getString(R.string.rule_import_focus_from_file, it.groupName)
        }
        val editor = WarningConfigFragment.newInstance(
            group.warningScreenConfig,
            UNLOCK_REQUEST,
            supportsOnEachOpen = true,
            extraFocusGroups = fileFocusGroups
        )
        parentFragmentManager.openScreenOver(this, editor)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        appsJob = null
        renderedPackages = null
        _binding = null
    }
}
