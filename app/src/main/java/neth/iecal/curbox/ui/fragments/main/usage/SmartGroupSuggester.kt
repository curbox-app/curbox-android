package neth.iecal.curbox.ui.fragments.main.usage

import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupConfig
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.AppUsageConfig
import neth.iecal.curbox.data.models.AutoDndGroup
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.data.models.hasWebsites
import neth.iecal.curbox.data.models.websiteCount
import neth.iecal.curbox.utils.CompiledKeywords
import neth.iecal.curbox.utils.KeywordMatcher
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

enum class SmartAppCategory { SOCIAL, VIDEO, GAME, NEWS, OTHER }

/** A daily limit in minutes. Weekends get their own value when the user's weekends look different. */
data class SmartLimit(val weekdayMinutes: Long, val weekendMinutes: Long) {
    val isSplit: Boolean get() = weekdayMinutes != weekendMinutes

    fun toUsageConfig(): AppUsageConfig = AppUsageConfig(
        isDailyUniform = !isSplit,
        uniformLimit = weekdayMinutes,
        // Index 0 is Sunday and 6 is Saturday.
        dailyLimits = LongArray(7) { if (it == 0 || it == 6) weekendMinutes else weekdayMinutes }
    )
}

data class SmartGroupSuggestion(
    val kind: Kind,
    val packages: List<String>,
    val websites: List<String>,
    /** Time on a normal day. For bedtime and mornings, only the time inside the window. */
    val typicalDailyMs: Long,
    /** How much time the rule should give back each day if the user keeps it. */
    val savedDailyMs: Long,
    val limit: SmartLimit? = null,
    val typicalWeekdayMs: Long = typicalDailyMs,
    val typicalWeekendMs: Long = typicalDailyMs,
    /** Bedtime and morning blocks run from [startHour] to [endHour], crossing midnight when needed. */
    val startHour: Int = 0,
    val endHour: Int = 24,
    val dailyOpens: Int = 0,
    val averageSessionMs: Long = 0L,
    /** Set when the suggestion changes a group the user already has instead of adding one. */
    val existingGroup: AppGroup? = null,
    val daysUnderLimit: Int = 0,
    val daysChecked: Int = 0,
    /** For [Kind.BATCH_NOTIFICATIONS]: minutes since midnight when held notifications arrive. */
    val deliveryMinutes: List<Int> = emptyList(),
    /** For [Kind.BATCH_NOTIFICATIONS]: apps that still notify right away. */
    val allowedApps: List<String> = emptyList(),
) {
    /** [isAppGroup] is false for kinds saved as another tool, like grayscale or Do Not Disturb. */
    enum class Kind(val isAppGroup: Boolean = true) {
        SOCIAL, VIDEO, GAMES, NEWS, WEBSITES, PAUSE, BEDTIME, MORNING,
        TIGHTEN, ADD_TO_LIMIT, ADD_TO_BLOCK, ADD_TO_PAUSE,
        GRAYSCALE(false), QUIET_NIGHTS(false), BATCH_NOTIFICATIONS(false)
    }

    /** Unique per suggestion, since several groups can each get a tighter limit. */
    val key: String get() = existingGroup?.let { "${kind.name}:${it.id}" } ?: kind.name

    /**
     * Makes the change to [group], the saved copy of [existingGroup]. A lower limit replaces
     * the old one. Every other change adds [packages] and [websites] to the group.
     */
    fun applyTo(group: AppGroup): AppGroup {
        if (kind == Kind.TIGHTEN) {
            val config = group.config ?: return group
            return group.copy(config = config.copy(usage = limit!!.toUsageConfig()))
        }
        return group.copy(
            selectedPackages = (group.selectedPackages + packages).distinct(),
            selectedKeywords = (group.selectedKeywords + websites).distinct()
        )
    }

    fun toAppGroup(name: String, messages: List<String>, nowMs: Long = System.currentTimeMillis()): AppGroup {
        val schedule = when (kind) {
            Kind.BEDTIME, Kind.MORNING -> windowSchedule()
            else -> AppTimeConfig.allDay()
        }
        val usage = limit?.toUsageConfig()
            ?: AppUsageConfig(isDailyUniform = true, uniformLimit = 0L, dailyLimits = LongArray(7))
        val warning = when (kind) {
            // Habit opens happen before any thought. A short wait, typing why you came, and
            // picking how long you need turn the automatic tap into a choice. The zero limit
            // all day asks on every open once the chosen time is up, even mid session.
            Kind.PAUSE -> AppBlockerWarningScreenConfig(
                message = messages,
                unlockTasks = listOf(
                    UnlockTaskSetup(UnlockTask.INTENT, minIntentLength = SmartGroupSuggester.PAUSE_MIN_INTENT_LENGTH)
                ),
                isDynamicIntervalSettingAllowed = true,
                proceedDelayInSecs = SmartGroupSuggester.PAUSE_DELAY_SECONDS
            )
            // Willpower is lowest when tired or just awake, and a quick unlock would turn into
            // the scrolling these blocks are meant to stop. The group can still be turned off.
            Kind.BEDTIME, Kind.MORNING -> AppBlockerWarningScreenConfig(
                message = messages,
                isProceedDisabled = true
            )
            else -> AppBlockerWarningScreenConfig(message = messages)
        }
        return AppGroup(
            id = UUID.randomUUID().toString(),
            name = name,
            selectedPackages = packages,
            selectedKeywords = websites,
            config = AppGroupConfig(schedule = schedule, usage = usage),
            isActive = true,
            warningScreenConfig = warning,
            autoAddCheckedUntilMs = nowMs
        )
    }

    fun toGrayscaleGroup(name: String): GrayscaleGroup = GrayscaleGroup(
        groupName = name,
        packages = packages.toHashSet(),
        timeConfig = AppTimeConfig.allDay()
    )

    fun toAutoDndGroup(name: String): AutoDndGroup = AutoDndGroup(
        groupName = name,
        timeConfig = windowSchedule()
    )

    private fun windowSchedule() = AppTimeConfig(
        isEveryday = true,
        everydayIntervals = if (startHour < endHour) {
            mutableListOf(TimeInterval(startHour, 0, endHour, 0))
        } else {
            mutableListOf(TimeInterval(startHour, 0, 24, 0), TimeInterval(0, 0, endHour, 0))
        }
    )
}

/**
 * Turns past usage into ready to use rules. Everything runs on the device. The rules
 * follow a few ideas from habit research:
 *
 * - Fit the habit. Apps opened again and again for a few seconds are a checking habit,
 *   so they get a pause before opening instead of a limit. Long sessions get a limit.
 * - Small steps. Limits start a little below a normal day, not the average, so one long
 *   day does not set the goal. Weekends get their own limit when they look different.
 * - Protect the edges of the day. The bedtime block follows the user's own sleep time and
 *   starts an hour early to wind down. Mornings get a block when the feed comes first.
 *   Both stay closed until they end, with no way to unlock for a few minutes.
 * - Build on success. A limit the user kept almost every day gets a slightly lower next step.
 * - Grow what works. A new habit that looks like one the user already limits joins that
 *   group, so one rule covers it instead of a second one next to it.
 * - Make it less rewarding. Gray screens take the color out of feeds without blocking them.
 * - Fewer pulls back. Silence at night and notifications in a few batches during the day
 *   cut the moments that pull the user back to the phone.
 */
object SmartGroupSuggester {

    data class AppInput(
        val packageName: String,
        /** Time per day, in the same order as the days passed to [suggest]. */
        val dailyTime: LongArray,
        val sessions: Int,
        val hourlyUsage: LongArray,
        val category: SmartAppCategory,
    ) {
        val totalTime: Long get() = dailyTime.sum()
    }

    const val MIN_DAYS = 3
    const val PAUSE_DELAY_SECONDS = 10
    const val PAUSE_MIN_INTENT_LENGTH = 3
    const val TIGHTEN_DAYS = 7

    /**
     * What the user already has, so no suggestion repeats it. [limited] holds apps and
     * websites with a daily limit, [paused] holds apps that ask before each open, and
     * [blockedHours] holds the hours of the day already fully blocked by a time window.
     * [limitedSites] are the websites of limited groups as typed and imported, since one
     * entry like "reddit" covers many domains. [editable] holds the groups that new apps can join.
     */
    data class ExistingRules(
        val limited: Set<String>,
        val paused: Set<String>,
        val blockedHours: Set<Int>,
        val hasGrayscale: Boolean,
        val hasAutoDnd: Boolean,
        val hasScheduledNotifications: Boolean,
        val editable: List<EditableGroup> = emptyList(),
        val limitedSites: List<CompiledKeywords> = emptyList(),
    )

    /**
     * A group that is on and can take more apps. For [Role.LIMIT], [dailyUsage] is the group's
     * usage on each day passed to [suggest] and [categories] are the kinds of apps in it.
     */
    class EditableGroup(
        val group: AppGroup,
        val role: Role,
        val dailyUsage: LongArray = LongArray(0),
        val categories: Set<SmartAppCategory> = emptySet(),
    ) {
        enum class Role { LIMIT, PAUSE, WINDOW }
    }

    /** Sorts the user's app groups by what they do. */
    fun existingRules(
        groups: List<AppGroup>,
        hasGrayscale: Boolean,
        hasAutoDnd: Boolean,
        hasScheduledNotifications: Boolean,
        usageOf: (AppGroup) -> LongArray,
        categoryOf: (String) -> SmartAppCategory?,
        websitesOf: (AppGroup) -> CompiledKeywords = { KeywordMatcher.compileKeywords(it.selectedKeywords) },
    ): ExistingRules {
        val limited = mutableSetOf<String>()
        val paused = mutableSetOf<String>()
        val blockedHours = mutableSetOf<Int>()
        val editable = mutableListOf<EditableGroup>()
        val limitedSites = mutableListOf<CompiledKeywords>()
        groups.forEach { group ->
            val config = group.config
            val packages = group.selectedPackages.map(String::trim)
            val targets = packages + group.selectedKeywords.map(String::lowercase)
            // A zero limit all day shows the warning on every open, like a pause. Pause
            // groups from smart groups look like this so the user can pick how long to stay.
            val isAllDayBlock = config != null && isZeroLimit(config.usage) && isAllDay(config.schedule)
            val role = when {
                group.warningScreenConfig.isOnOpenConfig || isAllDayBlock -> EditableGroup.Role.PAUSE
                config != null && isTimeWindowBlock(config) -> EditableGroup.Role.WINDOW
                else -> EditableGroup.Role.LIMIT
            }
            when (role) {
                EditableGroup.Role.PAUSE -> paused += targets
                EditableGroup.Role.WINDOW -> blockedHours += coveredHours(config!!.schedule)
                EditableGroup.Role.LIMIT -> Unit
            }
            // Apps that are stopped on every open need no daily limit on top.
            if (role == EditableGroup.Role.LIMIT || isAllDayBlock) {
                limited += targets
                if (group.hasWebsites) limitedSites += websitesOf(group)
            }
            // Adding to a group that is off or paused for now would change nothing.
            if (config == null || !group.isActive || group.temporarilyDisabledUntilMs > 0L) return@forEach
            when (role) {
                EditableGroup.Role.LIMIT -> if (isAllDay(config.schedule) && hasLimitEveryDay(config.usage)) {
                    editable += EditableGroup(group, role, usageOf(group), packages.mapNotNull(categoryOf).toSet())
                }
                // A group that never unlocks is a full block, far more than a pause.
                EditableGroup.Role.PAUSE ->
                    if (packages.isNotEmpty() && !group.warningScreenConfig.isProceedDisabled) {
                        editable += EditableGroup(group, role)
                    }
                EditableGroup.Role.WINDOW -> editable += EditableGroup(group, role)
            }
        }
        return ExistingRules(
            limited, paused, blockedHours, hasGrayscale, hasAutoDnd, hasScheduledNotifications, editable,
            limitedSites
        )
    }

    fun isAllDay(schedule: AppTimeConfig): Boolean =
        schedule.isEveryday && schedule.everydayIntervals == listOf(TimeInterval(0, 0, 24, 0))

    // A day with a zero limit blocks the apps all day, which is far more than one small step.
    private fun hasLimitEveryDay(usage: AppUsageConfig): Boolean =
        if (usage.isDailyUniform) usage.uniformLimit > 0L else usage.dailyLimits.all { it > 0L }

    private fun limitMinutes(usage: AppUsageConfig, date: LocalDate): Long =
        if (usage.isDailyUniform) usage.uniformLimit
        // Index 0 is Sunday, and DayOfWeek counts Monday as 1 and Sunday as 7.
        else usage.dailyLimits.getOrElse(date.dayOfWeek.value % 7) { 0L }

    // A zero limit on part of the day, like a bedtime or work hours block. It is not a
    // daily limit, so the apps in it can still get one.
    private fun isTimeWindowBlock(config: AppGroupConfig): Boolean =
        isZeroLimit(config.usage) && coveredHours(config.schedule).size < 24

    private fun isZeroLimit(usage: AppUsageConfig): Boolean =
        if (usage.isDailyUniform) usage.uniformLimit == 0L else usage.dailyLimits.all { it == 0L }

    private fun coveredHours(schedule: AppTimeConfig): Set<Int> {
        val intervals = if (schedule.isEveryday) schedule.everydayIntervals
        else schedule.dailyIntervals.values.flatten()
        return intervals.flatMap { interval ->
            val start = interval.startHour * 60 + interval.startMinute
            val end = interval.endHour * 60 + interval.endMinute
            (0 until 24).filter { hour ->
                val hourStart = hour * 60
                val hourEnd = hourStart + 60
                if (start <= end) hourStart < end && hourEnd > start
                else hourEnd > start || hourStart < end
            }
        }.toSet()
    }

    private const val MINUTE_MS = 60_000L

    private const val MIN_APP_DAILY_MS = 3 * MINUTE_MS
    private const val MIN_GROUP_DAILY_MS = 15 * MINUTE_MS
    private const val MIN_WEBSITE_DAILY_MS = 5 * MINUTE_MS
    private const val MAX_WEBSITES = 10

    // Checking habit: many opens that each last only a short time.
    private const val PAUSE_MIN_DAILY_OPENS = 15
    private const val PAUSE_MAX_SESSION_MS = 3 * MINUTE_MS
    private const val PAUSE_MIN_APP_DAILY_MS = 5 * MINUTE_MS
    private const val PAUSE_MIN_GROUP_DAILY_OPENS = 20
    // Apps outside the known distracting kinds need a stronger signal, since they may be tools.
    private const val PAUSE_OTHER_MIN_DAILY_OPENS = 20
    private const val PAUSE_OTHER_MIN_DAILY_MS = 20 * MINUTE_MS

    // Limits drop by about a quarter of a normal day, but never by less than ten minutes
    // or more than an hour, so a heavy user still gets a step they can keep.
    private const val LIMIT_CUT_SHARE = 0.25
    private const val MIN_CUT_MS = 10 * MINUTE_MS
    private const val MAX_CUT_MS = 60 * MINUTE_MS
    private const val LIMIT_STEP_MINUTES = 5L
    private const val MIN_LIMIT_MINUTES = 10L

    private const val SPLIT_MIN_DIFFERENCE_MS = 15 * MINUTE_MS
    private const val SPLIT_MIN_DIFFERENCE_SHARE = 0.3

    private const val SLEEP_HOURS = 7
    private const val DEFAULT_BEDTIME_HOUR = 23
    private const val DEFAULT_WAKE_HOUR = 6
    private const val EARLIEST_BEDTIME_HOUR = 21
    private const val LATEST_BEDTIME_HOUR = 1
    private const val EARLIEST_WAKE_HOUR = 5
    private const val LATEST_WAKE_HOUR = 9
    private const val MIN_LATE_APP_DAILY_MS = 2 * MINUTE_MS
    private const val MIN_LATE_GROUP_DAILY_MS = 10 * MINUTE_MS
    private const val MIN_MORNING_DAILY_MS = 5 * MINUTE_MS

    private const val TIGHTEN_SHARE = 0.85

    private val GRAYSCALE_CATEGORIES = setOf(SmartAppCategory.SOCIAL, SmartAppCategory.VIDEO, SmartAppCategory.GAME)
    private const val MIN_GRAYSCALE_DAILY_MS = 30 * MINUTE_MS
    private const val MIN_QUIET_NIGHT_DAILY_MS = 5 * MINUTE_MS
    private const val MIN_BATCH_DAILY_OPENS = 60
    private const val FIRST_DELIVERY_AFTER_WAKE_HOURS = 2
    private val LATER_DELIVERY_HOURS = listOf(13, 18)
    // Batching saves no fixed amount of time, so it ranks as if it saved this much.
    private const val BATCH_PRIORITY_MS = 15 * MINUTE_MS
    private const val MIN_TIGHTEN_USAGE_MS = 5 * MINUTE_MS

    private val categoryKinds = listOf(
        SmartAppCategory.SOCIAL to SmartGroupSuggestion.Kind.SOCIAL,
        SmartAppCategory.VIDEO to SmartGroupSuggestion.Kind.VIDEO,
        SmartAppCategory.GAME to SmartGroupSuggestion.Kind.GAMES,
        SmartAppCategory.NEWS to SmartGroupSuggestion.Kind.NEWS,
    )

    /**
     * [apps] and [websiteDaily] hold usage for each of [days]. [allHourlyUsage] covers every
     * app, including ones that are never limited, and is used to find when the user sleeps.
     * Nothing in [existing] is suggested again.
     * [allDailyOpens] counts opens of every app on a normal day. [instantApps] are installed
     * chat and call apps that should keep notifying right away.
     * Results are sorted with the rules that help most first.
     */
    fun suggest(
        apps: List<AppInput>,
        websiteDaily: Map<String, LongArray>,
        days: List<LocalDate>,
        allHourlyUsage: LongArray,
        allDailyOpens: Int,
        existing: ExistingRules,
        instantApps: List<String>,
    ): List<SmartGroupSuggestion> {
        if (days.size < MIN_DAYS) return emptyList()
        val dayCount = days.size
        fun daily(total: Long) = total / dayCount

        val suggestions = mutableListOf<SmartGroupSuggestion>()
        val distracting = mutableListOf<AppInput>()

        val limitGroups = existing.editable.filter { it.role == EditableGroup.Role.LIMIT }
        val additions = linkedMapOf<String, Addition>()
        for ((category, kind) in categoryKinds) {
            val members = apps.filter {
                it.category == category && daily(it.totalTime) >= MIN_APP_DAILY_MS
            }
            distracting += members
            val free = members.filter { it.packageName !in existing.limited }
            val newGroup = limitSuggestion(kind, free, days)
            // The most focused group with apps of the same kind is the natural home.
            val target = limitGroups.filter { category in it.categories }.minByOrNull { it.categories.size }
            if (target == null || free.isEmpty()) {
                newGroup?.let(suggestions::add)
                continue
            }
            additions.getOrPut(target.group.id) { Addition(target) }.apply {
                this.apps += free
                newGroup?.let(fallbacks::add)
            }
        }

        val freeSites = freeWebsites(websiteDaily, days) { domain ->
            domain in existing.limited ||
                existing.limitedSites.any { KeywordMatcher.matchesPatterns(it, domain) }
        }
        val siteTarget = limitGroups.filter { it.group.hasWebsites }
            .maxByOrNull { it.group.websiteCount }
        if (siteTarget == null || freeSites.isEmpty()) {
            websiteSuggestion(freeSites, days)?.let(suggestions::add)
        } else {
            additions.getOrPut(siteTarget.group.id) { Addition(siteTarget) }.apply {
                websites += freeSites
                websiteSuggestion(freeSites, days)?.let(fallbacks::add)
            }
        }

        // A change the group cannot take in one small step stays a group of its own.
        additions.values.forEach { addition ->
            addToLimitSuggestion(addition, days)?.let(suggestions::add) ?: suggestions.addAll(addition.fallbacks)
        }

        val checked = apps.filter { isCheckingHabit(it, dayCount) }
        val pauseTarget = existing.editable.filter { it.role == EditableGroup.Role.PAUSE }
            .maxByOrNull { it.group.selectedPackages.size }
        pauseSuggestion(checked.filter { it.packageName !in existing.paused }, dayCount, pauseTarget?.group)
            ?.let(suggestions::add)

        val (bedHour, wakeHour) = sleepWindow(allHourlyUsage)
        // Only known distracting kinds. Other apps may be tools, like a bank or a taxi app, and
        // these blocks cannot be unlocked when one is needed.
        // Wider blocks go first, and each app joins only one of them.
        val claimed = mutableSetOf<String>()
        existing.editable.filter { it.role == EditableGroup.Role.WINDOW }
            .sortedByDescending { coveredHours(it.group.config!!.schedule).size }
            .forEach { target ->
                addToBlockSuggestion(target.group, distracting.filter { it.packageName !in claimed }, dayCount)
                    ?.let {
                        claimed += it.packages
                        suggestions += it
                    }
            }
        // Any block already in these hours counts, even if its times differ a little. A
        // working bedtime block also moves the quiet hours, so exact matches would miss it.
        if (hoursBetween(bedHour, wakeHour).none { it in existing.blockedHours }) {
            windowSuggestion(SmartGroupSuggestion.Kind.BEDTIME, distracting, dayCount, bedHour, wakeHour)
                ?.let(suggestions::add)
        }
        if (wakeHour !in existing.blockedHours) {
            windowSuggestion(SmartGroupSuggestion.Kind.MORNING, distracting, dayCount, wakeHour, wakeHour + 1)
                ?.let(suggestions::add)
        }

        if (!existing.hasGrayscale) {
            grayscaleSuggestion(apps, dayCount)?.let(suggestions::add)
        }
        if (!existing.hasAutoDnd) {
            quietNightsSuggestion(allHourlyUsage, dayCount, bedHour, wakeHour)?.let(suggestions::add)
        }
        if (!existing.hasScheduledNotifications && allDailyOpens >= MIN_BATCH_DAILY_OPENS) {
            suggestions += SmartGroupSuggestion(
                kind = SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS,
                packages = emptyList(),
                websites = emptyList(),
                typicalDailyMs = 0L,
                savedDailyMs = 0L,
                dailyOpens = allDailyOpens,
                deliveryMinutes = (listOf(wakeHour + FIRST_DELIVERY_AFTER_WAKE_HOURS) + LATER_DELIVERY_HOURS)
                    .distinct().sorted().map { it * 60 },
                allowedApps = instantApps
            )
        }

        return suggestions.sortedByDescending(::priority)
    }

    /**
     * Suggests a lower limit for a group the user already keeps. [dailyUsage] is the group's
     * usage on each of the last few days, and [limitMinutes] is its current daily limit.
     */
    fun tightenSuggestion(group: AppGroup, limitMinutes: Long, dailyUsage: List<Long>): SmartGroupSuggestion? {
        if (dailyUsage.size < MIN_DAYS || limitMinutes <= MIN_LIMIT_MINUTES) return null
        val limitMs = limitMinutes * MINUTE_MS
        val daysUnder = dailyUsage.count { it <= limitMs }
        // One slip a week still counts as keeping it.
        val allowedMisses = dailyUsage.size / TIGHTEN_DAYS
        if (dailyUsage.size - daysUnder > allowedMisses) return null
        val typical = median(dailyUsage)
        if (typical < MIN_TIGHTEN_USAGE_MS) return null

        val newLimit = roundDownToStep((limitMinutes * TIGHTEN_SHARE).toLong())
            .coerceAtLeast(MIN_LIMIT_MINUTES)
        // A normal day must sit above the new limit. Otherwise the step changes nothing, and
        // right after it is saved the older, lower usage days would suggest another one.
        if (newLimit >= limitMinutes || typical <= newLimit * MINUTE_MS) return null
        return SmartGroupSuggestion(
            kind = SmartGroupSuggestion.Kind.TIGHTEN,
            packages = group.selectedPackages,
            websites = group.selectedKeywords,
            typicalDailyMs = typical,
            savedDailyMs = (typical - newLimit * MINUTE_MS).coerceAtLeast(0L),
            limit = SmartLimit(newLimit, newLimit),
            existingGroup = group,
            daysUnderLimit = daysUnder,
            daysChecked = dailyUsage.size
        )
    }

    // Rules that do not cut a fixed amount of time rank by a share of the time they touch.
    private fun priority(suggestion: SmartGroupSuggestion): Long = when (suggestion.kind) {
        SmartGroupSuggestion.Kind.PAUSE, SmartGroupSuggestion.Kind.ADD_TO_PAUSE -> suggestion.typicalDailyMs / 3
        SmartGroupSuggestion.Kind.GRAYSCALE -> suggestion.typicalDailyMs / 4
        SmartGroupSuggestion.Kind.QUIET_NIGHTS -> suggestion.typicalDailyMs / 2
        SmartGroupSuggestion.Kind.BATCH_NOTIFICATIONS -> BATCH_PRIORITY_MS
        else -> suggestion.savedDailyMs
    }

    // Apps that already have a limit are kept here, since gray works alongside a limit.
    private fun grayscaleSuggestion(apps: List<AppInput>, dayCount: Int): SmartGroupSuggestion? {
        val members = apps.filter {
            it.category in GRAYSCALE_CATEGORIES && it.totalTime / dayCount >= MIN_APP_DAILY_MS
        }
        val dailyAverage = members.sumOf { it.totalTime } / dayCount
        if (members.isEmpty() || dailyAverage < MIN_GRAYSCALE_DAILY_MS) return null
        return SmartGroupSuggestion(
            kind = SmartGroupSuggestion.Kind.GRAYSCALE,
            packages = members.sortedByDescending { it.totalTime }.map { it.packageName },
            websites = emptyList(),
            typicalDailyMs = dailyAverage,
            savedDailyMs = 0L
        )
    }

    private fun quietNightsSuggestion(
        allHourlyUsage: LongArray,
        dayCount: Int,
        bedHour: Int,
        wakeHour: Int,
    ): SmartGroupSuggestion? {
        val nightly = hoursBetween(bedHour, wakeHour).sumOf { allHourlyUsage[it] } / dayCount
        if (nightly < MIN_QUIET_NIGHT_DAILY_MS) return null
        return SmartGroupSuggestion(
            kind = SmartGroupSuggestion.Kind.QUIET_NIGHTS,
            packages = emptyList(),
            websites = emptyList(),
            typicalDailyMs = nightly,
            savedDailyMs = 0L,
            startHour = bedHour,
            endHour = wakeHour
        )
    }

    private fun isCheckingHabit(app: AppInput, dayCount: Int): Boolean {
        if (app.sessions <= 0) return false
        val dailyOpens = app.sessions / dayCount
        val dailyTime = app.totalTime / dayCount
        if (app.category == SmartAppCategory.OTHER) {
            return dailyOpens >= PAUSE_OTHER_MIN_DAILY_OPENS && dailyTime >= PAUSE_OTHER_MIN_DAILY_MS
        }
        return dailyOpens >= PAUSE_MIN_DAILY_OPENS &&
            dailyTime >= PAUSE_MIN_APP_DAILY_MS &&
            app.totalTime / app.sessions <= PAUSE_MAX_SESSION_MS
    }

    private fun limitSuggestion(
        kind: SmartGroupSuggestion.Kind,
        members: List<AppInput>,
        days: List<LocalDate>,
    ): SmartGroupSuggestion? {
        if (members.isEmpty()) return null
        val perDay = LongArray(days.size) { day -> members.sumOf { it.dailyTime[day] } }
        val packages = members.sortedByDescending { it.totalTime }.map { it.packageName }
        return planLimit(kind, packages, emptyList(), perDay, days)
    }

    private fun freeWebsites(
        websiteDaily: Map<String, LongArray>,
        days: List<LocalDate>,
        isLimited: (String) -> Boolean,
    ): List<Pair<String, LongArray>> = websiteDaily.entries
        .filter { (domain, perDay) ->
            !isLimited(domain) && perDay.sum() / days.size >= MIN_WEBSITE_DAILY_MS
        }
        .sortedByDescending { it.value.sum() }
        .take(MAX_WEBSITES)
        .map { it.key to it.value }

    private fun websiteSuggestion(top: List<Pair<String, LongArray>>, days: List<LocalDate>): SmartGroupSuggestion? {
        if (top.isEmpty()) return null
        val perDay = LongArray(days.size) { day -> top.sumOf { it.second[day] } }
        return planLimit(SmartGroupSuggestion.Kind.WEBSITES, emptyList(), top.map { it.first }, perDay, days)
    }

    /** Apps and websites waiting to join [target], and the new groups to suggest if they cannot. */
    private class Addition(val target: EditableGroup) {
        val apps = mutableListOf<AppInput>()
        val websites = mutableListOf<Pair<String, LongArray>>()
        val fallbacks = mutableListOf<SmartGroupSuggestion>()
    }

    /**
     * Adds apps to a group with a shared limit. The extra time pushes the group over its
     * limit, so this works like a lower limit. It is skipped when that step is bigger than
     * the one a new limit would take, since a sudden big drop is hard to keep.
     */
    private fun addToLimitSuggestion(addition: Addition, days: List<LocalDate>): SmartGroupSuggestion? {
        val target = addition.target
        val usage = target.group.config?.usage ?: return null
        val added = days.indices.map { day ->
            addition.apps.sumOf { it.dailyTime[day] } + addition.websites.sumOf { it.second[day] }
        }
        val before = days.indices.map { target.dailyUsage.getOrElse(it) { 0L } }
        val limits = days.map { limitMinutes(usage, it) * MINUTE_MS }
        // Only time over the limit that the new apps cause. Days the group already went over do not count.
        val cut = days.indices.map { day ->
            (before[day] + added[day] - limits[day]).coerceAtLeast(0L) - (before[day] - limits[day]).coerceAtLeast(0L)
        }
        val typicalCombined = median(days.indices.map { before[it] + added[it] })
        val maxStep = (typicalCombined * LIMIT_CUT_SHARE).toLong().coerceIn(MIN_CUT_MS, MAX_CUT_MS)
        val saved = median(cut)
        if (saved > maxStep) return null
        return SmartGroupSuggestion(
            kind = SmartGroupSuggestion.Kind.ADD_TO_LIMIT,
            packages = addition.apps.sortedByDescending { it.totalTime }.map { it.packageName },
            websites = addition.websites.map { it.first },
            typicalDailyMs = median(added),
            savedDailyMs = saved,
            existingGroup = target.group
        )
    }

    /** Adds apps the user still uses while a time block is on, so the block covers them too. */
    private fun addToBlockSuggestion(group: AppGroup, apps: List<AppInput>, dayCount: Int): SmartGroupSuggestion? {
        val hours = coveredHours(group.config?.schedule ?: return null)
        val inGroup = group.selectedPackages.map(String::trim).toSet()
        val usageByApp = apps
            .filter { it.packageName !in inGroup }
            .associate { app -> app.packageName to hours.sumOf { app.hourlyUsage[it] } }
            .filterValues { it > 0 && it / dayCount >= MIN_LATE_APP_DAILY_MS }
        val dailyAverage = usageByApp.values.sum() / dayCount
        if (usageByApp.isEmpty() || dailyAverage < MIN_MORNING_DAILY_MS) return null
        return SmartGroupSuggestion(
            kind = SmartGroupSuggestion.Kind.ADD_TO_BLOCK,
            packages = usageByApp.entries.sortedByDescending { it.value }.map { it.key },
            websites = emptyList(),
            typicalDailyMs = dailyAverage,
            savedDailyMs = dailyAverage,
            existingGroup = group
        )
    }

    /** Returns null when the group takes too little time for a limit to matter. */
    private fun planLimit(
        kind: SmartGroupSuggestion.Kind,
        packages: List<String>,
        websites: List<String>,
        perDay: LongArray,
        days: List<LocalDate>,
    ): SmartGroupSuggestion? {
        val typical = median(perDay.toList())
        if (typical < MIN_GROUP_DAILY_MS) return null

        val weekend = days.indices.filter { isWeekend(days[it]) }.map { perDay[it] }
        val weekday = days.indices.filterNot { isWeekend(days[it]) }.map { perDay[it] }
        var typicalWeekday = typical
        var typicalWeekend = typical
        if (weekend.isNotEmpty() && weekday.size >= 2) {
            val weekdayMedian = median(weekday)
            val weekendMedian = median(weekend)
            val difference = kotlin.math.abs(weekdayMedian - weekendMedian)
            val larger = maxOf(weekdayMedian, weekendMedian)
            if (difference >= SPLIT_MIN_DIFFERENCE_MS && difference >= larger * SPLIT_MIN_DIFFERENCE_SHARE) {
                typicalWeekday = weekdayMedian
                typicalWeekend = weekendMedian
            }
        }

        val limit = SmartLimit(stepDownMinutes(typicalWeekday), stepDownMinutes(typicalWeekend))
        val savedWeekday = (typicalWeekday - limit.weekdayMinutes * MINUTE_MS).coerceAtLeast(0L)
        val savedWeekend = (typicalWeekend - limit.weekendMinutes * MINUTE_MS).coerceAtLeast(0L)
        return SmartGroupSuggestion(
            kind = kind,
            packages = packages,
            websites = websites,
            typicalDailyMs = typical,
            savedDailyMs = (savedWeekday * 5 + savedWeekend * 2) / 7,
            limit = limit,
            typicalWeekdayMs = typicalWeekday,
            typicalWeekendMs = typicalWeekend
        )
    }

    /** With a [target], the apps join that pause group, so even one checking habit is enough. */
    private fun pauseSuggestion(members: List<AppInput>, dayCount: Int, target: AppGroup?): SmartGroupSuggestion? {
        val sessions = members.sumOf { it.sessions }
        val dailyOpens = sessions / dayCount
        if (members.isEmpty()) return null
        if (target == null && dailyOpens < PAUSE_MIN_GROUP_DAILY_OPENS) return null
        val total = members.sumOf { it.totalTime }
        return SmartGroupSuggestion(
            kind = if (target == null) SmartGroupSuggestion.Kind.PAUSE else SmartGroupSuggestion.Kind.ADD_TO_PAUSE,
            existingGroup = target,
            packages = members.sortedByDescending { it.sessions }.map { it.packageName },
            websites = emptyList(),
            typicalDailyMs = total / dayCount,
            savedDailyMs = 0L,
            dailyOpens = dailyOpens,
            averageSessionMs = total / sessions
        )
    }

    // Time in these windows costs more than the same time at noon: late use pushes sleep
    // back, and the first hour of the day sets its tone. So these get a full block, even
    // for apps that already have a daily limit.
    private fun windowSuggestion(
        kind: SmartGroupSuggestion.Kind,
        apps: List<AppInput>,
        dayCount: Int,
        startHour: Int,
        endHour: Int,
    ): SmartGroupSuggestion? {
        val hours = hoursBetween(startHour, endHour)
        val minAppDaily = if (kind == SmartGroupSuggestion.Kind.BEDTIME) MIN_LATE_APP_DAILY_MS else 0L
        val minGroupDaily =
            if (kind == SmartGroupSuggestion.Kind.BEDTIME) MIN_LATE_GROUP_DAILY_MS else MIN_MORNING_DAILY_MS
        val usageByApp = apps
            .associate { app -> app.packageName to hours.sumOf { app.hourlyUsage[it] } }
            .filterValues { it > 0 && it / dayCount >= minAppDaily }
        val dailyAverage = usageByApp.values.sum() / dayCount
        if (usageByApp.isEmpty() || dailyAverage < minGroupDaily) return null
        return SmartGroupSuggestion(
            kind = kind,
            packages = usageByApp.entries.sortedByDescending { it.value }.map { it.key },
            websites = emptyList(),
            typicalDailyMs = dailyAverage,
            savedDailyMs = dailyAverage,
            startHour = startHour,
            endHour = endHour % 24
        )
    }

    /**
     * Finds the quietest [SLEEP_HOURS] stretch of phone use and returns a bedtime one hour
     * before it starts and the hour it ends. Falls back to 23 and 6 when the quiet stretch
     * is not at night, such as for shift workers.
     */
    fun sleepWindow(allHourlyUsage: LongArray): Pair<Int, Int> {
        if (allHourlyUsage.sum() == 0L) return DEFAULT_BEDTIME_HOUR to DEFAULT_WAKE_HOUR
        val quietStart = (0 until 24).minByOrNull { start ->
            (0 until SLEEP_HOURS).sumOf { allHourlyUsage[(start + it) % 24] }
        } ?: return DEFAULT_BEDTIME_HOUR to DEFAULT_WAKE_HOUR
        // Counted from noon so the night hours sort in order: 21 is 9 and 1 is 13.
        fun fromNoon(hour: Int) = (hour + 12) % 24
        if (fromNoon(quietStart) !in fromNoon(EARLIEST_BEDTIME_HOUR)..fromNoon(4)) {
            return DEFAULT_BEDTIME_HOUR to DEFAULT_WAKE_HOUR
        }
        val bedFromNoon = fromNoon((quietStart + 23) % 24)
            .coerceIn(fromNoon(EARLIEST_BEDTIME_HOUR), fromNoon(LATEST_BEDTIME_HOUR))
        val wake = ((quietStart + SLEEP_HOURS) % 24).coerceIn(EARLIEST_WAKE_HOUR, LATEST_WAKE_HOUR)
        return (bedFromNoon + 12) % 24 to wake
    }

    private fun hoursBetween(startHour: Int, endHour: Int): List<Int> {
        val length = ((endHour - startHour) % 24 + 24) % 24
        return (0 until length).map { (startHour + it) % 24 }
    }

    private fun stepDownMinutes(typicalMs: Long): Long {
        val cut = (typicalMs * LIMIT_CUT_SHARE).toLong().coerceIn(MIN_CUT_MS, MAX_CUT_MS)
        return roundDownToStep((typicalMs - cut) / MINUTE_MS).coerceAtLeast(MIN_LIMIT_MINUTES)
    }

    private fun roundDownToStep(minutes: Long): Long = minutes / LIMIT_STEP_MINUTES * LIMIT_STEP_MINUTES

    private fun isWeekend(date: LocalDate) =
        date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY

    private fun median(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    }
}
