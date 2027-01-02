package neth.iecal.curbox.ui.fragments.main.share

import android.content.Context
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.FocusBlockMode
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.appGroupDetails
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.TaskChoice
import neth.iecal.curbox.utils.TimeTools

fun Context.sharedRuleKind(rule: SharedRule): String = getString(
    when {
        rule.appGroup != null && rule.isChange -> R.string.rule_import_kind_app_group_change
        rule.appGroup != null -> R.string.rule_import_kind_app_group
        rule.isChange -> R.string.rule_import_kind_focus_group_change
        else -> R.string.rule_import_kind_focus_group
    }
)

/** What the rule blocks and when, so it can be judged before it is added. */
fun Context.sharedRuleDetails(rule: SharedRule): String {
    rule.appGroup?.let { return appGroupDetails(it) + "\n" + appGroupLimit(it) }
    return rule.focusGroup?.let(::focusGroupDetails).orEmpty()
}

/** What the user still has to pick before the rule can be added, one line for each step. */
fun Context.sharedRuleSetupLines(rule: SharedRule): List<String> = rule.stepsToSetUp.map { task ->
    when (task) {
        UnlockTask.QR -> getString(R.string.rule_import_setup_qr)
        UnlockTask.NFC -> getString(R.string.rule_import_setup_nfc)
        UnlockTask.FRIEND -> getString(R.string.rule_import_setup_friend)
        UnlockTask.EXTERNAL -> getString(R.string.rule_import_setup_external)
        else -> getString(R.string.rule_import_setup_other, getString(TaskChoice.of(task).title))
    }
}

/** True when the warning screen of the rule has nothing that lets the user through. */
val SharedRule.cannotUnlock: Boolean
    get() = appGroup?.warningScreenConfig?.let { it.isProceedDisabled || it.isWarningDialogHidden } == true

private fun Context.appGroupLimit(group: AppGroup): String {
    val usage = group.config?.usage
    return when {
        group.warningScreenConfig.isOnOpenConfig -> getString(R.string.rule_import_limit_each_open)
        usage == null -> getString(R.string.rule_import_limit_whole_time)
        !usage.isDailyUniform -> getString(R.string.rule_import_limit_by_day)
        usage.uniformLimit > 0 -> getString(
            R.string.smart_group_rule_limit,
            TimeTools.formatDuration(usage.uniformLimit * 60_000L)
        )
        else -> getString(R.string.rule_import_limit_whole_time)
    }
}

private fun Context.focusGroupDetails(group: ManualFocusGroup): String {
    val parts = buildList {
        if (group.packages.isNotEmpty()) {
            add(resources.getQuantityString(R.plurals.focus_group_apps, group.packages.size, group.packages.size))
        }
        if (group.keywords.isNotEmpty()) {
            add(resources.getQuantityString(R.plurals.focus_group_websites, group.keywords.size, group.keywords.size))
        }
    }
    val items = when (parts.size) {
        0 -> null
        1 -> parts[0]
        else -> getString(R.string.focus_group_and, parts[0], parts[1])
    }
    val blocks = if (group.blockMode == FocusBlockMode.BLOCK_SELECTED) {
        items?.let { getString(R.string.focus_group_blocks, it) } ?: getString(R.string.focus_group_blocks_nothing)
    } else {
        items?.let { getString(R.string.focus_group_blocks_all_except, it) }
            ?: getString(R.string.focus_group_blocks_everything)
    }
    val exit = getString(if (group.exitable) R.string.focus_group_can_quit else R.string.focus_group_locked)
    return "$blocks\n$exit"
}
