package neth.iecal.curbox.utils

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Rules one person sends another as a .cbox file: app groups and focus groups, the websites of
 * their imported lists, and the names of their apps. Nothing else in the settings is read or
 * written, so opening a file can only add groups. Anything that only works on the sender's
 * phone, such as their codes, tags, friend, or links to their other tools, is left out. An unlock
 * step that needs one of those stays in the file without it, for the person who opens it to set up.
 */
object RuleShare {
    const val EXTENSION = "cbox"
    const val MIME_TYPE = "application/vnd.curbox"
    private const val FORMAT = "curbox-rules"
    private const val VERSION = 1
    private const val MAX_GROUPS = 500
    private const val MAX_APP_NAME_LENGTH = 200
    private const val MAX_FILE_NAME_LENGTH = 60
    private const val CACHE_DIR = "shared_rules"
    private val gson = Gson()

    /** Tasks that need the sender's own QR codes, NFC tags, friend, or another app of theirs. */
    private val personalTasks = setOf(UnlockTask.QR, UnlockTask.NFC, UnlockTask.FRIEND, UnlockTask.EXTERNAL)

    data class Rules(
        val appGroups: List<AppGroup>,
        val focusGroups: List<ManualFocusGroup>,
        /** The websites of the app groups' imported lists, by list ID. */
        val websiteLists: Map<String, List<String>> = emptyMap(),
        /** App names on the sender's phone by package, for apps the other phone does not have. */
        val appNames: Map<String, String> = emptyMap(),
        /** App groups that lost their focus goal, since its focus group is not in the file. */
        val trimmedGroupIds: Set<String> = emptySet()
    )

    fun encode(rules: Rules): ByteArray {
        val shared = trim(rules)
        val root = JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
            add("rules", JsonObject().apply {
                add("blockedAppGroups", gson.toJsonTree(shared.appGroups))
                add("manualFocusGroups", gson.toJsonTree(shared.focusGroups))
            })
            // One website per line, as in a backup.
            if (shared.websiteLists.isNotEmpty()) add("websiteLists", JsonObject().apply {
                shared.websiteLists.forEach { (id, websites) -> addProperty(id, websites.joinToString("\n")) }
            })
            if (shared.appNames.isNotEmpty()) add("appNames", gson.toJsonTree(shared.appNames))
        }
        return gson.toJson(root).toByteArray(Charsets.UTF_8).also {
            require(it.size <= SettingsBackupCodec.MAX_BYTES) { "Shared rules are too large" }
        }
    }

    fun decode(input: InputStream): Rules {
        val root = SettingsBackupCodec.readObject(input)
        require(root.get("format")?.asString == FORMAT) { "Not a Curbox rules file" }
        require(root.get("version")?.toString() == VERSION.toString()) { "Unsupported rules version" }
        val payload = root.getAsJsonObject("rules") ?: error("Missing rules")
        // Only the groups are copied over, so a file cannot change any other setting.
        val groupsOnly = JsonObject().apply {
            payload.get("blockedAppGroups")?.let { add("blockedAppGroups", it) }
            payload.get("manualFocusGroups")?.let { add("manualFocusGroups", it) }
        }
        val settings = SettingsBackupCodec.readSettings(groupsOnly)
        require(settings.blockedAppGroups.size + settings.manualFocusGroups.size in 1..MAX_GROUPS) {
            "Unexpected number of groups"
        }
        return trim(
            Rules(
                appGroups = settings.blockedAppGroups,
                focusGroups = settings.manualFocusGroups,
                websiteLists = SettingsBackupCodec.websiteLists(root),
                appNames = appNames(root)
            )
        )
    }

    suspend fun read(context: Context, uri: Uri): Rules = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Unable to open rules file")
        input.buffered().use(::decode)
    }

    /** The chosen groups as they work right now, ready to write to a file. */
    suspend fun encodeChosen(context: Context, appGroupIds: Set<String>, focusGroupIds: Set<String>): ByteArray =
        withContext(Dispatchers.IO) {
            val settings = DataStoreManager(context).settings.first()
            val appGroups = settings.blockedAppGroups.filter { it.id in appGroupIds }
            val focusGroups = settings.manualFocusGroups.filter { it.groupId in focusGroupIds }
            val lists = appGroups.flatMap { it.websiteLists }
                .associate { it.id to WebsiteLists.read(context, it.id) }
            val packages = (appGroups.flatMap { it.selectedPackages } + focusGroups.flatMap { it.packages }).toSet()
            val names = packages.mapNotNull { pkg -> appLabel(context, pkg)?.let { pkg to it } }.toMap()
            encode(Rules(appGroups, focusGroups, lists, names))
        }

    /** Writes the chosen groups to a file in the cache that other apps can be given. */
    suspend fun writeShareFile(context: Context, appGroupIds: Set<String>, focusGroupIds: Set<String>, name: String): File {
        val bytes = encodeChosen(context, appGroupIds, focusGroupIds)
        return withContext(Dispatchers.IO) {
            // Only the newest file is kept. An app that was sent an older one has had time to copy it.
            val dir = File(context.cacheDir, CACHE_DIR).apply {
                deleteRecursively()
                mkdirs()
            }
            File(dir, name).apply { writeBytes(bytes) }
        }
    }

    /** Named after the group when there is one, so the person who gets it knows what it is. */
    fun fileName(context: Context, groupNames: List<String>): String {
        val base = groupNames.singleOrNull()
            ?.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            ?.trim()
            ?.take(MAX_FILE_NAME_LENGTH)
            ?.takeIf(String::isNotBlank)
            ?: context.getString(R.string.rule_share_default_file_name)
        return "$base.$EXTENSION"
    }

    fun appLabel(context: Context, packageName: String): String? = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (_: Exception) {
        null
    }

    private fun trim(rules: Rules): Rules {
        val focusIds = rules.focusGroups.mapTo(hashSetOf()) { it.groupId }
        val trimmedIds = rules.trimmedGroupIds.toMutableSet()
        val appGroups = rules.appGroups.map { group ->
            val warning = group.warningScreenConfig
            // With the friend key, whoever has the file could make the phrases that unlock the sender.
            val tasks = warning.unlockTasks.map {
                if (it.task in personalTasks) UnlockTaskSetup(it.task) else it.ownFieldsOnly()
            }
            // A goal for a focus group that is not in the file could never be met.
            val keepsGoal = warning.focusGoalGroupId in focusIds
            if (warning.isFocusGoalRequirementEnabled && !keepsGoal) trimmedIds += group.id
            group.copy(
                websiteLists = group.websiteLists.filter { rules.websiteLists[it.id].orEmpty().isNotEmpty() },
                temporarilyDisabledUntilMs = 0L,
                autoAddCheckedUntilMs = 0L,
                warningScreenConfig = warning.copy(
                    unlockTasks = tasks,
                    isFocusGoalRequirementEnabled = warning.isFocusGoalRequirementEnabled && keepsGoal,
                    focusGoalGroupId = if (keepsGoal) warning.focusGoalGroupId else ""
                )
            )
        }
        val focusGroups = rules.focusGroups.map {
            it.copy(grayscaleGroupIds = hashSetOf(), uiHiderScriptIds = hashSetOf())
        }
        val usedLists = appGroups.flatMap { it.websiteLists }.mapTo(hashSetOf()) { it.id }
        val usedPackages = (appGroups.flatMap { it.selectedPackages } + focusGroups.flatMap { it.packages }).toSet()
        return Rules(
            appGroups = appGroups,
            focusGroups = focusGroups,
            websiteLists = rules.websiteLists.filterKeys { it in usedLists },
            appNames = rules.appNames
                .filterKeys { it in usedPackages }
                .mapValues { (_, name) -> name.take(MAX_APP_NAME_LENGTH) },
            trimmedGroupIds = trimmedIds
        )
    }

    private fun appNames(root: JsonObject): Map<String, String> {
        val names = root.get("appNames") ?: return emptyMap()
        require(names.isJsonObject) { "Invalid app names" }
        return names.asJsonObject.entrySet().mapNotNull { (pkg, name) ->
            if (!name.isJsonPrimitive || !name.asJsonPrimitive.isString) return@mapNotNull null
            pkg to name.asString
        }.toMap()
    }
}
