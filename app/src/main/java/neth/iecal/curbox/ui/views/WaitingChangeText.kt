package neth.iecal.curbox.ui.views

import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.uihider.script.InputKind
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.blockers.uihider.script.ScriptInput
import neth.iecal.curbox.blockers.uihider.script.inputs
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.AppUsageConfig
import neth.iecal.curbox.data.models.AutoDndGroup
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.data.models.ReelBlocker
import neth.iecal.curbox.data.models.ReelBlockerConfig
import neth.iecal.curbox.data.models.ReelTimeConfig
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.data.models.UnlockTimeSource
import neth.iecal.curbox.data.models.WebsiteListRef
import neth.iecal.curbox.data.models.unlockTimeSource
import neth.iecal.curbox.data.models.upgradeLegacyConfig
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.TaskChoice
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.WayInChoice
import neth.iecal.curbox.utils.ListedGroup
import neth.iecal.curbox.utils.LiveAndRequested
import neth.iecal.curbox.utils.SettingsChangeDelayUtils
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.WaitingChange
import java.text.DateFormatSymbols
import java.util.Calendar

/** Puts a waiting change into words, one line for each thing that will be different. */
class WaitingChangeText(private val context: Context) {

    /** Everything that waits in [field], including rules that turn off or get deleted. */
    fun summary(field: GatedSettingsField, settings: LiveAndRequested): List<CharSequence> {
        val effect = settings.waitingChange(field)?.effect ?: return emptyList()
        return when (field) {
            GatedSettingsField.APP_GROUPS -> groups(settings.appGroups(), AppGroup::name, ::appGroup)
            GatedSettingsField.AUTO_DND_GROUPS -> groups(settings.autoDndGroups(), AutoDndGroup::groupName, ::autoDndGroup)
            GatedSettingsField.GRAYSCALE_GROUPS ->
                groups(settings.grayscaleGroups(), GrayscaleGroup::groupName, ::grayscaleGroup)
            else -> effectLine(effect) + details(field, settings)
        }
    }

    /** What changes in a single rule, apart from it turning off. Use [groupDetails] for groups. */
    fun details(field: GatedSettingsField, settings: LiveAndRequested): List<String> {
        val before = settings.live
        val after = settings.requested
        val lines = when (field) {
            GatedSettingsField.REEL_BLOCKER -> reelBlocker(before.reelBlockerConfig, after.reelBlockerConfig)
            GatedSettingsField.KEYWORD_BLOCKER -> buildList {
                addToggle(
                    R.string.block_all_browsers_except_supported_ones,
                    before.keywordBlockerConfig.run { isActive && blockAllExceptSupported },
                    after.keywordBlockerConfig.run { isActive && blockAllExceptSupported }
                )
            }
            GatedSettingsField.MINDFUL_MESSAGES -> buildList {
                addApps(before.mindfulMessageConfig.selectedApps, after.mindfulMessageConfig.selectedApps)
            }
            GatedSettingsField.SIP_STRETCH -> sipStretch(before, after)
            GatedSettingsField.SCHEDULED_NOTIFICATIONS -> scheduledNotifications(before, after)
            GatedSettingsField.GHOST_APPS -> buildList {
                addApps(before.ghostAppsConfig.ghostApps, after.ghostAppsConfig.ghostApps)
            }
            GatedSettingsField.UI_HIDER -> uiHider(before.uiHiderConfig, after.uiHiderConfig)
            GatedSettingsField.CHANGE_DELAY -> buildList {
                addValue(
                    R.string.waiting_looser_rules,
                    looserRulesStart(before, settings.isLocked),
                    looserRulesStart(after, settings.isLocked)
                )
            }
            GatedSettingsField.APP_GROUPS,
            GatedSettingsField.AUTO_DND_GROUPS,
            GatedSettingsField.GRAYSCALE_GROUPS,
            GatedSettingsField.REEL_COUNTER,
            GatedSettingsField.APP_USAGE_TRACKING,
            GatedSettingsField.APP_USAGE_SOURCE,
            GatedSettingsField.WEBSITE_USAGE_TRACKING,
            GatedSettingsField.LAUNCHER_SUSPENSION -> emptyList()
        }
        val isEdit = settings.waitingChange(field)?.effect == WaitingChange.Effect.EDIT
        return if (isEdit) lines.orSmallDetails() else lines
    }

    /** What changes in one listed group, apart from it turning off or getting deleted. */
    fun <T> groupDetails(item: ListedGroup<T>, describe: (T, T) -> List<String>): List<String> {
        val effect = item.waiting?.effect ?: return emptyList()
        val next = item.next ?: return emptyList()
        val lines = describe(item.group, next)
        return if (effect == WaitingChange.Effect.EDIT) lines.orSmallDetails() else lines
    }

    fun appGroup(before: AppGroup, after: AppGroup): List<String> = buildList {
        addValue(R.string.group_name, before.name, after.name)
        addApps(before.selectedPackages, after.selectedPackages)
        addNames(R.string.waiting_websites_removed, before.selectedKeywords - after.selectedKeywords.toSet())
        addNames(R.string.waiting_websites_added, after.selectedKeywords - before.selectedKeywords.toSet())
        addWebsiteLists(before.websiteLists, after.websiteLists)
        addToggle(R.string.waiting_auto_add, before.autoAddNewApps, after.autoAddNewApps)
        val oldConfig = before.config
        val newConfig = after.config
        if (oldConfig != null && newConfig != null) {
            addPerDay(R.string.active_hours, { hours(oldConfig.schedule, it) }, { hours(newConfig.schedule, it) })
            addPerDay(R.string.usage_limit_title, { usageLimit(oldConfig.usage, it) }, { usageLimit(newConfig.usage, it) })
        }
        addWarningScreen(before.warningScreenConfig, after.warningScreenConfig)
    }

    fun grayscaleGroup(before: GrayscaleGroup, after: GrayscaleGroup): List<String> = buildList {
        addValue(R.string.group_name, before.groupName, after.groupName)
        addToggle(R.string.grayscale_exclude_selected_title, before.excludeSelectedApps, after.excludeSelectedApps)
        if (before.excludeSelectedApps && after.excludeSelectedApps) {
            addExceptions(before.packages, after.packages)
        } else {
            addApps(before.packages, after.packages)
        }
        // Without any hours, a grayscale group works all day.
        addPerDay(
            R.string.active_hours,
            { hours(before.timeConfig, it, whenEmpty = R.string.schedule_mode_all_day) },
            { hours(after.timeConfig, it, whenEmpty = R.string.schedule_mode_all_day) }
        )
    }

    fun autoDndGroup(before: AutoDndGroup, after: AutoDndGroup): List<String> = buildList {
        addValue(R.string.group_name, before.groupName, after.groupName)
        addPerDay(R.string.active_hours, { hours(before.timeConfig, it) }, { hours(after.timeConfig, it) })
    }

    private fun <T> groups(
        items: List<ListedGroup<T>>,
        nameOf: (T) -> String,
        describe: (T, T) -> List<String>
    ): List<CharSequence> = items.flatMap { item ->
        val effect = item.waiting?.effect ?: return@flatMap emptyList()
        val name = buildSpannedString { bold { append(nameOf(item.group)) } }
        listOf(name) + effectLine(effect) + groupDetails(item, describe)
    }

    private fun effectLine(effect: WaitingChange.Effect): List<String> = when (effect) {
        WaitingChange.Effect.TURN_OFF -> listOf(context.getString(R.string.waiting_effect_turn_off))
        WaitingChange.Effect.DELETE -> listOf(context.getString(R.string.waiting_effect_delete))
        WaitingChange.Effect.EDIT -> emptyList()
    }

    private fun List<String>.orSmallDetails(): List<String> =
        ifEmpty { listOf(context.getString(R.string.waiting_small_details)) }

    private fun reelBlocker(old: ReelBlocker, new: ReelBlocker): List<String> = buildList {
        val before = old.upgradeLegacyConfig()
        val after = new.upgradeLegacyConfig()
        val oldConfig = before.config ?: ReelBlockerConfig()
        val newConfig = after.config ?: ReelBlockerConfig()
        addPerDay(R.string.active_hours, { hours(oldConfig.schedule, it) }, { hours(newConfig.schedule, it) })
        addPerDay(R.string.usage_limit_title, { reelUsageLimit(oldConfig, it) }, { reelUsageLimit(newConfig, it) })
        addPerDay(R.string.video_limit_title, { reelCountLimit(oldConfig, it) }, { reelCountLimit(newConfig, it) })
        addExceptions(before.excludedPackages, after.excludedPackages)
        addToggle(
            R.string.allow_instagram_reels_from_dm_inbox,
            before.allowInstagramReelsFromDmInbox,
            after.allowInstagramReelsFromDmInbox
        )
        addWarningScreen(before.warningScreenConfig, after.warningScreenConfig)
    }

    private fun sipStretch(before: Settings, after: Settings): List<String> = buildList {
        val old = before.sipStretchConfig
        val new = after.sipStretchConfig
        addApps(old.selectedApps, new.selectedApps)
        addValue(R.string.sip_stretch_usage_limit, minutes(old.usageLimitMinutes), minutes(new.usageLimitMinutes))
        addValue(R.string.sip_stretch_break_length, minutes(old.breakMinutes), minutes(new.breakMinutes))
    }

    private fun scheduledNotifications(before: Settings, after: Settings): List<String> = buildList {
        val old = before.scheduledNotificationsConfig
        val new = after.scheduledNotificationsConfig
        fun times(minutes: List<Int>) = minutes.sorted().map { time(it / 60, it % 60) }
        addNames(R.string.waiting_times_removed, times(old.deliveryMinutes - new.deliveryMinutes.toSet()))
        addNames(R.string.waiting_times_added, times(new.deliveryMinutes - old.deliveryMinutes.toSet()))
        addExceptions(old.allowedApps, new.allowedApps)
        addToggle(
            R.string.scheduled_notifications_allow_priority,
            old.allowPriorityConversations,
            new.allowPriorityConversations
        )
    }

    private fun uiHider(old: UiHiderConfig, new: UiHiderConfig): List<String> = buildList {
        fun nameOf(script: UiHiderScript) = script.label.ifBlank { appLabel(script.packageName) }
        val newScripts = new.allScripts().associateBy { it.id }
        val oldScripts = old.allScripts()
        oldScripts.forEach { before ->
            val after = newScripts[before.id]
            val line = when {
                after == before -> {
                    val picks = inputChanges(before.source, old.inputValues[before.id], new.inputValues[before.id])
                    picks.forEach { add(context.getString(R.string.waiting_script_line, nameOf(before), it)) }
                    return@forEach
                }
                after == null -> context.getString(R.string.waiting_effect_delete)
                before.isEnabled && !after.isEnabled -> context.getString(R.string.waiting_effect_turn_off)
                !before.isEnabled && after.isEnabled -> context.getString(R.string.waiting_effect_turn_on)
                else -> context.getString(R.string.waiting_script_edited)
            }
            add(context.getString(R.string.waiting_script_line, nameOf(before), line))
        }
        val oldIds = oldScripts.map { it.id }.toSet()
        addNames(R.string.waiting_scripts_added, newScripts.values.filter { it.id !in oldIds }.map(::nameOf))
    }

    private fun inputChanges(
        source: String,
        old: Map<String, List<String>>?,
        new: Map<String, List<String>>?
    ): List<String> {
        if (old.orEmpty() == new.orEmpty()) return emptyList()
        val inputs = runCatching { Parser.parse(source).inputs() }.getOrDefault(emptyList())
        return inputs.mapNotNull { input ->
            val before = scriptInput(input, input.resolve(old?.get(input.name)))
            val after = scriptInput(input, input.resolve(new?.get(input.name)))
            if (before == after) null
            else context.getString(R.string.waiting_value_change, input.label, before, after)
        }
    }

    /** What the user picked for a script's variable, short enough for one row. */
    fun scriptInput(input: ScriptInput, values: List<String>): String = when (input.kind) {
        InputKind.APPS -> names(values, ::appLabel)
        InputKind.WORDS -> names(values)
        InputKind.SCHEDULE -> ScriptInput.parseSchedule(values)?.let(::schedule).orEmpty()
        InputKind.TIME -> (ScriptInput.parseMinutes(values.single()) ?: 0).let { time(it / 60, it % 60) }
        InputKind.TOGGLE -> onOff(values.single() == "true")
        InputKind.NUMBER, InputKind.CHOICE, InputKind.TEXT ->
            values.single().ifBlank { context.getString(R.string.ui_hider_nothing_picked) }
    }

    /** Days with the same hours share one part, like "Mon, Tue: 9:00 to 17:00". */
    private fun schedule(config: AppTimeConfig): String {
        val dayNames = DateFormatSymbols.getInstance().shortWeekdays
        val daysByHours = (0..6).groupBy { hours(config, it) }
        daysByHours.keys.singleOrNull()?.let { return it }
        return daysByHours
            .filterValues { days -> days.any { !config.dailyIntervals[it].isNullOrEmpty() } }
            .map { (hours, days) ->
                context.getString(R.string.waiting_script_line, days.joinToString(", ") { dayNames[it + 1] }, hours)
            }
            .joinToString("\n")
    }

    private fun looserRulesStart(settings: Settings, isLocked: Boolean): String {
        val config = settings.settingsChangeDelayConfig2
        return when {
            config.isHeldByLock(isLocked) -> context.getString(R.string.tamper_loosen_unlock)
            config.isEnabled && config.delayMinutes > 0 -> context.getString(
                R.string.waiting_after_time,
                SettingsChangeDelayUtils.formatWait(config.delayMinutes * 60_000L)
            )
            else -> context.getString(R.string.tamper_loosen_now)
        }
    }

    private fun MutableList<String>.addWarningScreen(
        old: AppBlockerWarningScreenConfig,
        new: AppBlockerWarningScreenConfig
    ) {
        if (old == new) return
        val linesBefore = size
        addValue(R.string.waiting_way_in, wayIn(old), wayIn(new))
        addValue(R.string.warning_external_condition, externalConditions(old), externalConditions(new))
        addValue(R.string.warning_fixed_unlock_duration_input, unlockTime(old), unlockTime(new))
        addValue(
            R.string.warning_wait_before_unlock_input,
            context.getString(R.string.waiting_seconds, old.proceedDelayInSecs),
            context.getString(R.string.waiting_seconds, new.proceedDelayInSecs)
        )
        addToggle(R.string.warning_show_on_each_open, old.isOnOpenConfig, new.isOnOpenConfig)
        addValue(R.string.label_limit_unlock_frequency, unlockLimit(old), unlockLimit(new))
        addValue(R.string.label_focus_goal_unlock, focusGoal(old), focusGoal(new))
        taskPairs(old, new).forEach { (before, after) -> addTask(before, after) }
        addToggle(R.string.label_vibrate_brightness, old.vibrateAndIncBrightness, new.vibrateAndIncBrightness)
        if (size == linesBefore) add(context.getString(R.string.waiting_warning_screen))
    }

    /** Each task that stays, with itself after: the first math task with the first one, and so on. */
    private fun taskPairs(
        old: AppBlockerWarningScreenConfig,
        new: AppBlockerWarningScreenConfig
    ): List<Pair<UnlockTaskSetup, UnlockTaskSetup>> = old.unlockTasks.mapIndexedNotNull { index, before ->
        val copy = old.unlockTasks.take(index).count { it.task == before.task }
        new.unlockTasks.filter { it.task == before.task }.getOrNull(copy)?.let { before to it }
    }

    private fun MutableList<String>.addTask(before: UnlockTaskSetup, after: UnlockTaskSetup) {
        when (before.task) {
            UnlockTask.INTENT -> addValue(
                R.string.warning_intent_min_length_input, "${before.minIntentLength}", "${after.minIntentLength}"
            )
            UnlockTask.MATH -> {
                addValue(
                    R.string.warning_math_question_count_input,
                    "${before.adaptiveMathQuestionCount}", "${after.adaptiveMathQuestionCount}"
                )
                addValue(
                    R.string.warning_math_starting_level_input,
                    "${before.adaptiveMathStartingLevel}", "${after.adaptiveMathStartingLevel}"
                )
            }
            UnlockTask.QR -> addValue(R.string.label_configured_qr, "${before.qrKeys.size}", "${after.qrKeys.size}")
            UnlockTask.NFC -> addValue(R.string.label_configured_nfc, "${before.nfcKeys.size}", "${after.nfcKeys.size}")
            UnlockTask.FRIEND -> if (before.friendUnlockKey != after.friendUnlockKey) {
                add(context.getString(R.string.waiting_friend_changed))
            }
            UnlockTask.TYPING, UnlockTask.EXTERNAL -> Unit
        }
    }

    private fun externalConditions(config: AppBlockerWarningScreenConfig): String? =
        config.unlockTasks.mapNotNull { it.externalUnlockCondition?.label }.joinToString(", ").ifEmpty { null }

    private fun wayIn(config: AppBlockerWarningScreenConfig): String {
        val wayIn = WayInChoice.of(config)
        if (wayIn != WayInChoice.TASK) return context.getString(wayIn.title)
        return config.unlockTasks.joinToString(", ") { context.getString(TaskChoice.of(it.task).title) }
    }

    /** Null when the unlock time is not up to this setting, like with a code that has its own. */
    private fun unlockTime(config: AppBlockerWarningScreenConfig): String? = when {
        config.isProceedDisabled || config.isOnOpenConfig || config.unlockTimeSource != UnlockTimeSource.WARNING -> null
        config.isDynamicIntervalSettingAllowed -> context.getString(R.string.warning_option_choose_time)
        else -> TimeTools.formatTimeForWidget(config.timeInterval)
    }

    private fun unlockLimit(config: AppBlockerWarningScreenConfig): String =
        if (config.proceedLimitEnabled) {
            context.getString(
                R.string.waiting_unlock_limit, config.allowedProceeds, minutes(config.proceedsTimeWindowMn.toInt())
            )
        } else {
            onOff(false)
        }

    private fun focusGoal(config: AppBlockerWarningScreenConfig): String =
        if (config.isFocusGoalRequirementEnabled) minutes(config.focusGoalRequiredMinutes) else onOff(false)

    private fun usageLimit(config: AppUsageConfig, day: Int): String {
        val limit = if (config.isDailyUniform) config.uniformLimit else config.dailyLimits.getOrElse(day) { 0L }
        return if (limit <= 0L) context.getString(R.string.waiting_blocked) else minutes(limit.toInt())
    }

    private fun reelUsageLimit(config: ReelBlockerConfig, day: Int): String =
        reelLimit(config, day, config.usage.limitFor(day) > 0L) { minutes(config.usage.limitFor(day).toInt()) }

    private fun reelCountLimit(config: ReelBlockerConfig, day: Int): String =
        reelLimit(config, day, config.reelCount.limitFor(day) > 0) { "${config.reelCount.limitFor(day)}" }

    // Zero turns one reel limit off while the other one is set. With both at zero, every reel is blocked.
    private fun reelLimit(config: ReelBlockerConfig, day: Int, isSet: Boolean, value: () -> String): String = when {
        isSet -> value()
        config.usage.limitFor(day) <= 0L && config.reelCount.limitFor(day) <= 0 ->
            context.getString(R.string.waiting_blocked)
        else -> context.getString(R.string.waiting_no_limit)
    }

    private fun hours(config: AppTimeConfig, day: Int, @StringRes whenEmpty: Int = R.string.waiting_no_hours): String =
        hours(if (config.isEveryday) config.everydayIntervals else config.dailyIntervals[day].orEmpty(), whenEmpty)

    private fun hours(config: ReelTimeConfig, day: Int): String = hours(
        if (config.isEveryday) config.everydayIntervals else config.dailyIntervals[day].orEmpty(),
        R.string.waiting_no_hours
    )

    private fun hours(intervals: List<TimeInterval>, @StringRes whenEmpty: Int): String {
        if (intervals.isEmpty()) return context.getString(whenEmpty)
        return intervals.joinToString(", ") {
            if (it == TimeInterval(0, 0, 24, 0)) {
                context.getString(R.string.schedule_mode_all_day)
            } else {
                context.getString(
                    R.string.waiting_time_range, time(it.startHour, it.startMinute), time(it.endHour, it.endMinute)
                )
            }
        }
    }

    private fun time(hour: Int, minute: Int): String {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour % 24)
            set(Calendar.MINUTE, minute)
        }
        return DateFormat.getTimeFormat(context).format(calendar.time)
    }

    private fun minutes(minutes: Int): String =
        if (minutes <= 0) "0m" else TimeTools.formatTimeForWidget(minutes * 60_000L)

    private fun onOff(isOn: Boolean) = context.getString(if (isOn) R.string.waiting_on else R.string.waiting_off)

    /** Adds one line for every set of days that changes in the same way. */
    private fun MutableList<String>.addPerDay(
        @StringRes label: Int,
        before: (Int) -> String,
        after: (Int) -> String
    ) {
        val name = context.getString(label)
        val dayNames = DateFormatSymbols.getInstance().shortWeekdays
        (0..6).groupBy { before(it) to after(it) }
            .filterKeys { (old, new) -> old != new }
            .forEach { (values, days) ->
                val title = if (days.size == 7) name else context.getString(
                    R.string.waiting_label_on_days, name, days.joinToString(", ") { dayNames[it + 1] }
                )
                add(context.getString(R.string.waiting_value_change, title, values.first, values.second))
            }
    }

    /** Skipped when one side has no value, because another line already says why. */
    private fun MutableList<String>.addValue(@StringRes label: Int, before: String?, after: String?) {
        if (before == null || after == null || before == after) return
        add(context.getString(R.string.waiting_value_change, context.getString(label), before, after))
    }

    private fun MutableList<String>.addToggle(@StringRes label: Int, before: Boolean, after: Boolean) =
        addValue(label, onOff(before), onOff(after))

    private fun MutableList<String>.addApps(before: Collection<String>, after: Collection<String>) {
        addNames(R.string.waiting_apps_removed, before - after.toSet(), ::appLabel)
        addNames(R.string.waiting_apps_added, after - before.toSet(), ::appLabel)
    }

    private fun MutableList<String>.addExceptions(before: Collection<String>, after: Collection<String>) {
        addNames(R.string.waiting_exceptions_removed, before - after.toSet(), ::appLabel)
        addNames(R.string.waiting_exceptions_added, after - before.toSet(), ::appLabel)
    }

    // A list swapped for a new copy under the same name, like an updated pack, is one change.
    private fun MutableList<String>.addWebsiteLists(before: List<WebsiteListRef>, after: List<WebsiteListRef>) {
        val removed = (before - after.toSet()).map { it.name }
        val added = (after - before.toSet()).map { it.name }
        val changed = removed.filter { it in added }.distinct()
        addNames(R.string.waiting_website_lists_changed, changed)
        addNames(R.string.waiting_website_lists_removed, removed - changed.toSet())
        addNames(R.string.waiting_website_lists_added, added - changed.toSet())
    }

    private fun MutableList<String>.addNames(
        @StringRes label: Int,
        items: List<String>,
        nameOf: (String) -> String = { it }
    ) {
        if (items.isNotEmpty()) add(context.getString(label, names(items, nameOf)))
    }

    private fun names(items: List<String>, nameOf: (String) -> String = { it }): String {
        if (items.isEmpty()) return context.getString(R.string.ui_hider_nothing_picked)
        val shown = items.take(MAX_NAMES).joinToString(", ", transform = nameOf)
        val rest = items.size - MAX_NAMES
        return if (rest > 0) context.getString(R.string.waiting_and_more, shown, rest) else shown
    }

    private fun appLabel(packageName: String): String = try {
        val packageManager = context.packageManager
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (_: Exception) {
        packageName
    }

    private companion object {
        const val MAX_NAMES = 5
    }
}
