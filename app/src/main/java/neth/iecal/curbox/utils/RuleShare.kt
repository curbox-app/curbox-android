package neth.iecal.curbox.utils

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import java.io.File
import java.io.IOException

/**
 * Rules one person sends another as a .cbox file: app groups and focus groups, the websites of
 * their imported lists, and the names of their apps. Nothing else in the settings is read or
 * written, so opening a file can only add groups or change them. Anything that only works on the
 * sender's phone, such as their codes, tags, friend, or links to their other tools, is left out.
 * An unlock step that needs one of those stays in the file without it, for the person who opens
 * it to set up.
 *
 * A file marked [UPDATES_EXISTING], such as the one Ask AI sends and the answer it gets back, can
 * also change the user's own groups: a group with the ID of one of theirs is merged into it, so
 * the fields the file leaves out keep their value. The user still looks over every rule first,
 * and a change that makes one weaker waits for the settings change delay like any other edit.
 */
object RuleShare {
    const val EXTENSION = "cbox"
    const val MIME_TYPE = "application/vnd.curbox"
    private const val FORMAT = "curbox-rules"
    private const val VERSION = 1
    const val UPDATES_EXISTING = "updatesExisting"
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
        val trimmedGroupIds: Set<String> = emptySet(),
        /** Groups with the ID of one of the user's own change that group instead of being added. */
        val updatesExisting: Boolean = false,
        /** The groups that change one of the user's own, by ID. Only the first with an ID does. */
        val changedAppGroupIds: Set<String> = emptySet(),
        val changedFocusGroupIds: Set<String> = emptySet()
    )

    fun encode(rules: Rules): ByteArray {
        val shared = trim(rules)
        val root = JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
            if (shared.updatesExisting) addProperty(UPDATES_EXISTING, true)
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

    /** [own] holds the user's groups, which a file marked [UPDATES_EXISTING] may change. */
    private fun decode(root: JsonObject, own: Settings?): Rules {
        require(root.get("format")?.asString == FORMAT) { "Not a Curbox rules file" }
        require(root.get("version")?.toString() == VERSION.toString()) { "Unsupported rules version" }
        val updatesExisting = updatesExisting(root)
        val mine = if (updatesExisting) own ?: Settings() else null
        val payload = root.getAsJsonObject("rules") ?: error("Missing rules")
        // Only the groups are copied over, so a file cannot change any other setting.
        val groupsOnly = JsonObject().apply {
            payload.get("blockedAppGroups")?.let {
                add("blockedAppGroups", mergedIntoOwn(it, mine?.blockedAppGroups.orEmpty(), "id", AppGroup::id))
            }
            payload.get("manualFocusGroups")?.let {
                add("manualFocusGroups", mergedIntoOwn(it, mine?.manualFocusGroups.orEmpty(), "groupId", ManualFocusGroup::groupId))
            }
        }
        val settings = SettingsBackupCodec.readSettings(groupsOnly, friendToSetUp = true)
        require(settings.blockedAppGroups.size + settings.manualFocusGroups.size in 1..MAX_GROUPS) {
            "Unexpected number of groups"
        }
        val rules = trim(
            Rules(
                appGroups = settings.blockedAppGroups,
                focusGroups = settings.manualFocusGroups,
                websiteLists = SettingsBackupCodec.websiteLists(root),
                appNames = appNames(root),
                updatesExisting = updatesExisting
            )
        )
        return if (mine == null) rules else keepOwn(rules, mine)
    }

    suspend fun read(context: Context, uri: Uri): Rules = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Unable to open rules file")
        val root = input.buffered().use(SettingsBackupCodec::readObject)
        // Changes are merged into what the editors show, waiting changes included.
        val own = if (updatesExisting(root)) DataStoreManager(context).settingsForEditing.first() else null
        decode(root, own)
    }

    /**
     * All of the user's groups for Ask AI, with their IDs, so an answer can change them. An
     * imported list is named but its websites are left out, since one can hold thousands.
     */
    suspend fun encodeForAi(context: Context): String = withContext(Dispatchers.IO) {
        val settings = DataStoreManager(context).settingsForEditing.first()
        val packages = (settings.blockedAppGroups.flatMap { it.selectedPackages } +
            settings.manualFocusGroups.flatMap { it.packages }).toSet()
        val names = packages.mapNotNull { pkg -> appLabel(context, pkg)?.let { pkg to it } }.toMap()
        val rules = Rules(settings.blockedAppGroups, settings.manualFocusGroups, appNames = names, updatesExisting = true)
        String(encode(rules), Charsets.UTF_8)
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

    /**
     * Leaves out what only works on the sender's phone. In a file that changes the user's own
     * groups, a goal or list can be one the user already has, so [keepOwn] checks those instead.
     */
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
            val keepsGoal = rules.updatesExisting || warning.focusGoalGroupId in focusIds
            if (warning.isFocusGoalRequirementEnabled && !keepsGoal) trimmedIds += group.id
            group.copy(
                websiteLists = group.websiteLists.filter {
                    rules.updatesExisting || rules.websiteLists[it.id].orEmpty().isNotEmpty()
                },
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
        return rules.copy(
            appGroups = appGroups,
            focusGroups = focusGroups,
            websiteLists = rules.websiteLists.filterKeys { it in usedLists },
            appNames = rules.appNames
                .filterKeys { it in usedPackages }
                .mapValues { (_, name) -> name.take(MAX_APP_NAME_LENGTH) },
            trimmedGroupIds = trimmedIds
        )
    }

    /**
     * Gives the groups that change one of [own] back what the file can't hold: the user's codes,
     * tags, friend, and other tools, their lists, and how the group is paused right now.
     */
    private fun keepOwn(rules: Rules, own: Settings): Rules {
        val ownApps = own.blockedAppGroups.associateBy { it.id }
        val ownFocus = own.manualFocusGroups.associateBy { it.groupId }
        val focusIds = rules.focusGroups.mapTo(hashSetOf()) { it.groupId } + ownFocus.keys
        val trimmedIds = rules.trimmedGroupIds.toMutableSet()
        val changedApps = hashSetOf<String>()
        val appGroups = rules.appGroups.map { group ->
            val mine = ownApps[group.id]?.takeIf { changedApps.add(group.id) }
            val ownLists = mine?.websiteLists.orEmpty().associateBy { it.id }
            val warning = group.warningScreenConfig
            val keepsGoal = warning.focusGoalGroupId in focusIds
            if (warning.isFocusGoalRequirementEnabled && !keepsGoal) trimmedIds += group.id
            val trimmed = group.copy(
                // A list the file only names is kept when the group already has it.
                websiteLists = group.websiteLists.mapNotNull { list ->
                    list.takeIf { rules.websiteLists[it.id].orEmpty().isNotEmpty() } ?: ownLists[list.id]
                },
                warningScreenConfig = warning.copy(
                    unlockTasks = if (mine == null) warning.unlockTasks
                    else withOwnSetups(warning.unlockTasks, mine.warningScreenConfig.unlockTasks),
                    isFocusGoalRequirementEnabled = warning.isFocusGoalRequirementEnabled && keepsGoal,
                    focusGoalGroupId = if (keepsGoal) warning.focusGoalGroupId else ""
                )
            )
            when {
                mine == null -> trimmed
                // Reading the file turned a paused group back on. It stays paused until its time.
                mine.temporarilyDisabledUntilMs > 0L -> trimmed.copy(
                    isActive = mine.isActive,
                    temporarilyDisabledUntilMs = mine.temporarilyDisabledUntilMs,
                    autoAddCheckedUntilMs = mine.autoAddCheckedUntilMs
                )
                else -> trimmed.copy(autoAddCheckedUntilMs = mine.autoAddCheckedUntilMs)
            }
        }
        val changedFocus = hashSetOf<String>()
        val focusGroups = rules.focusGroups.map { group ->
            val mine = ownFocus[group.groupId]?.takeIf { changedFocus.add(group.groupId) } ?: return@map group
            group.copy(grayscaleGroupIds = mine.grayscaleGroupIds, uiHiderScriptIds = mine.uiHiderScriptIds)
        }
        val usedLists = appGroups.flatMap { it.websiteLists }.mapTo(hashSetOf()) { it.id }
        return rules.copy(
            appGroups = appGroups,
            focusGroups = focusGroups,
            websiteLists = rules.websiteLists.filterKeys { it in usedLists },
            trimmedGroupIds = trimmedIds,
            changedAppGroupIds = changedApps,
            changedFocusGroupIds = changedFocus
        )
    }

    /** Each personal task of the file gets the user's own setup for that task, in order, if they have one. */
    private fun withOwnSetups(tasks: List<UnlockTaskSetup>, own: List<UnlockTaskSetup>): List<UnlockTaskSetup> {
        val left = own.filter { it.task in personalTasks }.toMutableList()
        return tasks.map { setup ->
            if (setup.task !in personalTasks) return@map setup
            val index = left.indexOfFirst { it.task == setup.task }
            if (index < 0) setup else left.removeAt(index).ownFieldsOnly()
        }
    }

    /**
     * Merges each group of the file that has the ID of one of [own] into it, so a file only
     * needs the fields it changes. Objects merge, and anything else the file has replaces.
     */
    private fun <T : Any> mergedIntoOwn(groups: JsonElement, own: List<T>, idField: String, id: (T) -> String): JsonElement {
        if (own.isEmpty() || !groups.isJsonArray) return groups
        val ownById = own.associateBy(id)
        val usedIds = hashSetOf<String>()
        return JsonArray().apply {
            groups.asJsonArray.forEach { group ->
                val groupId = (group as? JsonObject)?.get(idField)
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString
                val mine = groupId?.let(ownById::get)?.takeIf { usedIds.add(groupId) }
                add(if (mine == null) group else merged(gson.toJsonTree(mine).asJsonObject, group.asJsonObject))
            }
        }
    }

    private fun merged(mine: JsonObject, theirs: JsonObject): JsonObject = mine.deepCopy().apply {
        theirs.entrySet().forEach { (key, value) ->
            val old = get(key)
            add(key, if (old is JsonObject && value is JsonObject) merged(old, value) else value)
        }
    }

    private fun updatesExisting(root: JsonObject): Boolean {
        val flag = root.get(UPDATES_EXISTING) ?: return false
        require(flag.isJsonPrimitive && flag.asJsonPrimitive.isBoolean) { "Invalid $UPDATES_EXISTING" }
        return flag.asBoolean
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
