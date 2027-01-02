package neth.iecal.curbox.utils

import com.google.gson.Gson
import neth.iecal.curbox.blockers.uihider.script.InputKind
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.blockers.uihider.script.ScriptInput
import neth.iecal.curbox.blockers.uihider.script.inputs
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppBlockingType
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.AppUsageConfig
import neth.iecal.curbox.data.models.AutoDndGroup
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.data.models.KeywordBlocker
import neth.iecal.curbox.data.models.KeywordGroup
import neth.iecal.curbox.data.models.MAX_PICKED_UNLOCK_MINUTES
import neth.iecal.curbox.data.models.MindfulMessageConfig
import neth.iecal.curbox.data.models.ReelBlocker
import neth.iecal.curbox.data.models.ReelBlockerConfig
import neth.iecal.curbox.data.models.ReelTimeConfig
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.data.models.ScheduledNotificationsConfig
import neth.iecal.curbox.data.models.SipStretchConfig
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.data.models.UnlockTimeSource
import neth.iecal.curbox.data.models.unlockTimeSource
import neth.iecal.curbox.data.models.upgradeLegacyConfig
import neth.iecal.curbox.hardcoded.allScripts

/**
 * Decides whether a proposed settings value keeps every restriction at least as strong as
 * the current one. The settings change delay applies "same or stricter" changes right away
 * and holds everything else for the countdown.
 *
 * The comparison is deliberately conservative: whenever a change cannot be proven to be
 * same or stricter (unparseable config, incomparable blocking types, unknown fields), it is
 * treated as a reduction and delayed. A restriction that is currently switched off imposes
 * nothing, so any change to it passes.
 */
object RestrictionComparator {

    private val gson = Gson()

    /**
     * [isLocked] says whether the Commitment Lock app is locked. Leaving it out counts the lock
     * as on, so dropping "After I unlock" always waits.
     */
    fun isSameOrStricter(
        field: GatedSettingsField,
        current: Settings,
        proposed: Settings,
        isLocked: Boolean = true
    ): Boolean {
        return try {
            when (field) {
                GatedSettingsField.APP_GROUPS ->
                    appGroups(current.blockedAppGroups, proposed.blockedAppGroups)
                GatedSettingsField.AUTO_DND_GROUPS ->
                    autoDndGroups(current.autoDndGroups, proposed.autoDndGroups)
                GatedSettingsField.REEL_BLOCKER ->
                    reelBlocker(current.reelBlockerConfig, proposed.reelBlockerConfig)
                GatedSettingsField.KEYWORD_BLOCKER ->
                    keywordBlocker(current.keywordBlockerConfig, proposed.keywordBlockerConfig)
                GatedSettingsField.REEL_COUNTER ->
                    !current.isReelCounterOn || proposed.isReelCounterOn
                GatedSettingsField.GRAYSCALE_GROUPS ->
                    grayscaleGroups(current.grayscaleGroups, proposed.grayscaleGroups)
                GatedSettingsField.MINDFUL_MESSAGES ->
                    mindfulMessages(current.mindfulMessageConfig, proposed.mindfulMessageConfig)
                GatedSettingsField.SIP_STRETCH ->
                    sipStretch(current.sipStretchConfig, proposed.sipStretchConfig)
                GatedSettingsField.SCHEDULED_NOTIFICATIONS ->
                    scheduledNotifications(
                        current.scheduledNotificationsConfig,
                        proposed.scheduledNotificationsConfig
                    )
                GatedSettingsField.GHOST_APPS ->
                    current.ghostAppsConfig.ghostApps.containsAll(proposed.ghostAppsConfig.ghostApps)
                GatedSettingsField.UI_HIDER ->
                    uiHider(current.uiHiderConfig, proposed.uiHiderConfig)
                GatedSettingsField.APP_USAGE_TRACKING ->
                    !current.isAppUsageTrackingEnabled || proposed.isAppUsageTrackingEnabled
                // Accessibility is the default way to count, so only moving away from it waits.
                GatedSettingsField.APP_USAGE_SOURCE ->
                    current.useUsageStatsForAppUsage || !proposed.useUsageStatsForAppUsage
                GatedSettingsField.WEBSITE_USAGE_TRACKING ->
                    !current.isWebsiteUsageTrackingEnabled || proposed.isWebsiteUsageTrackingEnabled
                GatedSettingsField.LAUNCHER_SUSPENSION ->
                    !current.isLauncherSuspensionEnabled || proposed.isLauncherSuspensionEnabled
                GatedSettingsField.CHANGE_DELAY -> {
                    // While unlocked, "After I unlock" holds nothing, so dropping it is not weaker
                    val old = current.settingsChangeDelayConfig2
                    changeDelay(
                        old.copy(requireTamperProtectionOff = old.isHeldByLock(isLocked)),
                        proposed.settingsChangeDelayConfig2
                    )
                }
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Groups are separate rules, so one that gets stricter does not have to wait for another that
     * gets weaker. Returns [current] with only the stricter and new groups from [proposed] in it.
     */
    fun applyStricterGroups(field: GatedSettingsField, current: Settings, proposed: Settings): Settings {
        val merged = when (field) {
            GatedSettingsField.APP_GROUPS -> current.copy(
                blockedAppGroups = mergeStricter(
                    current.blockedAppGroups, proposed.blockedAppGroups, AppGroup::id, ::appGroups
                )
            )
            GatedSettingsField.AUTO_DND_GROUPS -> current.copy(
                autoDndGroups = mergeStricter(
                    current.autoDndGroups, proposed.autoDndGroups, AutoDndGroup::groupId, ::autoDndGroups
                )
            )
            GatedSettingsField.GRAYSCALE_GROUPS -> current.copy(
                grayscaleGroups = mergeStricter(
                    current.grayscaleGroups, proposed.grayscaleGroups, GrayscaleGroup::groupId, ::grayscaleGroups
                )
            )
            else -> return current
        }
        return if (isSameOrStricter(field, current, merged)) merged else current
    }

    private fun <T> mergeStricter(
        old: List<T>,
        new: List<T>,
        idOf: (T) -> String,
        sameOrStricter: (List<T>, List<T>) -> Boolean
    ): List<T> {
        val oldIds = old.map(idOf).toSet()
        val kept = old.mapNotNull { o ->
            val replacement = new.filter { idOf(it) == idOf(o) }
            val allowed = runCatching { sameOrStricter(listOf(o), replacement) }.getOrDefault(false)
            if (allowed) replacement.firstOrNull() else o
        }
        return kept + new.filter { idOf(it) !in oldIds }
    }

    fun changeDelay(old: SettingsChangeDelayConfig, new: SettingsChangeDelayConfig): Boolean {
        // Off or set to no wait means the timer holds nothing, so any change to it passes
        val timeOk = !old.isEnabled || old.delayMinutes <= 0 ||
            (new.isEnabled && new.delayMinutes >= old.delayMinutes)
        // Dropping "After I unlock" is a reduction of its own, so it has to wait too
        val lockOk = !old.requireTamperProtectionOff || new.requireTamperProtectionOff
        return timeOk && lockOk
    }

    fun appGroups(old: List<AppGroup>, new: List<AppGroup>): Boolean {
        return old.filter { it.isActive || it.temporarilyDisabledUntilMs > 0L }.all { o ->
            val n = new.find { it.id == o.id } ?: return@all false
            appGroup(o, n)
        }
    }

    private fun appGroup(o: AppGroup, n: AppGroup): Boolean {
        if (!temporaryDisableSameOrShorter(o.isActive, o.temporarilyDisabledUntilMs,
                n.isActive, n.temporarilyDisabledUntilMs)) return false
        if (!n.selectedPackages.containsAll(o.selectedPackages)) return false
        if (!n.selectedKeywords.toHashSet().containsAll(o.selectedKeywords)) return false
        // A list never changes once saved, so the same ID means the same websites.
        if (!n.websiteLists.map { it.id }.containsAll(o.websiteLists.map { it.id })) return false
        if (o.autoAddNewApps && !n.autoAddNewApps) return false
        if (!warningConfig(o.warningScreenConfig, n.warningScreenConfig)) return false
        val oldConfig = o.config ?: return false
        val newConfig = n.config ?: return false
        return appTimeCoverageSameOrWider(oldConfig.schedule, newConfig.schedule) &&
            usageLimitSameOrLower(oldConfig.usage, newConfig.usage) &&
            usageWindowsSameOrWider(oldConfig.schedule, newConfig.schedule, newConfig.usage)
    }

    fun keywordBlocker(old: KeywordBlocker, new: KeywordBlocker): Boolean {
        if (!old.isActive) return true
        if (!new.isActive) return false
        if (old.blockAllExceptSupported && !new.blockAllExceptSupported) return false
        return old.keywordGroups.filter { it.isActive || it.temporarilyDisabledUntilMs > 0L }.all { o ->
            val n = new.keywordGroups.find { it.id == o.id } ?: return@all false
            keywordGroup(o, n)
        }
    }

    private fun keywordGroup(o: KeywordGroup, n: KeywordGroup): Boolean {
        if (!temporaryDisableSameOrShorter(o.isActive, o.temporarilyDisabledUntilMs,
                n.isActive, n.temporarilyDisabledUntilMs)) return false
        if (!n.selectedKeywords.toHashSet().containsAll(o.selectedKeywords)) return false
        if (!warningConfig(o.warningScreenConfig, n.warningScreenConfig)) return false
        val oldConfig = o.config ?: return false
        val newConfig = n.config ?: return false
        return appTimeCoverageSameOrWider(oldConfig.schedule, newConfig.schedule) &&
            usageLimitSameOrLower(oldConfig.usage, newConfig.usage) &&
            usageWindowsSameOrWider(oldConfig.schedule, newConfig.schedule, newConfig.usage)
    }

    fun reelBlocker(old: ReelBlocker, new: ReelBlocker): Boolean {
        val o = old.upgradeLegacyConfig(gson)
        val n = new.upgradeLegacyConfig(gson)
        if (!o.isActive && o.temporarilyDisabledUntilMs == 0L) return true
        if (!temporaryDisableSameOrShorter(o.isActive, o.temporarilyDisabledUntilMs,
                n.isActive, n.temporarilyDisabledUntilMs)) return false
        if (!o.excludedPackages.containsAll(n.excludedPackages)) return false
        if (!o.allowInstagramReelsFromDmInbox && n.allowInstagramReelsFromDmInbox) return false
        if (!warningConfig(o.warningScreenConfig, n.warningScreenConfig)) return false
        val oldConfig = o.config ?: return false
        val newConfig = n.config ?: return false
        // Reel intervals are the hours the blocker is on, so a stricter schedule covers every old hour.
        return timeCoverageSameOrWider(
            oldFor = { day -> reelIntervalsFor(oldConfig.schedule, day) },
            newFor = { day -> reelIntervalsFor(newConfig.schedule, day) }
        ) && (0..6).all { day ->
            !hasActiveMinutes(oldConfig.schedule, day) || reelLimitsSameOrLower(oldConfig, newConfig, day)
        }
    }

    private fun reelIntervalsFor(schedule: ReelTimeConfig, day: Int): List<TimeInterval> =
        if (schedule.isEveryday) schedule.everydayIntervals else schedule.dailyIntervals[day].orEmpty()

    // An overnight interval from the day before also runs on this day, under this day's limits.
    private fun hasActiveMinutes(schedule: ReelTimeConfig, day: Int): Boolean =
        reelIntervalsFor(schedule, day).any { it.toMinuteRange().first != it.toMinuteRange().second } ||
            reelIntervalsFor(schedule, (day + 6) % 7).any { it.toMinuteRange().first > it.toMinuteRange().second }

    private fun reelLimitsSameOrLower(old: ReelBlockerConfig, new: ReelBlockerConfig, day: Int): Boolean {
        val oldUsage = old.usage.limitFor(day)
        val newUsage = new.usage.limitFor(day)
        val oldCount = old.reelCount.limitFor(day).toLong()
        val newCount = new.reelCount.limitFor(day).toLong()
        if (oldUsage < 0L || newUsage < 0L || oldCount < 0L || newCount < 0L) return false
        // With no limit set, every reel in the active hours is blocked.
        if (newUsage == 0L && newCount == 0L) return true
        if (oldUsage == 0L && oldCount == 0L) return false
        return optionalLimitSameOrLower(oldUsage, newUsage) && optionalLimitSameOrLower(oldCount, newCount)
    }

    // While the other limit is set, zero turns this one off.
    private fun optionalLimitSameOrLower(old: Long, new: Long): Boolean =
        old == 0L || new in 1..old

    fun grayscaleGroups(old: List<GrayscaleGroup>, new: List<GrayscaleGroup>): Boolean {
        return old.filter { it.isActive }.all { o ->
            val n = new.find { it.groupId == o.groupId } ?: return@all false
            n.isActive &&
                grayscaleAppCoverageSameOrWider(o, n) &&
                grayscaleTimeCoverageSameOrWider(o.timeConfig, n.timeConfig)
        }
    }

    // In "everywhere except" mode the packages are the apps that stay in color.
    private fun grayscaleAppCoverageSameOrWider(old: GrayscaleGroup, new: GrayscaleGroup): Boolean =
        when {
            !old.excludeSelectedApps && !new.excludeSelectedApps -> new.packages.containsAll(old.packages)
            old.excludeSelectedApps && new.excludeSelectedApps -> old.packages.containsAll(new.packages)
            !old.excludeSelectedApps -> old.packages.none { it in new.packages }
            // A list of apps can never cover every app on the phone.
            else -> false
        }

    private fun grayscaleTimeCoverageSameOrWider(old: AppTimeConfig, new: AppTimeConfig): Boolean {
        fun intervalsFor(config: AppTimeConfig, day: Int): List<TimeInterval> {
            val intervals = if (config.isEveryday) config.everydayIntervals
                else config.dailyIntervals[day].orEmpty()
            if (intervals.isEmpty()) return listOf(TimeInterval(0, 0, 24, 0))
            // Grayscale evaluates both halves of overnight intervals on the selected day.
            return intervals.flatMap { interval ->
                val (start, end) = interval.toMinuteRange()
                if (start > end) listOf(
                    interval.copy(endHour = 24, endMinute = 0),
                    interval.copy(startHour = 0, startMinute = 0)
                ) else listOf(interval)
            }
        }
        return timeCoverageSameOrWider(
            oldFor = { intervalsFor(old, it) },
            newFor = { intervalsFor(new, it) }
        )
    }

    fun autoDndGroups(old: List<AutoDndGroup>, new: List<AutoDndGroup>): Boolean {
        return old.filter { it.autoTurnOnDnd }.all { o ->
            val n = new.find { it.groupId == o.groupId } ?: return@all false
            (!o.autoTurnOnDnd || n.autoTurnOnDnd) &&
                appTimeCoverageSameOrWider(o.timeConfig, n.timeConfig)
        }
    }

    fun mindfulMessages(old: MindfulMessageConfig, new: MindfulMessageConfig): Boolean {
        if (!old.isActive) return true
        fun isVisible(config: MindfulMessageConfig) =
            (config.messages.isNotBlank() && config.textOpacity > 0) ||
                (config.pictures.isNotEmpty() && config.pictureOpacity > 0)
        return new.isActive && new.selectedApps.containsAll(old.selectedApps) &&
            (isVisible(new) || !isVisible(old))
    }

    fun sipStretch(old: SipStretchConfig, new: SipStretchConfig): Boolean {
        if (!old.isActive) return true
        return new.isActive &&
            new.selectedApps.containsAll(old.selectedApps) &&
            new.usageLimitMinutes <= old.usageLimitMinutes &&
            new.breakMinutes >= old.breakMinutes
    }

    /** Fewer delivery times, fewer allowed apps, and stricter priority rules hold notifications for longer. */
    fun scheduledNotifications(
        old: ScheduledNotificationsConfig,
        new: ScheduledNotificationsConfig
    ): Boolean {
        if (!old.isActive || old.deliveryMinutes.isEmpty()) return true
        return new.isActive &&
            new.deliveryMinutes.isNotEmpty() &&
            old.deliveryMinutes.containsAll(new.deliveryMinutes) &&
            old.allowedApps.containsAll(new.allowedApps) &&
            (old.allowPriorityConversations || !new.allowPriorityConversations)
    }

    fun uiHider(old: UiHiderConfig, new: UiHiderConfig): Boolean {
        if (!old.isActive) return true
        if (!new.isActive) return false
        return old.allScripts().filter { it.isEnabled }.all { o ->
            val n = new.allScripts().find { it.id == o.id } ?: return@all false
            n.isEnabled && n.packageName == o.packageName && n.source == o.source &&
                scriptInputs(o.source, old.inputValues[o.id].orEmpty(), new.inputValues[o.id].orEmpty())
        }
    }

    /**
     * Only the script knows what its variables do, so any change to one counts as weaker unless the
     * script says that more of it is stricter.
     */
    private fun scriptInputs(
        source: String,
        old: Map<String, List<String>>,
        new: Map<String, List<String>>
    ): Boolean {
        if (old == new) return true
        return Parser.parse(source).inputs().all { input ->
            val o = input.resolve(old[input.name])
            val n = input.resolve(new[input.name])
            o == n || (input.moreIsStricter && scriptInputSameOrMore(input, o, n))
        }
    }

    private fun scriptInputSameOrMore(input: ScriptInput, old: List<String>, new: List<String>): Boolean {
        return when (input.kind) {
            InputKind.APPS, InputKind.WORDS -> new.containsAll(old)
            InputKind.SCHEDULE -> {
                val o = ScriptInput.parseSchedule(old) ?: return false
                val n = ScriptInput.parseSchedule(new) ?: return false
                appTimeCoverageSameOrWider(o, n)
            }
            InputKind.NUMBER -> new.single().toInt() >= old.single().toInt()
            InputKind.TOGGLE -> new.single() == "true"
            InputKind.TIME, InputKind.CHOICE, InputKind.TEXT -> false
        }
    }

    private fun blockingSetting(type: AppBlockingType, oldJson: String, newJson: String): Boolean {
        if (oldJson == newJson) return true
        return when (type) {
            AppBlockingType.Usage -> {
                val o = parse<AppUsageConfig>(oldJson) ?: return false
                val n = parse<AppUsageConfig>(newJson) ?: return false
                usageLimitSameOrLower(o, n)
            }
            AppBlockingType.Timed -> {
                val o = parse<AppTimeConfig>(oldJson) ?: return false
                val n = parse<AppTimeConfig>(newJson) ?: return false
                appTimeCoverageSameOrWider(o, n)
            }
            // OnOpen has no comparable knobs; a changed config is treated as a reduction
            AppBlockingType.OnOpen -> false
        }
    }

    /**
     * The intervals are the times when the restriction is in force, so stricter means the new
     * intervals cover at least every minute the old ones did, on every day of the week.
     */
    private fun appTimeCoverageSameOrWider(old: AppTimeConfig, new: AppTimeConfig): Boolean {
        return timeCoverageSameOrWider(
            oldFor = { day -> if (old.isEveryday) old.everydayIntervals else old.dailyIntervals[day] ?: mutableListOf() },
            newFor = { day -> if (new.isEveryday) new.everydayIntervals else new.dailyIntervals[day] ?: mutableListOf() }
        )
    }

    private fun usageLimitSameOrLower(old: AppUsageConfig, new: AppUsageConfig): Boolean {
        val oldLimits =
            if (old.isDailyUniform) List(7) { old.uniformLimit } else old.dailyLimits.toList()
        val newLimits =
            if (new.isDailyUniform) List(7) { new.uniformLimit } else new.dailyLimits.toList()
        return oldLimits.size == 7 && newLimits.size == 7 &&
            newLimits.indices.all { newLimits[it] >= 0 && newLimits[it] <= oldLimits[it] }
    }

    private fun temporaryDisableSameOrShorter(
        oldActive: Boolean, oldUntil: Long, newActive: Boolean, newUntil: Long
    ): Boolean = if (newActive) newUntil == 0L
        else !oldActive && oldUntil > 0L && newUntil in 1..oldUntil

    private fun usageWindowsSameOrWider(old: AppTimeConfig, new: AppTimeConfig, usage: AppUsageConfig): Boolean {
        if (old == new) return true
        fun windowsFor(config: AppTimeConfig, day: Int): List<Pair<Int, Int>> {
            fun intervalsFor(index: Int) = if (config.isEveryday) config.everydayIntervals
                else config.dailyIntervals[index].orEmpty()
            return intervalsFor(day).map { it.toWindowRange() } +
                intervalsFor((day + 6) % 7)
                    .filter { it.toMinuteRange().first > it.toMinuteRange().second }
                    .map { it.toWindowRange().let { range -> range.first - 1440 to range.second - 1440 } }
        }
        // Usage resets at each interval start. Adjacent intervals cannot replace one window.
        return (0..6).all { day ->
            val limit = if (usage.isDailyUniform) usage.uniformLimit else usage.dailyLimits[day]
            if (limit <= 0L) return@all true
            val ranges = windowsFor(new, day).sortedBy { it.first }
            if (ranges.zipWithNext().any { (a, b) -> a.second > b.first }) return@all false
            windowsFor(old, day).all { range ->
                ranges.any { it.first <= range.first && it.second >= range.second }
            }
        }
    }

    private fun TimeInterval.toWindowRange(): Pair<Int, Int> {
        val range = toMinuteRange()
        return if (range.second < range.first) range.first to range.second + 1440 else range
    }

    private fun timeCoverageSameOrWider(
        oldFor: (Int) -> List<TimeInterval>,
        newFor: (Int) -> List<TimeInterval>
    ): Boolean {
        fun rangesFor(day: Int, intervalsFor: (Int) -> List<TimeInterval>): List<TimeInterval> {
            val today = intervalsFor(day)
            val previous = intervalsFor((day + 6) % 7)
            return today.flatMap { interval ->
                val range = interval.toMinuteRange()
                require(range.first in 0..1439 && range.second in 0..1440)
                if (range.first > range.second) listOf(interval.copy(endHour = 24, endMinute = 0))
                else listOf(interval)
            } + previous.filter { it.toMinuteRange().first > it.toMinuteRange().second }
                .map { it.copy(startHour = 0, startMinute = 0) }
        }
        return (0..6).all { day -> covers(rangesFor(day, newFor), rangesFor(day, oldFor)) }
    }

    /** True when the union of [covering] contains every minute of every interval in [covered]. */
    private fun covers(covering: List<TimeInterval>, covered: List<TimeInterval>): Boolean {
        val merged = mergeRanges(covering.map { it.toMinuteRange() })
        return covered.map { it.toMinuteRange() }
            .filter { it.first < it.second }
            .all { (start, end) -> merged.any { it.first <= start && end <= it.second } }
    }

    private fun TimeInterval.toMinuteRange(): Pair<Int, Int> =
        Pair(startHour * 60 + startMinute, endHour * 60 + endMinute)

    private fun mergeRanges(ranges: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val sorted = ranges.filter { it.first < it.second }.sortedBy { it.first }
        val merged = mutableListOf<Pair<Int, Int>>()
        for (range in sorted) {
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.second) {
                merged[merged.size - 1] = Pair(last.first, maxOf(last.second, range.second))
            } else {
                merged.add(range)
            }
        }
        return merged
    }

    fun warningConfig(o: AppBlockerWarningScreenConfig, n: AppBlockerWarningScreenConfig): Boolean {
        // Message wording never changes how strong the block is
        if (o.copy(message = listOf()) == n.copy(message = listOf())) return true

        // With no way to unlock, nothing else on the warning screen matters. Without "on each open"
        // the usage limit still gives free time before the block starts.
        if (n.isProceedDisabled || n.isWarningDialogHidden) return !o.isOnOpenConfig || n.isOnOpenConfig

        // "On each open" warns sooner, but one unlock then lasts until the user leaves the app.
        val onEachOpenOk = o.isOnOpenConfig == n.isOnOpenConfig
        // Websites use the unlock time even in an "on each open" group.
        // A code or tag that decides the time alone leaves the saved time unused.
        val isSavedTimeUsed = o.isOnOpenConfig || o.unlockTimeSource != UnlockTimeSource.KEY
        val unlockTimeOk = (!isSavedTimeUsed || n.timeInterval <= o.timeInterval) &&
            longestUnlockMs(n) <= longestUnlockMs(o)
        val neverUnlockedBefore = o.isProceedDisabled || o.isWarningDialogHidden
        val proceedDelayOk = n.proceedDelayInSecs >= o.proceedDelayInSecs
        val vibrateOk = !o.vibrateAndIncBrightness || n.vibrateAndIncBrightness
        val proceedLimitOk = when {
            o.proceedLimitEnabled && !n.proceedLimitEnabled -> false
            o.proceedLimitEnabled && n.proceedLimitEnabled ->
                n.allowedProceeds <= o.allowedProceeds && n.proceedsTimeWindowMn >= o.proceedsTimeWindowMn
            else -> true
        }
        // Every task has to be done, so more of them is stricter. Their order makes no difference.
        // Each old task needs a new one of its own that is at least as hard, since one task done
        // once cannot stand in for two.
        val tasksOk = everyOneMatched(o.unlockTasks, n.unlockTasks) { old, new -> taskOk(o, n, old, new) }
        val focusGoalOk = when {
            o.isFocusGoalRequirementEnabled && !n.isFocusGoalRequirementEnabled -> false
            o.isFocusGoalRequirementEnabled && n.isFocusGoalRequirementEnabled ->
                n.focusGoalGroupId == o.focusGoalGroupId &&
                    n.focusGoalRequiredMinutes.coerceAtLeast(1) >=
                    o.focusGoalRequiredMinutes.coerceAtLeast(1)
            else -> true
        }

        return !neverUnlockedBefore && onEachOpenOk && unlockTimeOk &&
            proceedDelayOk && vibrateOk && proceedLimitOk && tasksOk && focusGoalOk
    }

    /** [new] is the same task as [old] and asks for at least as much. */
    private fun taskOk(
        o: AppBlockerWarningScreenConfig,
        n: AppBlockerWarningScreenConfig,
        old: UnlockTaskSetup,
        new: UnlockTaskSetup
    ): Boolean = old.task == new.task && when (old.task) {
        UnlockTask.QR -> unlockKeysOk(o, n, old.qrKeys, new.qrKeys)
        UnlockTask.NFC -> unlockKeysOk(o, n, old.nfcKeys, new.nfcKeys)
        // Another key may belong to someone who says yes more easily, or to the user.
        UnlockTask.FRIEND -> new.friendUnlockKey == old.friendUnlockKey
        // Only a sentence that still has all of the old one in it is sure to take as much typing.
        UnlockTask.TYPING -> old.typingSentence in new.typingSentence
        UnlockTask.MATH ->
            new.adaptiveMathQuestionCount.coerceAtLeast(1) >= old.adaptiveMathQuestionCount.coerceAtLeast(1) &&
                new.adaptiveMathStartingLevel.coerceIn(1, 10) >= old.adaptiveMathStartingLevel.coerceIn(1, 10)
        UnlockTask.INTENT -> new.minIntentLength.coerceAtLeast(1) >= old.minIntentLength.coerceAtLeast(1)
        // Different providers or conditions cannot be compared for restriction strength.
        UnlockTask.EXTERNAL -> new.externalUnlockCondition == old.externalUnlockCondition
    }

    /**
     * True when every one of [old] can be paired with a different one of [new] that [fits] it. The
     * pairs are searched for, because the first fit is not always right: a short sentence taking
     * the new long one would leave nothing for the old long one.
     */
    private fun <T> everyOneMatched(old: List<T>, new: List<T>, fits: (T, T) -> Boolean): Boolean {
        val pairedWith = IntArray(new.size) { -1 }
        fun pair(oldIndex: Int, tried: BooleanArray): Boolean {
            for (newIndex in new.indices) {
                if (tried[newIndex] || !fits(old[oldIndex], new[newIndex])) continue
                tried[newIndex] = true
                val other = pairedWith[newIndex]
                if (other == -1 || pair(other, tried)) {
                    pairedWith[newIndex] = oldIndex
                    return true
                }
            }
            return false
        }
        return old.indices.all { pair(it, BooleanArray(new.size)) }
    }

    /** The longest unlock the warning screen can give. */
    private fun longestUnlockMs(config: AppBlockerWarningScreenConfig): Long = when (config.unlockTimeSource) {
        UnlockTimeSource.FRIEND -> FriendUnlock.MAX_UNLOCK_MS
        UnlockTimeSource.KEY -> {
            val task = config.unlockTasks.single()
            val keys = if (task.task == UnlockTask.QR) task.qrKeys else task.nfcKeys
            keys.values.maxOfOrNull {
                if (it == UNLOCK_TIME_ASKED) MAX_PICKED_UNLOCK_MINUTES * 60_000L else it
            } ?: 0L
        }
        UnlockTimeSource.WARNING ->
            if (config.isDynamicIntervalSettingAllowed) MAX_PICKED_UNLOCK_MINUTES * 60_000L else config.timeInterval
    }

    /**
     * Shared "unlock keys may only get stricter" rule for QR and NFC. Adding a new key/tag weakens
     * the block; a kept key may not unlock for longer than before, and a key that asks for the time
     * is only same-or-stricter when it still asks. In a stack the keys have no time of their own, so
     * a key that joins one is held to the time of the stack.
     */
    private fun unlockKeysOk(
        old: AppBlockerWarningScreenConfig,
        new: AppBlockerWarningScreenConfig,
        oldKeys: Map<String, Long>,
        newKeys: Map<String, Long>
    ): Boolean = newKeys.all { (key, ownDuration) ->
        val oldDuration = oldKeys[key] ?: return@all false
        if (old.unlockTimeSource != UnlockTimeSource.KEY) return@all true
        val duration = when {
            new.unlockTimeSource == UnlockTimeSource.KEY -> ownDuration
            new.unlockTimeSource == UnlockTimeSource.WARNING && new.isDynamicIntervalSettingAllowed -> UNLOCK_TIME_ASKED
            else -> longestUnlockMs(new)
        }
        if (oldDuration == UNLOCK_TIME_ASKED || duration == UNLOCK_TIME_ASKED) duration == oldDuration
        else duration <= oldDuration
    }

    private inline fun <reified T> parse(json: String): T? =
        runCatching { gson.fromJson(json, T::class.java) }.getOrNull()
}
