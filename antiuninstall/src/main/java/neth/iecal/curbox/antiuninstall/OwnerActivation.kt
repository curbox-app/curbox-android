package neth.iecal.curbox.antiuninstall

import android.os.Build

/** The result of one shell command run inside Shizuku's process. */
internal data class CommandResult(val code: Int, val output: String) {
    fun requireSuccess(): String {
        check(code == 0) { output.ifBlank { "Command failed (exit $code)" } }
        return output.trim()
    }
}

/**
 * Makes this app the device owner from inside Shizuku's shell or root process.
 *
 * On a phone that has finished its setup wizard, Android refuses `dpm set-device-owner`
 * when any account is signed in. The fix, from the thread below, is to turn the setup
 * flag off for a moment so Android's device policy service skips that check, set the
 * owner, then turn the flag back on.
 *
 * - https://xdaforums.com/t/how-i-got-device-owner-without-factory-reset.4745834/#post-90768446
 * - https://github.com/BinTianqi/OwnDroid/issues/371
 *
 * The flag only takes effect once the device policy service rereads it, which needs
 * [refreshSetupState], a hidden call that works from Android 12. Below Android 12 the
 * toggle is skipped and setup runs plainly, so it still fails if accounts block it.
 */
internal class OwnerActivation(
    private val sdkInt: Int,
    private val adminComponent: String,
    private val command: (List<String>) -> CommandResult,
    private val refreshSetupState: (Int) -> Unit,
) {
    data class Result(val ok: Boolean, val output: String)

    fun activate(userId: Int): Result {
        fun settings(vararg args: String) =
            command(listOf("settings", "--user", userId.toString()) + args)

        var restoreSetup = false
        try {
            if (sdkInt >= Build.VERSION_CODES.S) {
                val original = settings("get", "secure", "user_setup_complete").requireSuccess()
                if (original == "1") {
                    // Restore in finally even if a later command throws.
                    restoreSetup = true
                    settings("put", "secure", "user_setup_complete", "0").requireSuccess()
                    refreshSetupState(userId)
                }
            }
            val owner = command(
                listOf("dpm", "set-device-owner", "--user", userId.toString(), adminComponent)
            )
            return Result(owner.code == 0, owner.output.trim())
        } catch (e: Exception) {
            return Result(false, e.message.orEmpty())
        } finally {
            if (restoreSetup) {
                runCatching {
                    settings("put", "secure", "user_setup_complete", "1").requireSuccess()
                    refreshSetupState(userId)
                }
            }
        }
    }
}
