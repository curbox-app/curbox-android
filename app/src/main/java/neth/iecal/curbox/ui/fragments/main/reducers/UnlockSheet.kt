package neth.iecal.curbox.ui.fragments.main.reducers

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.Constants
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.hasWebsites
import neth.iecal.curbox.data.models.upgradeLegacyAppGroupConfigs
import neth.iecal.curbox.databinding.BottomSheetUnlockBinding
import neth.iecal.curbox.databinding.ItemUnlockGroupBinding
import neth.iecal.curbox.ui.activity.WarningActivity
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.AppBlockerSettingViewModel
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.activeWindow

/**
 * Unlocks an app group from inside Curbox. The unlock goes through the group's own warning card,
 * so it asks for the same checks and counts toward the same limits as opening one of its apps.
 */
class UnlockSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "unlock"

        fun show(fragments: FragmentManager) {
            if (fragments.isStateSaved || fragments.findFragmentByTag(TAG) != null) return
            UnlockSheet().show(fragments, TAG)
        }
    }

    private enum class Status { BLOCKED, NOT_BLOCKED, USAGE_LEFT, ON_EACH_OPEN, NEVER }

    private class Row(val group: AppGroup, val status: Status, val usageLeftMs: Long = 0L)

    private var _binding: BottomSheetUnlockBinding? = null
    private val binding get() = _binding!!

    private val viewModel: AppBlockerSettingViewModel by viewModels()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetUnlockBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val rows = try {
                loadRows(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                emptyList()
            }
            render(rows)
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

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private suspend fun loadRows(context: Context): List<Row> {
        // What the blockers enforce right now, never a change that is still waiting.
        val groups = DataStoreManager(context).settings.first().blockedAppGroups
            .upgradeLegacyAppGroupConfigs()
            .filter { it.isActive && (it.selectedPackages.isNotEmpty() || it.hasWebsites) }
        return groups.map { rowFor(it) }.sortedBy { it.status != Status.BLOCKED }
    }

    private suspend fun rowFor(group: AppGroup): Row {
        val warning = group.warningScreenConfig
        if (group.config?.schedule?.activeWindow() == null) return Row(group, Status.NOT_BLOCKED)
        if (warning.isWarningDialogHidden || warning.isProceedDisabled) return Row(group, Status.NEVER)
        // Its unlock lasts until the user leaves its apps, so it only works when opened from one.
        if (warning.isOnOpenConfig) return Row(group, Status.ON_EACH_OPEN)
        val left = viewModel.getRemainingUsageMillis(group) ?: return Row(group, Status.NOT_BLOCKED)
        return if (left > 0L) Row(group, Status.USAGE_LEFT, left) else Row(group, Status.BLOCKED)
    }

    private fun render(rows: List<Row>) {
        TransitionManager.beginDelayedTransition(binding.sheet, AutoTransition().setDuration(200))
        binding.tvEmpty.isVisible = rows.isEmpty()
        for (row in rows) {
            val item = ItemUnlockGroupBinding.inflate(layoutInflater, binding.listGroups, false)
            item.tvName.text = row.group.name
            item.tvStatus.text = statusText(row)
            val canUnlock = row.status == Status.BLOCKED
            item.ivOpen.isVisible = canUnlock
            if (canUnlock) {
                item.root.setOnClickListener { unlock(row.group) }
            } else {
                item.root.alpha = 0.6f
            }
            binding.listGroups.addView(item.root)
        }
    }

    private fun statusText(row: Row): String = when (row.status) {
        Status.BLOCKED -> getString(R.string.unlock_status_blocked)
        Status.NOT_BLOCKED -> getString(R.string.unlock_status_not_blocked)
        Status.USAGE_LEFT -> getString(R.string.group_usage_left, TimeTools.formatTimeForWidget(row.usageLeftMs))
        Status.ON_EACH_OPEN -> getString(R.string.unlock_status_on_each_open)
        Status.NEVER -> getString(R.string.unlock_status_never)
    }

    private fun unlock(group: AppGroup) {
        val hasApps = group.selectedPackages.isNotEmpty()
        val intent = Intent(requireContext(), WarningActivity::class.java).apply {
            // A group of only websites unlocks the way a blocked website does.
            putExtra(
                "mode",
                if (hasApps) Constants.WARNING_SCREEN_MODE_APP_BLOCKER
                else Constants.WARNING_SCREEN_MODE_KEYWORD_BLOCKER
            )
            putExtra("result_id", group.id)
            putExtra("warning_config", Gson().toJson(group.warningScreenConfig))
            putExtra(WarningActivity.EXTRA_OPENED_IN_APP, true)
            putExtra(WarningActivity.EXTRA_UNLOCKS_WEBSITES, group.hasWebsites)
        }
        startActivity(intent)
        dismiss()
    }
}
