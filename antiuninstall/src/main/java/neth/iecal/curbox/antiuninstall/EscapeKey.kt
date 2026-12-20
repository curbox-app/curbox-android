package neth.iecal.curbox.antiuninstall

import android.content.Context
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale

/**
 * Lets an escape key from the Curbox developer unlock this app, for someone stuck behind their own
 * lock. This app's screen shows the request code and takes the key, and so does Curbox, which asks
 * this app for the code and passes the key on. Either still works if the other app's screen breaks.
 * This app checks every key itself, since any app named like a Curbox debug build could ask.
 * Once used, the request code changes, so a key works only once.
 *
 * Curbox's `utils/EscapeKey.kt` and tools/escape-key hold the same format and public key, so change
 * all three together.
 */
object EscapeKey {
    private const val PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEGgYpPruGZ3el0VTd0iJaqcIZ/e/3xoB0XqXRw04//kXrahadLf/g7OX+EvZSerQvHl+wrG7PcI4BRXkvKofHDw=="

    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val REQUEST_LENGTH = 10
    private const val EXPIRY_BYTES = 4
    private const val SIGNATURE_BYTES = 64
    private const val KEY_LENGTH = ((EXPIRY_BYTES + SIGNATURE_BYTES) * 8 + 4) / 5

    private const val KEY_REQUEST = "request"

    private fun prefs(context: Context) = context.getSharedPreferences("escape_key", Context.MODE_PRIVATE)

    fun requestCode(context: Context): String {
        prefs(context).getString(KEY_REQUEST, null)?.let { return it }
        val random = SecureRandom()
        val code = String(CharArray(REQUEST_LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
        prefs(context).edit().putString(KEY_REQUEST, code).commit()
        return code
    }

    enum class Check { VALID, WRONG, EXPIRED }

    /** Unlocks if [text] is a key for the current request code that has not run out. */
    fun unlock(context: Context, text: String): Check {
        val check = check(requestCode(context), text, System.currentTimeMillis())
        if (check != Check.VALID) return check
        prefs(context).edit().remove(KEY_REQUEST).commit()
        if (Lock.isLocked(context)) Lock.unlock(context)
        return check
    }

    /** Checks the signature first, so a key for another phone never reads as run out. */
    private fun check(request: String, text: String, nowMs: Long): Check {
        val code = text.uppercase(Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }
            .replace('O', '0').replace('I', '1').replace('L', '1')
        if (code.length != KEY_LENGTH || code.any { it !in ALPHABET }) return Check.WRONG
        val bytes = decode(code)
        val expiresAtMinutes = ByteBuffer.wrap(bytes, 0, EXPIRY_BYTES).int.toLong() and 0xFFFFFFFFL
        val isSigned = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(
                    KeyFactory.getInstance("EC")
                        .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_KEY)))
                )
                update("curbox-escape:1:$request:$expiresAtMinutes".toByteArray(Charsets.UTF_8))
                verify(der(bytes.copyOfRange(EXPIRY_BYTES, EXPIRY_BYTES + SIGNATURE_BYTES)))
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
