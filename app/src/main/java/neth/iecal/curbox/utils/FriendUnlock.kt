package neth.iecal.curbox.utils

import android.content.Context
import androidx.core.content.edit
import neth.iecal.curbox.R
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Checks the unlock phrases a friend makes on the page in tools/friend-unlock/index.html. It works
 * like an authenticator app: the page and this phone share a key, so neither needs the internet.
 *
 * The page turns a secret that only the friend knows into the key. The user pastes that key as the
 * setup code, but the page only takes the secret, so the user cannot make phrases from the code.
 *
 * A phrase is a 40 bit number written as 4 words of 10 bits each:
 *   19 bits  unlock length (4), end of the phrase in 5 minute slots (11), counter (4)
 *   21 bits  tag that only someone with the key can make
 * The first part is mixed with a mask made from the tag, so phrases do not look alike.
 *
 * The page has its own copy of this format, [UNLOCK_MINUTES], and the word list. Change them
 * together, and only in a way that keeps the pages and phones already paired working.
 */
object FriendUnlock {
    const val PAGE_URL = "https://curbox.app/friend-unlock/"
    const val WORD_COUNT = 4

    /** The last one is a phrase that turns a block off, which a phrase with a time cannot do. */
    private val UNLOCK_MINUTES =
        intArrayOf(5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240, 360, 480, 720, 1440, 0)
    const val MAX_UNLOCK_MS = 1440 * 60_000L

    private const val WORD_BITS = 10
    // Words differ in their first 4 letters, so a small typo or autocorrect after that is fine.
    private const val WORD_PREFIX = 4
    private const val TAG_BITS = 21
    private const val DETAILS_BITS = 19
    private const val SLOT_MS = 5 * 60_000L
    private const val SLOT_RANGE = 2048L

    private const val PREFS = "friend_unlock"
    private const val KEY_USED = "used_phrases"
    private const val MAX_USED = 500

    private val KEY_FORMAT = Regex("[0-9a-f]{32}")
    private val SETUP_CODE = Regex("(?:[0-9a-f]{4}[\\s-]*){9}")

    sealed class Result {
        data class Valid(val phrase: Long, val unlockMs: Long) : Result() {
            val turnsBlockOff get() = unlockMs == 0L
        }
        object Wrong : Result()
        object Expired : Result()
        object Used : Result()
    }

    fun isKey(key: String): Boolean = KEY_FORMAT.matches(key)

    /** Finds the setup code in [text], which may be the friend's whole message. */
    fun keyFromSetupCode(text: String): String? {
        val code = SETUP_CODE.find(text.lowercase(Locale.ROOT))?.value ?: return null
        val digits = code.filter(Char::isLetterOrDigit)
        val key = digits.take(32)
        return key.takeIf { digits.drop(32) == checkOf(key) }
    }

    fun setupCode(key: String): String =
        if (isKey(key)) (key + checkOf(key)).chunked(4).joinToString("-") else ""

    /** The page uses the end of this link to tell the friend when they typed another secret. */
    fun askUrl(key: String): String = if (isKey(key)) "$PAGE_URL#${checkOf(key)}" else PAGE_URL

    fun wordsIn(text: String): List<String> =
        text.lowercase(Locale.ROOT).split(Regex("[^a-z]+")).filter { it.isNotEmpty() }

    fun check(
        context: Context,
        key: String,
        text: String,
        now: Long = System.currentTimeMillis()
    ): Result {
        if (!isKey(key)) return Result.Wrong
        val list = context.resources.openRawResource(R.raw.friend_unlock_words)
            .bufferedReader().use { it.readLines() }
        val phrase = decode(list, key, wordsIn(text), now)
        return if (phrase is Result.Valid && isUsed(context, phrase.phrase)) {
            Result.Used
        } else {
            phrase
        }
    }

    internal fun decode(list: List<String>, key: String, words: List<String>, now: Long): Result {
        if (words.size != WORD_COUNT) return Result.Wrong
        var phrase = 0L
        words.forEach { word ->
            val index = list.indexOfFirst { it.take(WORD_PREFIX) == word.take(WORD_PREFIX) }
            if (index < 0) return Result.Wrong
            phrase = (phrase shl WORD_BITS) or index.toLong()
        }

        val tag = (phrase and ((1L shl TAG_BITS) - 1)).toInt()
        val details = (phrase shr TAG_BITS).toInt() xor hmac(key, "mask:$tag", DETAILS_BITS)
        val lengthIndex = details shr 15
        val counter = details and 15
        // Only the end of the slot number fits in the phrase. The rest is whatever is closest to now.
        val nowSlot = now / SLOT_MS
        var slotsLeft = Math.floorMod(((details shr 4) and 2047) - nowSlot, SLOT_RANGE)
        if (slotsLeft > SLOT_RANGE / 2) slotsLeft -= SLOT_RANGE
        val endSlot = nowSlot + slotsLeft

        return when {
            hmac(key, "phrase:$lengthIndex:$endSlot:$counter", TAG_BITS) != tag -> Result.Wrong
            slotsLeft <= 0 -> Result.Expired
            else -> Result.Valid(phrase, UNLOCK_MINUTES[lengthIndex] * 60_000L)
        }
    }

    fun markUsed(context: Context, phrase: Long) {
        // Kept by count and not by time, so moving the phone's clock never frees a used phrase.
        val used = (usedPhrases(context) + phrase.toString()).takeLast(MAX_USED)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit { putString(KEY_USED, used.joinToString(",")) }
    }

    fun isUsed(context: Context, phrase: Long): Boolean = phrase.toString() in usedPhrases(context)

    private fun usedPhrases(context: Context): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_USED, "").orEmpty().split(",").filter { it.isNotEmpty() }

    private fun checkOf(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(bytesOf(key))
            .take(2).joinToString("") { "%02x".format(Locale.ROOT, it) }

    /** The first [bits] bits of the HMAC of [message]. */
    private fun hmac(key: String, message: String, bits: Int): Int {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(bytesOf(key), "HmacSHA256"))
        return ByteBuffer.wrap(mac.doFinal(message.toByteArray())).int ushr (32 - bits)
    }

    private fun bytesOf(key: String): ByteArray =
        key.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
