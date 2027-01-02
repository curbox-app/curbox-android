package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.ExternalUnlockCondition
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.datastore.core.DataMigration
import androidx.datastore.core.MultiProcessDataStoreFactory
import androidx.datastore.core.Serializer
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.FocusClock
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.GhostAppsConfig
import neth.iecal.curbox.data.models.MissedUsageGap
import neth.iecal.curbox.data.models.KeywordBlocker
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.PendingSettingsChange
import neth.iecal.curbox.data.models.PomodoroPhase
import neth.iecal.curbox.data.models.PomodoroState
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.data.models.SettingsChangeDelayPrefs
import neth.iecal.curbox.data.models.holdsWeakerChanges
import neth.iecal.curbox.data.models.upgradeLegacyAppGroupConfigs
import neth.iecal.curbox.data.models.keywordGroupsAsAppGroups
import neth.iecal.curbox.data.models.moveKeywordGroupsIntoAppGroups
import neth.iecal.curbox.data.models.upgradeLegacyConfig
import neth.iecal.curbox.hardcoded.normalized
import neth.iecal.curbox.receivers.FocusAlarmReceiver
import neth.iecal.curbox.services.TemporaryGroupDisableJob
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.lang.reflect.Type
import kotlin.jvm.java

class GsonSerializer<T>(
    private val gson: Gson,
    private val type: Type,
    override val defaultValue: T
) : Serializer<T> {

    // Streamed both ways: with a long website list, holding the whole file as one string
    // needs several times its size in memory at once.
    override suspend fun readFrom(input: InputStream): T {
        return try {
            gson.fromJson<T>(InputStreamReader(input, Charsets.UTF_8), type)
                ?: throw IOException("Settings file is empty or null")
        } catch (e: JsonParseException) {
            // A failed read must block updates, not replace the saved settings with defaults.
            throw IOException("Unable to read settings", e)
        }
    }

    override suspend fun writeTo(t: T, output: OutputStream) {
        // DataStore closes the stream, so the writer is only flushed.
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        gson.toJson(t, writer)
        writer.flush()
    }
}

private class ScheduledUsageConfigMigration(
    private val gson: Gson
) : DataMigration<Settings> {
    override suspend fun shouldMigrate(currentData: Settings): Boolean {
        if (currentData.blockedAppGroups.any { it.config == null }) return true
        if (currentData.keywordBlockerConfig.keywordGroups.isNotEmpty()) return true
        return currentData.settingsChangeDelayConfig2.pendingChanges.any {
            pendingChangeNeedsMigration(it)
        }
    }

    override suspend fun migrate(currentData: Settings): Settings {
        // Website groups now live with the app groups, including in a waiting app group change.
        val movedWebsiteGroups = currentData.keywordBlockerConfig.keywordGroupsAsAppGroups(gson)
        val upgradedPending = currentData.settingsChangeDelayConfig2.pendingChanges.map { change ->
            when (change.field) {
                GatedSettingsField.APP_GROUPS.name -> {
                    val groups = parseAppGroups(change.newValueJson) ?: return@map change
                    val ids = groups.map(AppGroup::id).toSet()
                    change.copy(
                        newValueJson = gson.toJson(
                            groups.upgradeLegacyAppGroupConfigs(gson) +
                                movedWebsiteGroups.filter { it.id !in ids }
                        )
                    )
                }
                GatedSettingsField.KEYWORD_BLOCKER.name -> {
                    // A waiting edit to an old website group is dropped. Its current, stricter
                    // version has already moved to the app groups.
                    val config = parseKeywordBlocker(change.newValueJson) ?: return@map change
                    change.copy(newValueJson = gson.toJson(config.copy(keywordGroups = emptyList())))
                }
                else -> change
            }
        }
        return currentData.copy(
            blockedAppGroups = currentData.blockedAppGroups.upgradeLegacyAppGroupConfigs(gson),
            settingsChangeDelayConfig2 = currentData.settingsChangeDelayConfig2.copy(
                pendingChanges = upgradedPending
            )
        ).moveKeywordGroupsIntoAppGroups(gson)
    }

    override suspend fun cleanUp() = Unit

    private fun pendingChangeNeedsMigration(change: PendingSettingsChange): Boolean =
        when (change.field) {
            GatedSettingsField.APP_GROUPS.name ->
                parseAppGroups(change.newValueJson)?.any { it.config == null } == true
            GatedSettingsField.KEYWORD_BLOCKER.name ->
                parseKeywordBlocker(change.newValueJson)
                    ?.keywordGroups
                    ?.isNotEmpty() == true
            else -> false
        }

    private fun parseAppGroups(json: String): List<AppGroup>? = runCatching {
        gson.fromJson<List<AppGroup>>(json, object : TypeToken<List<AppGroup>>() {}.type)
    }.getOrNull()

    private fun parseKeywordBlocker(json: String): KeywordBlocker? = runCatching {
        gson.fromJson(json, KeywordBlocker::class.java)
    }.getOrNull()
}

/** Moves websites imported before lists existed out of settings, see [WebsiteLists]. */
private class WebsiteListMigration(
    private val context: Context,
    private val gson: Gson
) : DataMigration<Settings> {
    override suspend fun shouldMigrate(currentData: Settings): Boolean =
        currentData.blockedAppGroups.any(::hasTooManyTyped) ||
            currentData.settingsChangeDelayConfig2.pendingChanges.any { change ->
                change.field == GatedSettingsField.APP_GROUPS.name &&
                    parseAppGroups(change.newValueJson)?.any(::hasTooManyTyped) == true
            }

    override suspend fun migrate(currentData: Settings): Settings {
        val pending = currentData.settingsChangeDelayConfig2.pendingChanges.map { change ->
            if (change.field != GatedSettingsField.APP_GROUPS.name) return@map change
            val groups = parseAppGroups(change.newValueJson) ?: return@map change
            change.copy(newValueJson = gson.toJson(groups.map(::moveToList)))
        }
        return currentData.copy(
            blockedAppGroups = currentData.blockedAppGroups.map(::moveToList),
            settingsChangeDelayConfig2 = currentData.settingsChangeDelayConfig2.copy(
                pendingChanges = pending
            )
        )
    }

    override suspend fun cleanUp() = Unit

    private fun hasTooManyTyped(group: AppGroup): Boolean =
        group.selectedKeywords.size > WebsiteLists.MAX_TYPED_ENTRIES

    // A list that fails to save stays in settings, where it still works.
    private fun moveToList(group: AppGroup): AppGroup = try {
        WebsiteLists.moveLargeTypedList(context, group)
    } catch (e: IOException) {
        CrashLogger(context).logNonFatalError(e)
        group
    }

    private fun parseAppGroups(json: String): List<AppGroup>? = runCatching {
        gson.fromJson<List<AppGroup>>(json, object : TypeToken<List<AppGroup>>() {}.type)
    }.getOrNull()
}

/**
 * Versions up to 7 had an uninstall lock built into Curbox, which is gone now. When it was on, the
 * lock, the settings change delay and "After I unlock" are all turned off, every waiting change is
 * made due so the next check applies it, and the user is asked to set things up again. Someone who
 * only used the delay keeps it as it was.
 */
private class OldUninstallLockMigration(private val context: Context) : DataMigration<Settings> {
    override suspend fun shouldMigrate(currentData: Settings): Boolean =
        currentData.antiUninstallConfig2 != null

    override suspend fun migrate(currentData: Settings): Settings {
        // The admin can outlive the lock, for example when the user granted it but never finished
        // turning the lock on, so give it back either way.
        ServiceProtectionManager.releaseOldLock(context)
        if (currentData.antiUninstallConfig2?.isEnabled != true) {
            return currentData.copy(antiUninstallConfig2 = null)
        }
        val delayConfig = currentData.settingsChangeDelayConfig2
        return currentData.copy(
            antiUninstallConfig2 = null,
            askToSetUpLockAgain = true,
            settingsChangeDelayConfig2 = delayConfig.copy(
                isEnabled = false,
                requireTamperProtectionOff = false,
                pendingChanges = delayConfig.pendingChanges.map { it.copy(appliesAtMs = 0L) }
            )
        )
    }

    override suspend fun cleanUp() = Unit
}

class DataStoreManager(private val context: Context) {
    private val gson = Gson()

    companion object {
        private const val WAIT_CLOCK_SAVE_MS = 5 * 60_000L

        @Volatile
        private var INSTANCE: androidx.datastore.core.DataStore<Settings>? = null

        fun getSettingsDataStore(context: Context, gson: Gson): androidx.datastore.core.DataStore<Settings> {
            // Double checked locking: the inner re-check is essential. Without it,
            // two threads racing the first access each build a DataStore for the
            // same file, which crashes with "There are multiple DataStores active
            // for the same file". This is easy to hit on a cold start (e.g. right
            // after a reinstall) when several coroutines touch settings at once.
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: MultiProcessDataStoreFactory.create(
                    serializer = GsonSerializer(
                        gson = gson,
                        type = Settings::class.java,
                        defaultValue = Settings()
                    ),
                    migrations = listOf(
                        ScheduledUsageConfigMigration(gson),
                        WebsiteListMigration(context.applicationContext, gson),
                        OldUninstallLockMigration(context.applicationContext)
                    ),
                    produceFile = { File(context.applicationContext.filesDir, "datastore/settings.json") }
                ).also { INSTANCE = it }
            }
        }
    }

    private val settingsDataStore = getSettingsDataStore(context, gson)

    val settings = settingsDataStore.data

    /**
     * The values the user has requested, including changes still waiting for their deadline.
     * Settings editors should use this flow; blockers must keep using [settings].
     */
    val settingsForEditing = settings.map(::overlayPendingChanges).flowOn(Dispatchers.Default)

    /** For screens that show what works right now together with what is still waiting. */
    val liveAndRequested = settings
        .map {
            LiveAndRequested(
                live = it,
                requested = overlayPendingChanges(it),
                isLocked = AntiUninstallBridge.isLocked(context)
            )
        }
        .flowOn(Dispatchers.Default)

    /** Deletes imported website lists that no group uses, now or in a waiting change. */
    suspend fun deleteUnusedWebsiteLists() = withContext(Dispatchers.IO) {
        val current = settings.first()
        val used = (current.blockedAppGroups + overlayPendingChanges(current).blockedAppGroups)
            .flatMap { it.websiteLists }
            .mapTo(mutableSetOf()) { it.id }
        WebsiteLists.deleteUnused(context, used)
    }

    suspend fun restoreSettingsDuringOnboarding(backup: Settings) {
        OnboardingState.restore(context) {
            val restored = SettingsBackupCodec.forDevice(
                backup,
                supportsUiHider = neth.iecal.curbox.BuildConfig.SUPPORTS_UI_HIDER,
                supportsGrayscale = neth.iecal.curbox.BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS
            )
            settingsDataStore.updateData { restored }
        }
        schedulePendingChanges()
        restoreDueTemporaryAppGroups()
    }

    suspend fun registerExternalUnlockCondition(condition: ExternalUnlockCondition) {
        settingsDataStore.updateData { current ->
            val existing = current.externalUnlockConditions.find {
                it.packageName == condition.packageName && it.id == condition.id
            }
            require(existing == null || existing == condition) { "Condition ids are immutable" }
            require(existing != null || current.externalUnlockConditions.count {
                it.packageName == condition.packageName
            } < 50) { "Too many conditions" }
            if (existing != null) current else current.copy(
                externalUnlockConditions = current.externalUnlockConditions + condition
            )
        }
    }

    suspend fun removeExternalUnlockCondition(packageName: String, id: String) {
        settingsDataStore.updateData { current ->
            current.copy(externalUnlockConditions = current.externalUnlockConditions.filterNot {
                it.packageName == packageName && it.id == id
            })
        }
    }

    suspend fun updateAppGroups(newGroups: List<AppGroup>) {
        updateGated(GatedSettingsField.APP_GROUPS) { newGroups }
    }

    /** Only touches this group, so changes that wait for other groups are kept. */
    suspend fun setAppGroupActive(groupId: String, isActive: Boolean) {
        updateGated(GatedSettingsField.APP_GROUPS) { settings ->
            settings.blockedAppGroups.map {
                if (it.id == groupId) it.copy(isActive = isActive, temporarilyDisabledUntilMs = 0L) else it
            }
        }
    }

    suspend fun undoWaitingAppGroup(groupId: String) {
        val live = settings.first().blockedAppGroups
        updateGated(GatedSettingsField.APP_GROUPS) {
            it.blockedAppGroups.withLiveGroup(live, groupId, AppGroup::id)
        }
    }

    // Skips the settings change delay on purpose: it only adds apps, which is stricter.
    suspend fun addNewlyInstalledApps(installedApps: Map<String, Long>, checkedAtMs: Long): Boolean =
        withContext(Dispatchers.Default) {
            var addedAny = false
            fun patch(groups: List<AppGroup>): List<AppGroup> = groups.map { group ->
                if (!group.autoAddNewApps) return@map group
                val existing = group.selectedPackages.toHashSet()
                val additions = installedApps
                    .filter { (pkg, installedAt) -> installedAt > group.autoAddCheckedUntilMs && pkg !in existing }
                    .keys.sorted()
                if (additions.isNotEmpty()) addedAny = true
                group.copy(
                    selectedPackages = group.selectedPackages + additions,
                    autoAddCheckedUntilMs = maxOf(group.autoAddCheckedUntilMs, checkedAtMs)
                )
            }
            settingsDataStore.updateData { current ->
                addedAny = false
                val delayConfig = current.settingsChangeDelayConfig2
                val pendingChanges = delayConfig.pendingChanges.map { change ->
                    if (change.field != GatedSettingsField.APP_GROUPS.name) return@map change
                    val pendingGroups = runCatching {
                        gson.fromJson<List<AppGroup>>(change.newValueJson, object : TypeToken<List<AppGroup>>() {}.type)
                    }.getOrNull() ?: return@map change
                    change.copy(newValueJson = gson.toJson(patch(pendingGroups)))
                }
                current.copy(
                    blockedAppGroups = patch(current.blockedAppGroups),
                    settingsChangeDelayConfig2 = delayConfig.copy(pendingChanges = pendingChanges)
                )
            }
            addedAny
        }

    /** Edits the focus groups in one atomic step, so a racing session change is never lost. */
    suspend fun editManualFocusGroups(transform: (Settings) -> List<ManualFocusGroup>) {
        settingsDataStore.updateData { it.copy(manualFocusGroups = transform(it)) }
    }

    /**
     * Applies a configuration received from sync without letting another device bypass this
     * device's settings change delay. Runtime focus state stays on its dedicated sync channel,
     * and pending changes remain local because their deadlines are based on this device's clock.
     */
    suspend fun updateFromSync(incoming: Settings) {
        // A device on an older version still sends its website groups separately.
        val remote = incoming.moveKeywordGroupsIntoAppGroups(gson)
        settingsDataStore.updateData { current ->
            val delayConfig = current.settingsChangeDelayConfig2
            val timeGateActive = delayConfig.isEnabled && delayConfig.delayMinutes > 0
            val isLocked = AntiUninstallBridge.isLocked(context)
            val lockGated = delayConfig.isHeldByLock(isLocked)

            val remoteWithLocalRuntime = remote.copy(
                blockedAppGroups = remote.blockedAppGroups.map { group ->
                    group.copy(
                        temporarilyDisabledUntilMs = current.blockedAppGroups
                            .find { it.id == group.id }
                            ?.temporarilyDisabledUntilMs
                            ?: 0L
                    )
                },
                reelBlockerConfig = remote.reelBlockerConfig.copy(
                    temporarilyDisabledUntilMs = current.reelBlockerConfig.temporarilyDisabledUntilMs
                ),
                sipStretchBreakEndsAtMs = current.sipStretchBreakEndsAtMs,
                // Imported usage lives in this device's database, so another device's flag means nothing here.
                wellbeingUsageImported = current.wellbeingUsageImported,
                missedUsageGaps = current.missedUsageGaps,
                waitClock = current.waitClock.now(),
                serviceProtectionConfig = remote.serviceProtectionConfig.copy(
                    appBlockerLastAliveMs = current.serviceProtectionConfig.appBlockerLastAliveMs
                ),
            )

            // Start with non-gated configuration from the remote device. Each gated field is
            // restored to its local value and considered independently below.
            var updated = remoteWithLocalRuntime.copy(
                blockedAppGroups = current.blockedAppGroups,
                manualFocusGroups = current.manualFocusGroups,
                autoDndGroups = current.autoDndGroups,
                activeManualFocusGroupId = current.activeManualFocusGroupId,
                activePomodoroState = current.activePomodoroState,
                focusClock = current.focusClock,
                reelBlockerConfig = current.reelBlockerConfig,
                keywordBlockerConfig = current.keywordBlockerConfig,
                isReelCounterOn = current.isReelCounterOn,
                grayscaleGroups = current.grayscaleGroups,
                ghostAppsConfig = current.ghostAppsConfig,
                isAppUsageTrackingEnabled = current.isAppUsageTrackingEnabled,
                useUsageStatsForAppUsage = current.useUsageStatsForAppUsage,
                isWebsiteUsageTrackingEnabled = current.isWebsiteUsageTrackingEnabled,
                isLauncherSuspensionEnabled = current.isLauncherSuspensionEnabled,
                mindfulMessageConfig = current.mindfulMessageConfig,
                sipStretchConfig = current.sipStretchConfig,
                scheduledNotificationsConfig = current.scheduledNotificationsConfig,
                uiHiderConfig = current.uiHiderConfig,
                nextWebsiteRecheckTime = current.nextWebsiteRecheckTime,
                externalUnlockConditions = current.externalUnlockConditions,
                settingsChangeDelayConfig2 = delayConfig,
            )

            for (field in GatedSettingsField.values()) {
                val newValueJson = syncedFieldValueJson(remoteWithLocalRuntime, field) ?: continue
                val existingPending = updated.settingsChangeDelayConfig2.pendingChanges
                    .find { it.field == field.name }
                if (existingPending?.newValueJson == newValueJson) continue

                val proposed = withFieldValue(updated, field, newValueJson) ?: continue
                if ((!timeGateActive && !lockGated) ||
                    RestrictionComparator.isSameOrStricter(field, current, proposed, isLocked)
                ) {
                    updated = proposed.copy(
                        settingsChangeDelayConfig2 = proposed.settingsChangeDelayConfig2.copy(
                            pendingChanges = proposed.settingsChangeDelayConfig2.pendingChanges
                                .filterNot { it.field == field.name }
                        )
                    )
                } else {
                    val now = updated.waitClock.timeMs
                    val delayMinutes = delayConfig.delayMinutes.coerceIn(
                        0,
                        SettingsChangeDelayConfig.MAX_DELAY_MINUTES,
                    )
                    val kept = keepablePendingTimer(field, current, existingPending, proposed, isLocked)
                    // Held only by the lock, it starts the moment the lock opens
                    val appliesAt = kept?.appliesAtMs
                        ?: if (timeGateActive) now + delayMinutes * 60_000L else now
                    val pending = PendingSettingsChange(
                        field = field.name,
                        newValueJson = newValueJson,
                        requestedAtMs = kept?.requestedAtMs ?: now,
                        appliesAtMs = appliesAt,
                    )
                    updated = updated.copy(
                        settingsChangeDelayConfig2 = updated.settingsChangeDelayConfig2.copy(
                            pendingChanges = updated.settingsChangeDelayConfig2.pendingChanges
                                .filterNot { it.field == field.name } + pending
                        )
                    )
                }
            }
            updated
        }
        schedulePendingChanges()
    }

    suspend fun updateAutoDndGroups(newGroups: List<neth.iecal.curbox.data.models.AutoDndGroup>) {
        updateGated(GatedSettingsField.AUTO_DND_GROUPS) { newGroups }
    }

    suspend fun undoWaitingAutoDndGroup(groupId: String) {
        val live = settings.first().autoDndGroups
        updateGated(GatedSettingsField.AUTO_DND_GROUPS) {
            it.autoDndGroups.withLiveGroup(live, groupId) { group -> group.groupId }
        }
    }
    
    suspend fun setManualFocusStateToActive(
        focusGroupId: String,
        durationInMs: Long,
        pomodoroState: PomodoroState = PomodoroState(),
        endTimeInMillis: Long = System.currentTimeMillis() + durationInMs,
        requireExitableSession: Boolean = false
    ) {
        val updated = settingsDataStore.updateData {
            require(!requireExitableSession || neth.iecal.curbox.api.ApiRestrictionPolicy.canReplaceFocus(
                it, System.currentTimeMillis()
            )) { "The active focus session cannot be ended early" }
            it.copy(
                activeManualFocusGroupId = Pair(focusGroupId, endTimeInMillis),
                activePomodoroState = pomodoroState.normalized(),
                focusClock = focusClockNow()
            )
        }
        FocusAlarmReceiver.schedule(context, updated)
    }

    /** What [checkFocus] changed. [before] already has the end that fits the phone's clock. */
    class FocusCheck(val before: Settings, val after: Settings, val clockMovedMs: Long, val isGroupGone: Boolean) {
        val endedPhase: Boolean get() = before.activeManualFocusGroupId != after.activeManualFocusGroupId
    }

    /**
     * Moves the end of the focus session along when the phone's clock was moved, and ends the
     * session or the current Pomodoro phase once its time is up. It is one step, so however many
     * callers and processes notice at once, only one of them gets a result. Returns null when
     * nothing changed. Call it through [FocusSessions.check], which also keeps the stats right.
     */
    suspend fun checkFocus(): FocusCheck? {
        var check: FocusCheck? = null
        val updated = settingsDataStore.updateData { saved ->
            check = null
            val (groupId, savedEnd) = saved.activeManualFocusGroupId
            if (groupId == null) return@updateData saved

            val clock = focusClockNow()
            val movedMs = saved.focusClock.movedMs(clock)
            val current = if (saved.focusClock.isUsable(clock)) saved else saved.copy(
                activeManualFocusGroupId = Pair(groupId, savedEnd + movedMs),
                focusClock = clock
            )
            // Nothing can be blocked without the group, so the session would never do or end anything.
            val isGroupGone = current.manualFocusGroups.none { it.groupId == groupId }
            val overdueMs = clock.wallMs - current.activeManualFocusGroupId.second
            val next = if (isGroupGone || overdueMs >= 0) current.withNextFocusPhase(groupId, isGroupGone, overdueMs) else current
            if (movedMs != 0L || next !== current) check = FocusCheck(current, next, movedMs, isGroupGone)
            next
        }
        FocusAlarmReceiver.schedule(context, updated)
        return check
    }

    private fun Settings.withNextFocusPhase(groupId: String, isGroupGone: Boolean, overdueMs: Long): Settings {
        // A phone that was off all night must not wake up to the rest of yesterday's Pomodoro.
        val isAllOver = !activePomodoroState.isActive || overdueMs >= activePomodoroState.msAfterCurrentPhase()
        val next = if (isGroupGone || isAllOver) PomodoroState() else activePomodoroState.nextPhase()
        return copy(
            activeManualFocusGroupId = if (next.isActive) {
                Pair(groupId, System.currentTimeMillis() + next.currentPhaseDurationMs())
            } else {
                Pair(null, 0L)
            },
            activePomodoroState = next
        )
    }

    private fun focusClockNow() = FocusClock(
        wallMs = System.currentTimeMillis(),
        elapsedMs = SystemClock.elapsedRealtime(),
        bootCount = android.provider.Settings.Global.getInt(
            context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0
        )
    )

    /** True when the phone's clock was moved and [checkFocus] has not caught up with it yet. */
    fun isFocusClockOff(settings: Settings): Boolean = settings.focusClock.movedMs(focusClockNow()) != 0L

    /**
     * Moves the end of the running focus session, or the current Pomodoro round, later.
     * Returns the new end, or null when nothing changed.
     */
    suspend fun extendManualFocus(expectedEndTimeInMillis: Long, extraMs: Long): Long? {
        var newEndTimeInMillis: Long? = null
        val updated = settingsDataStore.updateData { current ->
            newEndTimeInMillis = null
            val (groupId, endTimeInMillis) = current.activeManualFocusGroupId
            val pomodoro = current.activePomodoroState
            val now = System.currentTimeMillis()
            if (groupId == null ||
                endTimeInMillis != expectedEndTimeInMillis ||
                endTimeInMillis <= now
            ) {
                return@updateData current
            }
            val isBreak = pomodoro.isActive && pomodoro.phase == PomodoroPhase.BREAK
            val maxMinutes = if (isBreak) PomodoroState.MAX_BREAK_MINUTES else PomodoroState.MAX_FOCUS_MINUTES
            val maxEnd = now + maxMinutes * 60_000L
            val extended = minOf(endTimeInMillis + extraMs, maxEnd)
            if (extended <= endTimeInMillis) return@updateData current
            newEndTimeInMillis = extended
            current.copy(activeManualFocusGroupId = Pair(groupId, extended))
        }
        FocusAlarmReceiver.schedule(context, updated)
        return newEndTimeInMillis
    }

    suspend fun setManualFocusStateToInactive(requireExitableSession: Boolean = false) {
        val updated = settingsDataStore.updateData {
            require(!requireExitableSession || neth.iecal.curbox.api.ApiRestrictionPolicy.canReplaceFocus(
                it, System.currentTimeMillis()
            )) { "The active focus session cannot be ended early" }
            it.copy(
                activeManualFocusGroupId = Pair(null, 0L),
                activePomodoroState = PomodoroState()
            )
        }
        FocusAlarmReceiver.schedule(context, updated)
    }

    suspend fun updateReelBlockerConfig(config: neth.iecal.curbox.data.models.ReelBlocker) {
        updateGated(GatedSettingsField.REEL_BLOCKER) { config.upgradeLegacyConfig(gson) }
    }

    suspend fun setReelBlockerActive(isActive: Boolean) {
        updateGated(GatedSettingsField.REEL_BLOCKER) {
            it.reelBlockerConfig.upgradeLegacyConfig(gson).copy(
                isActive = isActive,
                temporarilyDisabledUntilMs = 0L
            )
        }
    }

    suspend fun updateAllowInstagramReelsFromDmInbox(allow: Boolean) {
        updateGated(GatedSettingsField.REEL_BLOCKER) {
            it.reelBlockerConfig.upgradeLegacyConfig(gson).copy(
                allowInstagramReelsFromDmInbox = allow
            )
        }
    }

    suspend fun updateKeywordBlockerConfig(transform: (neth.iecal.curbox.data.models.KeywordBlocker) -> neth.iecal.curbox.data.models.KeywordBlocker) {
        updateGated(GatedSettingsField.KEYWORD_BLOCKER) { transform(it.keywordBlockerConfig) }
    }

    suspend fun updateReelCounterState(isActive: Boolean) {
        updateGated(GatedSettingsField.REEL_COUNTER) { isActive }
    }

    suspend fun updateGrayscaleGroups(newGroups: List<neth.iecal.curbox.data.models.GrayscaleGroup>) {
        updateGated(GatedSettingsField.GRAYSCALE_GROUPS) { newGroups }
    }

    suspend fun setGrayscaleGroupActive(groupId: String, isActive: Boolean) {
        updateGated(GatedSettingsField.GRAYSCALE_GROUPS) { settings ->
            settings.grayscaleGroups.map {
                if (it.groupId == groupId) it.copy(isActive = isActive) else it
            }
        }
    }

    suspend fun undoWaitingGrayscaleGroup(groupId: String) {
        val live = settings.first().grayscaleGroups
        updateGated(GatedSettingsField.GRAYSCALE_GROUPS) {
            it.grayscaleGroups.withLiveGroup(live, groupId) { group -> group.groupId }
        }
    }

    /** Apps taken off the list are remembered, so detection never adds them back. */
    suspend fun updateGhostApps(ghostApps: List<String>) {
        updateGated(GatedSettingsField.GHOST_APPS) { settings ->
            val old = settings.ghostAppsConfig
            val removed = old.ghostApps - ghostApps.toSet()
            GhostAppsConfig(
                ghostApps = ghostApps.distinct(),
                dismissedApps = (old.dismissedApps - ghostApps.toSet() + removed).distinct()
            )
        }
    }

    suspend fun updateAskToSetUpLockAgain(ask: Boolean) {
        settingsDataStore.updateData { it.copy(askToSetUpLockAgain = ask) }
    }

    suspend fun updateGhostAppsTipHidden(hidden: Boolean) {
        settingsDataStore.updateData { it.copy(isGhostAppsTipHidden = hidden) }
    }

    // Skips the settings change delay on purpose: the service found it, the user did not ask.
    suspend fun addDetectedGhostApp(packageName: String) = withContext(Dispatchers.Default) {
        fun patch(config: GhostAppsConfig): GhostAppsConfig =
            if (packageName in config.ghostApps || packageName in config.dismissedApps) config
            else config.copy(ghostApps = config.ghostApps + packageName)
        settingsDataStore.updateData { current ->
            val delayConfig = current.settingsChangeDelayConfig2
            val pendingChanges = delayConfig.pendingChanges.map { change ->
                if (change.field != GatedSettingsField.GHOST_APPS.name) return@map change
                val pending = runCatching {
                    gson.fromJson(change.newValueJson, GhostAppsConfig::class.java)
                }.getOrNull() ?: return@map change
                change.copy(newValueJson = gson.toJson(patch(pending)))
            }
            current.copy(
                ghostAppsConfig = patch(current.ghostAppsConfig),
                settingsChangeDelayConfig2 = delayConfig.copy(pendingChanges = pendingChanges)
            )
        }
    }

    suspend fun updateUsageBackgroundArt(artName: String) {
        settingsDataStore.updateData { it.copy(usageBackgroundArt = artName) }
    }

    suspend fun updateArtAnimationsChoice(isOn: Boolean) {
        settingsDataStore.updateData { it.copy(artAnimationsChoice = isOn) }
    }

    suspend fun updateAppTheme(themeId: String) {
        settingsDataStore.updateData { it.copy(appTheme = themeId) }
    }

    suspend fun updateAskAiHidden(hidden: Boolean) {
        settingsDataStore.updateData { it.copy(isAskAiHidden = hidden) }
    }

    suspend fun updateLauncherSuspensionEnabled(isEnabled: Boolean) {
        updateGated(GatedSettingsField.LAUNCHER_SUSPENSION) { isEnabled }
    }

    suspend fun updateWellbeingUsageImported(imported: Boolean) {
        settingsDataStore.updateData { it.copy(wellbeingUsageImported = imported) }
    }

    suspend fun addMissedUsageGap(gap: MissedUsageGap, maxGaps: Int) {
        settingsDataStore.updateData { current ->
            // A restart before anything new was tracked repeats the start of the last gap.
            val start = maxOf(gap.startMs, current.missedUsageGaps.maxOfOrNull { it.endMs } ?: 0L)
            if (start >= gap.endMs) return@updateData current
            current.copy(
                missedUsageGaps = (current.missedUsageGaps + gap.copy(startMs = start)).takeLast(maxGaps)
            )
        }
    }

    suspend fun removeMissedUsageGaps(gaps: List<MissedUsageGap>) {
        settingsDataStore.updateData { it.copy(missedUsageGaps = it.missedUsageGaps - gaps.toSet()) }
    }

    suspend fun updateUsageTrackerIgnoredApps(newApps: List<String>) {
        settingsDataStore.updateData { it.copy(usageTrackerIgnoredApps = newApps) }
    }

    suspend fun updateNudgeConfig(config: neth.iecal.curbox.data.models.NudgeConfig) {
        settingsDataStore.updateData { it.copy(nudgeConfig = config) }
    }

    suspend fun updateUsageRecapConfig(config: neth.iecal.curbox.data.models.UsageRecapConfig) {
        settingsDataStore.updateData { it.copy(usageRecapConfig = config) }
    }

    suspend fun updateAppUsageTrackingEnabled(isEnabled: Boolean) {
        updateGated(GatedSettingsField.APP_USAGE_TRACKING) { isEnabled }
    }

    suspend fun updateUseUsageStatsForAppUsage(useUsageStats: Boolean) {
        updateGated(GatedSettingsField.APP_USAGE_SOURCE) { useUsageStats }
    }

    suspend fun updateWebsiteUsageTrackingEnabled(isEnabled: Boolean) {
        updateGated(GatedSettingsField.WEBSITE_USAGE_TRACKING) { isEnabled }
    }

    suspend fun updateMindfulMessageConfig(config: neth.iecal.curbox.data.models.MindfulMessageConfig) {
        updateGated(GatedSettingsField.MINDFUL_MESSAGES) { config }
    }

    suspend fun updateSipStretchConfig(config: neth.iecal.curbox.data.models.SipStretchConfig) {
        updateGated(GatedSettingsField.SIP_STRETCH) { config }
    }

    suspend fun updateScheduledNotificationsConfig(config: neth.iecal.curbox.data.models.ScheduledNotificationsConfig) {
        updateGated(GatedSettingsField.SCHEDULED_NOTIFICATIONS) { config }
    }

    suspend fun updateSipStretchBreakEndsAt(endsAtMs: Long) {
        settingsDataStore.updateData { it.copy(sipStretchBreakEndsAtMs = endsAtMs) }
    }

    suspend fun updateUrgeSurfConfig(config: neth.iecal.curbox.data.models.UrgeSurfConfig) {
        settingsDataStore.updateData { it.copy(urgeSurfConfig = config) }
    }

    suspend fun updateUiHiderConfig(transform: (neth.iecal.curbox.data.models.UiHiderConfig) -> neth.iecal.curbox.data.models.UiHiderConfig) {
        updateGated(GatedSettingsField.UI_HIDER) { transform(it.uiHiderConfig.normalized()) }
    }

    suspend fun updateReelCounterOverlayConfig(config: neth.iecal.curbox.data.models.ReelCounterOverlayConfig) {
        settingsDataStore.updateData { it.copy(reelCounterOverlayConfig = config) }
    }

    suspend fun updateNextWebsiteRecheckTime(time: Long) {
        settingsDataStore.updateData { it.copy(nextWebsiteRecheckTime = time) }
    }

    suspend fun updateServiceProtectionConfig(transform: (neth.iecal.curbox.data.models.ServiceProtectionConfig) -> neth.iecal.curbox.data.models.ServiceProtectionConfig) {
        settingsDataStore.updateData { it.copy(serviceProtectionConfig = transform(it.serviceProtectionConfig)) }
    }

    suspend fun updateSettingsChangeDelay(
        isEnabled: Boolean,
        delayMinutes: Int,
        requireTamperProtectionOff: Boolean
    ) {
        val clamped = delayMinutes.coerceIn(0, SettingsChangeDelayConfig.MAX_DELAY_MINUTES)
        updateGated(GatedSettingsField.CHANGE_DELAY) {
            SettingsChangeDelayPrefs(isEnabled, clamped, requireTamperProtectionOff)
        }
    }

    suspend fun temporarilyDisableAppGroup(groupId: String, durationMinutes: Long): Boolean {
        val untilMs = temporaryDisableDeadline(durationMinutes)
        var changed = false
        var nextDeadline: Long? = null
        settingsDataStore.updateData { current ->
            if (current.holdsWeakerChanges(AntiUninstallBridge.isLocked(context))) return@updateData current
            val groups = current.blockedAppGroups.map { group ->
                if (group.id == groupId && group.isActive) {
                    changed = true
                    group.copy(isActive = false, temporarilyDisabledUntilMs = untilMs)
                } else {
                    group
                }
            }
            val updated = current.copy(blockedAppGroups = groups)
            nextDeadline = earliestTemporaryDisable(updated)
            updated
        }
        if (changed) {
            neth.iecal.curbox.services.TemporaryGroupDisableJob.schedule(context, nextDeadline)
        }
        return changed
    }

    suspend fun temporarilyDisableReelBlocker(durationMinutes: Long): Boolean {
        val untilMs = temporaryDisableDeadline(durationMinutes)
        var changed = false
        var nextDeadline: Long? = null
        settingsDataStore.updateData { current ->
            if (current.holdsWeakerChanges(AntiUninstallBridge.isLocked(context)) ||
                !current.reelBlockerConfig.isActive
            ) return@updateData current
            changed = true
            val updated = current.copy(
                reelBlockerConfig = current.reelBlockerConfig.copy(
                    isActive = false,
                    temporarilyDisabledUntilMs = untilMs
                )
            )
            nextDeadline = earliestTemporaryDisable(updated)
            updated
        }
        if (changed) TemporaryGroupDisableJob.schedule(context, nextDeadline)
        return changed
    }

    /**
     * @param rescheduleAlways false skips rescheduling the job when nothing expired, so the
     * frequent service heartbeat does not keep cancelling and recreating it.
     */
    suspend fun restoreDueTemporaryAppGroups(rescheduleAlways: Boolean = true) {
        var nextDeadline: Long? = null
        var changed = false
        settingsDataStore.updateData { current ->
            val updated = current.restoreExpiredTemporaryDisables(System.currentTimeMillis())
            changed = updated != current
            nextDeadline = earliestTemporaryDisable(updated)
            updated
        }
        if (changed || rescheduleAlways) {
            neth.iecal.curbox.services.TemporaryGroupDisableJob.schedule(context, nextDeadline)
        }
    }

    private fun temporaryDisableDeadline(durationMinutes: Long): Long =
        if (durationMinutes == TemporaryDisableDialog.UNTIL_MANUALLY_ENABLED) {
            TemporaryDisableDialog.UNTIL_MANUALLY_ENABLED
        } else {
            System.currentTimeMillis() + durationMinutes.coerceIn(1L, 43_200L) * 60_000L
        }

    private fun earliestTemporaryDisable(settings: Settings): Long? {
        val deadlines = buildList {
            addAll(settings.blockedAppGroups.map { it.temporarilyDisabledUntilMs })
            addAll(
                settings.keywordBlockerConfig.keywordGroups.map {
                    it.temporarilyDisabledUntilMs
                }
            )
            add(settings.reelBlockerConfig.temporarilyDisabledUntilMs)
        }
        val now = System.currentTimeMillis()
        return deadlines.filter { it > now }.minOrNull()
    }

    suspend fun cancelPendingSettingsChange(fieldName: String, expectedAppliesAtMs: Long? = null) {
        settingsDataStore.updateData {
            val config = it.settingsChangeDelayConfig2
            it.copy(settingsChangeDelayConfig2 = config.copy(
                pendingChanges = config.pendingChanges.filterNot { p ->
                    p.field == fieldName && (expectedAppliesAtMs == null || p.appliesAtMs == expectedAppliesAtMs)
                }
            ))
        }
        schedulePendingChanges()
    }

    /**
     * For a valid [EscapeKey]: every waiting change starts now, however long it had left, and the
     * delay and "After I unlock" are turned off so nothing waits from here on.
     */
    suspend fun clearAllWaits() {
        settingsDataStore.updateData { current ->
            var settings = current
            current.settingsChangeDelayConfig2.pendingChanges.forEach { change ->
                applyPendingValue(settings, change)?.let { settings = it }
            }
            settings.restoreExpiredTemporaryDisables(System.currentTimeMillis()).copy(
                settingsChangeDelayConfig2 = settings.settingsChangeDelayConfig2.copy(
                    isEnabled = false,
                    requireTamperProtectionOff = false,
                    pendingChanges = emptyList()
                )
            )
        }
        schedulePendingChanges()
    }

    /**
     * Writes any pending settings change whose countdown has run out into the live settings.
     * Called from the blocking service heartbeat, app start, the tamper protection screen and the
     * Commitment Lock app when its lock changes, so a due change lands no matter which
     * process is alive. Returns true if anything applied.
     */
    suspend fun applyDuePendingChanges(): Boolean {
        var appliedAny = false
        settingsDataStore.updateData { saved ->
            val current = saved.withWaitClockSaved()
            val now = current.waitClock.now().timeMs
            val delayConfig = current.settingsChangeDelayConfig2
            // "After I unlock" holds every waiting change back, however long its own timer has run
            val heldByLock = delayConfig.isHeldByLock(AntiUninstallBridge.isLocked(context))
            val (due, waiting) = delayConfig.pendingChanges.partition { it.appliesAtMs <= now && !heldByLock }
            appliedAny = due.isNotEmpty()
            if (due.isEmpty()) {
                current
            } else {
                var settings = current
                due.forEach { change ->
                    applyPendingValue(settings, change)?.let { settings = it }
                }
                settings.restoreExpiredTemporaryDisables(System.currentTimeMillis()).copy(
                    settingsChangeDelayConfig2 = settings.settingsChangeDelayConfig2.copy(pendingChanges = waiting)
                )
            }
        }
        schedulePendingChanges()
        return appliedAny
    }

    /**
     * Saves how far the waits have come, so a restart of the phone does not set them back to the
     * start. Every save makes all features reload, so it only happens now and then.
     */
    private fun Settings.withWaitClockSaved(): Settings {
        val clock = waitClock.now()
        val isWaiting = settingsChangeDelayConfig2.pendingChanges.any { it.appliesAtMs > clock.timeMs }
        val isFresh = waitClock.timeMs > 0L &&
            clock.elapsedMs - waitClock.elapsedMs in 0 until WAIT_CLOCK_SAVE_MS
        return if (!isWaiting || isFresh) this else copy(waitClock = clock)
    }

    /**
     * The settings change delay gate. Changes that keep every restriction at least as strong
     * apply right away; anything else is parked as a [PendingSettingsChange] until the
     * countdown ends, and with "After I unlock", until the Commitment Lock app is unlocked. A stricter instant write also drops the field's pending change, because
     * that pending snapshot no longer matches what the user sees. In a list of groups, the groups
     * that only got stricter apply right away even when the rest of the list has to wait.
     */
    private suspend fun updateGated(field: GatedSettingsField, computeNewValue: (Settings) -> Any): Unit = withContext(Dispatchers.Default) {
        var waitMs: Long? = null
        var restartedTimer = false
        var lockGated = false
        var keptTimer = false
        settingsDataStore.updateData { current ->
            waitMs = null
            restartedTimer = false
            keptTimer = false
            val newValueJson = gson.toJson(computeNewValue(overlayPendingChanges(current)))
            val proposed = withFieldValue(current, field, newValueJson) ?: return@updateData current
            val delayConfig = current.settingsChangeDelayConfig2
            val existingPending = delayConfig.pendingChanges.find { it.field == field.name }
            val isLocked = AntiUninstallBridge.isLocked(context)
            lockGated = delayConfig.isHeldByLock(isLocked)
            val timeGateActive = delayConfig.isEnabled && delayConfig.delayMinutes > 0
            val isGateOpen = !timeGateActive && !lockGated
            val clock = current.waitClock.now()
            if (!isGateOpen && existingPending != null && existingPending.newValueJson == newValueJson) {
                // Asking again for something that already waits only repeats when it starts.
                waitMs = existingPending.appliesAtMs - clock.timeMs
                return@updateData current
            }
            if (isGateOpen || RestrictionComparator.isSameOrStricter(field, current, proposed, isLocked)) {
                lockGated = false
                val proposedDelayConfig = proposed.settingsChangeDelayConfig2
                proposed.copy(settingsChangeDelayConfig2 = proposedDelayConfig.copy(
                    pendingChanges = proposedDelayConfig.pendingChanges.filterNot { it.field == field.name }
                ))
            } else {
                val now = clock.timeMs
                val delayMinutes = delayConfig.delayMinutes.coerceIn(0, SettingsChangeDelayConfig.MAX_DELAY_MINUTES)
                val kept = keepablePendingTimer(field, current, existingPending, proposed, isLocked)
                keptTimer = kept != null
                restartedTimer = existingPending != null && kept == null
                // Held only by the lock, it starts the moment the lock opens
                val appliesAtMs = kept?.appliesAtMs
                    ?: if (timeGateActive) now + delayMinutes * 60_000L else now
                waitMs = appliesAtMs - now
                val pending = PendingSettingsChange(
                    field = field.name,
                    newValueJson = newValueJson,
                    requestedAtMs = kept?.requestedAtMs ?: now,
                    appliesAtMs = appliesAtMs
                )
                RestrictionComparator.applyStricterGroups(field, current, proposed).copy(
                    waitClock = clock,
                    settingsChangeDelayConfig2 = delayConfig.copy(
                        pendingChanges = delayConfig.pendingChanges.filterNot { it.field == field.name } + pending
                    )
                )
            }
        }
        schedulePendingChanges()
        // An edit that keeps the timer makes nothing new wait, so there is nothing to announce.
        waitMs?.takeIf { !keptTimer }?.let { notifyChangeDeferred(it, restartedTimer, lockGated) }
    }

    /**
     * Returns [existing] when [proposed] is same or stricter than the value already waiting
     * for [field]. Such an edit only adds restrictions on top of that waiting change, so it
     * rides on the same timer instead of restarting it: when the timer ends the user gets
     * nothing weaker than the waiting change would already have given them.
     */
    private fun keepablePendingTimer(
        field: GatedSettingsField,
        current: Settings,
        existing: PendingSettingsChange?,
        proposed: Settings,
        isLocked: Boolean
    ): PendingSettingsChange? {
        existing ?: return null
        val waiting = withFieldValue(current, field, existing.newValueJson) ?: return null
        return existing.takeIf { RestrictionComparator.isSameOrStricter(field, waiting, proposed, isLocked) }
    }

    private fun applyPendingValue(settings: Settings, change: PendingSettingsChange): Settings? {
        val field = runCatching { GatedSettingsField.valueOf(change.field) }.getOrNull() ?: return null
        return withFieldValue(settings, field, change.newValueJson)
    }

    private fun overlayPendingChanges(settings: Settings): Settings {
        var displayed = settings
        settings.settingsChangeDelayConfig2.pendingChanges.forEach { change ->
            applyPendingValue(displayed, change)?.let { displayed = it }
        }
        return displayed
    }

    private suspend fun schedulePendingChanges() {
        neth.iecal.curbox.services.PendingSettingsChangeJob.schedule(
            context.applicationContext,
            settingsDataStore.data.first()
        )
    }

    private fun withFieldValue(settings: Settings, field: GatedSettingsField, valueJson: String): Settings? {
        return runCatching {
            when (field) {
                GatedSettingsField.APP_GROUPS -> settings.copy(
                    blockedAppGroups = gson.fromJson<List<AppGroup>>(
                        valueJson,
                        object : TypeToken<List<AppGroup>>() {}.type
                    ).upgradeLegacyAppGroupConfigs(gson)
                )
                GatedSettingsField.AUTO_DND_GROUPS -> settings.copy(
                    autoDndGroups = gson.fromJson(valueJson, object : TypeToken<List<neth.iecal.curbox.data.models.AutoDndGroup>>() {}.type)
                )
                GatedSettingsField.REEL_BLOCKER -> settings.copy(
                    reelBlockerConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.ReelBlocker::class.java)
                        .upgradeLegacyConfig(gson)
                )
                GatedSettingsField.KEYWORD_BLOCKER -> settings.copy(
                    keywordBlockerConfig = gson.fromJson(
                        valueJson,
                        neth.iecal.curbox.data.models.KeywordBlocker::class.java
                    )
                ).moveKeywordGroupsIntoAppGroups(gson)
                GatedSettingsField.REEL_COUNTER -> settings.copy(
                    isReelCounterOn = gson.fromJson(valueJson, Boolean::class.java)
                )
                GatedSettingsField.GRAYSCALE_GROUPS -> settings.copy(
                    grayscaleGroups = gson.fromJson(valueJson, object : TypeToken<List<neth.iecal.curbox.data.models.GrayscaleGroup>>() {}.type)
                )
                GatedSettingsField.MINDFUL_MESSAGES -> settings.copy(
                    mindfulMessageConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.MindfulMessageConfig::class.java)
                )
                GatedSettingsField.SIP_STRETCH -> settings.copy(
                    sipStretchConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.SipStretchConfig::class.java)
                )
                GatedSettingsField.SCHEDULED_NOTIFICATIONS -> settings.copy(
                    scheduledNotificationsConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.ScheduledNotificationsConfig::class.java)
                )
                GatedSettingsField.GHOST_APPS -> settings.copy(
                    ghostAppsConfig = gson.fromJson(valueJson, GhostAppsConfig::class.java)
                )
                GatedSettingsField.UI_HIDER -> settings.copy(
                    uiHiderConfig = gson.fromJson(valueJson, neth.iecal.curbox.data.models.UiHiderConfig::class.java)
                )
                GatedSettingsField.APP_USAGE_TRACKING -> settings.copy(
                    isAppUsageTrackingEnabled = gson.fromJson(valueJson, Boolean::class.java)
                )
                GatedSettingsField.APP_USAGE_SOURCE -> settings.copy(
                    useUsageStatsForAppUsage = gson.fromJson(valueJson, Boolean::class.java)
                )
                GatedSettingsField.WEBSITE_USAGE_TRACKING -> settings.copy(
                    isWebsiteUsageTrackingEnabled = gson.fromJson(valueJson, Boolean::class.java)
                )
                GatedSettingsField.LAUNCHER_SUSPENSION -> settings.copy(
                    isLauncherSuspensionEnabled = gson.fromJson(valueJson, Boolean::class.java)
                )
                GatedSettingsField.CHANGE_DELAY -> {
                    val prefs = gson.fromJson(valueJson, SettingsChangeDelayPrefs::class.java)
                    settings.copy(settingsChangeDelayConfig2 = settings.settingsChangeDelayConfig2.copy(
                        isEnabled = prefs.isEnabled,
                        delayMinutes = prefs.delayMinutes.coerceIn(0, SettingsChangeDelayConfig.MAX_DELAY_MINUTES),
                        requireTamperProtectionOff = prefs.requireTamperProtectionOff
                    ))
                }
            }
        }.getOrNull()
    }

    private fun syncedFieldValueJson(settings: Settings, field: GatedSettingsField): String? =
        runCatching {
            val value: Any = when (field) {
                GatedSettingsField.APP_GROUPS -> settings.blockedAppGroups
                GatedSettingsField.AUTO_DND_GROUPS -> settings.autoDndGroups
                GatedSettingsField.REEL_BLOCKER -> settings.reelBlockerConfig
                GatedSettingsField.KEYWORD_BLOCKER -> settings.keywordBlockerConfig
                GatedSettingsField.REEL_COUNTER -> settings.isReelCounterOn
                GatedSettingsField.GRAYSCALE_GROUPS -> settings.grayscaleGroups
                GatedSettingsField.MINDFUL_MESSAGES -> settings.mindfulMessageConfig
                GatedSettingsField.SIP_STRETCH -> settings.sipStretchConfig
                GatedSettingsField.SCHEDULED_NOTIFICATIONS -> settings.scheduledNotificationsConfig
                GatedSettingsField.GHOST_APPS -> settings.ghostAppsConfig
                GatedSettingsField.UI_HIDER -> settings.uiHiderConfig
                GatedSettingsField.APP_USAGE_TRACKING -> settings.isAppUsageTrackingEnabled
                GatedSettingsField.APP_USAGE_SOURCE -> settings.useUsageStatsForAppUsage
                GatedSettingsField.WEBSITE_USAGE_TRACKING -> settings.isWebsiteUsageTrackingEnabled
                GatedSettingsField.LAUNCHER_SUSPENSION -> settings.isLauncherSuspensionEnabled
                GatedSettingsField.CHANGE_DELAY -> SettingsChangeDelayPrefs(
                    isEnabled = settings.settingsChangeDelayConfig2.isEnabled,
                    delayMinutes = settings.settingsChangeDelayConfig2.delayMinutes.coerceIn(
                        0,
                        SettingsChangeDelayConfig.MAX_DELAY_MINUTES,
                    ),
                    requireTamperProtectionOff = settings.settingsChangeDelayConfig2.requireTamperProtectionOff,
                )
            }
            gson.toJson(value)
        }.getOrNull()

    /** Says when a held back change starts. The screens keep showing it until then. */
    private fun notifyChangeDeferred(waitMs: Long, restartedTimer: Boolean, lockGated: Boolean) {
        val appContext = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            try {
                val wait = SettingsChangeDelayUtils.formatWait(waitMs)
                val message = when {
                    lockGated -> appContext.getString(R.string.change_delay_lock_gated_toast)
                    restartedTimer -> appContext.getString(R.string.change_delay_restarted_toast, wait)
                    else -> appContext.getString(R.string.change_delay_deferred_toast, wait)
                }
                Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
            }
        }
    }
}
