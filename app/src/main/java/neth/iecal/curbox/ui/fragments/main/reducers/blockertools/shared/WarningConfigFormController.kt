package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import neth.iecal.curbox.data.models.ExternalUnlockCondition
import android.content.Intent
import android.graphics.Rect
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTimeSource
import neth.iecal.curbox.data.models.WarningMessageText
import neth.iecal.curbox.databinding.FragmentWarningConfigBinding
import neth.iecal.curbox.utils.FriendUnlock

internal class WarningConfigFormController(
    private val fragment: Fragment,
    private val binding: FragmentWarningConfigBinding,
    private val keysFor: (UnlockTask) -> Map<String, Long>,
    private val onStackChanged: () -> Unit,
    private val onEachOpenChanged: () -> Unit
) {
    private var supportsOnEachOpen = false
    private lateinit var wayInChoices: WarningChoiceList<WayInChoice>
    private lateinit var taskCards: TaskCards
    private lateinit var timeChoices: WarningChoiceList<TimeChoice>
    private val taskSetups: Map<UnlockTask, View> = mapOf(
        UnlockTask.QR to binding.qrSetupContainer,
        UnlockTask.TYPING to binding.typingSetupContainer,
        UnlockTask.INTENT to binding.intentSetupContainer,
        UnlockTask.NFC to binding.nfcSetupContainer,
        UnlockTask.MATH to binding.mathSetupContainer,
        UnlockTask.FRIEND to binding.friendSetupContainer,
        UnlockTask.EXTERNAL to binding.externalConditionLayout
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

    fun bind(
        config: AppBlockerWarningScreenConfig,
        isNew: Boolean,
        supportsOnEachOpen: Boolean
    ) {
        selectedExternalCondition = config.externalUnlockCondition
        this.supportsOnEachOpen = supportsOnEachOpen
        val isOnEachOpenEnabled = supportsOnEachOpen && config.isOnOpenConfig
        binding.onEachOpenContainer.isVisible = supportsOnEachOpen
        binding.switchOnEachOpen.isChecked = isOnEachOpenEnabled
        wayInChoices = WarningChoiceList(binding.unlockChallengeChoices, WayInChoice.values(), ::onWayInSelected)
        taskCards = TaskCards(
            mapOf(
                UnlockTask.QR to binding.taskQr,
                UnlockTask.TYPING to binding.taskTyping,
                UnlockTask.INTENT to binding.taskIntent,
                UnlockTask.NFC to binding.taskNfc,
                UnlockTask.MATH to binding.taskMath,
                UnlockTask.FRIEND to binding.taskFriend,
                UnlockTask.EXTERNAL to binding.taskExternal
            ),
            ::onTaskTapped
        )
        timeChoices = WarningChoiceList(binding.timeChoices, TimeChoice.values()) {
            refreshUnlockConfiguration(animate = true)
        }

        if (!isNew) {
            wayInChoices.select(WayInChoice.of(config))
            taskCards.select(config.unlockTasks, isStacked = config.unlockTasks.size > 1)
            binding.stackSwitch.isChecked = taskCards.isStacked
        }
        timeChoices.select(if (config.isDynamicIntervalSettingAllowed) TimeChoice.ASK else TimeChoice.FIXED)
        refreshUnlockConfiguration(animate = false)

        binding.typingSentenceEdit.setText(config.typingSentence)
        binding.friendSetupCodeInput.setText(FriendUnlock.setupCode(config.friendUnlockKey))
        val intentMinLength = config.minIntentLength.coerceAtLeast(1)
        updateIntentMinLengthInput(intentMinLength.toLong())

        val mathQuestionCount = config.adaptiveMathQuestionCount.coerceAtLeast(MIN_MATH_QUESTIONS)
        updateMathQuestionCountInput(mathQuestionCount.toLong())
        val mathStartingLevel = config.adaptiveMathStartingLevel.coerceAtLeast(MIN_MATH_LEVEL)
        updateMathStartingLevelInput(mathStartingLevel.toLong())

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
        binding.stackSwitch.setOnCheckedChangeListener { _, isChecked -> setStacked(isChecked) }
        binding.stackCard.setOnClickListener { binding.stackSwitch.toggle() }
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
        val tasks = selectedTasks()
        return AppBlockerWarningScreenConfig(
            message = WarningMessageText.parse(binding.warningMsgEdit.text.toString()),

            timeInterval = numericInputValue(binding.fixedTimeInput) * 60_000L,
            isDynamicIntervalSettingAllowed = usesTimeChoice() && selectedTime() == TimeChoice.ASK,
            isProceedDisabled = wayInChoices.selected == WayInChoice.NEVER,
            isWarningDialogHidden = false,
            unlockTasks = tasks,
            qrKeys = if (UnlockTask.QR in tasks) keysFor(UnlockTask.QR) else emptyMap(),
            nfcKeys = if (UnlockTask.NFC in tasks) keysFor(UnlockTask.NFC) else emptyMap(),
            typingSentence = binding.typingSentenceEdit.text.toString(),
            friendUnlockKey = if (UnlockTask.FRIEND in tasks) friendKey().orEmpty() else "",
            minIntentLength = numericInputValue(binding.intentMinLengthInput).toInt(),
            adaptiveMathQuestionCount = numericInputValue(binding.mathQuestionCountInput).toInt(),
            adaptiveMathStartingLevel = numericInputValue(binding.mathStartingLevelInput).toInt(),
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
            isOnOpenConfig = isOnEachOpenEnabled(),
            externalUnlockCondition = if (UnlockTask.EXTERNAL in tasks) selectedExternalCondition else null
        )
    }

    fun isStacked(): Boolean = taskCards.isStacked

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
        val fewestTasks = if (isStacked()) MIN_STACKED_TASKS else 1
        if (wayInChoices.selected == WayInChoice.TASK && tasks.size < fewestTasks) {
            binding.taskError.setText(
                if (isStacked()) R.string.warning_stack_error else R.string.warning_pick_task_error
            )
            binding.taskError.isVisible = true
            scrollTo(binding.taskSection)
            return false
        }
        if (UnlockTask.QR in tasks && keysFor(UnlockTask.QR).isEmpty()) {
            binding.qrError.isVisible = true
            scrollTo(binding.taskQr.root)
            return false
        }
        if (UnlockTask.NFC in tasks && keysFor(UnlockTask.NFC).isEmpty()) {
            binding.nfcError.isVisible = true
            scrollTo(binding.taskNfc.root)
            return false
        }
        if (UnlockTask.TYPING in tasks && binding.typingSentenceEdit.text.isNullOrBlank()) {
            binding.typingSentenceLayout.error = fragment.getString(R.string.warning_typing_missing)
            scrollTo(binding.taskTyping.root)
            return false
        }
        if (UnlockTask.EXTERNAL in tasks && selectedExternalCondition == null) {
            binding.externalConditionLayout.error = fragment.getString(R.string.warning_external_select)
            scrollTo(binding.externalConditionLayout)
            return false
        }
        if (UnlockTask.FRIEND in tasks && friendKey() == null) {
            binding.friendSetupCodeLayout.error = fragment.getString(R.string.warning_friend_setup_invalid)
            scrollTo(binding.friendSetupContainer)
            return false
        }
        if (!numericInputs().all { validateNumericInput(it) }) {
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
                1L
            ),
            NumericInput(
                binding.mathQuestionCountInput,
                binding.mathQuestionCountInputLayout,
                MIN_MATH_QUESTIONS.toLong()
            ),
            NumericInput(
                binding.mathStartingLevelInput,
                binding.mathStartingLevelInputLayout,
                MIN_MATH_LEVEL.toLong()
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
        if (wayIn == WayInChoice.TASK && taskCards.tasks.isEmpty()) scrollTo(binding.taskSection)
    }

    private fun onTaskTapped(task: UnlockTask) {
        binding.taskError.isVisible = false
        refreshUnlockConfiguration(animate = true)
        if (task in taskCards.tasks) revealSetup(task)
    }

    /** A stack starts from the task the user already had, and turning it off keeps the first one. */
    private fun setStacked(isStacked: Boolean) {
        if (isStacked == taskCards.isStacked) return
        binding.taskError.isVisible = false
        if (isStacked) keepShortestKeyTime()
        taskCards.select(if (isStacked) taskCards.tasks else taskCards.tasks.take(1), isStacked)
        refreshUnlockConfiguration(animate = true)
        onStackChanged()
    }

    /** Codes and tags lose their own times in a stack, so it starts with the shortest of them. */
    private fun keepShortestKeyTime() {
        val times = taskCards.tasks.flatMap { keysFor(it).values }
        if (times.isEmpty()) return
        val shortestMs = times.filter { it != UNLOCK_TIME_ASKED }.minOrNull()
        timeChoices.select(if (shortestMs == null) TimeChoice.ASK else TimeChoice.FIXED)
        if (shortestMs != null) updateFixedTimeInput((shortestMs / 60_000L).coerceAtLeast(1L))
    }

    private fun refreshUnlockConfiguration(animate: Boolean) {
        if (animate) {
            TransitionManager.beginDelayedTransition(
                binding.mainContentContainer,
                AutoTransition()
            )
        }
        val wayIn = wayInChoices.selected
        val tasks = selectedTasks()
        val isStack = wayIn == WayInChoice.TASK && isStacked()
        val timeSource = UnlockTimeSource.of(tasks, isStack)
        val isTimeChoiceVisible = usesTimeChoice() && !isOnEachOpenEnabled()
        binding.taskSection.isVisible = wayIn == WayInChoice.TASK
        binding.taskSectionDesc.setText(
            if (isStack) R.string.warning_stack_section_desc else R.string.warning_section_task_desc
        )
        binding.timeChoiceSection.isVisible =
            isTimeChoiceVisible || isStack && tasks.isNotEmpty() && !isOnEachOpenEnabled()
        binding.timeChoices.isVisible = isTimeChoiceVisible
        binding.stackTimeNote.isVisible = isStack
        binding.stackTimeNote.setText(
            if (timeSource == UnlockTimeSource.FRIEND) R.string.warning_stack_time_friend
            else R.string.warning_stack_time_desc
        )
        binding.timingContainer.isVisible = isTimeChoiceVisible && selectedTime() == TimeChoice.FIXED
        binding.proceedDelayContainer.isVisible = wayIn != null && wayIn != WayInChoice.NEVER
        taskSetups.forEach { (task, setup) -> setup.isVisible = task in tasks }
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

    private fun scrollTo(view: View) {
        binding.configScroll.post {
            val bounds = Rect(0, 0, view.width, view.height)
            binding.configScroll.offsetDescendantRectToMyCoords(view, bounds)
            binding.configScroll.smoothScrollTo(0, bounds.top)
        }
    }

    /** Scrolls only as far as it takes to see what a task still needs. */
    private fun revealSetup(task: UnlockTask) {
        val setup = taskSetups.getValue(task)
        setup.post { setup.requestRectangleOnScreen(Rect(0, 0, setup.width, setup.height)) }
    }

    private fun selectedTasks(): List<UnlockTask> =
        if (wayInChoices.selected == WayInChoice.TASK) taskCards.tasks else emptyList()

    private fun usesTimeChoice(): Boolean = when (wayInChoices.selected) {
        WayInChoice.NO_TASK -> true
        WayInChoice.TASK -> taskCards.tasks.isNotEmpty() &&
            UnlockTimeSource.of(taskCards.tasks, isStacked()) == UnlockTimeSource.WARNING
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

    private fun setNumericInputValue(input: TextInputEditText, value: Long) {
        val text = value.toString()
        if (input.text?.toString() != text) {
            input.setText(text)
        }
    }

    private companion object {
        const val MIN_STACKED_TASKS = 2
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
    val maximumValue: Long = Int.MAX_VALUE.toLong()
)
