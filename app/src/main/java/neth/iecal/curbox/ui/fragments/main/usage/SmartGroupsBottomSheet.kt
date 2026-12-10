package neth.iecal.curbox.ui.fragments.main.usage

import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.viewModels
import androidx.transition.ChangeBounds
import androidx.transition.TransitionManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.holdsWeakerChanges
import neth.iecal.curbox.databinding.BottomSheetSmartGroupsBinding
import neth.iecal.curbox.databinding.ItemSmartGroupPickBinding
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.main.reducers.advanced.TamperProtectionFragment
import neth.iecal.curbox.ui.views.dots.DotIdeaView
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.DndHelper
import neth.iecal.curbox.utils.GrayscaleControl
import neth.iecal.curbox.utils.SystemPermission
import neth.iecal.curbox.utils.TimeTools
import java.util.Calendar

/**
 * Shows ideas one at a time, a few per round. Nothing is saved until the user has seen their
 * picks together, since a rule can be slow to undo once the settings change delay is on.
 */
class SmartGroupsBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "smart_groups"
        private const val ARG_FROM_INTRO = "from_intro"
        private const val MAX_ICONS = 6
        private const val ICON_SIZE_DP = 32
        private const val DAYS_PER_MONTH = 30

        /** The ideas offered after the first import. They end by pointing to tamper protection. */
        fun forIntro() = SmartGroupsBottomSheet().apply {
            arguments = Bundle().apply { putBoolean(ARG_FROM_INTRO, true) }
        }
    }

    private var _binding: BottomSheetSmartGroupsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SmartGroupsViewModel by viewModels()
    private val fromIntro get() = arguments?.getBoolean(ARG_FROM_INTRO) == true

    /** True while one idea makes room for the next, so a double tap cannot answer an unseen one. */
    private var isChanging = false
    // The idea whose Allow button was tapped, so it can be picked once access comes back.
    private var awaitingAccessKey: String? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetSmartGroupsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        isChanging = false
        val dataStoreManager = DataStoreManager(requireContext().applicationContext)
        viewLifecycleOwner.lifecycleScope.launch {
            binding.picture.setMotion(dataStoreManager.settings.first().artAnimationsChoice)
        }

        binding.btnBack.setOnClickListener { goTo(viewModel.step - 1) }
        binding.btnWhy.setOnClickListener {
            animateSheet()
            binding.btnWhy.visibility = View.GONE
            binding.tvReason.visibility = View.VISIBLE
        }

        viewModel.state.observe(viewLifecycleOwner) { state ->
            when (state) {
                SmartGroupsViewModel.State.Loading -> Unit
                SmartGroupsViewModel.State.NotEnoughData -> showMessage(R.string.smart_groups_not_enough_data)
                SmartGroupsViewModel.State.NothingToSuggest -> {
                    binding.picture.show(DotIdeaView.Picture.CHECK)
                    showMessage(R.string.smart_groups_nothing)
                }
                is SmartGroupsViewModel.State.Ready -> {
                    // Ideas that work right away come first. The order is kept once it is set.
                    viewModel.startIdeas(state.suggestions.sortedBy { isWaitingForAccess(it.kind) })
                    if (viewModel.showsTamperNote) showTamperNote() else goTo(viewModel.step)
                }
            }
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

    override fun onResume() {
        super.onResume()
        // Access may have changed in system settings while the sheet was in the background.
        val idea = viewModel.currentIdea ?: return
        if (isChanging) return
        bindAccess(idea)
        if (idea.key == awaitingAccessKey && !isWaitingForAccess(idea.kind)) pick(idea)
        awaitingAccessKey = null
    }

    private fun showMessage(messageRes: Int) {
        binding.tvNow.setText(messageRes)
        binding.actions.visibility = View.VISIBLE
        binding.btnSecondary.visibility = View.GONE
        binding.btnPrimary.setText(R.string.close)
        binding.btnPrimary.setOnClickListener { dismiss() }
    }

    /** Fades the current step out, then shows the one at [step]. */
    private fun goTo(step: Int) {
        if (isChanging) return
        val forward = step >= viewModel.step
        viewModel.step = step
        val idea = viewModel.currentIdea
        if (idea != null) {
            binding.picture.show(pictureFor(idea), keptShare(idea))
        } else {
            binding.picture.show(
                if (viewModel.picked.isEmpty()) DotIdeaView.Picture.MOON else DotIdeaView.Picture.CHECK
            )
        }
        fadeTo(forward) { if (idea != null) showIdea(idea) else showReview() }
    }

    /** Fades the content out, lets [show] fill it in, then fades it back. */
    private fun fadeTo(forward: Boolean, show: () -> Unit) {
        isChanging = true
        val shift = 28f * resources.displayMetrics.density * if (forward) 1f else -1f
        binding.content.animate().alpha(0f).translationX(-shift).setDuration(120L).withEndAction {
            val b = _binding ?: return@withEndAction
            isChanging = false
            animateSheet()
            show()
            b.content.translationX = shift
            b.content.animate().alpha(1f).translationX(0f).setDuration(260L).withEndAction(null)
        }
    }

    /** Lets the sheet grow or shrink smoothly when its content changes. */
    private fun animateSheet() {
        val sheetContainer = binding.root.parent?.parent as? ViewGroup ?: return
        // The content fades by itself, so only sizes and positions are animated here.
        TransitionManager.beginDelayedTransition(sheetContainer, ChangeBounds().setDuration(250))
    }

    private fun showIdea(idea: SmartGroupSuggestion) {
        val b = binding
        b.btnBack.visibility = if (viewModel.step > 0) View.VISIBLE else View.INVISIBLE
        b.tvProgress.text = getString(R.string.smart_groups_progress, viewModel.step + 1, viewModel.roundEnd)
        b.tvName.text = nameFor(idea)
        b.tvName.visibility = View.VISIBLE
        b.tvRule.text = ruleFor(idea)
        b.tvRule.visibility = View.VISIBLE
        b.tvNow.text = nowFor(idea)
        bindIcons(idea)
        b.tvReason.text = detailsFor(idea)
        b.tvReason.visibility = View.GONE
        b.btnWhy.visibility = View.VISIBLE
        b.picks.visibility = View.GONE

        b.actions.visibility = View.VISIBLE
        b.btnSecondary.visibility = View.VISIBLE
        b.btnSecondary.setText(R.string.smart_groups_skip)
        b.btnSecondary.setOnClickListener {
            if (isChanging) return@setOnClickListener
            viewModel.picked.remove(idea.key)
            goTo(viewModel.step + 1)
        }
        b.btnPrimary.setOnClickListener {
            if (isWaitingForAccess(idea.kind)) askForAccess(idea) else pick(idea)
        }
        bindAccess(idea)
    }

    private fun pick(idea: SmartGroupSuggestion) {
        if (isChanging) return
        viewModel.picked.add(idea.key)
        binding.btnPrimary.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        binding.picture.pulse()
        goTo(viewModel.step + 1)
    }

    /** The last step of a round, where the picks are turned on together. */
    private fun showReview() {
        val b = binding
        val picks = viewModel.ideas.filter { it.key in viewModel.picked }
        val isEmpty = picks.isEmpty()
        b.btnBack.visibility = View.VISIBLE
        b.tvProgress.setText(R.string.smart_groups_title)
        b.tvName.visibility = View.GONE
        b.tvRule.setText(
            if (isEmpty) R.string.smart_groups_review_empty_title else R.string.smart_groups_review_title
        )
        b.tvRule.visibility = View.VISIBLE
        b.tvNow.setText(if (isEmpty) R.string.smart_groups_review_empty_body else R.string.smart_groups_review_body)
        b.iconsRow.visibility = View.GONE
        b.tvAccess.visibility = View.GONE
        b.btnWhy.visibility = View.GONE
        b.tvReason.visibility = View.GONE

        b.picks.visibility = if (isEmpty) View.GONE else View.VISIBLE
        b.picks.removeAllViews()
        picks.forEach { idea ->
            val item = ItemSmartGroupPickBinding.inflate(layoutInflater, b.picks, true)
            val name = nameFor(idea)
            item.tvName.text = name
            item.tvRule.text = ruleFor(idea)
            item.btnRemove.contentDescription = getString(R.string.smart_groups_remove, name)
            item.btnRemove.setOnClickListener {
                if (isChanging) return@setOnClickListener
                viewModel.picked.remove(idea.key)
                if (viewModel.picked.isEmpty()) {
                    goTo(viewModel.step)
                } else {
                    animateSheet()
                    b.picks.removeView(item.root)
                }
            }
        }

        b.actions.visibility = View.VISIBLE
        b.btnSecondary.visibility = if (viewModel.hasMoreIdeas) View.VISIBLE else View.GONE
        b.btnSecondary.setText(R.string.smart_groups_more)
        b.btnSecondary.setOnClickListener {
            if (isChanging) return@setOnClickListener
            viewModel.startNextRound()
            goTo(viewModel.step)
        }
        b.btnPrimary.setText(if (isEmpty) R.string.close else R.string.smart_groups_turn_on)
        b.btnPrimary.setOnClickListener {
            if (isChanging) return@setOnClickListener
            if (isEmpty) dismiss() else addPickedIdeas()
        }
    }

    /**
     * After the first picks are on, says that tamper protection exists. It only points the way,
     * since a wait the user did not choose would make their new rules feel like a trap.
     */
    private fun showTamperNote() {
        viewModel.showsTamperNote = true
        binding.picture.show(DotIdeaView.Picture.LOCK)
        fadeTo(forward = true) { bindTamperNote() }
    }

    private fun bindTamperNote() {
        val b = binding
        b.btnBack.visibility = View.INVISIBLE
        b.tvProgress.setText(R.string.smart_groups_title)
        b.tvName.visibility = View.GONE
        b.tvRule.text = resources.getQuantityString(
            R.plurals.smart_groups_tamper_title, viewModel.picked.size
        )
        b.tvRule.visibility = View.VISIBLE
        b.tvNow.setText(R.string.smart_groups_tamper_body)
        b.iconsRow.visibility = View.GONE
        b.tvAccess.visibility = View.GONE
        b.picks.visibility = View.GONE
        b.tvReason.text = getString(R.string.smart_groups_tamper_details) + "\n\n" +
            getString(R.string.smart_groups_tamper_anti_uninstall)
        b.tvReason.visibility = View.GONE
        b.btnWhy.setText(R.string.smart_groups_tamper_how)
        b.btnWhy.visibility = View.VISIBLE

        b.actions.visibility = View.VISIBLE
        b.btnSecondary.isEnabled = true
        b.btnSecondary.visibility = View.VISIBLE
        b.btnSecondary.setText(R.string.smart_groups_tamper_open)
        b.btnSecondary.setOnClickListener {
            startActivity(Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", TamperProtectionFragment.FRAGMENT_ID)
            })
            dismiss()
        }
        b.btnPrimary.isEnabled = true
        b.btnPrimary.setText(R.string.done)
        b.btnPrimary.setOnClickListener { dismiss() }
    }

    private fun pictureFor(idea: SmartGroupSuggestion): DotIdeaView.Picture = when (idea.kind) {
        SmartGroupSuggestion.Kind.BEDTIME, SmartGroupSuggestion.Kind.QUIET_NIGHTS -> DotIdeaView.Picture.MOON
        SmartGroupSuggestion.Kind.MORNING -> DotIdeaView.Picture.SUNRISE
        SmartGroupSuggestion.Kind.PAUSE, SmartGroupSuggestion.Kind.ADD_TO_PAUSE -> DotIdeaView.Picture.PAUSE
        SmartGroupSuggestion.Kind.ADD_TO_BLOCK -> DotIdeaView.Picture.LOCK
        SmartGroupSuggestion.Kind.GRAYSCALE -> DotIdeaView.Picture.GRAY
        SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS -> DotIdeaView.Picture.BELL
        else -> DotIdeaView.Picture.LIMIT
    }

    /** The part of today's use that is left once the rule is kept. */
    private fun keptShare(idea: SmartGroupSuggestion): Float =
        if (idea.typicalDailyMs <= 0L) 1f
        else (1f - idea.savedDailyMs.toFloat() / idea.typicalDailyMs).coerceIn(0f, 1f)

    private fun ruleFor(idea: SmartGroupSuggestion): String = when (idea.kind) {
        SmartGroupSuggestion.Kind.BEDTIME, SmartGroupSuggestion.Kind.MORNING ->
            getString(R.string.smart_group_rule_window, formatHour(idea.startHour), formatHour(idea.endHour))
        SmartGroupSuggestion.Kind.PAUSE ->
            getString(R.string.smart_group_rule_pause, SmartGroupSuggester.PAUSE_DELAY_SECONDS)
        SmartGroupSuggestion.Kind.GRAYSCALE -> getString(R.string.smart_group_rule_grayscale)
        SmartGroupSuggestion.Kind.QUIET_NIGHTS ->
            getString(R.string.smart_group_rule_quiet_nights, formatHour(idea.startHour), formatHour(idea.endHour))
        SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS -> resources.getQuantityString(
            R.plurals.smart_group_rule_batch_notifications, idea.deliveryMinutes.size, idea.deliveryMinutes.size
        )
        SmartGroupSuggestion.Kind.TIGHTEN -> getString(
            R.string.smart_group_rule_tighten,
            minutes(idea.limit?.weekdayMinutes ?: 0L),
            minutes(idea.existingGroup?.config?.usage?.uniformLimit ?: 0L)
        )
        SmartGroupSuggestion.Kind.ADD_TO_LIMIT -> {
            val usage = idea.existingGroup?.config?.usage
            if (usage != null && usage.isDailyUniform) {
                getString(R.string.smart_group_rule_add_to_limit, minutes(usage.uniformLimit))
            } else {
                getString(R.string.smart_group_rule_add_to_limit_split)
            }
        }
        SmartGroupSuggestion.Kind.ADD_TO_BLOCK -> getString(R.string.smart_group_rule_add_to_block)
        SmartGroupSuggestion.Kind.ADD_TO_PAUSE -> getString(R.string.smart_group_rule_add_to_pause)
        else -> {
            val limit = idea.limit
            when {
                limit == null -> ""
                limit.isSplit -> getString(
                    R.string.smart_group_rule_split, minutes(limit.weekdayMinutes), minutes(limit.weekendMinutes)
                )
                else -> getString(R.string.smart_group_rule_limit, minutes(limit.weekdayMinutes))
            }
        }
    }

    /** The one fact from the user's own days that led to the idea. */
    private fun nowFor(idea: SmartGroupSuggestion): String {
        val typical = TimeTools.formatDuration(idea.typicalDailyMs).keepTogether()
        return when (idea.kind) {
            SmartGroupSuggestion.Kind.BEDTIME -> getString(R.string.smart_group_now_night, typical)
            SmartGroupSuggestion.Kind.MORNING -> getString(R.string.smart_group_now_morning, typical)
            SmartGroupSuggestion.Kind.QUIET_NIGHTS -> getString(R.string.smart_group_now_phone_night, typical)
            SmartGroupSuggestion.Kind.PAUSE, SmartGroupSuggestion.Kind.ADD_TO_PAUSE ->
                getString(R.string.smart_group_now_opens, idea.dailyOpens)
            SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS ->
                getString(R.string.smart_group_now_all_opens, idea.dailyOpens)
            SmartGroupSuggestion.Kind.TIGHTEN ->
                getString(R.string.smart_group_now_kept, idea.daysUnderLimit, idea.daysChecked)
            SmartGroupSuggestion.Kind.ADD_TO_BLOCK -> getString(R.string.smart_group_now_gap, typical)
            else -> getString(R.string.smart_group_now_daily, typical)
        }
    }

    /** Everything else about the idea, for those who ask. */
    private fun detailsFor(idea: SmartGroupSuggestion): String = buildList {
        add(reasonFor(idea))
        if (idea.kind == SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS) {
            add(getString(
                R.string.smart_group_batch_times,
                idea.deliveryMinutes.joinToString(", ") { formatHour(it / 60) }
            ))
        }
        if (idea.kind == SmartGroupSuggestion.Kind.GRAYSCALE && needsAccess(idea.kind)) {
            add(getString(R.string.smart_group_grayscale_optional))
        }
        // A concrete gain over a month feels more real than a few minutes a day.
        val monthlySaved = idea.savedDailyMs * DAYS_PER_MONTH
        if (monthlySaved >= 60_000L) {
            add(getString(R.string.smart_group_saves_month, TimeTools.formatDuration(monthlySaved)))
        }
        // Without apps, the websites are already shown in place of the icons.
        if (idea.websites.isNotEmpty() && idea.packages.isNotEmpty()) add(idea.websites.joinToString(", "))
    }.joinToString("\n\n")

    private fun reasonFor(idea: SmartGroupSuggestion): String {
        val typical = TimeTools.formatDuration(idea.typicalDailyMs).keepTogether()
        return when (idea.kind) {
            SmartGroupSuggestion.Kind.BEDTIME -> getString(
                R.string.smart_group_reason_bedtime, typical, formatHour(idea.startHour), formatHour(idea.endHour)
            )
            SmartGroupSuggestion.Kind.MORNING -> getString(R.string.smart_group_reason_morning, typical)
            SmartGroupSuggestion.Kind.PAUSE -> getString(
                R.string.smart_group_reason_pause, idea.dailyOpens, formatShortDuration(idea.averageSessionMs)
            )
            SmartGroupSuggestion.Kind.GRAYSCALE -> getString(R.string.smart_group_reason_grayscale, typical)
            SmartGroupSuggestion.Kind.QUIET_NIGHTS -> getString(R.string.smart_group_reason_quiet_nights, typical)
            SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS -> {
                val reason = getString(R.string.smart_group_reason_batch_notifications, idea.dailyOpens)
                if (idea.allowedApps.isEmpty()) reason
                else reason + " " + getString(R.string.smart_group_reason_batch_instant)
            }
            SmartGroupSuggestion.Kind.TIGHTEN ->
                getString(R.string.smart_group_reason_tighten, idea.daysUnderLimit, idea.daysChecked)
            SmartGroupSuggestion.Kind.ADD_TO_LIMIT ->
                getString(R.string.smart_group_reason_add_to_limit, typical, groupName(idea))
            SmartGroupSuggestion.Kind.ADD_TO_BLOCK ->
                getString(R.string.smart_group_reason_add_to_block, typical, groupName(idea))
            SmartGroupSuggestion.Kind.ADD_TO_PAUSE -> getString(
                R.string.smart_group_reason_add_to_pause,
                idea.dailyOpens,
                formatShortDuration(idea.averageSessionMs),
                groupName(idea)
            )
            else -> if (idea.limit?.isSplit == true) {
                getString(
                    R.string.smart_group_reason_split,
                    TimeTools.formatDuration(idea.typicalWeekdayMs),
                    TimeTools.formatDuration(idea.typicalWeekendMs)
                )
            } else {
                getString(R.string.smart_group_reason_limit, typical)
            }
        }
    }

    /**
     * Quiet nights and batched notifications do nothing without access, so they can only be
     * picked once the user allows it. Grayscale works right away with a gray overlay; its
     * optional setup for full grayscale can be finished later from its own screen.
     */
    private fun bindAccess(idea: SmartGroupSuggestion) {
        val waiting = isWaitingForAccess(idea.kind)
        binding.tvAccess.visibility = if (waiting) View.VISIBLE else View.GONE
        binding.btnPrimary.setText(if (waiting) R.string.smart_group_allow_access else R.string.smart_groups_pick)
    }

    private fun bindIcons(idea: SmartGroupSuggestion) {
        val row = binding.iconsRow
        row.removeAllViews()
        val packages = idea.packages
        row.visibility = if (packages.isEmpty() && idea.websites.isEmpty()) View.GONE else View.VISIBLE
        if (packages.isEmpty()) {
            if (idea.websites.isNotEmpty()) row.addView(iconsText(idea.websites.joinToString(", ")))
            return
        }
        val size = (ICON_SIZE_DP * resources.displayMetrics.density).toInt()
        packages.take(MAX_ICONS).forEach { packageName ->
            val icon = try {
                requireContext().packageManager.getApplicationIcon(packageName)
            } catch (_: Exception) {
                null
            } ?: return@forEach
            row.addView(ImageView(requireContext()).apply {
                setImageDrawable(icon)
                contentDescription = appLabel(packageName)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginStart = size / 8
                    marginEnd = size / 8
                }
            })
        }
        val hidden = packages.size - MAX_ICONS
        if (hidden > 0) row.addView(iconsText(getString(R.string.smart_group_more_items, hidden)))
    }

    private fun iconsText(content: String) = TextView(requireContext()).apply {
        text = content
        gravity = Gravity.CENTER
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
    }

    private fun addPickedIdeas() {
        val chosen = viewModel.ideas.filter { it.key in viewModel.picked }
        if (chosen.isEmpty()) return
        val now = System.currentTimeMillis()
        val (appGroupSuggestions, toolSuggestions) = chosen.partition { it.kind.isAppGroup }
        val (edits, newGroups) = appGroupSuggestions.partition { it.existingGroup != null }
        val groups = newGroups.map { it.toAppGroup(nameFor(it), messagesFor(it.kind), now) }
        val tools = toolSuggestions.map { it to nameFor(it) }
        setReviewEnabled(false)
        binding.picture.pulse()
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = viewModel.applySuggestions(groups, edits, tools)
            val activity = activity ?: return@launch
            if (saved) {
                val holdsWeakerChanges = DataStoreManager(activity.applicationContext).settings.first()
                    .holdsWeakerChanges(AntiUninstallBridge.isLocked(activity))
                if (fromIntro && !holdsWeakerChanges) {
                    showTamperNote()
                    return@launch
                }
                Toast.makeText(
                    activity,
                    resources.getQuantityString(R.plurals.smart_groups_added, chosen.size, chosen.size),
                    Toast.LENGTH_LONG
                ).show()
                dismiss()
            } else {
                Toast.makeText(activity, R.string.settings_save_failed, Toast.LENGTH_SHORT).show()
                setReviewEnabled(true)
            }
        }
    }

    /** Keeps the review as it is while its picks are being saved. */
    private fun setReviewEnabled(enabled: Boolean) {
        val b = _binding ?: return
        isChanging = !enabled
        b.btnPrimary.isEnabled = enabled
        b.btnSecondary.isEnabled = enabled
    }

    private fun needsAccess(kind: SmartGroupSuggestion.Kind): Boolean {
        val context = requireContext()
        return when (kind) {
            SmartGroupSuggestion.Kind.GRAYSCALE ->
                !GrayscaleControl.canUseSystemGrayscale(context) &&
                    GrayscaleControl.shortcutToggleAction(context) == null
            SmartGroupSuggestion.Kind.QUIET_NIGHTS -> !DndHelper.hasDndAccess(context)
            SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS ->
                !SystemPermission.NOTIFICATION_ACCESS.isGranted(context)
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
                PermissionDisclosure.NOTIFICATION_ACCESS.show(
                    requireContext(),
                    onCancel = { awaitingAccessKey = null }
                ) { openNotificationAccessSettings() }
            else -> awaitingAccessKey = null
        }
    }

    private fun openNotificationAccessSettings() {
        val context = context ?: return
        if (!SystemPermission.NOTIFICATION_ACCESS.open(context)) awaitingAccessKey = null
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

    private fun minutes(value: Long): String = TimeTools.formatDuration(value * 60_000L).keepTogether()

    /** Stops a time like 1h 35m from being split over two lines. */
    private fun String.keepTogether() = replace(' ', '\u00A0')

    // Short visits are often under a minute, which the usual format would show as zero.
    private fun formatShortDuration(ms: Long): String =
        if (ms < 60_000L) getString(R.string.smart_group_seconds, (ms / 1000L).coerceAtLeast(1L))
        else TimeTools.formatDuration(ms)

    private fun formatHour(hour: Int): String {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
        }
        return DateFormat.getTimeFormat(requireContext()).format(calendar.time).keepTogether()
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
