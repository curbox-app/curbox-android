package neth.iecal.curbox.utils

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale

/**
 * The way out for someone stuck behind their own locks. The phone shows a request code, the user
 * sends it to the Curbox developer, who makes an escape key for it with tools/escape-key. A valid
 * key starts every waiting change, turns the settings change delay and "After I unlock" off, and
 * unlocks Commitment Lock, all at once.
 *
 * Curbox is open source, so the key is signed: the developer keeps the private half and the apps
 * hold only [PUBLIC_KEY]. A key fits only the request code it was made for and stops working at the
 * time the developer picked. Once a key is used the request code changes, so it works only once.
 *
 * While Commitment Lock is set up, the request code is that app's, so it can check the key
 * itself before it unlocks. Its `EscapeKey.kt` and the tool hold the same format and public key, so
 * change all three together.
 */
object EscapeKey {
    private const val PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEGgYpPruGZ3el0VTd0iJaqcIZ/e/3xoB0XqXRw04//kXrahadLf/g7OX+EvZSerQvHl+wrG7PcI4BRXkvKofHDw=="

    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val REQUEST_LENGTH = 10
    private const val EXPIRY_BYTES = 4
    private const val SIGNATURE_BYTES = 64
    private const val KEY_LENGTH = ((EXPIRY_BYTES + SIGNATURE_BYTES) * 8 + 4) / 5

    private const val PREFS = "escape_key"
    private const val KEY_REQUEST = "request"

    /** [opensLock] is false when Commitment Lock can't take keys, so a key leaves it locked. */
    data class Request(val code: String, val opensLock: Boolean) {
        val shown get() = code.chunked(5).joinToString("-")
    }

    enum class Check { VALID, WRONG, EXPIRED }

    sealed class Result {
        /** [stillLocked] is true when Commitment Lock is still locked afterwards. */
        data class Used(val stillLocked: Boolean) : Result()
        object Wrong : Result()
        object Expired : Result()
    }

    /** Blocking. The code the user sends to ask for a key. */
    fun request(context: Context): Request {
        val fromLock = AntiUninstallBridge.escapeRequest(context)?.let(::normalize)
            ?.takeIf { it.length == REQUEST_LENGTH }
        return Request(fromLock ?: ownRequest(context), opensLock = fromLock != null)
    }

    suspend fun use(context: Context, text: String): Result = withContext(Dispatchers.IO) {
        val dataStore = DataStoreManager(context)
        val request = request(context)
        // The phone's clock, as in Commitment Lock. The wait clock stays ahead for good if the
        // phone's clock was ahead when it started, and then every key would read as run out.
        // Setting the clock back can only bring back a key made for this code and never used.
        when (check(request.code, text, System.currentTimeMillis())) {
            Check.WRONG -> Result.Wrong
            Check.EXPIRED -> Result.Expired
            // Finished even if the screen closes, so a key never opens only half of the locks.
            Check.VALID -> withContext(NonCancellable) {
                if (request.opensLock) {
                    AntiUninstallBridge.useEscapeKey(context, text)
                } else {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit(commit = true) { remove(KEY_REQUEST) }
                }
                dataStore.clearAllWaits()
                Result.Used(stillLocked = AntiUninstallBridge.isLocked(context))
            }
        }
    }

    internal fun check(request: String, text: String, nowMs: Long, publicKey: String = PUBLIC_KEY): Check {
        val code = normalize(text)
        if (code == null || code.length != KEY_LENGTH) return Check.WRONG
        val bytes = decode(code)
        val expiresAtMinutes = ByteBuffer.wrap(bytes, 0, EXPIRY_BYTES).int.toLong() and 0xFFFFFFFFL
        val signature = bytes.copyOfRange(EXPIRY_BYTES, EXPIRY_BYTES + SIGNATURE_BYTES)
        val isSigned = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(
                    KeyFactory.getInstance("EC")
                        .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
                )
                update("curbox-escape:1:$request:$expiresAtMinutes".toByteArray(Charsets.UTF_8))
                verify(der(signature))
            }
        } catch (e: GeneralSecurityException) {
            false
        }
        return when {
            !isSigned -> Check.WRONG
            nowMs >= expiresAtMinutes * 60_000L -> Check.EXPIRED
            else -> Check.VALID
        }
    }

    private fun ownRequest(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_REQUEST, null)?.let { return it }
        val random = SecureRandom()
        val code = String(CharArray(REQUEST_LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
        prefs.edit(commit = true) { putString(KEY_REQUEST, code) }
        return code
    }

    /** Upper case without spaces or dashes, reading O as 0 and I or L as 1. Null if anything else is left. */
    private fun normalize(text: String): String? {
        val code = text.uppercase(Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }
            .replace('O', '0').replace('I', '1').replace('L', '1')
        return code.takeIf { it.all { c -> c in ALPHABET } }
    }

    private fun decode(code: String): ByteArray {
        val out = ByteArray(code.length * 5 / 8)
        var buffer = 0
        var bits = 0
        var index = 0
        code.forEach { c ->
            buffer = (buffer shl 5) or ALPHABET.indexOf(c)
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out[index++] = (buffer shr bits).toByte()
                buffer = buffer and ((1 shl bits) - 1)
            }
        }
        return out
    }

    /** Java checks signatures in DER form. The tool writes r and s side by side to keep keys short. */
    private fun der(raw: ByteArray): ByteArray {
        fun integer(part: ByteArray): ByteArray {
            val trimmed = part.dropWhile { it == 0.toByte() }.toByteArray()
            val value = if (trimmed.isEmpty() || trimmed[0] < 0) byteArrayOf(0) + trimmed else trimmed
            return byteArrayOf(0x02, value.size.toByte()) + value
        }
        val half = raw.size / 2
        val body = integer(raw.copyOfRange(0, half)) + integer(raw.copyOfRange(half, raw.size))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }
}
