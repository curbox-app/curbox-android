package neth.iecal.curbox.data.models

import com.google.gson.TypeAdapter
import com.google.gson.annotations.JsonAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.IOException

/** The longest unlock the user can pick on the warning screen. */
const val MAX_PICKED_UNLOCK_MINUTES = 100

/** Saved as the time of a code or tag that lets the user pick how long the unlock lasts. */
const val UNLOCK_TIME_ASKED = -1L

/**
 * Something the user has to do on the warning screen before it unlocks. The names are stored, so
 * do not rename them. What each task needs is in [AppBlockerWarningScreenConfig].
 */
enum class UnlockTask { QR, TYPING, INTENT, NFC, MATH, FRIEND, EXTERNAL }

/**
 * One task of a stack and what it needs. A stack can hold the same task more than once, and each
 * copy has its own setup, such as another sentence or other codes. Only the fields of [task] count.
 * Versions up to 11 kept these fields on the warning screen itself, under the same names.
 */
data class UnlockTaskSetup(
    val task: UnlockTask = UnlockTask.INTENT,
    val qrKeys: Map<String, Long> = mapOf(), // qr code content -> Duration of unlock, or UNLOCK_TIME_ASKED
    val nfcKeys: Map<String, Long> = mapOf(), // nfc tag key (written UUID or UID) -> Duration of unlock, or UNLOCK_TIME_ASKED
    val typingSentence: String = "",
    val minIntentLength: Int = 1,
    val adaptiveMathQuestionCount: Int = 3,
    val adaptiveMathStartingLevel: Int = 3,
    val externalUnlockCondition: ExternalUnlockCondition? = null,
    /** Key shared with the friend's page, as 32 hex digits. See FriendUnlock. */
    val friendUnlockKey: String = "",
) {
    /** The same setup with every field [task] does not use back at its default. */
    fun ownFieldsOnly(): UnlockTaskSetup {
        val blank = UnlockTaskSetup(task)
        return when (task) {
            UnlockTask.QR -> blank.copy(qrKeys = qrKeys)
            UnlockTask.NFC -> blank.copy(nfcKeys = nfcKeys)
            UnlockTask.TYPING -> blank.copy(typingSentence = typingSentence)
            UnlockTask.INTENT -> blank.copy(minIntentLength = minIntentLength)
            UnlockTask.MATH -> blank.copy(
                adaptiveMathQuestionCount = adaptiveMathQuestionCount,
                adaptiveMathStartingLevel = adaptiveMathStartingLevel
            )
            UnlockTask.FRIEND -> blank.copy(friendUnlockKey = friendUnlockKey)
            UnlockTask.EXTERNAL -> blank.copy(externalUnlockCondition = externalUnlockCondition)
        }
    }
}

/** Who decides how long an unlock lasts. It is always one of these, so times never compete. */
enum class UnlockTimeSource {
    /** The warning screen: the time saved with it, or the user each time when that is allowed. */
    WARNING,

    /** The code or tag that was used. Each has its own time, or asks. */
    KEY,

    /** The friend, who picks a time with every phrase. */
    FRIEND;

    companion object {
        /** In a stack, codes and tags only prove that the user did the task. Their times are ignored. */
        fun of(tasks: List<UnlockTask>): UnlockTimeSource = when {
            UnlockTask.FRIEND in tasks -> FRIEND
            tasks.size == 1 && (UnlockTask.QR in tasks || UnlockTask.NFC in tasks) -> KEY
            else -> WARNING
        }
    }
}

/** The tasks of the stack in order, without what each one needs. */
val AppBlockerWarningScreenConfig.taskTypes: List<UnlockTask>
    get() = unlockTasks.map { it.task }

val AppBlockerWarningScreenConfig.unlockTimeSource: UnlockTimeSource
    get() = UnlockTimeSource.of(taskTypes)

//You can setup a custom message to appear here!
@JsonAdapter(WarningScreenConfigAdapterFactory::class)
data class AppBlockerWarningScreenConfig(
    @field:JsonAdapter(WarningMessagesAdapter::class)
    val message: List<String> = listOf("Message 1", "Message 2"),
    val timeInterval: Long = 120000L, // default cooldown period
    val isDynamicIntervalSettingAllowed: Boolean = false,
    val isProceedDisabled: Boolean = false,
    val isWarningDialogHidden: Boolean = false, // perform back/home action directly without showing warning screen
    val proceedDelayInSecs: Int = 15,
    val vibrateAndIncBrightness: Boolean = false,
    val proceedLimitEnabled: Boolean = false,
    val allowedProceeds: Int = 3,
    val proceedsTimeWindowMn: Long = 60L,
    /** Tasks to finish before the unlock, done one after another in this order. */
    val unlockTasks: List<UnlockTaskSetup> = listOf(),
    val isFocusGoalRequirementEnabled: Boolean = false,
    val focusGoalGroupId: String = "",
    val focusGoalRequiredMinutes: Int = 60,
    /** For app groups, grant access only for the current selected-app session. */
    val isOnOpenConfig: Boolean = false,
)

/**
 * Converts warning messages to and from the single text field the user edits.
 * Messages are separated by commas, and `\,` keeps a comma inside a message.
 */
object WarningMessageText {
    fun parse(text: String): List<String> {
        val messages = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\\' && text.getOrNull(i + 1) == ',' -> {
                    current.append(',')
                    i++
                }
                c == ',' -> {
                    messages.add(current.toString())
                    current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        messages.add(current.toString())
        return messages.map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun format(messages: List<String>): String =
        messages.joinToString(", ") { it.replace(",", "\\,") }
}

class WarningMessagesAdapter : TypeAdapter<List<String>>() {
    override fun read(reader: JsonReader): List<String> {
        // V4 stored one message. Keep it when loading settings, sync, or pending changes.
        if (reader.peek() == JsonToken.STRING) return listOf(reader.nextString())
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw IOException("Expected warning message string or array at ${reader.path}")
        }
        val messages = mutableListOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.STRING) {
                throw IOException("Expected warning message string at ${reader.path}")
            }
            messages.add(reader.nextString())
        }
        reader.endArray()
        return messages
    }

    override fun write(writer: JsonWriter, messages: List<String>) {
        writer.beginArray()
        messages.forEach { writer.value(it) }
        writer.endArray()
    }
}
