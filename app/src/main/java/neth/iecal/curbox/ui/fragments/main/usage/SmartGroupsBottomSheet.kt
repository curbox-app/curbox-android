package neth.iecal.curbox.ui.fragments.main.usage

import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.viewModels
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.BottomSheetSmartGroupsBinding
import neth.iecal.curbox.databinding.ItemSmartGroupSuggestionBinding
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale.GrayscaleFragment
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.scheduled_notifications.ScheduledNotificationsFragment
import neth.iecal.curbox.utils.DndHelper
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.ui.activity.FragmentActivity as CurboxFragmentActivity
import java.util.Calendar

class SmartGroupsBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "smart_groups"
        private const val MAX_ICONS = 6
        private const val ICON_SIZE_DP = 28
        // A few rules kept beat many rules dropped, so only the strongest start checked.
        private const val PRESELECTED = 3
        private const val DAYS_PER_MONTH = 30
    }

    private var _binding: BottomSheetSmartGroupsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SmartGroupsViewModel by viewModels()

    private var suggestions: List<SmartGroupSuggestion> = emptyList()
    private val selected = mutableSetOf<String>()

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
            selected.addAll(newSuggestions.take(PRESELECTED).map { it.key })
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

        if (needsAccess(suggestion.kind)) item.tvAccess.visibility = View.VISIBLE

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
        val chosen = suggestions.filter { it.key in selected }
        if (chosen.isEmpty()) return
        val now = System.currentTimeMillis()
        val (appGroupSuggestions, toolSuggestions) = chosen.partition { it.kind.isAppGroup }
        val groups = appGroupSuggestions.map { it.toAppGroup(nameFor(it), messagesFor(it.kind), now) }
        val tools = toolSuggestions.map { it to nameFor(it) }
        val missingAccess = toolSuggestions.firstOrNull { needsAccess(it.kind) }?.kind
        binding.btnAddGroups.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = viewModel.applySuggestions(groups, tools)
            val activity = activity ?: return@launch
            if (saved) {
                Toast.makeText(
                    activity,
                    resources.getQuantityString(R.plurals.smart_groups_added, chosen.size, chosen.size),
                    Toast.LENGTH_LONG
                ).show()
                missingAccess?.let { askForAccess(activity, it) }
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
                if (BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS) !PermissionUtils.hasWriteSecureSettings(context)
                else !PermissionUtils.hasShizukuPermission()
            SmartGroupSuggestion.Kind.QUIET_NIGHTS -> !DndHelper.hasDndAccess(context)
            SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS ->
                context.packageName !in NotificationManagerCompat.getEnabledListenerPackages(context)
            else -> false
        }
    }

    // Each tool's own screen already explains its permission and how to grant it.
    private fun askForAccess(activity: FragmentActivity, kind: SmartGroupSuggestion.Kind) {
        if (kind == SmartGroupSuggestion.Kind.QUIET_NIGHTS) {
            DndHelper.ensureDndAccess(activity)
            return
        }
        val fragmentId = when (kind) {
            SmartGroupSuggestion.Kind.GRAYSCALE -> GrayscaleFragment.FRAGMENT_ID
            SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS -> ScheduledNotificationsFragment.FRAGMENT_ID
            else -> return
        }
        activity.startActivity(
            Intent(activity, CurboxFragmentActivity::class.java).putExtra("fragment", fragmentId)
        )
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
        SmartGroupSuggestion.Kind.TIGHTEN ->
            getString(R.string.smart_group_name_tighten, suggestion.existingGroup?.name.orEmpty())
    }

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
