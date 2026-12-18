package neth.iecal.curbox.ui.fragments.main.reducers

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.Constants
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.blockers.AppGroupOverlap
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.hasWebsites
import neth.iecal.curbox.data.models.upgradeLegacyAppGroupConfigs
import neth.iecal.curbox.databinding.BottomSheetUnlockBinding
import neth.iecal.curbox.databinding.ItemUnlockRowBinding
import neth.iecal.curbox.ui.activity.WarningActivity
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.AppBlockerSettingViewModel
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.activeWindow
import java.text.NumberFormat

/**
 * Unlocks a blocked app, or a group's websites, from inside Curbox. It lists apps rather than
 * groups because an app in several groups stays blocked until every one of them is unlocked.
 * Tapping an app shows the same warnings as opening it, one after another, and each row names
 * the groups blocking it right now.
 */
class UnlockSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "unlock"
        private const val STATE_PACKAGE = "unlocking_package"
        private const val STATE_PASSED = "passed_group_ids"
        private const val STATE_SHOWN = "shown_group_ids"

        fun show(fragments: FragmentManager) {
            if (fragments.isStateSaved || fragments.findFragmentByTag(TAG) != null) return
            UnlockSheet().show(fragments, TAG)
        }
    }

    private enum class Status { BLOCKED, ON_EACH_OPEN, NEVER }

    private class GroupState(val group: AppGroup, val isBlocking: Boolean)

    private class AppRow(
        val packageName: String,
        val label: String,
        val icon: Drawable,
        val blockers: List<AppGroup>,
        val status: Status
    )

    private class WebsiteRow(val group: AppGroup, val status: Status)

    private class Rows(val hasGroups: Boolean, val apps: List<AppRow>, val websites: List<WebsiteRow>)

    private var _binding: BottomSheetUnlockBinding? = null
    private val binding get() = _binding!!

    private val viewModel: AppBlockerSettingViewModel by viewModels()

    // A second warning launched over the first would clear Curbox's own screens with it.
    private var isUnlocking = false
    /** The app whose warnings are showing. Null while a group's websites are being unlocked. */
    private var unlockingPackage: String? = null
    private var passedGroupIds = ArrayList<String>()
    private var shownGroupIds = ArrayList<String>()

    private val warningLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        isUnlocking = false
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val packageName = unlockingPackage
        if (packageName == null) {
            finishUnlocking()
            return@registerForActivityResult
        }
        passedGroupIds.addAll(shownGroupIds)
        showNextWarning(packageName)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let { state ->
            unlockingPackage = state.getString(STATE_PACKAGE)
            passedGroupIds = state.getStringArrayList(STATE_PASSED) ?: ArrayList()
            shownGroupIds = state.getStringArrayList(STATE_SHOWN) ?: ArrayList()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PACKAGE, unlockingPackage)
        outState.putStringArrayList(STATE_PASSED, passedGroupIds)
        outState.putStringArrayList(STATE_SHOWN, shownGroupIds)
    }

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
                Rows(hasGroups = false, apps = emptyList(), websites = emptyList())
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

    private suspend fun loadGroups(context: Context): List<GroupState> {
        // What the blockers enforce right now, never a change that is still waiting.
        return DataStoreManager(context).settings.first().blockedAppGroups
            .upgradeLegacyAppGroupConfigs()
            .filter { it.isActive && (it.selectedPackages.isNotEmpty() || it.hasWebsites) }
            .map { GroupState(it, isBlocking(it)) }
    }

    /** True when its schedule is on and it blocks on every open or its usage limit is used up. */
    private suspend fun isBlocking(group: AppGroup): Boolean {
        if (group.config?.schedule?.activeWindow() == null) return false
        if (group.warningScreenConfig.isOnOpenConfig) return true
        val left = viewModel.getRemainingUsageMillis(group) ?: return false
        return left <= 0L
    }

    private suspend fun loadRows(context: Context): Rows {
        val groups = loadGroups(context)
        val apps = withContext(Dispatchers.IO) { appRows(context.packageManager, groups) }
        val websites = groups
            .filter { it.isBlocking && it.group.hasWebsites }
            .map { WebsiteRow(it.group, statusOf(listOf(it.group))) }
            .sortedBy { it.status != Status.BLOCKED }
        return Rows(groups.isNotEmpty(), apps, websites)
    }

    private fun appRows(packageManager: PackageManager, groups: List<GroupState>): List<AppRow> {
        val packages = groups
            .filter { it.isBlocking }
            .flatMap { state -> state.group.selectedPackages.map(String::trim) }
            .distinct()
        return packages.mapNotNull { packageName ->
            // An app removed from the phone can stay in a group, but there is nothing to unlock.
            val info = try {
                packageManager.getApplicationInfo(packageName, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return@mapNotNull null
            }
            val blockers = blockersOf(packageName, groups)
            AppRow(
                packageName,
                packageManager.getApplicationLabel(info).toString(),
                packageManager.getApplicationIcon(info),
                blockers,
                statusOf(blockers)
            )
        }.sortedWith(
            compareBy<AppRow> { it.status != Status.BLOCKED }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        )
    }

    private fun blockersOf(packageName: String, groups: List<GroupState>): List<AppGroup> =
        groups.filter { it.isBlocking && it.group.selectedPackages.any { pkg -> pkg.trim() == packageName } }
            .map { it.group }

    private fun statusOf(blockers: List<AppGroup>): Status = when {
        blockers.any { it.warningScreenConfig.isWarningDialogHidden || it.warningScreenConfig.isProceedDisabled } ->
            Status.NEVER
        // Its unlock lasts until the user leaves its apps, so it only works when opened from one.
        blockers.any { it.warningScreenConfig.isOnOpenConfig } -> Status.ON_EACH_OPEN
        else -> Status.BLOCKED
    }

    private fun render(rows: Rows) {
        TransitionManager.beginDelayedTransition(binding.sheet, AutoTransition().setDuration(200))
        val isEmpty = rows.apps.isEmpty() && rows.websites.isEmpty()
        binding.tvEmpty.isVisible = isEmpty
        binding.tvEmpty.setText(
            if (rows.hasGroups) R.string.unlock_sheet_nothing_blocked else R.string.unlock_sheet_empty
        )
        binding.tvAppsHeader.isVisible = rows.apps.isNotEmpty()
        binding.tvWebsitesHeader.isVisible = rows.websites.isNotEmpty()

        for (row in rows.apps) {
            val item = addRow(
                binding.listApps,
                row.label,
                statusText(row.status, row.blockers, isWebsite = false),
                row.status
            ) { unlockApp(row.packageName) }
            item.ivIcon.setImageDrawable(row.icon)
        }
        for (row in rows.websites) {
            val item = addRow(
                binding.listWebsites,
                websiteSummary(row.group),
                statusText(row.status, listOf(row.group), isWebsite = true),
                row.status
            ) { unlockWebsites(row.group) }
            item.ivIcon.setImageResource(R.drawable.baseline_public_24)
            ImageViewCompat.setImageTintList(
                item.ivIcon,
                ColorStateList.valueOf(
                    MaterialColors.getColor(item.ivIcon, com.google.android.material.R.attr.colorOnSurfaceVariant)
                )
            )
            // Drawn smaller than an app icon, which fills its whole square.
            val padding = (8 * resources.displayMetrics.density).toInt()
            item.ivIcon.setPadding(padding, padding, padding, padding)
        }
    }

    private fun addRow(
        list: LinearLayout,
        name: String,
        status: String,
        rowStatus: Status,
        onUnlock: () -> Unit
    ): ItemUnlockRowBinding {
        val item = ItemUnlockRowBinding.inflate(layoutInflater, list, false)
        item.tvName.text = name
        item.tvStatus.text = status
        val canUnlock = rowStatus == Status.BLOCKED
        item.ivOpen.isVisible = canUnlock
        if (canUnlock) {
            item.root.setOnClickListener { if (!isUnlocking) onUnlock() }
        } else {
            item.root.alpha = 0.6f
        }
        list.addView(item.root)
        return item
    }

    private fun statusText(status: Status, blockers: List<AppGroup>, isWebsite: Boolean): String {
        val names = groupNames(blockers)
        return when (status) {
            Status.BLOCKED -> getString(R.string.unlock_status_blocked, names)
            Status.NEVER -> getString(R.string.unlock_status_never, names)
            Status.ON_EACH_OPEN -> getString(
                if (isWebsite) R.string.unlock_status_on_each_visit else R.string.unlock_status_on_each_open,
                names
            )
        }
    }

    private fun groupNames(groups: List<AppGroup>): String {
        val names = groups.map { it.name }
        return when (names.size) {
            1 -> names[0]
            2 -> getString(R.string.unlock_two_names, names[0], names[1])
            else -> getString(R.string.unlock_and_more, names.take(2).joinToString(", "), names.size - 2)
        }
    }

    /** A few of the group's websites, since an imported list can hold thousands. */
    private fun websiteSummary(group: AppGroup): String {
        val typed = group.selectedKeywords.map(String::trim).filter(String::isNotEmpty)
        val listed = group.websiteLists.sumOf { it.count }
        if (typed.isEmpty()) {
            val list = group.websiteLists.singleOrNull()
            return if (list != null) {
                resources.getQuantityString(
                    R.plurals.website_list_row,
                    list.count,
                    list.name,
                    NumberFormat.getIntegerInstance().format(list.count)
                )
            } else {
                resources.getQuantityString(R.plurals.focus_group_websites, listed, listed)
            }
        }
        val shown = typed.take(2)
        val rest = typed.size - shown.size + listed
        val text = shown.joinToString(", ")
        return if (rest > 0) getString(R.string.unlock_and_more, text, rest) else text
    }

    private fun unlockApp(packageName: String) {
        unlockingPackage = packageName
        passedGroupIds = ArrayList()
        showNextWarning(packageName)
    }

    /**
     * Shows the warning of the strictest group still blocking [packageName], which also covers
     * the simpler groups, the same way opening the app picks it. Closes once none are left.
     */
    private fun showNextWarning(packageName: String) {
        if (!isAdded) return
        isUnlocking = true
        val context = requireContext().applicationContext
        lifecycleScope.launch {
            val blockers = try {
                blockersOf(packageName, loadGroups(context)).filter { it.id !in passedGroupIds }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                isUnlocking = false
                return@launch
            }
            if (blockers.isEmpty() || statusOf(blockers) != Status.BLOCKED) {
                isUnlocking = false
                finishUnlocking()
                return@launch
            }
            val now = System.currentTimeMillis()
            val groups = blockers.map { it.toOverlapGroup(now) }
            val leader = AppGroupOverlap.leader(groups)
            val warning = AppGroupOverlap.combine(leader, groups.filter { it.id != leader.id })
            shownGroupIds = ArrayList(listOf(warning.groupId) + warning.coveredGroupIds)
            launchWarning(
                Intent(context, WarningActivity::class.java).apply {
                    putExtra("mode", Constants.WARNING_SCREEN_MODE_APP_BLOCKER)
                    putExtra("result_id", warning.groupId)
                    putExtra("launch_package", packageName)
                    putExtra(AppBlocker.EXTRA_COVERED_GROUPS, warning.coveredGroupIds.toTypedArray())
                    putExtra("warning_config", Gson().toJson(warning.config))
                    putExtra(WarningActivity.EXTRA_OPENED_IN_APP, true)
                }
            )
        }
    }

    /** A group's websites unlock the way a blocked website does, apart from its apps. */
    private fun unlockWebsites(group: AppGroup) {
        isUnlocking = true
        unlockingPackage = null
        shownGroupIds = arrayListOf(group.id)
        launchWarning(
            Intent(requireContext(), WarningActivity::class.java).apply {
                putExtra("mode", Constants.WARNING_SCREEN_MODE_KEYWORD_BLOCKER)
                putExtra("result_id", group.id)
                putExtra("warning_config", Gson().toJson(group.warningScreenConfig))
                putExtra(WarningActivity.EXTRA_OPENED_IN_APP, true)
            }
        )
    }

    private fun launchWarning(intent: Intent) {
        if (!isAdded) {
            isUnlocking = false
            return
        }
        warningLauncher.launch(intent)
    }

    private fun finishUnlocking() {
        if (isAdded) dismissAllowingStateLoss()
    }

    private fun AppGroup.toOverlapGroup(now: Long): AppGroupOverlap.Group {
        val window = config?.schedule?.activeWindow(now)
        return AppGroupOverlap.Group(
            id = id,
            warning = warningScreenConfig,
            windowMs = window?.let { it.endMs - it.startMs } ?: Long.MAX_VALUE
        )
    }
}
