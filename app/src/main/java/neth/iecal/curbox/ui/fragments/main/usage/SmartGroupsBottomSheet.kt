package neth.iecal.curbox.ui.fragments.main.usage

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.viewModels
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.BottomSheetSmartGroupsBinding
import neth.iecal.curbox.databinding.ItemSmartGroupSuggestionBinding
import neth.iecal.curbox.services.ScheduledNotificationsService
import neth.iecal.curbox.utils.DndHelper
import neth.iecal.curbox.utils.GrayscaleControl
import neth.iecal.curbox.utils.TimeTools
import java.util.Calendar

class SmartGroupsBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "smart_groups"
        private const val MAX_ICONS = 6
        private const val ICON_SIZE_DP = 28
        // A few rules kept beat many rules dropped, so only the strongest start checked.
        private const val PRESELECTED = 3
        private const val DAYS_PER_MONTH = 30
        private const val ARG_IMPORTED_DAYS = "imported_days"

        // Opened right after an import, so the sheet says where its data came from.
        fun afterImport(importedDays: Int) = SmartGroupsBottomSheet().apply {
            arguments = Bundle().apply { putInt(ARG_IMPORTED_DAYS, importedDays) }
        }
    }

    private var _binding: BottomSheetSmartGroupsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SmartGroupsViewModel by viewModels()

    private var suggestions: List<SmartGroupSuggestion> = emptyList()
    private val selected = mutableSetOf<String>()
    private val cards = mutableMapOf<String, ItemSmartGroupSuggestionBinding>()
    // The card whose Allow button was tapped, so it can be checked once access comes back.
    private var awaitingAccessKey: String? = null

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

    override fun onResume() {
        super.onResume()
        // Access may have changed in system settings while the sheet was in the background.
        suggestions.forEach { suggestion ->
            val item = cards[suggestion.key] ?: return@forEach
            bindAccess(item, suggestion)
            if (suggestion.key == awaitingAccessKey && item.cbSelected.isEnabled) {
                item.cbSelected.isChecked = true
            }
        }
        awaitingAccessKey = null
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
            selected.addAll(
                newSuggestions.filterNot { isWaitingForAccess(it.kind) }.take(PRESELECTED).map { it.key }
            )
        }
        val importedDays = arguments?.getInt(ARG_IMPORTED_DAYS) ?: 0
        if (importedDays > 0) {
            binding.tvSubtitle.text = resources.getQuantityString(
                R.plurals.smart_groups_imported_intro, importedDays, importedDays
            ) + " " + getString(R.string.smart_groups_subtitle)
        }
        binding.tvSubtitle.visibility = View.VISIBLE
        binding.suggestionsContainer.removeAllViews()
        cards.clear()
        suggestions.forEach { suggestion ->
            val item = ItemSmartGroupSuggestionBinding.inflate(
                layoutInflater, binding.suggestionsContainer, true
            )
            bindSuggestion(item, suggestion)
            cards[suggestion.key] = item
        }
        binding.suggestionsContainer.visibility = View.VISIBLE
        binding.btnAddGroups.visibility = View.VISIBLE
        updateAddButton()
    }

    private fun bindSuggestion(item: ItemSmartGroupSuggestionBinding, suggestion: SmartGroupSuggestion) {
        val typical = TimeTools.formatDuration(suggestion.typicalDailyMs)
        item.tvName.text = nameFor(suggestion)

        when (suggestion.kind) {
            SmartGroupSuggestion.Kind.BEDTIME, SmartGroupSuggestion.Kind.MORNING -> {
                val start = formatHour(suggestion.startHour)
                val end = formatHour(suggestion.endHour)
                item.tvRule.text = getString(R.string.smart_group_rule_window, start, end)
                item.tvReason.text = if (suggestion.kind == SmartGroupSuggestion.Kind.BEDTIME) {
                    getString(R.string.smart_group_reason_bedtime, typical, start, end)
                } else {
                    getString(R.string.smart_group_reason_morning, typical)
                }
            }
            SmartGroupSuggestion.Kind.PAUSE -> {
                item.tvRule.text = getString(
                    R.string.smart_group_rule_pause, SmartGroupSuggester.PAUSE_DELAY_SECONDS
                )
                item.tvReason.text = getString(
                    R.string.smart_group_reason_pause,
                    suggestion.dailyOpens,
                    formatShortDuration(suggestion.averageSessionMs)
                )
            }
            SmartGroupSuggestion.Kind.GRAYSCALE -> {
                item.tvRule.setText(R.string.smart_group_rule_grayscale)
                item.tvReason.text = getString(R.string.smart_group_reason_grayscale, typical)
            }
            SmartGroupSuggestion.Kind.QUIET_NIGHTS -> {
                item.tvRule.text = getString(
                    R.string.smart_group_rule_quiet_nights,
                    formatHour(suggestion.startHour),
                    formatHour(suggestion.endHour)
                )
                item.tvReason.text = getString(R.string.smart_group_reason_quiet_nights, typical)
            }
            SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS -> {
                item.tvRule.text = getString(
                    R.string.smart_group_rule_batch_notifications,
                    suggestion.deliveryMinutes.joinToString(", ") { formatHour(it / 60) }
                )
                val reason = getString(R.string.smart_group_reason_batch_notifications, suggestion.dailyOpens)
                item.tvReason.text = if (suggestion.allowedApps.isEmpty()) reason
                else reason + " " + getString(R.string.smart_group_reason_batch_instant)
            }
            SmartGroupSuggestion.Kind.TIGHTEN -> {
                val oldLimit = suggestion.existingGroup?.config?.usage?.uniformLimit ?: 0L
                item.tvRule.text = getString(
                    R.string.smart_group_rule_tighten,
                    minutes(suggestion.limit?.weekdayMinutes ?: 0L),
                    minutes(oldLimit)
                )
                item.tvReason.text = getString(
                    R.string.smart_group_reason_tighten,
                    suggestion.daysUnderLimit,
                    suggestion.daysChecked
                )
            }
            SmartGroupSuggestion.Kind.ADD_TO_LIMIT -> {
                val usage = suggestion.existingGroup?.config?.usage
                item.tvRule.text = if (usage != null && usage.isDailyUniform) {
                    getString(R.string.smart_group_rule_add_to_limit, minutes(usage.uniformLimit))
                } else {
                    getString(R.string.smart_group_rule_add_to_limit_split)
                }
                item.tvReason.text = getString(R.string.smart_group_reason_add_to_limit, typical, groupName(suggestion))
            }
            SmartGroupSuggestion.Kind.ADD_TO_BLOCK -> {
                item.tvRule.setText(R.string.smart_group_rule_add_to_block)
                item.tvReason.text = getString(R.string.smart_group_reason_add_to_block, typical, groupName(suggestion))
            }
            SmartGroupSuggestion.Kind.ADD_TO_PAUSE -> {
                item.tvRule.setText(R.string.smart_group_rule_add_to_pause)
                item.tvReason.text = getString(
                    R.string.smart_group_reason_add_to_pause,
                    suggestion.dailyOpens,
                    formatShortDuration(suggestion.averageSessionMs),
                    groupName(suggestion)
                )
            }
            else -> {
                val limit = suggestion.limit ?: return
                if (limit.isSplit) {
                    item.tvRule.text = getString(
                        R.string.smart_group_rule_split,
                        minutes(limit.weekdayMinutes),
                        minutes(limit.weekendMinutes)
                    )
                    item.tvReason.text = getString(
                        R.string.smart_group_reason_split,
                        TimeTools.formatDuration(suggestion.typicalWeekdayMs),
                        TimeTools.formatDuration(suggestion.typicalWeekendMs)
                    )
                } else {
                    item.tvRule.text = getString(R.string.smart_group_rule_limit, minutes(limit.weekdayMinutes))
                    item.tvReason.text = getString(R.string.smart_group_reason_limit, typical)
                }
            }
        }

        // A concrete gain over a month feels more real than a few minutes a day.
        val monthlySaved = suggestion.savedDailyMs * DAYS_PER_MONTH
        if (monthlySaved >= 60_000L) {
            item.tvImpact.text = getString(
                R.string.smart_group_saves_month, TimeTools.formatDuration(monthlySaved)
            )
            item.tvImpact.visibility = View.VISIBLE
        }

        bindIcons(item.iconsRow, suggestion.packages)
        if (suggestion.websites.isNotEmpty()) {
            item.tvWebsites.text = suggestion.websites.joinToString(", ")
            item.tvWebsites.visibility = View.VISIBLE
        }

        item.cbSelected.isChecked = suggestion.key in selected
        item.cbSelected.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) selected.add(suggestion.key) else selected.remove(suggestion.key)
            updateAddButton()
        }
        item.root.setOnClickListener { if (item.cbSelected.isEnabled) item.cbSelected.toggle() }
        item.btnAllowAccess.setOnClickListener { askForAccess(suggestion) }
        bindAccess(item, suggestion)
    }

    /**
     * Quiet nights and batched notifications do nothing without access, so their card stays
     * unchecked until the user allows it. Grayscale works right away with a gray overlay; its
     * optional setup for full grayscale can be finished later from its own screen.
     */
    private fun bindAccess(item: ItemSmartGroupSuggestionBinding, suggestion: SmartGroupSuggestion) {
        val missing = needsAccess(suggestion.kind)
        val waiting = missing && isWaitingForAccess(suggestion.kind)
        item.tvAccess.setText(
            if (suggestion.kind == SmartGroupSuggestion.Kind.GRAYSCALE) R.string.smart_group_grayscale_optional
            else R.string.smart_group_needs_access
        )
        item.accessRow.visibility = if (missing) View.VISIBLE else View.GONE
        item.btnAllowAccess.visibility = if (waiting) View.VISIBLE else View.GONE
        item.cbSelected.isEnabled = !waiting
        if (waiting) item.cbSelected.isChecked = false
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
        val chosen = suggestions.filter { it.key in selected }
        if (chosen.isEmpty()) return
        val now = System.currentTimeMillis()
        val (appGroupSuggestions, toolSuggestions) = chosen.partition { it.kind.isAppGroup }
        val (edits, newGroups) = appGroupSuggestions.partition { it.existingGroup != null }
        val groups = newGroups.map { it.toAppGroup(nameFor(it), messagesFor(it.kind), now) }
        val tools = toolSuggestions.map { it to nameFor(it) }
        binding.btnAddGroups.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = viewModel.applySuggestions(groups, edits, tools)
            val activity = activity ?: return@launch
            if (saved) {
                Toast.makeText(
                    activity,
                    resources.getQuantityString(R.plurals.smart_groups_added, chosen.size, chosen.size),
                    Toast.LENGTH_LONG
                ).show()
                dismiss()
            } else {
                Toast.makeText(activity, R.string.settings_save_failed, Toast.LENGTH_SHORT).show()
                _binding?.btnAddGroups?.isEnabled = true
            }
        }
    }

    private fun needsAccess(kind: SmartGroupSuggestion.Kind): Boolean {
        val context = requireContext()
        return when (kind) {
            SmartGroupSuggestion.Kind.GRAYSCALE ->
                !GrayscaleControl.canUseSystemGrayscale(context) &&
                    GrayscaleControl.shortcutToggleAction(context) == null
            SmartGroupSuggestion.Kind.QUIET_NIGHTS -> !DndHelper.hasDndAccess(context)
            SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS ->
                context.packageName !in NotificationManagerCompat.getEnabledListenerPackages(context)
            else -> false
        }
    }

    private fun isWaitingForAccess(kind: SmartGroupSuggestion.Kind): Boolean =
        (kind == SmartGroupSuggestion.Kind.QUIET_NIGHTS || kind == SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS) &&
            needsAccess(kind)

    // Uses the same disclosure each tool shows in its own screen before opening system settings.
    private fun askForAccess(suggestion: SmartGroupSuggestion) {
        awaitingAccessKey = suggestion.key
        when (suggestion.kind) {
            SmartGroupSuggestion.Kind.QUIET_NIGHTS -> DndHelper.ensureDndAccess(requireContext())
            SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS ->
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.scheduled_notifications_access_title)
                    .setMessage(R.string.scheduled_notifications_access_message)
                    .setPositiveButton(R.string.proceed) { _, _ -> openNotificationAccessSettings() }
                    .setNegativeButton(R.string.cancel) { _, _ -> awaitingAccessKey = null }
                    .show()
            else -> awaitingAccessKey = null
        }
    }

    private fun openNotificationAccessSettings() {
        val context = context ?: return
        val intents = buildList {
            // Newer Android can open Curbox's own switch instead of the full list.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                        Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        ComponentName(context, ScheduledNotificationsService::class.java).flattenToString()
                    )
                )
            }
            add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        val opened = intents.any { intent ->
            try {
                startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
        if (!opened) awaitingAccessKey = null
    }

    private fun nameFor(suggestion: SmartGroupSuggestion): String = when (suggestion.kind) {
        SmartGroupSuggestion.Kind.SOCIAL -> getString(R.string.smart_group_name_social)
        SmartGroupSuggestion.Kind.VIDEO -> getString(R.string.smart_group_name_video)
        SmartGroupSuggestion.Kind.GAMES -> getString(R.string.smart_group_name_games)
        SmartGroupSuggestion.Kind.NEWS -> getString(R.string.smart_group_name_news)
        SmartGroupSuggestion.Kind.WEBSITES -> getString(R.string.smart_group_name_websites)
        SmartGroupSuggestion.Kind.PAUSE -> getString(R.string.smart_group_name_pause)
        SmartGroupSuggestion.Kind.BEDTIME -> getString(R.string.smart_group_name_bedtime)
        SmartGroupSuggestion.Kind.MORNING -> getString(R.string.smart_group_name_morning)
        SmartGroupSuggestion.Kind.GRAYSCALE -> getString(R.string.smart_group_name_grayscale)
        SmartGroupSuggestion.Kind.QUIET_NIGHTS -> getString(R.string.smart_group_name_quiet_nights)
        SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS -> getString(R.string.smart_group_name_batch_notifications)
        SmartGroupSuggestion.Kind.TIGHTEN -> getString(R.string.smart_group_name_tighten, groupName(suggestion))
        SmartGroupSuggestion.Kind.ADD_TO_LIMIT,
        SmartGroupSuggestion.Kind.ADD_TO_BLOCK,
        SmartGroupSuggestion.Kind.ADD_TO_PAUSE -> getString(R.string.smart_group_name_add_to, groupName(suggestion))
    }

    private fun groupName(suggestion: SmartGroupSuggestion): String = suggestion.existingGroup?.name.orEmpty()

    private fun messagesFor(kind: SmartGroupSuggestion.Kind): List<String> = resources.getStringArray(
        when (kind) {
            SmartGroupSuggestion.Kind.PAUSE -> R.array.smart_group_messages_pause
            SmartGroupSuggestion.Kind.BEDTIME -> R.array.smart_group_messages_bedtime
            SmartGroupSuggestion.Kind.MORNING -> R.array.smart_group_messages_morning
            else -> R.array.smart_group_messages_limit
        }
    ).toList()

    private fun minutes(value: Long): String = TimeTools.formatDuration(value * 60_000L)

    // Short visits are often under a minute, which the usual format would show as zero.
    private fun formatShortDuration(ms: Long): String =
        if (ms < 60_000L) getString(R.string.smart_group_seconds, (ms / 1000L).coerceAtLeast(1L))
        else TimeTools.formatDuration(ms)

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
