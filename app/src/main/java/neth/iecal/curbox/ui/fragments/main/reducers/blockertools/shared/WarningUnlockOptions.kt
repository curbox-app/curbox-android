package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.view.LayoutInflater
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.databinding.ItemWarningChoiceBinding

internal interface WarningChoice {
    @get:StringRes val title: Int
    @get:StringRes val description: Int
    val isRecommended: Boolean
}

internal enum class WayInChoice(
    override val title: Int,
    override val description: Int,
    override val isRecommended: Boolean = false
) : WarningChoice {
    TASK(R.string.warning_option_require_effort, R.string.warning_option_require_effort_desc, true),
    NO_TASK(R.string.warning_option_wait, R.string.warning_option_wait_desc),
    NEVER(R.string.warning_option_never_unlock, R.string.warning_option_never_unlock_desc);

    companion object {
        fun of(config: AppBlockerWarningScreenConfig): WayInChoice = when {
            config.isProceedDisabled -> NEVER
            config.unlockTasks.isNotEmpty() -> TASK
            else -> NO_TASK
        }
    }
}

internal enum class TaskChoice(
    val task: UnlockTask,
    override val title: Int,
    override val description: Int,
    override val isRecommended: Boolean = false
) : WarningChoice {
    QR(UnlockTask.QR, R.string.warning_option_qr, R.string.warning_option_qr_desc, true),
    TYPING(UnlockTask.TYPING, R.string.warning_option_typing, R.string.warning_option_typing_desc),
    INTENT(UnlockTask.INTENT, R.string.warning_option_intent, R.string.warning_option_intent_desc),
    NFC(UnlockTask.NFC, R.string.warning_option_nfc, R.string.warning_option_nfc_desc),
    MATH(UnlockTask.MATH, R.string.warning_option_adaptive_math, R.string.warning_option_adaptive_math_desc),
    FRIEND(UnlockTask.FRIEND, R.string.warning_option_friend, R.string.warning_option_friend_desc),
    EXTERNAL(UnlockTask.EXTERNAL, R.string.warning_option_external, R.string.warning_option_external_desc);

    companion object {
        fun of(task: UnlockTask): TaskChoice = values().first { it.task == task }
    }
}

internal enum class TimeChoice(
    override val title: Int,
    override val description: Int,
    override val isRecommended: Boolean = false
) : WarningChoice {
    ASK(R.string.warning_option_choose_time, R.string.warning_option_choose_time_desc),
    FIXED(R.string.warning_option_fixed_time, R.string.warning_option_fixed_time_desc, true)
}

/** A list of cards where one can be picked. */
internal class WarningChoiceList<T : WarningChoice>(
    container: LinearLayout,
    choices: Array<T>,
    private val onSelected: (T) -> Unit
) {
    private val rows = mutableMapOf<T, ItemWarningChoiceBinding>()

    var selected: T? = null
        private set

    init {
        val inflater = LayoutInflater.from(container.context)
        container.removeAllViews()
        choices.forEach { choice ->
            val row = ItemWarningChoiceBinding.inflate(inflater, container, false)
            row.show(choice)
            row.root.setOnClickListener {
                if (selected == choice) return@setOnClickListener
                select(choice)
                onSelected(choice)
            }
            container.addView(row.root)
            rows[choice] = row
        }
    }

    fun select(choice: T?) {
        selected = choice
        rows.forEach { (rowChoice, row) ->
            row.root.isChecked = rowChoice == choice
            row.choiceRadio.isChecked = rowChoice == choice
        }
    }
}

internal fun ItemWarningChoiceBinding.show(choice: WarningChoice) {
    choiceTitle.setText(choice.title)
    choiceSubtext.setText(choice.description)
    recommendedBadge.isVisible = choice.isRecommended
}
