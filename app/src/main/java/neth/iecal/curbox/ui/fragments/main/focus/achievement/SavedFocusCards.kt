package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONObject
import java.io.File

/**
 * Focus cards the user chose to keep. Each one is saved as a finished file, a 10 second video for a
 * timelapse card or an image for the rest, with a small thumbnail for the list. Every card has its own
 * folder, so no database change is needed and deleting a card frees all of its space.
 */
object SavedFocusCards {
    private const val DIR = "saved_focus_cards"
    private const val META = "card.json"
    private const val THUMB = "thumb.jpg"
    private const val THUMB_WIDTH = 360

    class SavedCard(val dir: File, val savedAt: Long, val endMs: Long, val focusMs: Long, val isVideo: Boolean) {
        val id: String get() = dir.name
        val media get() = File(dir, mediaName(isVideo))
        val thumb get() = File(dir, THUMB)
    }

    private fun root(context: Context) = File(context.filesDir, DIR)

    private fun mediaName(isVideo: Boolean) = if (isVideo) "card.mp4" else "card.png"

    /** [preview] is a still of the card, used for the thumbnail. */
    fun save(context: Context, achievement: FocusAchievement, media: File, isVideo: Boolean, preview: Bitmap): SavedCard {
        val savedAt = System.currentTimeMillis()
        val dir = File(root(context), savedAt.toString()).apply { mkdirs() }
        try {
            media.copyTo(File(dir, mediaName(isVideo)), overwrite = true)
            val thumb = Bitmap.createScaledBitmap(preview, THUMB_WIDTH, THUMB_WIDTH * preview.height / preview.width, true)
            File(dir, THUMB).outputStream().use { thumb.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (thumb != preview) thumb.recycle()
            // Written last, so a card that failed halfway is never listed.
            val meta = JSONObject()
                .put("savedAt", savedAt)
                .put("endMs", achievement.endMs)
                .put("focusMs", achievement.focusMs)
                .put("isVideo", isVideo)
            File(dir, META).writeText(meta.toString())
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        return SavedCard(dir, savedAt, achievement.endMs, achievement.focusMs, isVideo)
    }

    fun list(context: Context): List<SavedCard> =
        root(context).listFiles().orEmpty().mapNotNull(::read).sortedByDescending { it.savedAt }

    fun find(context: Context, id: String): SavedCard? = read(File(root(context), id))

    fun delete(card: SavedCard) {
        card.dir.deleteRecursively()
    }

    private fun read(dir: File): SavedCard? {
        val meta = runCatching { JSONObject(File(dir, META).readText()) }.getOrNull() ?: return null
        val card = SavedCard(
            dir = dir,
            savedAt = meta.optLong("savedAt"),
            endMs = meta.optLong("endMs"),
            focusMs = meta.optLong("focusMs"),
            isVideo = meta.optBoolean("isVideo")
        )
        return card.takeIf { it.media.exists() }
    }
}
