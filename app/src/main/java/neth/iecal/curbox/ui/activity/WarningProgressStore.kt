package neth.iecal.curbox.ui.activity

import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import org.json.JSONObject

/**
 * Keeps what the user did on a warning on disk, so a restart, a tap outside the card, or a trip to
 * another app to fetch a code never loses it. Progress belongs to one warning: the same tasks, for
 * the same app, opened the same way. An unlock uses it up, and it is dropped an hour after the card
 * was last open, so an old answer never counts for a new try.
 */
internal class WarningProgressStore(context: Context, intent: Intent, isConfirmOnly: Boolean) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val key = keyOf(intent, isConfirmOnly)

    fun load(): JSONObject? = prefs.getString(key, null)?.let(::JSONObject)?.takeIf(::isFresh)

    fun save(progress: JSONObject) {
        progress.put(KEY_SAVED_AT, System.currentTimeMillis())
        // Written at once, since the app may be closed right after a task is done.
        prefs.edit(commit = true) {
            prefs.all.forEach { (otherKey, saved) ->
                if (otherKey != key && runCatching { !isFresh(JSONObject(saved as String)) }.getOrDefault(true)) {
                    remove(otherKey)
                }
            }
            putString(key, progress.toString())
        }
    }

    fun clear() = prefs.edit(commit = true) { remove(key) }

    // Moving the phone's clock can only keep progress a little longer, which gives nothing away.
    private fun isFresh(progress: JSONObject): Boolean =
        abs(System.currentTimeMillis() - progress.optLong(KEY_SAVED_AT)) <= KEEP_MS

    private companion object {
        const val PREFS = "warning_progress"
        const val KEY_SAVED_AT = "saved_at"
        const val KEEP_MS = 60 * 60_000L

        fun keyOf(intent: Intent, isConfirmOnly: Boolean): String {
            val warning = listOf(
                intent.getIntExtra("mode", 0).toString(),
                intent.getStringExtra("result_id").orEmpty(),
                intent.getStringExtra("launch_package").orEmpty(),
                isConfirmOnly.toString(),
                intent.getStringExtra("warning_config").orEmpty()
            ).joinToString("\n")
            return MessageDigest.getInstance("SHA-256").digest(warning.toByteArray())
                .joinToString("") { "%02x".format(Locale.ROOT, it) }
        }
    }
}
