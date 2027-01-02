package neth.iecal.curbox.data.models

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSyntaxException
import com.google.gson.TypeAdapter
import com.google.gson.TypeAdapterFactory
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter

private const val UNLOCK_TASKS = "unlockTasks"

/** The switches versions up to 8 saved, in the order their warning screen looked at them. */
private val OLD_TASK_SWITCHES = listOf(
    "isIntentRequirementEnabled" to UnlockTask.INTENT,
    "isTypingRequirementEnabled" to UnlockTask.TYPING,
    "isAdaptiveMathRequirementEnabled" to UnlockTask.MATH,
    "isQrUnlockRequirementEnabled" to UnlockTask.QR,
    "isNfcUnlockRequirementEnabled" to UnlockTask.NFC,
    "isFriendUnlockRequirementEnabled" to UnlockTask.FRIEND
)

/**
 * Loads warning screens saved before tasks could be stacked, when each task had its own switch, and
 * before a stack could hold the same task twice, when what each task needs sat on the warning screen.
 * It runs whenever one is read, so waiting changes and backups are converted like settings are.
 */
class WarningScreenConfigAdapterFactory : TypeAdapterFactory {
    override fun <T> create(gson: Gson, type: TypeToken<T>): TypeAdapter<T>? {
        if (type.rawType != AppBlockerWarningScreenConfig::class.java) return null
        val delegate = gson.getDelegateAdapter(this, type)
        return object : TypeAdapter<T>() {
            override fun write(writer: JsonWriter, value: T) = delegate.write(writer, value)

            override fun read(reader: JsonReader): T {
                val json = JsonParser.parseReader(reader) as? JsonObject
                    ?: throw JsonSyntaxException("Expected a warning screen at ${reader.path}")
                json.add(UNLOCK_TASKS, json.readUnlockTasks(gson))
                return delegate.fromJsonTree(json)
            }
        }
    }
}

private fun JsonObject.readUnlockTasks(gson: Gson): JsonArray {
    val saved = get(UNLOCK_TASKS) as? JsonArray
    if (saved != null && saved.any { it is JsonObject }) {
        // Gson would load a task from a newer version as null, so unknown ones are left out.
        return JsonArray().apply {
            saved.filter { it is JsonObject && taskNamed(it.get("task")) != null }.forEach(::add)
        }
    }
    val tasks = saved?.mapNotNull(::taskNamed)?.distinct() ?: oldTaskSwitches()
    // The fields each task needs have the same names they had on the warning screen.
    val sharedSetup = gson.fromJson(this, UnlockTaskSetup::class.java)
    return JsonArray().apply {
        tasks.forEach { add(gson.toJsonTree(sharedSetup.copy(task = it).ownFieldsOnly())) }
    }
}

private fun taskNamed(name: JsonElement?): UnlockTask? =
    UnlockTask.values().find { it.name == (name as? JsonPrimitive)?.asString }

private fun JsonObject.oldTaskSwitches(): List<UnlockTask> {
    val tasks = OLD_TASK_SWITCHES
        .filter { (switch, _) -> (get(switch) as? JsonPrimitive)?.asBoolean == true }
        .map { (_, task) -> task }
    // Picking another app's goal had no switch. It was on when a goal was saved.
    return if (get("externalUnlockCondition") is JsonObject) tasks + UnlockTask.EXTERNAL else tasks
}
