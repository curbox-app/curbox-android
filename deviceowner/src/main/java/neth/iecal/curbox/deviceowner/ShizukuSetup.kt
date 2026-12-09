package neth.iecal.curbox.deviceowner

import android.accounts.AccountManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * Does the whole setup in one tap through Shizuku, which runs commands with the same rights as a
 * computer connected over USB.
 *
 * Android refuses a new device owner while any account is signed in. Instead of signing out, the
 * apps that own those accounts are turned off for a few seconds. Android keeps an account stored
 * while its app is still installed, it only stops listing it, so the accounts come back as they
 * were once the apps are turned on again.
 */
object ShizukuSetup {
    class Result(val ok: Boolean, val output: String)

    private const val PREFS = "shizuku_setup"
    /** Apps that are turned off right now, kept so they can be turned back on if setup is cut off. */
    private const val KEY_HIDDEN = "hidden_account_apps"

    private val ACCOUNT_LINE = Regex("""^\s+Account \{name=.*, type=([^}]+)\}\s*$""", RegexOption.MULTILINE)
    private val AUTHENTICATOR_LINE =
        Regex("""AuthenticatorDescription \{type=([^}]+)\}, ComponentInfo\{([^/}]+)/""")

    /** Shizuku owns these, and turning them off would stop the setup itself. */
    private val NEVER_HIDE = setOf("android", "moe.shizuku.privileged.api")

    /** Keeps the heartbeat from turning the apps back on in the middle of a setup. */
    @Volatile
    private var isSettingUp = false

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)

    fun hasPermission(): Boolean =
        runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    /** The apps whose accounts are signed in. Blocking. */
    fun accountApps(context: Context): List<String> {
        if (Protection.isDeviceOwner(context)) return emptyList()
        // Only the account types are read from this. Names and emails are never kept.
        val dump = shell("dumpsys account").output
        val types = ACCOUNT_LINE.findAll(dump).map { it.groupValues[1] }.toSet()
        if (types.isEmpty()) return emptyList()
        val owners = mutableMapOf<String, String>()
        AUTHENTICATOR_LINE.findAll(dump).forEach { owners[it.groupValues[1]] = it.groupValues[2] }
        runCatching {
            AccountManager.get(context).authenticatorTypes.forEach { owners.getOrPut(it.type) { it.packageName } }
        }
        return types.mapNotNull { owners[it] }
            .distinct()
            .filter { it != context.packageName && it !in NEVER_HIDE }
    }

    fun label(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)).toString()
    }.getOrDefault(pkg)

    /** Grants WRITE_SECURE_SETTINGS and makes this app the device owner. Blocking. */
    fun run(context: Context, accountApps: List<String>): Result {
        restoreHiddenApps(context)
        val pkg = context.packageName
        val grant = "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS"
        if (Protection.isDeviceOwner(context)) return shell(grant)

        isSettingUp = true
        prefs(context).edit().putStringSet(KEY_HIDDEN, accountApps.toSet()).commit()
        val disable = accountApps.joinToString("\n") { "pm disable-user --user 0 '$it' > /dev/null" }
        val enable = accountApps.joinToString("\n") { "pm enable --user 0 '$it' > /dev/null" }
        // One script, so the apps come back even if this app is closed halfway.
        // Android notices the turned off apps a moment later, so a refusal over accounts is retried.
        val result = shell(
            """
            $grant
            $disable
            status=1
            for i in 1 2 3 4 5 6 7 8 9 10; do
              out=${'$'}(dpm set-device-owner $pkg/.AdminReceiver 2>&1) && status=0
              [ ${'$'}status = 0 ] && break
              case "${'$'}out" in *ccount*) sleep 1 ;; *) break ;; esac
            done
            $enable
            echo "${'$'}out"
            exit ${'$'}status
            """.trimIndent()
        )
        isSettingUp = false
        restoreHiddenApps(context)
        return result
    }

    /** Turns back on any account app a cut off setup left turned off. Blocking. */
    fun restoreHiddenApps(context: Context) {
        val hidden = prefs(context).getStringSet(KEY_HIDDEN, null).orEmpty()
        if (hidden.isEmpty() || !isRunning() || !hasPermission()) return
        val script = hidden.joinToString("\n") { "pm enable --user 0 '$it' > /dev/null" }
        if (shell(script).ok) prefs(context).edit().remove(KEY_HIDDEN).commit()
    }

    fun restoreInBackground(context: Context) {
        val app = context.applicationContext
        if (isSettingUp || prefs(app).getStringSet(KEY_HIDDEN, null).isNullOrEmpty()) return
        Thread { restoreHiddenApps(app) }.start()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun shell(script: String): Result = try {
        val process = IShizukuService.Stub.asInterface(Shizuku.getBinder())
            .newProcess(arrayOf("sh", "-c", "{\n$script\n} 2>&1"), null, null)
        val output = ParcelFileDescriptor.AutoCloseInputStream(process.inputStream)
            .use { it.readBytes() }.toString(Charsets.UTF_8)
        ParcelFileDescriptor.AutoCloseInputStream(process.errorStream).use { it.readBytes() }
        Result(process.waitFor() == 0, output.trim())
    } catch (e: Exception) {
        Result(false, e.message.orEmpty())
    }
}
