package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import neth.iecal.curbox.data.models.ExternalUnlockCondition
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import androidx.annotation.PluralsRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import neth.iecal.curbox.R
import neth.iecal.curbox.api.ExternalUnlockProviders
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.data.models.UnlockTimeSource
import neth.iecal.curbox.data.models.WarningMessageText
import neth.iecal.curbox.databinding.FragmentWarningConfigBinding
import neth.iecal.curbox.utils.FriendUnlock

internal class WarningConfigFormController(
    private val fragment: Fragment,
    private val binding: FragmentWarningConfigBinding,
    private val keysFor: (UnlockTask) -> Map<String, Long>,
    private val fillKeys: (UnlockTask, Map<String, Long>) -> Unit,
    private val onStackChanged: () -> Unit,
    private val onEachOpenChanged: () -> Unit
) {
    private var supportsOnEachOpen = false
    private lateinit var wayInChoices: WarningChoiceList<WayInChoice>
    private lateinit var timeChoices: WarningChoiceList<TimeChoice>
    private val taskSetups: Map<UnlockTask, View> = mapOf(
        UnlockTask.QR to binding.qrSetupContainer,
        UnlockTask.TYPING to binding.typingSetupContainer,
        UnlockTask.INTENT to binding.intentSetupContainer,
        UnlockTask.NFC to binding.nfcSetupContainer,
        UnlockTask.MATH to binding.mathSetupContainer,
        UnlockTask.FRIEND to binding.friendSetupContainer,
        UnlockTask.EXTERNAL to binding.externalSetupContainer
    )
    private val taskSteps = WarningTaskSteps(
        binding, taskSetups, ::readFields, ::fillFields, ::summaryOf, ::onTasksChanged,
        onOpened = {
            hideKeyboard()
            refreshUnlockConfiguration(animate = true)
        }
    )
    private var focusGroupOptions: List<FocusGroupUnlockOption> = emptyList()
    private var selectedFocusGroupId = ""
    private var selectedExternalCondition: ExternalUnlockCondition? = null
    private var externalConditions: List<ExternalUnlockCondition> = emptyList()

    fun bindExternalConditions(conditions: List<ExternalUnlockCondition>) {
        externalConditions = (conditions + listOfNotNull(selectedExternalCondition)).distinct()
        binding.externalConditionDropdown.setAdapter(android.widget.ArrayAdapter(
            fragment.requireContext(), android.R.layout.simple_dropdown_item_1line,
            externalConditions.map { "${it.label} (${it.packageName})" }
        ))
        val index = externalConditions.indexOf(selectedExternalCondition)
        if (index >= 0) binding.externalConditionDropdown.setText(
            "${externalConditions[index].label} (${externalConditions[index].packageName})", false
        )
        binding.externalConditionDropdown.setOnItemClickListener { _, _, position, _ ->
            selectedExternalCondition = externalConditions[position]
            binding.externalConditionLayout.error = null
        }
    }

    private fun showExternalCondition(condition: ExternalUnlockCondition?) {
        selectedExternalCondition = condition
        binding.externalConditionDropdown.setText(condition?.let { "${it.label} (${it.packageName})" }.orEmpty(), false)
    }

    fun bind(
        config: AppBlockerWarningScreenConfig,
        isNew: Boolean,
        supportsOnEachOpen: Boolean
    ) {
        this.supportsOnEachOpen = supportsOnEachOpen
        val isOnEachOpenEnabled = supportsOnEachOpen && config.isOnOpenConfig
        binding.onEachOpenContainer.isVisible = supportsOnEachOpen
        binding.switchOnEachOpen.isChecked = isOnEachOpenEnabled
        wayInChoices = WarningChoiceList(binding.unlockChallengeChoices, WayInChoice.values(), ::onWayInSelected)
        timeChoices = WarningChoiceList(binding.timeChoices, TimeChoice.values()) {
            refreshUnlockConfiguration(animate = true)
        }

        if (!isNew) {
            wayInChoices.select(WayInChoice.of(config))
            taskSteps.select(config.unlockTasks.map {
                it.copy(
                    minIntentLength = it.minIntentLength.coerceAtLeast(1),
                    adaptiveMathQuestionCount = it.adaptiveMathQuestionCount.coerceAtLeast(MIN_MATH_QUESTIONS),
                    adaptiveMathStartingLevel = it.adaptiveMathStartingLevel.coerceAtLeast(MIN_MATH_LEVEL)
                )
            })
        }
        timeChoices.select(if (config.isDynamicIntervalSettingAllowed) TimeChoice.ASK else TimeChoice.FIXED)

        val focusGoalMinutes = config.focusGoalRequiredMinutes.coerceAtLeast(MIN_FOCUS_MINUTES)
        updateFocusGoalMinutesInput(focusGoalMinutes.toLong())
        selectedFocusGroupId = config.focusGoalGroupId
        binding.focusGoalRequirementSwitch.isChecked = config.isFocusGoalRequirementEnabled
        binding.focusGoalSetupContainer.isVisible = config.isFocusGoalRequirementEnabled

        val fixedTimeMinutes = (config.timeInterval / 60_000L).coerceAtLeast(1L)
        updateFixedTimeInput(fixedTimeMinutes)

        val proceedDelay = config.proceedDelayInSecs.coerceAtLeast(0)
        updateProceedDelayInput(proceedDelay.toLong())

        binding.proceedLimitSwitch.isChecked = config.proceedLimitEnabled
        binding.proceedLimitContainer.isVisible = config.proceedLimitEnabled

        val allowedProceeds = config.allowedProceeds.coerceAtLeast(1)
        updateAllowedProceedsInput(allowedProceeds.toLong())

        val totalMinutes = config.proceedsTimeWindowMn
        val (initialUnitIndex, initialInputValue) = when {
            totalMinutes > 0 && totalMinutes % MINUTES_PER_DAY == 0L ->
                DAYS_INDEX to (totalMinutes / MINUTES_PER_DAY)
            totalMinutes > 0 && totalMinutes % MINUTES_PER_HOUR == 0L ->
                HOURS_INDEX to (totalMinutes / MINUTES_PER_HOUR)
            else -> MINUTES_INDEX to totalMinutes.coerceAtLeast(1L)
        }
        binding.proceedWindowUnitBtn.text = unitOptions()[initialUnitIndex]
        updateProceedWindowInput(initialInputValue)

        binding.warningMsgEdit.setText(WarningMessageText.format(config.message))
        binding.switchVibrateBrightness.isChecked = config.vibrateAndIncBrightness
    }

    fun setupListeners(onSave: () -> Unit) {
        setupNumericInput(
            binding.fixedTimeInput,
            binding.fixedTimeInputLayout,
            minimumValue = 1L,
            maximumValue = { Long.MAX_VALUE / 60_000L }
        )
        setupNumericInput(
            binding.proceedDelayInput,
            binding.proceedDelayInputLayout,
            minimumValue = 0L
        )
        binding.proceedLimitSwitch.setOnCheckedChangeListener { _, isChecked ->
            TransitionManager.beginDelayedTransition(
                binding.mainContentContainer,
                AutoTransition()
            )
            binding.proceedLimitContainer.isVisible = isChecked
        }
        binding.switchOnEachOpen.setOnCheckedChangeListener { _, _ ->
            refreshUnlockConfiguration(animate = true)
            onEachOpenChanged()
        }
        setupNumericInput(
            binding.allowedProceedsInput,
            binding.allowedProceedsInputLayout,
            minimumValue = 1L
        )
        setupNumericInput(
            binding.proceedWindowInput,
            binding.proceedWindowInputLayout,
            minimumValue = 1L,
            maximumValue = {
                Long.MAX_VALUE / 60_000L / minutesForUnit(selectedUnitIndex())
            }
        )
        binding.proceedWindowUnitBtn.setOnClickListener { button ->
            showProceedWindowUnitMenu(button)
        }
        setupNumericInput(
            binding.intentMinLengthInput,
            binding.intentMinLengthInputLayout,
            minimumValue = 1L
        )
        setupNumericInput(
            binding.mathQuestionCountInput,
            binding.mathQuestionCountInputLayout,
            minimumValue = MIN_MATH_QUESTIONS.toLong()
        )
        setupNumericInput(
            binding.mathStartingLevelInput,
            binding.mathStartingLevelInputLayout,
            minimumValue = MIN_MATH_LEVEL.toLong()
        )
        setupNumericInput(
            binding.focusGoalMinutesInput,
            binding.focusGoalMinutesInputLayout,
            minimumValue = MIN_FOCUS_MINUTES.toLong()
        )
        binding.btnShareFriendPage.setOnClickListener { shareFriendPage() }
        binding.btnFindUnlockApps.setOnClickListener { openUnlockAppsPage() }
        binding.typingSentenceEdit.doAfterTextChanged {
            binding.typingSentenceLayout.error = null
        }
        binding.friendSetupCodeInput.doAfterTextChanged {
            binding.friendSetupCodeLayout.error = null
        }
        binding.focusGoalGroupDropdown.setOnItemClickListener { _, _, position, _ ->
            selectedFocusGroupId = focusGroupOptions[position].groupId
            binding.focusGoalGroupLayout.error = null
        }
        binding.focusGoalRequirementSwitch.setOnCheckedChangeListener { _, isChecked ->
            TransitionManager.beginDelayedTransition(
                binding.mainContentContainer,
                AutoTransition()
            )
            binding.focusGoalSetupContainer.isVisible = isChecked
            if (!isChecked) {
                binding.focusGoalGroupLayout.error = null
            }
        }
        binding.saveconfigs.setOnClickListener { onSave() }
    }

    fun createConfig(): AppBlockerWarningScreenConfig {
        return AppBlockerWarningScreenConfig(
            message = WarningMessageText.parse(binding.warningMsgEdit.text.toString()),

            timeInterval = numericInputValue(binding.fixedTimeInput) * 60_000L,
            isDynamicIntervalSettingAllowed = usesTimeChoice() && selectedTime() == TimeChoice.ASK,
            isProceedDisabled = wayInChoices.selected == WayInChoice.NEVER,
            isWarningDialogHidden = false,
            unlockTasks = if (wayInChoices.selected == WayInChoice.TASK) {
                taskSteps.tasks.map { it.ownFieldsOnly() }
            } else {
                emptyList()
            },
            isFocusGoalRequirementEnabled = binding.focusGoalRequirementSwitch.isChecked,
            focusGoalGroupId = if (binding.focusGoalRequirementSwitch.isChecked) {
                selectedFocusGroupId
            } else {
                ""
            },
            focusGoalRequiredMinutes = numericInputValue(binding.focusGoalMinutesInput).toInt(),
            proceedDelayInSecs = numericInputValue(binding.proceedDelayInput).toInt(),
            vibrateAndIncBrightness = binding.switchVibrateBrightness.isChecked,
            proceedLimitEnabled = binding.proceedLimitSwitch.isChecked,
            allowedProceeds = numericInputValue(binding.allowedProceedsInput).toInt(),
            proceedsTimeWindowMn = selectedProceedWindowMinutes(),
            isOnOpenConfig = isOnEachOpenEnabled()
        )
    }

    fun isStacked(): Boolean = taskSteps.isStacked

    fun isOnEachOpenEnabled(): Boolean {
        return supportsOnEachOpen && binding.switchOnEachOpen.isChecked
    }

    fun bindFocusGroups(groups: List<ManualFocusGroup>) {
        focusGroupOptions = groups.map { FocusGroupUnlockOption(it.groupId, it.groupName) }
        binding.focusGoalGroupDropdown.setAdapter(
            android.widget.ArrayAdapter(
                fragment.requireContext(),
                android.R.layout.simple_dropdown_item_1line,
                focusGroupOptions
            )
        )
        val selectedGroup = focusGroupOptions.firstOrNull {
            it.groupId == selectedFocusGroupId
        }
        binding.focusGoalGroupDropdown.setText(selectedGroup?.name.orEmpty(), false)
    }

    fun validate(): Boolean {
        if (wayInChoices.selected == null) {
            binding.unlockChallengeError.isVisible = true
            scrollTo(binding.unlockChallengeChoices)
            return false
        }
        val tasks = selectedTasks()
        if (wayInChoices.selected == WayInChoice.TASK && tasks.isEmpty()) {
            binding.taskError.isVisible = true
            scrollTo(binding.taskSection)
            return false
        }
        if (tasks.isNotEmpty() && !validateTasks()) return false
        if (!numericInputs().filter { it.task == null }.all { validateNumericInput(it) }) {
            return false
        }
        if (binding.focusGoalRequirementSwitch.isChecked &&
            focusGroupOptions.none { it.groupId == selectedFocusGroupId }
        ) {
            binding.focusGoalGroupLayout.error = fragment.getString(
                R.string.warning_focus_goal_group_required
            )
            return false
        }
        return true
    }

    private fun setupNumericInput(
        input: TextInputEditText,
        inputLayout: TextInputLayout,
        minimumValue: Long,
        maximumValue: () -> Long = { Int.MAX_VALUE.toLong() }
    ) {
        input.doAfterTextChanged { editable ->
            val value = editable?.toString()?.toLongOrNull()
            if (value == null) {
                inputLayout.error = null
                return@doAfterTextChanged
            }
            if (value < minimumValue) {
                showNumericInputMinimumError(minimumValue, inputLayout)
                return@doAfterTextChanged
            }
            if (value > maximumValue()) {
                showNumericInputTooLargeError(inputLayout)
                return@doAfterTextChanged
            }
            inputLayout.error = null
        }
    }

    private fun numericInputs(): List<NumericInput> {
        return listOf(
            NumericInput(
                binding.fixedTimeInput,
                binding.fixedTimeInputLayout,
                1L,
                Long.MAX_VALUE / 60_000L
            ),
            NumericInput(
                binding.proceedDelayInput,
                binding.proceedDelayInputLayout,
                0L
            ),
            NumericInput(
                binding.allowedProceedsInput,
                binding.allowedProceedsInputLayout,
                1L
            ),
            NumericInput(
                binding.proceedWindowInput,
                binding.proceedWindowInputLayout,
                1L,
                Long.MAX_VALUE / 60_000L / minutesForUnit(selectedUnitIndex())
            ),
            NumericInput(
                binding.intentMinLengthInput,
                binding.intentMinLengthInputLayout,
                1L,
                task = UnlockTask.INTENT
            ),
            NumericInput(
                binding.mathQuestionCountInput,
                binding.mathQuestionCountInputLayout,
                MIN_MATH_QUESTIONS.toLong(),
                task = UnlockTask.MATH
            ),
            NumericInput(
                binding.mathStartingLevelInput,
                binding.mathStartingLevelInputLayout,
                MIN_MATH_LEVEL.toLong(),
                task = UnlockTask.MATH
            ),
            NumericInput(
                binding.focusGoalMinutesInput,
                binding.focusGoalMinutesInputLayout,
                MIN_FOCUS_MINUTES.toLong()
            )
        )
    }

    private fun validateNumericInput(numericInput: NumericInput): Boolean {
        if (isNumericInputValid(
                numericInput.input,
                numericInput.minimumValue,
                numericInput.maximumValue
            )
        ) {
            numericInput.inputLayout.error = null
            return true
        }
        val value = numericInput.input.text?.toString()?.toLongOrNull()
        if (value != null && value > numericInput.maximumValue) {
            showNumericInputTooLargeError(numericInput.inputLayout)
        } else {
            showNumericInputMinimumError(numericInput.minimumValue, numericInput.inputLayout)
        }
        numericInput.input.requestFocus()
        return false
    }

    private fun isNumericInputValid(
        input: TextInputEditText,
        minimumValue: Long,
        maximumValue: Long
    ): Boolean {
        val value = input.text?.toString()?.toLongOrNull() ?: return false
        return value >= minimumValue && value <= maximumValue
    }

    private fun showNumericInputMinimumError(minimumValue: Long, inputLayout: TextInputLayout) {
        inputLayout.error = fragment.getString(
            R.string.warning_numeric_value_minimum,
            minimumValue.toInt()
        )
    }

    private fun showNumericInputTooLargeError(inputLayout: TextInputLayout) {
        inputLayout.error = fragment.getString(R.string.warning_numeric_value_too_large)
    }

    private fun onWayInSelected(wayIn: WayInChoice) {
        binding.unlockChallengeError.isVisible = false
        binding.taskError.isVisible = false
        refreshUnlockConfiguration(animate = true)
        if (wayIn == WayInChoice.TASK && taskSteps.cards.isEmpty()) scrollTo(binding.taskSection)
    }

    private fun onTasksChanged(oldCards: List<WarningTaskSteps.Card>) {
        val wasStacked = oldCards.size > 1
        hideKeyboard()
        binding.taskError.isVisible = false
        if (isStacked() && !wasStacked) keepShortestKeyTime(oldCards)
        refreshUnlockConfiguration(animate = true)
        if (isStacked() != wasStacked) onStackChanged()
        (taskSteps.cards - oldCards.toSet()).firstOrNull()?.let(::revealStep)
    }

    /** Codes and tags lose their own times in a stack, so it starts with the shortest of them. */
    private fun keepShortestKeyTime(oldCards: List<WarningTaskSteps.Card>) {
        val times = oldCards.map(taskSteps::setupOf).flatMap { it.qrKeys.values + it.nfcKeys.values }
        if (times.isEmpty()) return
        val shortestMs = times.filter { it != UNLOCK_TIME_ASKED }.minOrNull()
        timeChoices.select(if (shortestMs == null) TimeChoice.ASK else TimeChoice.FIXED)
        if (shortestMs != null) updateFixedTimeInput((shortestMs / 60_000L).coerceAtLeast(1L))
    }

    /** What a task is set to, in one line, or null when it is not set up yet. */
    private fun summaryOf(setup: UnlockTaskSetup): String? = when (setup.task) {
        UnlockTask.QR -> countText(R.plurals.warning_codes_saved, setup.qrKeys.size)
        UnlockTask.NFC -> countText(R.plurals.warning_tags_saved, setup.nfcKeys.size)
        UnlockTask.TYPING -> setup.typingSentence.trim().ifEmpty { null }
            ?.let { fragment.getString(R.string.warning_typing_quote, it) }
        UnlockTask.INTENT -> countText(R.plurals.warning_letters_needed, setup.minIntentLength)
        UnlockTask.MATH -> countText(
            R.plurals.warning_answers_needed,
            setup.adaptiveMathQuestionCount,
            setup.adaptiveMathStartingLevel
        )
        UnlockTask.FRIEND -> setup.friendUnlockKey.takeIf(FriendUnlock::isKey)
            ?.let { fragment.getString(R.string.warning_friend_set_up) }
        UnlockTask.EXTERNAL -> setup.externalUnlockCondition?.label
    }

    /**
     * What the fields of a task say now. A number that is not a number, or too big, counts as 0 so
     * that [validateTasks] opens its card again.
     */
    private fun readFields(task: UnlockTask): UnlockTaskSetup = when (task) {
        UnlockTask.QR -> UnlockTaskSetup(task, qrKeys = keysFor(task).toMap())
        UnlockTask.NFC -> UnlockTaskSetup(task, nfcKeys = keysFor(task).toMap())
        UnlockTask.TYPING -> UnlockTaskSetup(task, typingSentence = binding.typingSentenceEdit.text.toString())
        UnlockTask.INTENT -> UnlockTaskSetup(task, minIntentLength = intInputValue(binding.intentMinLengthInput))
        UnlockTask.MATH -> UnlockTaskSetup(
            task,
            adaptiveMathQuestionCount = intInputValue(binding.mathQuestionCountInput),
            adaptiveMathStartingLevel = intInputValue(binding.mathStartingLevelInput)
        )
        UnlockTask.FRIEND -> UnlockTaskSetup(task, friendUnlockKey = friendKey().orEmpty())
        UnlockTask.EXTERNAL -> UnlockTaskSetup(task, externalUnlockCondition = selectedExternalCondition)
    }

    /** Shows the setup of one card in the fields of its task, which every card of that task shares. */
    private fun fillFields(setup: UnlockTaskSetup) {
        when (setup.task) {
            UnlockTask.QR -> fillKeys(setup.task, setup.qrKeys)
            UnlockTask.NFC -> fillKeys(setup.task, setup.nfcKeys)
            UnlockTask.TYPING -> binding.typingSentenceEdit.setText(setup.typingSentence)
            UnlockTask.INTENT -> updateIntentMinLengthInput(setup.minIntentLength.toLong())
            UnlockTask.MATH -> {
                updateMathQuestionCountInput(setup.adaptiveMathQuestionCount.toLong())
                updateMathStartingLevelInput(setup.adaptiveMathStartingLevel.toLong())
            }
            UnlockTask.FRIEND -> binding.friendSetupCodeInput.setText(FriendUnlock.setupCode(setup.friendUnlockKey))
            UnlockTask.EXTERNAL -> showExternalCondition(setup.externalUnlockCondition)
        }
        clearTaskErrors(setup.task)
    }

    /** The errors belong to the card that had the fields before. */
    private fun clearTaskErrors(task: UnlockTask) {
        when (task) {
            UnlockTask.QR -> binding.qrError.isVisible = false
            UnlockTask.NFC -> binding.nfcError.isVisible = false
            UnlockTask.TYPING -> binding.typingSentenceLayout.error = null
            UnlockTask.FRIEND -> binding.friendSetupCodeLayout.error = null
            UnlockTask.EXTERNAL -> binding.externalConditionLayout.error = null
            UnlockTask.INTENT, UnlockTask.MATH -> numericInputs()
                .filter { it.task == task }
                .forEach { it.inputLayout.error = null }
        }
    }

    /** Opens the first card that is not set up yet and says what it still needs. */
    private fun validateTasks(): Boolean {
        val card = taskSteps.cards.firstOrNull { !isSetUp(taskSteps.setupOf(it)) } ?: return true
        openStep(card)
        when (card.task) {
            UnlockTask.QR -> binding.qrError.isVisible = true
            UnlockTask.NFC -> binding.nfcError.isVisible = true
            UnlockTask.TYPING ->
                binding.typingSentenceLayout.error = fragment.getString(R.string.warning_typing_missing)
            UnlockTask.EXTERNAL ->
                binding.externalConditionLayout.error = fragment.getString(R.string.warning_external_select)
            UnlockTask.FRIEND ->
                binding.friendSetupCodeLayout.error = fragment.getString(R.string.warning_friend_setup_invalid)
            UnlockTask.INTENT, UnlockTask.MATH ->
                numericInputs().filter { it.task == card.task }.all { validateNumericInput(it) }
        }
        return false
    }

    private fun isSetUp(setup: UnlockTaskSetup): Boolean = when (setup.task) {
        UnlockTask.QR -> setup.qrKeys.isNotEmpty()
        UnlockTask.NFC -> setup.nfcKeys.isNotEmpty()
        UnlockTask.TYPING -> setup.typingSentence.isNotBlank()
        UnlockTask.EXTERNAL -> setup.externalUnlockCondition != null
        UnlockTask.FRIEND -> FriendUnlock.isKey(setup.friendUnlockKey)
        UnlockTask.INTENT -> setup.minIntentLength >= 1
        UnlockTask.MATH -> setup.adaptiveMathQuestionCount >= MIN_MATH_QUESTIONS &&
            setup.adaptiveMathStartingLevel >= MIN_MATH_LEVEL
    }

    private fun countText(@PluralsRes text: Int, count: Int, vararg more: Any): String? =
        if (count < 1) null else fragment.resources.getQuantityString(text, count, count, *more)

    fun refreshUnlockConfiguration(animate: Boolean) {
        if (animate) {
            TransitionManager.beginDelayedTransition(
                binding.mainContentContainer,
                AutoTransition()
            )
        }
        val wayIn = wayInChoices.selected
        val tasks = selectedTasks()
        val isStack = tasks.size > 1
        val isFriendTime = UnlockTimeSource.of(tasks) == UnlockTimeSource.FRIEND
        val isTimeChoiceVisible = usesTimeChoice() && !isOnEachOpenEnabled()
        binding.taskSection.isVisible = wayIn == WayInChoice.TASK
        binding.taskSectionTitle.setText(
            if (tasks.isEmpty()) R.string.warning_section_task else R.string.warning_section_tasks_picked
        )
        binding.taskSectionDesc.setText(
            if (isStack) R.string.warning_stack_section_desc else R.string.warning_section_task_desc
        )
        binding.timeChoiceSection.isVisible =
            isTimeChoiceVisible || isStack && !isOnEachOpenEnabled()
        binding.timeChoices.isVisible = isTimeChoiceVisible
        binding.stackTimeNote.isVisible = isStack
        binding.stackTimeNote.setText(
            when {
                !isFriendTime -> R.string.warning_stack_time_desc
                tasks.count { it == UnlockTask.FRIEND } > 1 -> R.string.warning_stack_time_friends
                else -> R.string.warning_stack_time_friend
            }
        )
        binding.timingContainer.isVisible = isTimeChoiceVisible && selectedTime() == TimeChoice.FIXED
        binding.proceedDelayContainer.isVisible = wayIn != null && wayIn != WayInChoice.NEVER
        taskSteps.refresh()
    }

    private fun friendKey(): String? =
        FriendUnlock.keyFromSetupCode(binding.friendSetupCodeInput.text.toString())

    private fun shareFriendPage() {
        val message = fragment.getString(R.string.warning_friend_invite_message, FriendUnlock.PAGE_URL)
        val intent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, message)
        fragment.startActivity(Intent.createChooser(intent, null))
    }

    private fun openUnlockAppsPage() {
        try {
            fragment.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ExternalUnlockProviders.APPS_PAGE_URL)))
        } catch (e: ActivityNotFoundException) {
            e.printStackTrace()
        }
    }

    private fun scrollTo(view: View) {
        binding.configScroll.post {
            val bounds = Rect(0, 0, view.width, view.height)
            binding.configScroll.offsetDescendantRectToMyCoords(view, bounds)
            binding.configScroll.smoothScrollTo(0, bounds.top)
        }
    }

    /** The field being typed in may be in a card that is about to close. */
    private fun hideKeyboard() {
        val focused = binding.root.findFocus() ?: return
        WindowInsetsControllerCompat(fragment.requireActivity().window, focused).hide(WindowInsetsCompat.Type.ime())
        focused.clearFocus()
    }

    /** Scrolls only as far as it takes to see the whole card. */
    private fun revealStep(card: WarningTaskSteps.Card) {
        val view = card.view
        view.post { view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height)) }
    }

    /** Shows the card of a task that still needs something before the user can save. */
    private fun openStep(card: WarningTaskSteps.Card) {
        taskSteps.open(card)
        refreshUnlockConfiguration(animate = true)
        revealStep(card)
    }

    private fun selectedTasks(): List<UnlockTask> =
        if (wayInChoices.selected == WayInChoice.TASK) taskSteps.cards.map { it.task } else emptyList()

    private fun usesTimeChoice(): Boolean = when (wayInChoices.selected) {
        WayInChoice.NO_TASK -> true
        WayInChoice.TASK -> taskSteps.cards.isNotEmpty() &&
            UnlockTimeSource.of(taskSteps.cards.map { it.task }) == UnlockTimeSource.WARNING
        else -> false
    }

    private fun selectedTime(): TimeChoice? =
        if (isOnEachOpenEnabled()) TimeChoice.FIXED else timeChoices.selected

    private fun showProceedWindowUnitMenu(anchor: View) {
        val options = unitOptions()
        PopupMenu(fragment.requireContext(), anchor).apply {
            options.forEachIndexed { index, option ->
                menu.add(0, index, index, option)
            }
            setOnMenuItemClickListener { item ->
                binding.proceedWindowUnitBtn.text = item.title
                true
            }
            show()
        }
    }

    private fun selectedProceedWindowMinutes(): Long {
        return numericInputValue(binding.proceedWindowInput) *
            minutesForUnit(selectedUnitIndex())
    }

    private fun selectedUnitIndex(): Int {
        return unitOptions().indexOf(binding.proceedWindowUnitBtn.text.toString())
            .coerceAtLeast(MINUTES_INDEX)
    }

    private fun minutesForUnit(unitIndex: Int): Long {
        return when (unitIndex) {
            HOURS_INDEX -> MINUTES_PER_HOUR
            DAYS_INDEX -> MINUTES_PER_DAY
            else -> 1L
        }
    }

    private fun updateProceedWindowInput(value: Long) {
        setNumericInputValue(binding.proceedWindowInput, value)
    }

    private fun updateFixedTimeInput(value: Long) {
        setNumericInputValue(binding.fixedTimeInput, value)
    }

    private fun updateProceedDelayInput(value: Long) {
        setNumericInputValue(binding.proceedDelayInput, value)
    }

    private fun updateAllowedProceedsInput(value: Long) {
        setNumericInputValue(binding.allowedProceedsInput, value)
    }

    private fun updateIntentMinLengthInput(value: Long) {
        setNumericInputValue(binding.intentMinLengthInput, value)
    }

    private fun updateMathQuestionCountInput(value: Long) {
        setNumericInputValue(binding.mathQuestionCountInput, value)
    }

    private fun updateMathStartingLevelInput(value: Long) {
        setNumericInputValue(binding.mathStartingLevelInput, value)
    }

    private fun updateFocusGoalMinutesInput(value: Long) {
        setNumericInputValue(binding.focusGoalMinutesInput, value)
    }

    private fun unitOptions(): List<String> {
        return listOf(
            fragment.getString(R.string.unit_minutes),
            fragment.getString(R.string.unit_hours),
            fragment.getString(R.string.unit_days)
        )
    }

    private fun numericInputValue(input: TextInputEditText): Long {
        return input.text?.toString()?.toLongOrNull() ?: 0L
    }

    private fun intInputValue(input: TextInputEditText): Int =
        numericInputValue(input).takeIf { it <= Int.MAX_VALUE }?.toInt() ?: 0

    private fun setNumericInputValue(input: TextInputEditText, value: Long) {
        val text = value.toString()
        if (input.text?.toString() != text) {
            input.setText(text)
        }
    }

    private companion object {
        const val MINUTES_INDEX = 0
        const val HOURS_INDEX = 1
        const val DAYS_INDEX = 2
        const val MINUTES_PER_HOUR = 60L
        const val MINUTES_PER_DAY = 1_440L
        const val MIN_MATH_QUESTIONS = 1
        const val MIN_MATH_LEVEL = 1
        const val MIN_FOCUS_MINUTES = 15
    }
}

private data class FocusGroupUnlockOption(
    val groupId: String,
    val name: String
) {
    override fun toString(): String = name
}

private data class NumericInput(
    val input: TextInputEditText,
    val inputLayout: TextInputLayout,
    val minimumValue: Long,
    val maximumValue: Long = Int.MAX_VALUE.toLong(),
    /** The task this belongs to, so it only counts when that task is picked. */
    val task: UnlockTask? = null
)
