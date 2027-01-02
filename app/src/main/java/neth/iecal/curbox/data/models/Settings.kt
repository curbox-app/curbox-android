package neth.iecal.curbox.data.models

data class Settings(
    val externalUnlockConditions: List<ExternalUnlockCondition> = emptyList(),
    val blockedAppGroups: List<AppGroup> = listOf(),
    val manualFocusGroups: List<ManualFocusGroup> = listOf(),
    val autoDndGroups: List<AutoDndGroup> = listOf(),
    /**
     * Stores info about active manual focus mode.
     * Format Pair<GroupId?, system ms when it ends>.
     * Set group id as null when no active focus mode is running
     */
    val activeManualFocusGroupId: Pair<String?, Long> = Pair(null, 0),
    val activePomodoroState: PomodoroState = PomodoroState(),
    /** Keeps the end of the running focus session right when the phone's clock is moved. */
    val focusClock: FocusClock = FocusClock(),

    val reelBlockerConfig: ReelBlocker = ReelBlocker(),
    val keywordBlockerConfig: KeywordBlocker = KeywordBlocker(),
    val isReelCounterOn: Boolean = true,
    val grayscaleGroups: List<GrayscaleGroup> = listOf(),
    val ghostAppsConfig: GhostAppsConfig = GhostAppsConfig(),
    val isGhostAppsTipHidden: Boolean = false,
    val usageBackgroundArt: String = "",
    /** If the dot art may move. Null until the user picks, which leaves it to how fast the phone is. */
    val artAnimationsChoice: Boolean? = null,
    /** Id of the picked AppTheme. Empty until the user picks one, which means the default. */
    val appTheme: String = "",
    /** The Ask AI button of the Reducers screen, for people who would rather not see it. */
    val isAskAiHidden: Boolean = false,
    val usageTrackerIgnoredApps: List<String> = listOf(),
    val usageRecapConfig: UsageRecapConfig = UsageRecapConfig(),
    val nudgeConfig: NudgeConfig = NudgeConfig(),
    val isAppUsageTrackingEnabled: Boolean = true,
    /** Counts app time from the phone's usage records instead of accessibility, while usage access is on. */
    val useUsageStatsForAppUsage: Boolean = false,
    val wellbeingUsageImported: Boolean = false,
    /** Candidate gaps to check against the phone's app records before importing usage. */
    val missedUsageGaps: List<MissedUsageGap> = emptyList(),
    val isWebsiteUsageTrackingEnabled: Boolean = true,
    /** Blocked apps are also paused through Shizuku so the launcher greys them out. */
    val isLauncherSuspensionEnabled: Boolean = false,
    val mindfulMessageConfig: MindfulMessageConfig = MindfulMessageConfig(),
    val sipStretchConfig: SipStretchConfig = SipStretchConfig(),
    /** System ms when the running Sip & Stretch break ends. 0 when no break is running. */
    val sipStretchBreakEndsAtMs: Long = 0L,
    val scheduledNotificationsConfig: ScheduledNotificationsConfig = ScheduledNotificationsConfig(),
    val urgeSurfConfig: UrgeSurfConfig = UrgeSurfConfig(),
    val uiHiderConfig: UiHiderConfig = UiHiderConfig(),
    val reelCounterOverlayConfig: ReelCounterOverlayConfig = ReelCounterOverlayConfig(),
    val nextWebsiteRecheckTime: Long = 0L,
    val serviceProtectionConfig: ServiceProtectionConfig = ServiceProtectionConfig(),
    val settingsChangeDelayConfig2: SettingsChangeDelayConfig = SettingsChangeDelayConfig(),
    /** The old built in uninstall lock, kept under its old name so it loads. Null once undone. */
    val antiUninstallConfig2: OldUninstallLock? = null,
    /** The old lock was undone on update, so the user is asked once to set it up again. */
    val askToSetUpLockAgain: Boolean = false,
    /** Measures the settings change delay. */
    val waitClock: WaitClock = WaitClock()
)
