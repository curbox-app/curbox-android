package neth.iecal.curbox.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.activity.RuleImportActivity
import java.io.File

/**
 * Ask AI hands a question about Curbox to an AI app the user picks, and brings its answer back
 * as a .cbox file of rules. Curbox stays offline: it shares text the way any app shares a photo,
 * and the user can read all of it first. What the AI is told is in assets/ask_ai_prompt.txt.
 */
object AskAi {
    private const val PROMPT_FILE = "ask_ai_prompt.txt"
    private const val ANSWER_DIR = "ai_answer"
    /** Shared text crosses to the other app in one piece, and Android refuses one that is too big. */
    private const val MAX_RULES_CHARS = 100_000
    /** Finding the rules in a pasted answer is slow when it has many braces that never close. */
    private const val MAX_ANSWER_CHARS = 2_000_000
    private val placeholder = Regex("\\{\\{([A-Z]+)\\}\\}")

    class Prompt(val text: String, val rulesLeftOut: Boolean)

    suspend fun prompt(context: Context, question: String, shareRules: Boolean): Prompt = withContext(Dispatchers.IO) {
        val template = context.assets.open(PROMPT_FILE).bufferedReader().use { it.readText() }
        val rules = if (shareRules) RuleShare.encodeForAi(context).takeIf { it.length <= MAX_RULES_CHARS } else null
        val values = mapOf(
            "BUILD" to build(),
            "QUESTION" to question.trim(),
            "RULES" to if (rules == null) {
                "I didn't share my rules, so make new groups only and leave out \"updatesExisting\"."
            } else {
                "My rules right now, with their ids:\n\n```json\n$rules\n```"
            }
        )
        // One pass, so a question or rule that happens to hold a placeholder stays as it is.
        val text = placeholder.replace(template) { values[it.groupValues[1]] ?: it.value }
        Prompt(text, rulesLeftOut = shareRules && rules == null)
    }

    /** Lets the user pick the app that gets the question. */
    fun send(context: Context, prompt: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, prompt)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.ask_ai_pick_app)))
    }

    /**
     * The rules file in an answer the user copied. AI apps often give it as JSON in a code block
     * between other words, so this finds the first JSON object that is a rules file.
     */
    fun rulesIn(answer: String): String? {
        val text = answer.take(MAX_ANSWER_CHARS)
        var start = text.indexOf('{')
        while (start >= 0) {
            val end = closingBrace(text, start)
            if (end >= 0) {
                val json = text.substring(start, end + 1)
                if ("\"curbox-rules\"" in json) return json
            }
            start = text.indexOf('{', if (end >= 0) end + 1 else start + 1)
        }
        return null
    }

    /** Opens rules found in an answer the same way as a .cbox file, so the user looks them over first. */
    suspend fun openAnswer(context: Context, rules: String) {
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, ANSWER_DIR).apply {
                deleteRecursively()
                mkdirs()
            }
            File(dir, "answer.${RuleShare.EXTENSION}").apply { writeText(rules) }
        }
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.provider", file)
        RuleImportActivity.open(context, uri)
    }

    /** So the AI only suggests what this copy of Curbox can do. */
    private fun build(): String = buildList {
        add("I have Curbox ${BuildConfig.VERSION_NAME}.")
        if (!BuildConfig.SUPPORTS_UI_HIDER) add("This copy can't hide parts of other apps.")
        if (BuildConfig.FLAVOR == "playstore") {
            add("It's the Google Play version. Don't tell me to install other apps or other versions of Curbox.")
        }
    }.joinToString(" ")

    private fun closingBrace(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val char = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
            } else when (char) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return -1
    }
}
