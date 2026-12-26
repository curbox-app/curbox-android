package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.view.LayoutInflater
import android.view.View
import androidx.core.view.children
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.databinding.FragmentWarningConfigBinding
import neth.iecal.curbox.databinding.ItemWarningChoiceBinding
import neth.iecal.curbox.databinding.ItemWarningStepBinding
import java.util.Locale

/**
 * The tasks the user picked, as cards in the order they are done, and the list to add more from.
 * One card is open at a time and holds what its task needs from [setups]. The others sum it up in
 * one line.
 *
 * Taps only change what is picked. The views follow in [refresh], so the caller can animate it.
 */
internal class WarningTaskSteps(
    private val binding: FragmentWarningConfigBinding,
    private val setups: Map<UnlockTask, View>,
    /** What a task is set to, or null when the user still has to set it up. */
    private val summaryOf: (UnlockTask) -> String?,
    private val onTasksChanged: (oldTasks: List<UnlockTask>) -> Unit,
    private val onOpened: () -> Unit
) {
    var tasks: List<UnlockTask> = emptyList()
        private set
    val isStacked: Boolean get() = tasks.size > 1

    private var openTask: UnlockTask? = null
    private var isAdding = false
    private val inflater = LayoutInflater.from(binding.root.context)

    private val steps: Map<UnlockTask, ItemWarningStepBinding>
    private val choices: Map<UnlockTask, ItemWarningChoiceBinding>

    init {
        binding.taskSteps.removeAllViews()
        steps = TaskChoice.values().associate { it.task to createStep(it) }
        choices = TaskChoice.values().associate { it.task to createChoice(it) }
        binding.btnAddTask.setOnClickListener {
            isAdding = !isAdding
            if (isAdding) openTask = null
            onOpened()
        }
    }

    fun select(tasks: List<UnlockTask>) {
        this.tasks = tasks
    }

    /** Opens the card of a task that still needs something. */
    fun open(task: UnlockTask) {
        openTask = task
        isAdding = false
    }

    fun cardOf(task: UnlockTask): View = steps.getValue(task).root

    fun refresh() {
        val cards = tasks.map(::cardOf)
        if (binding.taskSteps.children.toList() != cards) {
            binding.taskSteps.removeAllViews()
            cards.forEach(binding.taskSteps::addView)
        }
        tasks.forEachIndexed { index, task -> showStep(steps.getValue(task), task, index) }

        choices.forEach { (task, choice) -> choice.root.isVisible = task !in tasks }
        binding.taskChoices.isVisible = tasks.isEmpty() || isAdding
        binding.btnAddTask.isVisible = tasks.isNotEmpty() && tasks.size < choices.size
        binding.btnAddTask.setText(if (isAdding) R.string.cancel else R.string.warning_add_task)
        binding.btnAddTask.setIconResource(if (isAdding) 0 else R.drawable.baseline_add_24)
    }

    private fun showStep(step: ItemWarningStepBinding, task: UnlockTask, index: Int) {
        val isOpen = task == openTask
        step.stepPlace.isVisible = isStacked
        step.stepPlace.text = String.format(Locale.getDefault(), "%d", index + 1)
        step.stepPlace.contentDescription = step.root.context.getString(R.string.warning_stack_place, index + 1)

        val summary = summaryOf(task)
        step.stepSummary.isVisible = !isOpen
        step.stepSummary.text = summary ?: step.root.context.getString(R.string.warning_task_not_set_up)
        step.stepSummary.setTextColor(
            MaterialColors.getColor(
                step.stepSummary,
                if (summary == null) androidx.appcompat.R.attr.colorError
                else com.google.android.material.R.attr.colorOnSurfaceVariant
            )
        )

        step.stepBody.isVisible = isOpen
        step.stepArrow.animate().rotation(if (isOpen) 180f else 0f)
        step.btnMoveUp.isVisible = index > 0
    }

    private fun createStep(choice: TaskChoice): ItemWarningStepBinding {
        val task = choice.task
        val step = ItemWarningStepBinding.inflate(inflater, binding.taskSteps, false)
        step.stepTitle.setText(choice.title)
        step.stepSetup.addView(setups.getValue(task))
        step.stepHeader.setOnClickListener {
            if (openTask == task) openTask = null else open(task)
            onOpened()
        }
        step.btnMoveUp.setOnClickListener {
            val place = tasks.indexOf(task)
            change(tasks.toMutableList().apply { add(place - 1, removeAt(place)) })
        }
        step.btnRemoveTask.setOnClickListener {
            val left = tasks - task
            // A code or tag that is now on its own sets the time again, so show what it gives.
            openTask = left.singleOrNull()
            change(left)
        }
        return step
    }

    private fun createChoice(choice: TaskChoice): ItemWarningChoiceBinding {
        val row = ItemWarningChoiceBinding.inflate(inflater, binding.taskChoices, true)
        row.show(choice)
        row.choiceRadio.isInvisible = true
        row.choiceAdd.isVisible = true
        row.root.setOnClickListener {
            open(choice.task)
            change(tasks + choice.task)
        }
        return row
    }

    private fun change(newTasks: List<UnlockTask>) {
        val oldTasks = tasks
        tasks = newTasks
        onTasksChanged(oldTasks)
    }
}
