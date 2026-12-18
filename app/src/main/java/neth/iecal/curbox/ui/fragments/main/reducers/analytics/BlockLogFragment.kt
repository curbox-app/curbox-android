package neth.iecal.curbox.ui.fragments.main.reducers.analytics

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.data.db.BlockedAppCount
import neth.iecal.curbox.databinding.FragmentBlockLogBinding
import neth.iecal.curbox.databinding.ItemBlockEventBinding
import neth.iecal.curbox.databinding.ViewBlockLogHeaderBinding
import neth.iecal.curbox.ui.fragments.main.usage.FixedViewAdapter

/** Every time Curbox stopped an app, video, or website, with a count for the chosen range. */
class BlockLogFragment : Fragment() {

    private var _binding: FragmentBlockLogBinding? = null
    private val binding get() = _binding!!
    private var _header: ViewBlockLogHeaderBinding? = null
    private val header get() = _header!!

    private val viewModel: BlockLogViewModel by viewModels()

    private val rangeChips = mapOf(
        R.id.chip_today to BlockLogViewModel.Range.TODAY,
        R.id.chip_7_days to BlockLogViewModel.Range.WEEK,
        R.id.chip_30_days to BlockLogViewModel.Range.MONTH,
        R.id.chip_all_time to BlockLogViewModel.Range.ALL_TIME
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentBlockLogBinding.inflate(inflater, container, false)
        _header = ViewBlockLogHeaderBinding.inflate(inflater, binding.list, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.toolbar.setNavigationOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
        binding.toolbar.inflateMenu(R.menu.menu_block_log)
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId != R.id.menu_clear_log) return@setOnMenuItemClickListener false
            confirmClear()
            true
        }

        val apps = AppInfoCache(requireContext())
        val adapter = BlockLogAdapter(apps)
        binding.list.adapter = ConcatAdapter(FixedViewAdapter(header.root), adapter)

        val selectedChip = rangeChips.entries.first { it.value == viewModel.selectedRange.value }.key
        header.chipGroupRange.check(selectedChip)
        header.chipGroupRange.setOnCheckedStateChangeListener { _, checkedIds ->
            val range = checkedIds.firstOrNull()?.let(rangeChips::get) ?: return@setOnCheckedStateChangeListener
            viewModel.setRange(range)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    if (state == null) return@collect
                    header.textCount.text = state.count.toString()
                    header.textCountCaption.text = resources.getQuantityString(
                        R.plurals.block_log_count_caption, state.count
                    )
                    showTopApps(apps, state.topApps)
                    header.emptyView.isVisible = state.events.isEmpty()
                    adapter.submitEvents(state.events)
                }
            }
        }
    }

    private fun showTopApps(apps: AppInfoCache, topApps: List<BlockedAppCount>) {
        val container = header.topAppsContainer
        container.removeAllViews()
        header.sectionTopApps.isVisible = topApps.isNotEmpty()
        for (app in topApps) {
            val row = ItemBlockEventBinding.inflate(layoutInflater, container, false)
            row.appName.text = apps.label(app.packageName)
            row.appIcon.setImageDrawable(apps.icon(app.packageName))
            row.reason.isVisible = false
            row.time.text = resources.getQuantityString(R.plurals.block_log_times, app.count, app.count)
            container.addView(row.root)
        }
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.block_log_clear_title)
            .setMessage(R.string.block_log_clear_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.btn_clear) { _, _ -> viewModel.clearLog() }
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _header = null
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "block_log_fragment"
    }
}
