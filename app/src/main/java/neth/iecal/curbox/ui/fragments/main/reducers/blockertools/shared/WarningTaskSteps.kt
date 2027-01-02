package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.databinding.FragmentWarningConfigBinding
import neth.iecal.curbox.databinding.ItemWarningChoiceBinding
import neth.iecal.curbox.databinding.ItemWarningStepBinding
import java.util.Locale

/**
 * The tasks the user picked, as cards in the order they are done, and the list to add more from.
 * A task can be picked more than once, and each card has its own setup. One card is open at a time
 * and holds the fields of its task from [fields], filled in with that card's setup. The others sum
 * it up in one line.
 *
 * Taps only change what is picked. The views follow in [refresh], so the caller can animate it.
 */
internal class WarningTaskSteps(
    private val binding: FragmentWarningConfigBinding,
    private val fields: Map<UnlockTask, View>,
    /** What the fields of a task say now. */
    private val readFields: (UnlockTask) -> UnlockTaskSetup,
    /** Shows a setup in the fields of its task. */
    private val fillFields: (UnlockTaskSetup) -> Unit,
    /** What a task is set to, or null when the user still has to set it up. */
    private val summaryOf: (UnlockTaskSetup) -> String?,
    private val onTasksChanged: (oldCards: List<Card>) -> Unit,
    private val onOpened: () -> Unit
) {
    /** One picked task. Its [setup] is out of date while the fields of its task belong to it. */
    inner class Card(internal var setup: UnlockTaskSetup) {
        val task: UnlockTask get() = setup.task
        internal val step: ItemWarningStepBinding = createStep(this)
        val view: View get() = step.root
    }

    var cards: List<Card> = emptyList()
        private set
    val isStacked: Boolean get() = cards.size > 1

    /** The setups of the picked tasks, in order, with what their fields say now. */
    val tasks: List<UnlockTaskSetup> get() = cards.map(::setupOf)

    private var openCard: Card? = null
    private var isAdding = false
    private val inflater = LayoutInflater.from(binding.root.context)

    /** The card each task's fields were last filled in for. */
    private val fieldOwners = mutableMapOf<UnlockTask, Card>()

    init {
        binding.taskSteps.removeAllViews()
        TaskChoice.values().forEach(::createChoice)
        binding.btnAddTask.setOnClickListener {
            isAdding = !isAdding
            if (isAdding) openCard = null
            onOpened()
        }
    }

    fun select(setups: List<UnlockTaskSetup>) {
        cards = setups.map { Card(it) }
    }

    fun setupOf(card: Card): UnlockTaskSetup =
        if (fieldOwners[card.task] === card) readFields(card.task) else card.setup

    /** Opens a card, for example one that still needs something. */
    fun open(card: Card) {
        openCard = card
        isAdding = false
    }

    /** The open card gets the fields of its task here, once the caller hid the keyboard they may have. */
    fun refresh() {
        openCard?.let(::giveFieldsTo)
        val views = cards.map { it.view }
        if (binding.taskSteps.children.toList() != views) {
            binding.taskSteps.removeAllViews()
            views.forEach(binding.taskSteps::addView)
        }
        cards.forEachIndexed { index, card -> showStep(card, index) }

        binding.taskChoices.isVisible = cards.isEmpty() || isAdding
        binding.btnAddTask.isVisible = cards.isNotEmpty() && cards.size < MAX_TASKS
        binding.btnAddTask.setText(if (isAdding) R.string.cancel else R.string.warning_add_task)
        binding.btnAddTask.setIconResource(if (isAdding) 0 else R.drawable.baseline_add_24)
    }

    /** Keeps what the last card typed in the fields, then fills them in for [card]. */
    private fun giveFieldsTo(card: Card) {
        val owner = fieldOwners[card.task]
        if (owner !== card) {
            owner?.let { it.setup = readFields(it.task) }
            fillFields(card.setup)
            fieldOwners[card.task] = card
        }
        val taskFields = fields.getValue(card.task)
        if (taskFields.parent !== card.step.stepSetup) {
            (taskFields.parent as? ViewGroup)?.removeView(taskFields)
            card.step.stepSetup.addView(taskFields)
        }
    }

    private fun showStep(card: Card, index: Int) {
        val step = card.step
        val isOpen = card === openCard
        step.stepPlace.isVisible = isStacked
        step.stepPlace.text = String.format(Locale.getDefault(), "%d", index + 1)
        step.stepPlace.contentDescription = step.root.context.getString(R.string.warning_stack_place, index + 1)

        val summary = summaryOf(setupOf(card))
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

    private fun createStep(card: Card): ItemWarningStepBinding {
        val step = ItemWarningStepBinding.inflate(inflater, binding.taskSteps, false)
        step.stepTitle.setText(TaskChoice.of(card.task).title)
        step.stepHeader.setOnClickListener {
            if (openCard === card) openCard = null else open(card)
            onOpened()
        }
        step.btnMoveUp.setOnClickListener {
            val place = cards.indexOf(card)
            change(cards.toMutableList().apply { add(place - 1, removeAt(place)) })
        }
        step.btnRemoveTask.setOnClickListener {
            val left = cards - card
            // A code or tag that is now on its own sets the time again, so show what it gives.
            openCard = left.singleOrNull()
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
            val card = Card(UnlockTaskSetup(choice.task))
            open(card)
            change(cards + card)
        }
        return row
    }

    private fun change(newCards: List<Card>) {
        val oldCards = cards
        cards = newCards
        onTasksChanged(oldCards)
    }

    private companion object {
        /** Enough for any real stack, and the warning screen still shows where the user is. */
        const val MAX_TASKS = 10
    }
}
