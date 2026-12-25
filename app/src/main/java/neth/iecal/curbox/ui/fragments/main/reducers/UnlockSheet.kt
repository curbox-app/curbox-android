package neth.iecal.curbox.ui.fragments.main.reducers

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
import neth.iecal.curbox.ui.activity.WarningActivity
import neth.iecal.curbox.ui.fragments.main.reducers.UnlockRowAdapter.Row
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.AppBlockerSettingViewModel
import neth.iecal.curbox.utils.ActiveUnlocks
import neth.iecal.curbox.utils.CompiledKeywords
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.KeywordMatcher
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.WebsiteLists
import neth.iecal.curbox.utils.activeWindow
import java.text.NumberFormat
import java.util.concurrent.ConcurrentHashMap

/**
 * Unlocks a blocked app, or a group's websites, from inside Curbox. It lists apps rather than
 * groups because an app in several groups stays blocked until every one of them is unlocked.
 * Tapping an app shows the same warnings as opening it, one after another, and each row names
 * the groups blocking it right now. What is already unlocked is listed first, with its time left.
 */
class UnlockSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "unlock"
        private const val STATE_PACKAGE = "unlocking_package"
        private const val STATE_PASSED = "passed_group_ids"
        private const val STATE_SHOWN = "shown_group_ids"
        private const val MINUTE_MS = 60_000L
        /** How often the list is read again, for the time left and limits that run out. */
        private const val REFRESH_MS = 20_000L

        fun show(fragments: FragmentManager) {
            if (fragments.isStateSaved || fragments.findFragmentByTag(TAG) != null) return
            UnlockSheet().show(fragments, TAG)
        }
    }

    private enum class Status { UNLOCKED, BLOCKED, ON_EACH_OPEN, NEVER }

    private class GroupState(val group: AppGroup, val isBlocking: Boolean)

    private sealed class Entry {
        abstract val key: String
        /** The groups still blocking it, or the ones unlocked for now if nothing blocks it. */
        abstract val groups: List<AppGroup>
        abstract val status: Status
        /** When the first of its unlocks ends. Only set when [status] is unlocked. */
        abstract val unlockedUntil: Long
    }

    private class AppEntry(
        val packageName: String,
        val label: String,
        val canOpen: Boolean,
        override val groups: List<AppGroup>,
        override val status: Status,
        override val unlockedUntil: Long
    ) : Entry() {
        override val key = "app:$packageName"
    }

    private class WebsiteEntry(
        val group: AppGroup,
        val patterns: CompiledKeywords,
        override val status: Status,
        override val unlockedUntil: Long
    ) : Entry() {
        override val key = "websites:${group.id}"
        override val groups = listOf(group)
    }

    private class Entries(val hasGroups: Boolean, val apps: List<AppEntry>, val websites: List<WebsiteEntry>) {
        val all: List<Entry> get() = apps + websites
    }

    private var _binding: BottomSheetUnlockBinding? = null
    private val binding get() = _binding!!

    private val viewModel: AppBlockerSettingViewModel by viewModels()

    private lateinit var adapter: UnlockRowAdapter
    private var entries: Entries? = null
    private var refreshJob: Job? = null
    // Reading an app's name opens its resources, so it is only done once per app.
    private val labels = ConcurrentHashMap<String, String>()

    // A second warning launched over the first would clear Curbox's own screens with it.
    private var isUnlocking = false
    /** The app whose warnings are showing. Null while a group's websites are being unlocked. */
    private var unlockingPackage: String? = null
    /** The row the user last tapped to unlock. */
    private var pickedKey: String? = null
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

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        super.onCreateDialog(savedInstanceState).apply {
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetUnlockBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = UnlockRowAdapter(viewLifecycleOwner.lifecycleScope, ::onRowTapped, ::lockAgain)
        binding.list.layoutManager = LinearLayoutManager(requireContext())
        binding.list.adapter = adapter
        // The time left changes while the user reads, and a row should not blink for it.
        (binding.list.itemAnimator as? DefaultItemAnimator)?.supportsChangeAnimations = false

        binding.search.doAfterTextChanged {
            // The sheet keeps its height while results come and go, so the search box stays put.
            if (binding.sheet.minimumHeight == 0) binding.sheet.minimumHeight = binding.sheet.height
            if (query.isEmpty()) binding.sheet.minimumHeight = 0
            showRows(scrollToTop = true)
        }
        binding.search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) hideKeyboard()
            actionId == EditorInfo.IME_ACTION_SEARCH
        }
        binding.loading.show()
    }

    override fun onStart() {
        super.onStart()
        // Set after the dialog is shown so the sheet opens from the bottom at its real height.
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        refresh()
    }

    override fun onStop() {
        refreshJob?.cancel()
        super.onStop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private val query get() = binding.search.text?.toString()?.trim().orEmpty()

    private fun hideKeyboard() {
        binding.search.clearFocus()
        val window = dialog?.window ?: return
        WindowInsetsControllerCompat(window, binding.search).hide(WindowInsetsCompat.Type.ime())
    }

    /** Reads the list now, then again every so often while the sheet is on screen. */
    private fun refresh(scrollToTop: Boolean = false) {
        val context = requireContext().applicationContext
        refreshJob?.cancel()
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            var isFirst = true
            while (true) {
                entries = try {
                    loadEntries(context)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CrashLogger(context).logNonFatalError(e)
                    // Keeps the last good list, if there is one.
                    entries ?: Entries(hasGroups = false, apps = emptyList(), websites = emptyList())
                }
                binding.loading.hide()
                // Hiding only makes it invisible, which leaves a gap above the list.
                binding.loading.isVisible = false
                showRows(scrollToTop = scrollToTop && isFirst)
                isFirst = false
                delay(REFRESH_MS)
            }
        }
    }

    private suspend fun loadGroups(context: Context): List<GroupState> {
        // What the blockers enforce right now, never a change that is still waiting.
        return DataStoreManager(context).settings.first().blockedAppGroups
            .upgradeLegacyAppGroupConfigs()
            .filter { it.isActive && (it.selectedPackages.isNotEmpty() || it.hasWebsites) }
            .map { GroupState(it, isBlocking(it)) }
    }

    /**
     * True when its schedule is on and it blocks on every open or its usage limit is used up.
     * Stays true while the user has unlocked it for a while.
     */
    private suspend fun isBlocking(group: AppGroup): Boolean {
        if (group.config?.schedule?.activeWindow() == null) return false
        if (group.warningScreenConfig.isOnOpenConfig) return true
        val left = viewModel.getRemainingUsageMillis(group) ?: return false
        return left <= 0L
    }

    private suspend fun loadEntries(context: Context): Entries {
        val groups = loadGroups(context)
        val appUnlocks = ActiveUnlocks.ofApps(context)
        val websiteUnlocks = ActiveUnlocks.ofWebsites(context)
        return withContext(Dispatchers.IO) {
            Entries(
                groups.isNotEmpty(),
                appEntries(context.packageManager, groups, appUnlocks),
                websiteEntries(context, groups, websiteUnlocks)
            )
        }
    }

    private fun appEntries(
        packageManager: PackageManager,
        groups: List<GroupState>,
        unlocks: Map<String, Long>
    ): List<AppEntry> {
        val packages = groups
            .filter { it.isBlocking }
            .flatMap { state -> state.group.selectedPackages.map(String::trim) }
            .distinct()
        return packages.mapNotNull { packageName ->
            // An app removed from the phone can stay in a group, but there is nothing to unlock.
            val label = labels[packageName] ?: try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
            } catch (_: PackageManager.NameNotFoundException) {
                return@mapNotNull null
            }
            labels[packageName] = label
            val blockers = blockersOf(packageName, groups)
            val locked = blockers.filter { it.id !in unlocks }
            AppEntry(
                packageName,
                label,
                canOpen = packageManager.getLaunchIntentForPackage(packageName) != null,
                groups = locked.ifEmpty { blockers },
                status = statusOf(locked),
                unlockedUntil = blockers.minOf { unlocks[it.id] ?: 0L }
            )
        }.sortedWith(
            compareBy<AppEntry> { it.status == Status.NEVER }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        )
    }

    private fun websiteEntries(
        context: Context,
        groups: List<GroupState>,
        unlocks: Map<String, Long>
    ): List<WebsiteEntry> = groups
        .filter { it.isBlocking && it.group.hasWebsites }
        .map { state ->
            val end = unlocks[state.group.id]
            WebsiteEntry(
                state.group,
                WebsiteLists.compile(context, state.group),
                statusOf(if (end == null) listOf(state.group) else emptyList()),
                end ?: 0L
            )
        }
        .sortedBy { !canTap(it) }

    private fun blockersOf(packageName: String, groups: List<GroupState>): List<AppGroup> =
        groups.filter { it.isBlocking && it.group.selectedPackages.any { pkg -> pkg.trim() == packageName } }
            .map { it.group }

    /** [locked] holds the groups blocking something that the user has not unlocked. */
    private fun statusOf(locked: List<AppGroup>): Status = when {
        locked.isEmpty() -> Status.UNLOCKED
        locked.any { it.warningScreenConfig.isWarningDialogHidden || it.warningScreenConfig.isProceedDisabled } ->
            Status.NEVER
        // Its unlock lasts until the user leaves its apps, so it only works when opened from one.
        locked.any { it.warningScreenConfig.isOnOpenConfig } -> Status.ON_EACH_OPEN
        else -> Status.BLOCKED
    }

    private fun canTap(entry: Entry): Boolean = when (entry.status) {
        Status.BLOCKED -> true
        Status.UNLOCKED, Status.ON_EACH_OPEN -> entry is AppEntry && entry.canOpen
        Status.NEVER -> false
    }

    private fun showRows(scrollToTop: Boolean = false) {
        val entries = entries ?: return
        val query = query
        val apps = entries.apps.filter { matches(it, query) }.sortedBy { !it.label.contains(query, true) }
        val websites = entries.websites.filter { matches(it, query) }

        val rows = ArrayList<Row>()
        fun addSection(title: Int, section: List<Entry>) {
            if (section.isEmpty()) return
            rows += Row.Header(title)
            section.mapTo(rows) { toRow(it, query) }
        }
        addSection(
            R.string.unlock_section_unlocked,
            (apps + websites).filter { it.status == Status.UNLOCKED }
                // Its whole group unlocks with it, so the one the user picked goes first.
                .sortedBy { it.key != pickedKey }
        )
        addSection(R.string.unlock_section_apps, apps.filter { it.status != Status.UNLOCKED })
        addSection(R.string.unlock_section_websites, websites.filter { it.status != Status.UNLOCKED })

        binding.tvBody.isVisible = entries.all.isNotEmpty()
        binding.searchLayout.isVisible = entries.all.isNotEmpty()
        binding.list.isVisible = rows.isNotEmpty()
        binding.tvEmpty.isVisible = rows.isEmpty()
        binding.tvEmpty.text = when {
            entries.all.isNotEmpty() -> getString(R.string.unlock_search_empty, query)
            entries.hasGroups -> getString(R.string.unlock_sheet_nothing_blocked)
            else -> getString(R.string.unlock_sheet_empty)
        }
        adapter.submitList(rows) {
            if (scrollToTop) _binding?.list?.scrollToPosition(0)
        }
    }

    /** Matches a name, a group's name, or a website, including one inside an imported list. */
    private fun matches(entry: Entry, query: String): Boolean {
        if (query.isEmpty() || entry.groups.any { it.name.contains(query, ignoreCase = true) }) return true
        return when (entry) {
            is AppEntry -> entry.label.contains(query, ignoreCase = true)
            is WebsiteEntry ->
                entry.group.selectedKeywords.any { it.contains(query, ignoreCase = true) } ||
                    entry.group.websiteLists.any { it.name.contains(query, ignoreCase = true) } ||
                    // Lists can hold thousands of websites, so only a whole address is looked up.
                    ('.' in query && KeywordMatcher.matchesPatterns(entry.patterns, query))
        }
    }

    private fun toRow(entry: Entry, query: String) = Row.Item(
        key = entry.key,
        packageName = (entry as? AppEntry)?.packageName,
        name = when (entry) {
            is AppEntry -> entry.label
            is WebsiteEntry -> websiteSummary(entry.group, query)
        },
        status = statusText(entry),
        canTap = canTap(entry),
        canLock = entry.status == Status.UNLOCKED
    )

    private fun statusText(entry: Entry): String {
        val names = groupNames(entry.groups)
        return when (entry.status) {
            Status.UNLOCKED -> getString(
                if (canTap(entry)) R.string.unlock_status_unlocked_app else R.string.unlock_status_unlocked,
                timeLeft(entry.unlockedUntil)
            )
            Status.BLOCKED -> getString(R.string.unlock_status_blocked, names)
            Status.NEVER -> getString(R.string.unlock_status_never, names)
            Status.ON_EACH_OPEN -> getString(
                if (entry is WebsiteEntry) R.string.unlock_status_on_each_visit
                else R.string.unlock_status_on_each_open,
                names
            )
        }
    }

    /** Rounded up, so a fresh 10 minute unlock does not say 9. */
    private fun timeLeft(end: Long): String {
        val left = (end - System.currentTimeMillis()).coerceAtLeast(1L)
        return TimeTools.formatDuration((left + MINUTE_MS - 1) / MINUTE_MS * MINUTE_MS)
    }

    private fun groupNames(groups: List<AppGroup>): String {
        val names = groups.map { it.name }
        return when (names.size) {
            1 -> names[0]
            2 -> getString(R.string.unlock_two_names, names[0], names[1])
            else -> getString(R.string.unlock_and_more, names.take(2).joinToString(", "), names.size - 2)
        }
    }

    /** A few of the group's websites, since an imported list can hold thousands. Matches go first. */
    private fun websiteSummary(group: AppGroup, query: String): String {
        val typed = group.selectedKeywords.map(String::trim).filter(String::isNotEmpty)
            .sortedBy { !it.contains(query, ignoreCase = true) }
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

    private fun onRowTapped(key: String) {
        if (isUnlocking) return
        // Otherwise the keyboard comes back once the warning closes.
        hideKeyboard()
        val entry = entries?.all?.find { it.key == key } ?: return
        if (entry is AppEntry && entry.status != Status.BLOCKED) {
            openApp(entry.packageName)
            return
        }
        pickedKey = key
        when (entry) {
            is AppEntry -> unlockApp(entry.packageName)
            is WebsiteEntry -> unlockWebsites(entry.group)
        }
    }

    /** For an app that is unlocked, or one that asks each time it opens. */
    private fun openApp(packageName: String) {
        val intent = requireContext().packageManager.getLaunchIntentForPackage(packageName) ?: return
        startActivity(intent)
        dismiss()
    }

    /** Ends an unlock early. This also locks the other apps in the same groups. */
    private fun lockAgain(key: String) {
        val entry = entries?.all?.find { it.key == key } ?: return
        val context = requireContext().applicationContext
        val groupIds = entry.groups.map { it.id }
        viewLifecycleOwner.lifecycleScope.launch {
            when (entry) {
                is AppEntry -> ActiveUnlocks.endForApps(context, groupIds)
                is WebsiteEntry -> ActiveUnlocks.endForWebsites(context, groupIds)
            }
            refresh()
        }
    }

    private fun unlockApp(packageName: String) {
        unlockingPackage = packageName
        passedGroupIds = ArrayList()
        showNextWarning(packageName)
    }

    /**
     * Shows the warning of the strictest group still blocking [packageName], which also covers
     * the simpler groups, the same way opening the app picks it. Done once none are left.
     */
    private fun showNextWarning(packageName: String) {
        if (!isAdded) return
        isUnlocking = true
        val context = requireContext().applicationContext
        lifecycleScope.launch {
            val blockers: List<AppGroup>
            val unlocks: Map<String, Long>
            try {
                blockers = blockersOf(packageName, loadGroups(context)).filter { it.id !in passedGroupIds }
                unlocks = ActiveUnlocks.ofApps(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                isUnlocking = false
                return@launch
            }
            val (unlocked, locked) = blockers.partition { it.id in unlocks }
            if (statusOf(locked) != Status.BLOCKED) {
                isUnlocking = false
                finishUnlocking()
                return@launch
            }
            val now = System.currentTimeMillis()
            val leader = AppGroupOverlap.leader(locked.map { it.toOverlapGroup(now) })
            // An unlock that ends before this one would interrupt it, so it is renewed along with it.
            val endingSoon = unlocked.filter { unlocks.getValue(it.id) - now < leader.warning.timeInterval }
            val others = (locked + endingSoon).filter { it.id != leader.id }.map { it.toOverlapGroup(now) }
            val warning = AppGroupOverlap.combine(leader, others)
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

    /** Stays open and shows what was unlocked at the top, with its time left. */
    private fun finishUnlocking() {
        if (_binding == null) return
        binding.search.text = null
        refresh(scrollToTop = true)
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
