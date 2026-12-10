package neth.iecal.curbox.ui.fragments.main.focus

import android.Manifest
import android.animation.ValueAnimator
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
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.core.animation.doOnEnd
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.FocusBlockMode
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.PomodoroState
import neth.iecal.curbox.databinding.DialogFocusSessionConfigBinding
import neth.iecal.curbox.hardcoded.URL_BAR_ID_LIST
import neth.iecal.curbox.services.FocusBeatsStyle
import neth.iecal.curbox.services.FocusTimelapseService
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.activity.SelectAppsActivity

class FocusSetupBottomSheet : BottomSheetDialogFragment() {

    private var _binding: DialogFocusSessionConfigBinding? = null
    private val binding get() = _binding!!
    private val viewModel: FocusViewModel by activityViewModels()

    // The view model may reselect a group whenever settings change, so it can't tell create from edit.
    private var editingGroupId: String? = null
    private var isShowingForm = false
    private var sheetHeightAnimator: ValueAnimator? = null

    private val backToGroupsCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            showGroupPicker()
        }
    }

    private val selectAppsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val selectedApps = result.data?.getStringArrayListExtra("SELECTED_APPS") ?: return@registerForActivityResult
            viewModel.newGroupSelectedApps = HashSet(selectedApps)
            if (_binding != null) updatePickCounts()
        }

    // The camera picked while asking for the camera, when the user switched to it from the screen.
    private var pendingFrontCamera: Boolean? = null

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val front = pendingFrontCamera
            pendingFrontCamera = null
            front?.let { viewModel.setTimelapseFrontCamera(it) }
            viewModel.setTimelapseEnabled(true)
        } else {
            undoCameraChoice()
            Toast.makeText(requireContext(), R.string.focus_timelapse_camera_denied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun askForCamera() {
        PermissionDisclosure.CAMERA_TIMELAPSE.show(requireContext(), onCancel = ::undoCameraChoice) {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun undoCameraChoice() {
        pendingFrontCamera = null
        if (viewModel.isTimelapseScreen) {
            _binding?.timelapseCameraGroup?.check(R.id.btn_camera_screen)
        } else {
            _binding?.switchTimelapse?.isChecked = false
        }
    }

    private val screenConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val consent = result.data
        if (result.resultCode == Activity.RESULT_OK && consent != null) {
            viewModel.startFocusing(consent)
            dismiss()
        } else {
            Toast.makeText(requireContext(), R.string.focus_timelapse_screen_denied, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogFocusSessionConfigBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        (dialog as? ComponentDialog)?.onBackPressedDispatcher?.addCallback(viewLifecycleOwner, backToGroupsCallback)

        setupPomodoroOptions()
        setupTimelapseOption()
        setupBeatsOption()
        setupGroupForm()
        observeViewModel()

        if (viewModel.groups.value.isEmpty()) {
            showGroupForm(null)
        } else {
            showGroupPicker()
        }

        binding.btnCreateGroup.setOnClickListener {
            showGroupForm(null)
        }

        binding.groupChips.setOnCheckedStateChangeListener { group, checkedIds ->
            val groupId = checkedIds.firstOrNull()?.let { group.findViewById<View>(it)?.tag as? String }
            viewModel.selectedGroup = viewModel.groups.value.find { it.groupId == groupId }
            updateSelectedGroupSummary()
        }

        binding.btnEditGroup.setOnClickListener {
            val group = viewModel.selectedGroup ?: return@setOnClickListener
            showGroupForm(group)
        }

        binding.btnDeleteGroup.setOnClickListener {
            val group = viewModel.selectedGroup ?: return@setOnClickListener
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.focus_delete_group_title)
                .setMessage(R.string.focus_delete_group_message)
                .setPositiveButton(R.string.delete) { _, _ ->
                    viewModel.removeGroup(group)
                    viewModel.selectedGroup = null
                    updateSelectedGroupSummary()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        binding.btnConfirmStart.setOnClickListener {
            if (viewModel.selectedGroup == null) return@setOnClickListener
            val breakMinutes = binding.pomodoroBreakMinutes.text
                ?.toString()
                ?.toIntOrNull()
                ?: PomodoroState.DEFAULT_BREAK_MINUTES
            val focusIntervals = binding.pomodoroFocusIntervals.text
                ?.toString()
                ?.toIntOrNull()
                ?: PomodoroState.DEFAULT_FOCUS_INTERVALS
            viewModel.configurePomodoro(
                enabled = binding.switchPomodoro.isChecked,
                breakMinutes = breakMinutes,
                focusIntervals = focusIntervals
            )
            if (viewModel.timelapseEnabled.value && viewModel.isTimelapseScreen) {
                // Android asks before every screen recording. Focus starts once the user agrees.
                PermissionDisclosure.SCREEN_RECORDING.showOnce(requireContext()) {
                    screenConsent.launch(FocusTimelapseService.screenConsentIntent(requireContext()))
                }
                return@setOnClickListener
            }
            viewModel.startFocusing()
            dismiss()
        }
    }

    private fun setupGroupForm() {
        binding.btnBackToGroups.setOnClickListener {
            showGroupPicker()
        }

        binding.groupName.doAfterTextChanged {
            binding.groupNameLayout.error = null
        }

        binding.selectedBlockAction.addOnButtonCheckedListener { _, _, _ ->
            updateBlockModeHint()
        }

        binding.btnSelectApps.setOnClickListener {
            val intent = Intent(requireContext(), SelectAppsActivity::class.java)
            intent.putStringArrayListExtra("PRE_SELECTED_APPS", ArrayList(viewModel.newGroupSelectedApps))
            selectAppsLauncher.launch(intent)
        }

        binding.btnAddWebsites.setOnClickListener {
            showAddWebsitesDialog()
        }

        binding.advancedHeader.setOnClickListener {
            val expand = binding.advancedContent.visibility != View.VISIBLE
            animateSheetHeight { setAdvancedExpanded(expand) }
        }

        binding.btnPickGrayscale.setOnClickListener {
            showPickGrayscaleDialog()
        }

        binding.btnPickUiHider.visibility = if (BuildConfig.SUPPORTS_UI_HIDER) View.VISIBLE else View.GONE
        binding.btnPickUiHider.setOnClickListener {
            showPickUiHiderDialog()
        }

        binding.exitableRow.setOnClickListener {
            binding.exitable.toggle()
        }

        binding.dndRow.setOnClickListener {
            binding.autoTurnOnDnd.toggle()
        }

        binding.autoTurnOnDnd.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && !neth.iecal.curbox.utils.DndHelper.ensureDndAccess(requireContext())) {
                binding.autoTurnOnDnd.isChecked = false
            }
        }

        binding.saveGroup.setOnClickListener {
            val isEditing = editingGroupId != null
            val blockMode = selectedBlockMode()

            if (binding.groupName.text.isNullOrBlank()) {
                binding.groupNameLayout.error = getString(R.string.focus_group_name_error)
                binding.groupName.requestFocus()
                return@setOnClickListener
            }

            val nothingPicked = viewModel.newGroupSelectedApps.isEmpty() && viewModel.newGroupSelectedKeywords.isEmpty()
            if (blockMode == FocusBlockMode.BLOCK_SELECTED && nothingPicked) {
                binding.pickError.visibility = View.VISIBLE
                return@setOnClickListener
            }

            if (viewModel.newGroupSelectedKeywords.isNotEmpty()) {
                val supportedBrowsers = URL_BAR_ID_LIST.keys
                val hasBrowserSelected = viewModel.newGroupSelectedApps.any { it in supportedBrowsers }

                if (!hasBrowserSelected) {
                    if (blockMode == FocusBlockMode.BLOCK_ALL_EXCEPT_SELECTED) {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.focus_no_browser_title)
                            .setMessage(R.string.focus_no_browser_allow_message)
                            .setPositiveButton(R.string.focus_add_browser) { _, _ ->
                                binding.btnSelectApps.performClick()
                            }
                            .setNegativeButton(R.string.focus_save_anyway) { _, _ ->
                                saveFocusGroup(isEditing, blockMode)
                            }
                            .show()
                    } else {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.focus_block_notice_title)
                            .setMessage(R.string.focus_block_notice_message)
                            .setPositiveButton(R.string.focus_add_browser) { _, _ ->
                                binding.btnSelectApps.performClick()
                            }
                            .setNegativeButton(R.string.focus_save_anyway) { _, _ ->
                                saveFocusGroup(isEditing, blockMode)
                            }
                            .show()
                    }
                    return@setOnClickListener
                }
            }

            saveFocusGroup(isEditing, blockMode)
        }
    }

    private fun showGroupPicker() {
        if (viewModel.groups.value.isEmpty()) {
            showGroupForm(null)
            return
        }
        isShowingForm = false
        editingGroupId = null
        backToGroupsCallback.isEnabled = false
        hideKeyboard()
        swapSections(showForm = false)
        rebuildGroupChips()
    }

    /** Opens the group form. Pass a group to edit it, or null to create a new one. */
    private fun showGroupForm(group: ManualFocusGroup?) {
        isShowingForm = true
        editingGroupId = group?.groupId
        val canGoBack = viewModel.groups.value.isNotEmpty()
        backToGroupsCallback.isEnabled = canGoBack
        binding.btnBackToGroups.visibility = if (canGoBack) View.VISIBLE else View.GONE

        binding.groupFormTitle.setText(
            if (group == null) R.string.create_a_new_group else R.string.focus_edit_group_title
        )
        binding.groupFormSubtitle.visibility = if (group == null) View.VISIBLE else View.GONE
        binding.groupName.setText(group?.groupName.orEmpty())
        binding.groupNameLayout.error = null
        viewModel.newGroupSelectedApps = HashSet(group?.packages.orEmpty())
        viewModel.newGroupSelectedKeywords = HashSet(group?.keywords.orEmpty())
        viewModel.newGroupGrayscaleIds = HashSet(group?.grayscaleGroupIds.orEmpty())
        viewModel.newGroupUiHiderIds = HashSet(group?.uiHiderScriptIds.orEmpty())
        binding.selectedBlockAction.check(
            if (group?.blockMode == FocusBlockMode.BLOCK_ALL_EXCEPT_SELECTED) {
                R.id.btn_block_all_excpt_selected
            } else {
                R.id.btn_selected
            }
        )
        binding.exitable.isChecked = group?.exitable ?: true
        binding.autoTurnOnDnd.isChecked = group?.autoTurnOnDnd ?: false
        // Keep advanced picks in view when the group already uses them.
        setAdvancedExpanded(
            viewModel.newGroupGrayscaleIds.isNotEmpty() || viewModel.newGroupUiHiderIds.isNotEmpty()
        )
        updatePickCounts()
        updateBlockModeHint()
        swapSections(showForm = true)
    }

    private fun swapSections(showForm: Boolean) {
        val incoming = if (showForm) binding.createGroup else binding.selectGroup
        val outgoing = if (showForm) binding.selectGroup else binding.createGroup
        if (incoming.visibility == View.VISIBLE && outgoing.visibility == View.GONE) return

        outgoing.animate().cancel()
        incoming.animate().cancel()

        if (outgoing.visibility != View.VISIBLE || !binding.root.isLaidOut) {
            outgoing.visibility = View.GONE
            incoming.visibility = View.VISIBLE
            incoming.alpha = 1f
            return
        }

        // Fade the old page out, then grow or shrink the sheet while the new page fades in.
        outgoing.animate()
            .alpha(0f)
            .setDuration(SECTION_FADE_MS)
            .withEndAction {
                if (_binding == null) return@withEndAction
                animateSheetHeight {
                    outgoing.visibility = View.GONE
                    outgoing.alpha = 1f
                    incoming.alpha = 0f
                    incoming.visibility = View.VISIBLE
                    binding.root.scrollTo(0, 0)
                }
                incoming.animate()
                    .alpha(1f)
                    .setDuration(SHEET_RESIZE_MS)
                    .start()
            }
            .start()
    }

    /** Applies [change] and smoothly resizes the sheet from its old height to the new one. */
    private fun animateSheetHeight(change: () -> Unit) {
        val sheet = (dialog as? BottomSheetDialog)
            ?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        if (sheet == null || !sheet.isLaidOut) {
            change()
            return
        }

        sheetHeightAnimator?.cancel()
        val startHeight = sheet.height
        change()

        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(sheet.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val maxHeight = (sheet.parent as? View)?.height ?: sheet.measuredHeight
        val endHeight = sheet.measuredHeight.coerceAtMost(maxHeight)

        sheet.layoutParams.height = startHeight
        sheet.requestLayout()
        sheetHeightAnimator = ValueAnimator.ofInt(startHeight, endHeight).apply {
            duration = SHEET_RESIZE_MS
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener {
                sheet.layoutParams.height = it.animatedValue as Int
                sheet.requestLayout()
            }
            doOnEnd {
                sheet.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
                sheet.requestLayout()
            }
            start()
        }
    }

    private fun setAdvancedExpanded(expanded: Boolean) {
        binding.advancedContent.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.advancedArrow.animate().rotation(if (expanded) 180f else 0f).start()
    }

    private fun selectedBlockMode(): FocusBlockMode {
        return if (binding.selectedBlockAction.checkedButtonId == R.id.btn_selected) {
            FocusBlockMode.BLOCK_SELECTED
        } else {
            FocusBlockMode.BLOCK_ALL_EXCEPT_SELECTED
        }
    }

    private fun updateBlockModeHint() {
        binding.blockModeHint.setText(
            if (selectedBlockMode() == FocusBlockMode.BLOCK_SELECTED) {
                R.string.focus_mode_hint_selected
            } else {
                R.string.focus_mode_hint_all_except
            }
        )
        binding.pickError.visibility = View.GONE
    }

    private fun updatePickCounts() {
        val apps = viewModel.newGroupSelectedApps.size
        val websites = viewModel.newGroupSelectedKeywords.size
        binding.selectedAppCount.text = if (apps == 0) {
            getString(R.string.focus_nothing_picked)
        } else {
            resources.getQuantityString(R.plurals.focus_group_apps, apps, apps)
        }
        binding.selectedWebsiteCount.text = if (websites == 0) {
            getString(R.string.focus_nothing_picked)
        } else {
            resources.getQuantityString(R.plurals.focus_group_websites, websites, websites)
        }
        if (apps + websites > 0) binding.pickError.visibility = View.GONE

        val grayscaleGroups = countExisting(
            viewModel.newGroupGrayscaleIds, viewModel.grayscaleGroups.value.map { it.groupId }
        )
        binding.selectedGrayscaleCount.text = if (grayscaleGroups == 0) {
            getString(R.string.focus_nothing_picked)
        } else {
            resources.getQuantityString(R.plurals.focus_group_grayscale_groups, grayscaleGroups, grayscaleGroups)
        }
        val uiHiderScripts = countExisting(
            viewModel.newGroupUiHiderIds, viewModel.uiHiderScripts.value.map { it.id }
        )
        binding.selectedUiHiderCount.text = if (uiHiderScripts == 0) {
            getString(R.string.focus_nothing_picked)
        } else {
            resources.getQuantityString(R.plurals.focus_group_ui_hider_scripts, uiHiderScripts, uiHiderScripts)
        }
    }

    /** Counts only picks that still exist, since a grayscale group or script may have been deleted. */
    private fun countExisting(picked: Set<String>, existingIds: List<String>): Int =
        existingIds.count { it in picked }

    private fun showPickGrayscaleDialog() {
        val groups = viewModel.grayscaleGroups.value
        showMultiPickDialog(
            title = R.string.focus_grayscale_pick_title,
            emptyMessage = R.string.focus_grayscale_none,
            ids = groups.map { it.groupId },
            labels = groups.map { it.groupName.ifBlank { getString(R.string.focus_group_untitled) } },
            picked = viewModel.newGroupGrayscaleIds
        ) { viewModel.newGroupGrayscaleIds = it }
    }

    private fun showPickUiHiderDialog() {
        val scripts = viewModel.uiHiderScripts.value
        showMultiPickDialog(
            title = R.string.focus_ui_hider_pick_title,
            emptyMessage = R.string.focus_ui_hider_none,
            ids = scripts.map { it.id },
            labels = scripts.map { it.label.ifBlank { it.packageName } },
            picked = viewModel.newGroupUiHiderIds
        ) { viewModel.newGroupUiHiderIds = it }
    }

    private fun showMultiPickDialog(
        title: Int,
        emptyMessage: Int,
        ids: List<String>,
        labels: List<String>,
        picked: Set<String>,
        onSave: (HashSet<String>) -> Unit
    ) {
        if (ids.isEmpty()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setMessage(emptyMessage)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val checked = BooleanArray(ids.size) { ids[it] in picked }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.save) { _, _ ->
                onSave(ids.filterIndexedTo(HashSet()) { index, _ -> checked[index] })
                if (_binding != null) updatePickCounts()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun rebuildGroupChips() {
        val groups = viewModel.groups.value
        // Settings may have replaced the group object, so look it up again by id.
        val selected = groups.find { it.groupId == viewModel.selectedGroup?.groupId }

        binding.groupChips.removeAllViews()
        viewModel.selectedGroup = selected
        val inflater = LayoutInflater.from(requireContext())
        for (group in groups) {
            val chip = inflater.inflate(R.layout.item_focus_group_chip, binding.groupChips, false) as Chip
            chip.id = View.generateViewId()
            chip.tag = group.groupId
            chip.text = group.groupName.ifBlank { getString(R.string.focus_group_untitled) }
            binding.groupChips.addView(chip)
            if (group.groupId == selected?.groupId) {
                binding.groupChips.check(chip.id)
            }
        }
        updateSelectedGroupSummary()
    }

    private fun updateSelectedGroupSummary() {
        val group = viewModel.selectedGroup
        binding.btnConfirmStart.isEnabled = group != null
        updateSetupSubtitle()

        if (group == null) {
            binding.groupSummaryCard.visibility = View.GONE
            return
        }

        binding.groupSummaryTitle.text = describeBlockedItems(group)
        val details = mutableListOf(
            getString(if (group.exitable) R.string.focus_group_can_quit else R.string.focus_group_locked)
        )
        if (group.autoTurnOnDnd) details.add(getString(R.string.focus_group_dnd_on))
        if (viewModel.grayscaleGroups.value.any { it.groupId in group.grayscaleGroupIds }) {
            details.add(getString(R.string.focus_group_grayscale_on))
        }
        if (BuildConfig.SUPPORTS_UI_HIDER && viewModel.uiHiderScripts.value.any { it.id in group.uiHiderScriptIds }) {
            details.add(getString(R.string.focus_group_ui_hider_on))
        }
        binding.groupSummaryDetail.text = details.joinToString(" • ")
        binding.groupSummaryCard.visibility = View.VISIBLE
    }

    private fun describeBlockedItems(group: ManualFocusGroup): String {
        val parts = mutableListOf<String>()
        if (group.packages.isNotEmpty()) {
            parts.add(resources.getQuantityString(R.plurals.focus_group_apps, group.packages.size, group.packages.size))
        }
        if (group.keywords.isNotEmpty()) {
            parts.add(resources.getQuantityString(R.plurals.focus_group_websites, group.keywords.size, group.keywords.size))
        }
        val items = when (parts.size) {
            0 -> null
            1 -> parts[0]
            else -> getString(R.string.focus_group_and, parts[0], parts[1])
        }

        return if (group.blockMode == FocusBlockMode.BLOCK_SELECTED) {
            items?.let { getString(R.string.focus_group_blocks, it) }
                ?: getString(R.string.focus_group_blocks_nothing)
        } else {
            items?.let { getString(R.string.focus_group_blocks_all_except, it) }
                ?: getString(R.string.focus_group_blocks_everything)
        }
    }

    private fun updateSetupSubtitle() {
        val duration = formatDuration(viewModel.selectedMins)
        binding.setupSubtitle.text = if (binding.switchPomodoro.isChecked) {
            getString(R.string.focus_setup_subtitle_pomodoro, duration)
        } else {
            getString(R.string.focus_setup_subtitle, duration)
        }
    }

    private fun formatDuration(totalMinutes: Int): String {
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return when {
            hours == 0 -> getString(R.string.focus_duration_minutes_short, minutes)
            minutes == 0 -> getString(R.string.focus_duration_hours_short, hours)
            else -> getString(R.string.focus_duration_hours_minutes_short, hours, minutes)
        }
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.root.windowToken, 0)
        binding.groupName.clearFocus()
    }

    private fun saveFocusGroup(isEditing: Boolean, blockMode: FocusBlockMode) {
        val newGroup = ManualFocusGroup(
            groupId = if (isEditing) editingGroupId!! else java.util.UUID.randomUUID().toString(),
            groupName = binding.groupName.text.toString().trim(),
            packages = viewModel.newGroupSelectedApps,
            keywords = viewModel.newGroupSelectedKeywords,
            blockMode = blockMode,
            exitable = binding.exitable.isChecked,
            autoTurnOnDnd = binding.autoTurnOnDnd.isChecked,
            grayscaleGroupIds = viewModel.newGroupGrayscaleIds,
            uiHiderScriptIds = viewModel.newGroupUiHiderIds
        )

        if (isEditing) {
            viewModel.updateGroup(newGroup)
        } else {
            viewModel.addGroup(newGroup)
        }

        // Select it right away. The saved list arrives a moment later and rebuilds the chips.
        viewModel.selectedGroup = newGroup
        isShowingForm = false
        editingGroupId = null
        backToGroupsCallback.isEnabled = false
        hideKeyboard()
        swapSections(showForm = false)
        updateSelectedGroupSummary()
    }

    private fun showAddWebsitesDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_focus_add_websites, null)
        val etWebsite = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.et_website)
        val btnAdd = view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_add)
        val rvWebsites = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rv_websites)
        
        val tempKeywords = ArrayList(viewModel.newGroupSelectedKeywords)
        val adapter = KeywordAdapter(tempKeywords)
        rvWebsites.adapter = adapter

        btnAdd.setOnClickListener {
            val text = etWebsite.text.toString().trim()
            if (text.isNotEmpty()) {
                val parts = text.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                parts.forEach {
                    if (!tempKeywords.contains(it)) {
                        tempKeywords.add(it)
                    }
                }
                etWebsite.setText("")
                adapter.notifyDataSetChanged()
            }
        }

        etWebsite.setOnEditorActionListener { _, _, _ ->
            btnAdd.performClick()
            true
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.focus_add_websites_title)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                viewModel.newGroupSelectedKeywords = HashSet(tempKeywords)
                updatePickCounts()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    inner class KeywordAdapter(private val items: MutableList<String>) : RecyclerView.Adapter<KeywordAdapter.ViewHolder>() {
        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvKeyword: android.widget.TextView = view.findViewById(R.id.tv_keyword)
            val btnRemove: android.widget.ImageButton = view.findViewById(R.id.btn_remove)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_keyword, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val keyword = items[position]
            holder.tvKeyword.text = keyword
            holder.btnRemove.setOnClickListener {
                val currentPos = holder.adapterPosition
                if (currentPos != RecyclerView.NO_POSITION) {
                    items.removeAt(currentPos)
                    notifyItemRemoved(currentPos)
                }
            }
        }

        override fun getItemCount() = items.size
    }

    private fun setupPomodoroOptions() {
        binding.switchPomodoro.isChecked = viewModel.isPomodoroEnabled
        binding.pomodoroBreakMinutes.setText(viewModel.pomodoroBreakMins.toString())
        binding.pomodoroFocusIntervals.setText(viewModel.pomodoroFocusIntervals.toString())

        fun updateVisibility() {
            binding.pomodoroOptions.visibility = if (binding.switchPomodoro.isChecked) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }

        binding.pomodoroRow.setOnClickListener {
            binding.switchPomodoro.toggle()
        }
        binding.switchPomodoro.setOnCheckedChangeListener { _, _ ->
            animateSheetHeight {
                updateVisibility()
                updateTimelapseBreaksVisibility()
            }
            updateSetupSubtitle()
        }
        updateVisibility()
    }

    private fun setupTimelapseOption() {
        val context = requireContext()
        val hasCamera = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        if (!hasCamera) {
            binding.btnCameraBack.visibility = View.GONE
            binding.btnCameraFront.visibility = View.GONE
        }
        binding.switchTimelapse.isChecked = viewModel.timelapseEnabled.value
        binding.timelapseCameraGroup.check(
            when {
                viewModel.isTimelapseScreen || !hasCamera -> R.id.btn_camera_screen
                viewModel.isTimelapseFrontCamera -> R.id.btn_camera_front
                else -> R.id.btn_camera_back
            }
        )
        binding.timelapseCameraGroup.addOnButtonCheckedListener { _, id, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val front = id == R.id.btn_camera_front
            when {
                id == R.id.btn_camera_screen -> viewModel.setTimelapseScreen()
                FocusTimelapseService.canRecord(context) -> viewModel.setTimelapseFrontCamera(front)
                else -> {
                    pendingFrontCamera = front
                    askForCamera()
                }
            }
        }
        binding.timelapseBreaks.isChecked = viewModel.isTimelapseRecordingBreaks
        binding.timelapseBreaks.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setTimelapseRecordingBreaks(isChecked)
        }

        fun updateVisibility() {
            binding.timelapseCameraGroup.visibility = if (binding.switchTimelapse.isChecked) View.VISIBLE else View.GONE
            updateTimelapseBreaksVisibility()
        }

        binding.timelapseRow.setOnClickListener { binding.switchTimelapse.toggle() }
        // The camera turns on as soon as the switch does, so the user can aim it before starting.
        binding.switchTimelapse.setOnCheckedChangeListener { _, isChecked ->
            when {
                !isChecked -> viewModel.setTimelapseEnabled(false)
                viewModel.isTimelapseScreen || !hasCamera -> viewModel.setTimelapseScreen()
                FocusTimelapseService.canRecord(context) -> viewModel.setTimelapseEnabled(true)
                else -> askForCamera()
            }
            animateSheetHeight { updateVisibility() }
        }
        updateVisibility()
    }

    // Breaks only exist in a Pomodoro, so the option only shows with both turned on.
    private fun updateTimelapseBreaksVisibility() {
        val show = binding.switchTimelapse.isChecked && binding.switchPomodoro.isChecked
        binding.timelapseBreaks.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun setupBeatsOption() {
        binding.switchBeats.isChecked = viewModel.focusBeatsEnabled.value
        binding.beatsStyleGroup.check(beatsButtons.first { it.second == viewModel.focusBeatsStyle }.first)
        updateBeatsHint()
        binding.beatsStyleGroup.addOnButtonCheckedListener { _, id, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val style = beatsButtons.firstOrNull { it.first == id }?.second ?: return@addOnButtonCheckedListener
            viewModel.setFocusBeats(binding.switchBeats.isChecked, style)
            animateSheetHeight { updateBeatsHint() }
        }

        fun updateVisibility() {
            val visibility = if (binding.switchBeats.isChecked) View.VISIBLE else View.GONE
            binding.beatsStyleGroup.visibility = visibility
            binding.beatsStyleHint.visibility = visibility
        }

        binding.beatsRow.setOnClickListener { binding.switchBeats.toggle() }
        binding.switchBeats.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setFocusBeats(isChecked)
            animateSheetHeight { updateVisibility() }
        }
        updateVisibility()
    }

    private fun updateBeatsHint() {
        binding.beatsStyleHint.setText(
            when (viewModel.focusBeatsStyle) {
                FocusBeatsStyle.SOFT_BEATS -> R.string.focus_beats_soft_hint
                FocusBeatsStyle.CALM_DRIFT -> R.string.focus_beats_calm_hint
                FocusBeatsStyle.BROWN_NOISE -> R.string.focus_beats_noise_hint
            }
        )
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.groups.collect { groups ->
                    if (isShowingForm) {
                        val canGoBack = groups.isNotEmpty()
                        backToGroupsCallback.isEnabled = canGoBack
                        binding.btnBackToGroups.visibility = if (canGoBack) View.VISIBLE else View.GONE
                    } else if (groups.isEmpty()) {
                        showGroupForm(null)
                    } else {
                        rebuildGroupChips()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return super.onCreateDialog(savedInstanceState).apply {
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    override fun onDestroyView() {
        sheetHeightAnimator?.cancel()
        sheetHeightAnimator = null
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "focus_session_screen_config"
        private const val SECTION_FADE_MS = 100L
        private const val SHEET_RESIZE_MS = 320L

        private val beatsButtons = listOf(
            R.id.btn_beats_soft to FocusBeatsStyle.SOFT_BEATS,
            R.id.btn_beats_calm to FocusBeatsStyle.CALM_DRIFT,
            R.id.btn_beats_noise to FocusBeatsStyle.BROWN_NOISE
        )
    }
}
