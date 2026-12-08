package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.content.Context
import android.view.LayoutInflater
import android.widget.LinearLayout
import androidx.core.view.isVisible
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.databinding.ItemWarningChoiceBinding

internal data class WarningUnlockOption(
    val title: String,
    val subtext: String,
    val isRecommended: Boolean = false
) {
    override fun toString(): String = title
}

internal fun createWarningChallengeOptions(context: Context) = listOf(
    WarningUnlockOption(
        context.getString(R.string.warning_option_never_unlock),
        context.getString(R.string.warning_option_never_unlock_desc)
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_require_effort),
        context.getString(R.string.warning_option_require_effort_desc),
        true
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_wait),
        context.getString(R.string.warning_option_wait_desc)
    )
)

internal fun createWarningEffortOptions(context: Context) = listOf(
    WarningUnlockOption(
        context.getString(R.string.warning_option_qr),
        context.getString(R.string.warning_option_qr_desc),
        true
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_typing),
        context.getString(R.string.warning_option_typing_desc)
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_intent),
        context.getString(R.string.warning_option_intent_desc)
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_nfc),
        context.getString(R.string.warning_option_nfc_desc)
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_adaptive_math),
        context.getString(R.string.warning_option_adaptive_math_desc)
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_external),
        context.getString(R.string.warning_option_external_desc)
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_friend),
        context.getString(R.string.warning_option_friend_desc)
    )
)

internal fun createWarningNoEffortOptions(context: Context) = listOf(
    WarningUnlockOption(
        context.getString(R.string.warning_option_choose_time),
        context.getString(R.string.warning_option_choose_time_desc)
    ),
    WarningUnlockOption(
        context.getString(R.string.warning_option_fixed_time),
        context.getString(R.string.warning_option_fixed_time_desc),
        true
    )
)

internal data class WarningUnlockSelection(
    val challengeIndex: Int,
    val secondaryIndex: Int
)

internal data class WarningUnlockFlags(
    val isProceedDisabled: Boolean = false,
    val isQrUnlockRequirementEnabled: Boolean = false,
    val isTypingRequirementEnabled: Boolean = false,
    val isIntentRequirementEnabled: Boolean = false,
    val isNfcUnlockRequirementEnabled: Boolean = false,
    val isAdaptiveMathRequirementEnabled: Boolean = false,
    val isFriendUnlockRequirementEnabled: Boolean = false,
    val isDynamicIntervalSettingAllowed: Boolean = false
)

internal object WarningUnlockSelectionMapper {
    const val NEVER_UNLOCK_INDEX = 0
    const val EFFORT_INDEX = 1
    const val NO_EFFORT_INDEX = 2
    const val CHOOSE_TIME_INDEX = 0
    const val FIXED_TIME_INDEX = 1
    const val QR_INDEX = 0
    const val TYPING_INDEX = 1
    const val INTENT_INDEX = 2
    const val NFC_INDEX = 3
    const val MATH_INDEX = 4
    const val EXTERNAL_INDEX = 5
    const val FRIEND_INDEX = 6

    /** Codes, tags, and a friend's phrase set their own unlock time, so only other tasks pick a time here. */
    fun taskUsesTimeChoice(taskIndex: Int): Boolean =
        taskIndex == TYPING_INDEX || taskIndex == INTENT_INDEX ||
            taskIndex == MATH_INDEX || taskIndex == EXTERNAL_INDEX

    fun timeIndexFromConfig(config: AppBlockerWarningScreenConfig): Int =
        if (config.isDynamicIntervalSettingAllowed) CHOOSE_TIME_INDEX else FIXED_TIME_INDEX

    fun fromConfig(
        config: AppBlockerWarningScreenConfig,
        isOnEachOpenEnabled: Boolean
    ): WarningUnlockSelection {
        val selection = when {
            config.isProceedDisabled -> WarningUnlockSelection(NEVER_UNLOCK_INDEX, -1)
            config.isQrUnlockRequirementEnabled -> WarningUnlockSelection(EFFORT_INDEX, QR_INDEX)
            config.isTypingRequirementEnabled -> WarningUnlockSelection(EFFORT_INDEX, TYPING_INDEX)
            config.isIntentRequirementEnabled -> WarningUnlockSelection(EFFORT_INDEX, INTENT_INDEX)
            config.isNfcUnlockRequirementEnabled -> WarningUnlockSelection(EFFORT_INDEX, NFC_INDEX)
            config.isFriendUnlockRequirementEnabled -> WarningUnlockSelection(EFFORT_INDEX, FRIEND_INDEX)
            config.externalUnlockCondition != null -> WarningUnlockSelection(EFFORT_INDEX, EXTERNAL_INDEX)
            config.isAdaptiveMathRequirementEnabled -> WarningUnlockSelection(EFFORT_INDEX, MATH_INDEX)
            else -> WarningUnlockSelection(NO_EFFORT_INDEX, timeIndexFromConfig(config))
        }
        return if (isOnEachOpenEnabled && selection.challengeIndex == NO_EFFORT_INDEX) {
            selection.copy(secondaryIndex = FIXED_TIME_INDEX)
        } else {
            selection
        }
    }

    fun toFlags(challengeIndex: Int, secondaryIndex: Int, timeIndex: Int): WarningUnlockFlags {
        return when (challengeIndex) {
            NEVER_UNLOCK_INDEX -> WarningUnlockFlags(isProceedDisabled = true)
            EFFORT_INDEX -> {
                val flags = when (secondaryIndex) {
                    QR_INDEX -> WarningUnlockFlags(isQrUnlockRequirementEnabled = true)
                    TYPING_INDEX -> WarningUnlockFlags(isTypingRequirementEnabled = true)
                    INTENT_INDEX -> WarningUnlockFlags(isIntentRequirementEnabled = true)
                    NFC_INDEX -> WarningUnlockFlags(isNfcUnlockRequirementEnabled = true)
                    MATH_INDEX -> WarningUnlockFlags(isAdaptiveMathRequirementEnabled = true)
                    FRIEND_INDEX -> WarningUnlockFlags(isFriendUnlockRequirementEnabled = true)
                    else -> WarningUnlockFlags()
                }
                flags.copy(
                    isDynamicIntervalSettingAllowed = taskUsesTimeChoice(secondaryIndex) &&
                        timeIndex == CHOOSE_TIME_INDEX
                )
            }
            NO_EFFORT_INDEX -> WarningUnlockFlags(
                isDynamicIntervalSettingAllowed = secondaryIndex == CHOOSE_TIME_INDEX
            )
            else -> WarningUnlockFlags()
        }
    }
}

internal class WarningChoiceList(
    container: LinearLayout,
    options: List<WarningUnlockOption>,
    displayOrder: List<Int> = options.indices.toList(),
    private val onSelected: (Int) -> Unit
) {
    private val rows = mutableMapOf<Int, ItemWarningChoiceBinding>()

    var selectedIndex = -1
        private set

    init {
        val inflater = LayoutInflater.from(container.context)
        container.removeAllViews()
        displayOrder.forEach { index ->
            val option = options[index]
            val row = ItemWarningChoiceBinding.inflate(inflater, container, false)
            row.choiceTitle.text = option.title
            row.choiceSubtext.text = option.subtext
            row.recommendedBadge.isVisible = option.isRecommended
            row.root.setOnClickListener {
                if (selectedIndex == index) return@setOnClickListener
                select(index)
                onSelected(index)
            }
            container.addView(row.root)
            rows[index] = row
        }
    }

    fun select(index: Int) {
        selectedIndex = index
        rows.forEach { (rowIndex, row) ->
            row.root.isChecked = rowIndex == index
            row.choiceRadio.isChecked = rowIndex == index
        }
    }
}
