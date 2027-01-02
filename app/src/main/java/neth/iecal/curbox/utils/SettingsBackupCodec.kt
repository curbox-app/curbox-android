package neth.iecal.curbox.utils

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.FocusClock
import neth.iecal.curbox.data.models.PomodoroState
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.WaitClock
import neth.iecal.curbox.data.models.upgradeLegacyAppGroupConfigs
import neth.iecal.curbox.data.models.moveKeywordGroupsIntoAppGroups
import neth.iecal.curbox.data.models.upgradeLegacyConfig
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Portable configuration only. No database files, account grants, or device permissions. */
object SettingsBackupCodec {
    const val MAX_BYTES = 32 * 1024 * 1024
    private const val FORMAT = "curbox-settings-backup"
    private const val VERSION = 1
    private val gson = Gson()

    /** A backup's settings, and the websites of their imported lists keyed by list ID. */
    data class Backup(val settings: Settings, val websiteLists: Map<String, List<String>>)

    fun encode(settings: Settings, websiteLists: Map<String, List<String>> = emptyMap()): ByteArray {
        val portable = portableSettings(settings)
        val root = JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
            add("settings", gson.toJsonTree(portable))
            // One website per line. Older versions ignore this and restore the groups without them.
            if (websiteLists.isNotEmpty()) add("websiteLists", JsonObject().apply {
                websiteLists.forEach { (id, websites) -> addProperty(id, websites.joinToString("\n")) }
            })
        }
        return gson.toJson(root).toByteArray(Charsets.UTF_8).also {
            require(it.size <= MAX_BYTES) { "Backup is too large" }
        }
    }

    fun decode(input: InputStream): Settings = decodeBackup(input).settings

    fun decodeBackup(input: InputStream): Backup {
        val root = readObject(input)
        require(root.get("format")?.asString == FORMAT) { "Not a Curbox settings backup" }
        require(root.get("version")?.toString() == VERSION.toString()) { "Unsupported backup version" }
        val payload = root.getAsJsonObject("settings") ?: error("Missing settings")
        return Backup(readSettings(payload), websiteLists(root))
    }

    /** Reads a JSON object of at most [MAX_BYTES], refusing one nested too deeply. */
    internal fun readObject(input: InputStream): JsonObject {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(count <= MAX_BYTES - bytes.size()) { "Backup is too large" }
            bytes.write(buffer, 0, count)
        }
        val json = bytes.toString(Charsets.UTF_8.name())
        validateDepth(json)
        val root = JsonParser.parseString(json)
        require(root.isJsonObject) { "Not a Curbox file" }
        return root.asJsonObject
    }

    /**
     * Checks settings from a file, then upgrades them the way a restore does. A rules file leaves
     * out the sender's friend, so [friendToSetUp] lets a friend step come without one, for the
     * user to set up before the rule is added.
     */
    internal fun readSettings(payload: JsonObject, friendToSetUp: Boolean = false): Settings {
        validateJson(payload)
        val settings = gson.fromJson(payload, Settings::class.java)
        validateSettings(settings, friendToSetUp)
        return portableSettings(settings).also { validateSettings(it, friendToSetUp) }
    }

    internal fun websiteLists(root: JsonObject): Map<String, List<String>> {
        val lists = root.get("websiteLists") ?: return emptyMap()
        require(lists.isJsonObject) { "Invalid website lists" }
        return lists.asJsonObject.entrySet().associate { (id, websites) ->
            require(websites.isJsonPrimitive && websites.asJsonPrimitive.isString) { "Invalid website list" }
            id to websites.asString.lines().filter(String::isNotBlank)
        }
    }

    fun forDevice(settings: Settings, supportsUiHider: Boolean, supportsGrayscale: Boolean): Settings {
        val portable = portableSettings(settings)
        return portable.copy(
            uiHiderConfig = if (supportsUiHider) portable.uiHiderConfig else UiHiderConfig(),
            grayscaleGroups = if (supportsGrayscale) portable.grayscaleGroups else emptyList()
        )
    }

    private fun portableSettings(backup: Settings): Settings {
        val settings = backup.moveKeywordGroupsIntoAppGroups()
        return settings.copy(
        blockedAppGroups = settings.blockedAppGroups.upgradeLegacyAppGroupConfigs().map {
            it.copy(isActive = it.isActive || it.temporarilyDisabledUntilMs > 0L, temporarilyDisabledUntilMs = 0L)
        },
        reelBlockerConfig = settings.reelBlockerConfig.upgradeLegacyConfig().let {
            it.copy(isActive = it.isActive || it.temporarilyDisabledUntilMs > 0L, temporarilyDisabledUntilMs = 0L)
        },
        activeManualFocusGroupId = Pair(null, 0L),
        activePomodoroState = PomodoroState(),
        focusClock = FocusClock(),
        nextWebsiteRecheckTime = 0L,
        missedUsageGaps = emptyList(),
        serviceProtectionConfig = settings.serviceProtectionConfig.copy(appBlockerLastAliveMs = 0L),
        settingsChangeDelayConfig2 = settings.settingsChangeDelayConfig2.copy(pendingChanges = emptyList()),
        waitClock = WaitClock(),
        antiUninstallConfig2 = null,
        askToSetUpLockAgain = false,
        // The picture files stay on this phone and are not part of the backup.
        mindfulMessageConfig = settings.mindfulMessageConfig.copy(pictures = emptyList())
        )
    }

    // Bound nesting before handing the document to Gson's parser.
    private fun validateDepth(json: String) {
        var depth = 0
        var inString = false
        var escaped = false
        json.forEach { char ->
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
            } else when (char) {
                '"' -> inString = true
                '{', '[' -> { depth++; require(depth <= 64) { "Backup is too deeply nested" } }
                '}', ']' -> depth--
            }
        }
    }

    private fun validateJson(value: JsonElement, depth: Int = 0) {
        require(depth <= 64) { "Backup is too deeply nested" }
        when {
            value.isJsonObject -> value.asJsonObject.entrySet().forEach { (name, child) ->
                if (child.isJsonNull) {
                    require(name in setOf("config", "linkedTimeGroupId", "first")) { "Null settings value" }
                } else validateJson(child, depth + 1)
            }
            value.isJsonArray -> value.asJsonArray.forEach {
                require(!it.isJsonNull) { "Null list entry" }
                validateJson(it, depth + 1)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun validateSettings(settings: Settings, friendToSetUp: Boolean = false) {
        fun schedule(config: AppTimeConfig) {
            require(config.dailyIntervals.keys.all { it in 0..6 })
            (config.everydayIntervals + config.dailyIntervals.values.flatten()).forEach {
                require(it.startHour in 0..23 && it.startMinute in 0..59)
                require(it.endHour in 0..24 && it.endMinute in 0..59)
                require(it.endHour != 24 || it.endMinute == 0)
            }
        }
        fun limits(uniform: Long, daily: LongArray) {
            require(uniform in 0..Long.MAX_VALUE / 60_000L)
            require(daily.size == 7 && daily.all { it in 0..Long.MAX_VALUE / 60_000L })
        }
        fun warning(config: AppBlockerWarningScreenConfig) {
            require(config.timeInterval > 0 && config.proceedDelayInSecs >= 0)
            require(config.allowedProceeds >= 0 && config.proceedsTimeWindowMn in 1..Long.MAX_VALUE / 60_000L)
            config.unlockTasks.forEach { task ->
                require(task.qrKeys.values.all { it == -1L || it > 0L })
                require(task.nfcKeys.values.all { it == -1L || it > 0L })
                require(
                    task.task != UnlockTask.FRIEND || FriendUnlock.isKey(task.friendUnlockKey) ||
                        (friendToSetUp && task.friendUnlockKey.isEmpty())
                )
            }
        }
        settings.blockedAppGroups.forEach {
            requireNotNull(it.blockingType)
            it.config?.let { config -> schedule(config.schedule); limits(config.usage.uniformLimit, config.usage.dailyLimits) }
            warning(it.warningScreenConfig)
        }
        settings.keywordBlockerConfig.keywordGroups.forEach {
            requireNotNull(it.blockingType)
            it.config?.let { config -> schedule(config.schedule); limits(config.usage.uniformLimit, config.usage.dailyLimits) }
            warning(it.warningScreenConfig)
        }
        settings.reelBlockerConfig.let {
            requireNotNull(it.blockingType)
            warning(it.warningScreenConfig)
            it.config?.let { config ->
                schedule(AppTimeConfig(config.schedule.isEveryday, config.schedule.everydayIntervals, config.schedule.dailyIntervals))
                limits(config.usage.uniformLimit, config.usage.dailyLimits)
                require(config.reelCount.uniformLimit >= 0)
                require(config.reelCount.dailyLimits.size == 7 && config.reelCount.dailyLimits.all { count -> count >= 0 })
            }
        }
        settings.manualFocusGroups.forEach { requireNotNull(it.blockMode) }
        settings.autoDndGroups.forEach { schedule(it.timeConfig) }
        settings.grayscaleGroups.forEach { schedule(it.timeConfig) }
        require(settings.settingsChangeDelayConfig2.delayMinutes in 0..SettingsChangeDelayConfig.MAX_DELAY_MINUTES)
        require(settings.mindfulMessageConfig.textSize.isFinite() && settings.mindfulMessageConfig.textSize > 0f)
        require(settings.mindfulMessageConfig.pictureSize > 0)
        require(settings.reelCounterOverlayConfig.textSize.isFinite() && settings.reelCounterOverlayConfig.textSize > 0f)
        require(settings.mindfulMessageConfig.positionX.isFinite() && settings.mindfulMessageConfig.positionY.isFinite())
        require(settings.reelCounterOverlayConfig.positionX.isFinite() && settings.reelCounterOverlayConfig.positionY.isFinite())
    }
}
