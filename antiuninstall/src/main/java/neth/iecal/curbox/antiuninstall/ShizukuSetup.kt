package neth.iecal.curbox.antiuninstall

import android.accounts.AccountManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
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
 * were once the apps are turned on again. [SetupAccount] makes Android notice they are gone.
 *
 * Turning an app off is not free: Android can also drop its home screen widgets, and if it was a
 * default app, such as the keyboard, pick another. So setup first tries without turning anything
 * off, and does it only when Android refused over accounts, which it checks last.
 */
object ShizukuSetup {
    class Result(val ok: Boolean, val output: String)

    /** Why Android refused, so the screen can say what to do about it. */
    enum class Problem { ACCOUNTS, OTHER_USERS, CURBOX_OWNER, OTHER_OWNER, BLOCKED_BY_PHONE, SHIZUKU_STOPPED, UNKNOWN }

    private const val PREFS = "shizuku_setup"
    /** Apps that are turned off right now, kept so they can be turned back on if setup is cut off. */
    private const val KEY_HIDDEN = "hidden_account_apps"
    private const val OWNER_ATTEMPTS = 10
    private const val ADMIN_REMOVAL_WAIT_MS = 5_000L

    private val ACCOUNT_LINE = Regex("""^\s+Account \{name=.*, type=([^}]+)\}\s*$""", RegexOption.MULTILINE)
    private val AUTHENTICATOR_LINE =
        Regex("""AuthenticatorDescription \{type=([^}]+)\}, ComponentInfo\{([^/}]+)/""")

    /** Shizuku owns these, and turning them off would stop the setup itself. */
    private val NEVER_HIDE = setOf("android", "moe.shizuku.privileged.api")

    /** Held while setting up and while turning apps back on, so neither runs in the middle of the other. */
    private val lock = Any()

    @Volatile
    private var isSettingUp = false

    /** True while a setup runs, also for a screen made again since it started. */
    fun isBusy(): Boolean = isSettingUp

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

    /**
     * Grants WRITE_SECURE_SETTINGS and makes this app the device owner. Blocking. With no
     * [accountApps] it tries once and turns nothing off. Two calls never overlap.
     */
    fun run(context: Context, accountApps: List<String>): Result = synchronized(lock) {
        isSettingUp = true
        try {
            setUp(context, accountApps)
        } finally {
            restoreHiddenApps(context)
            isSettingUp = false
        }
    }

    private fun setUp(context: Context, accountApps: List<String>): Result {
        restoreHiddenApps(context)
        val grant = shell("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
        if (Protection.isDeviceOwner(context)) return grant
        if (accountApps.isEmpty()) {
            val owner = setOwner(context)
            return Result(grant.ok && owner.ok, joinOutput(grant, owner))
        }

        // Saved before they are turned off, so they can be turned back on if setup is cut off. Any
        // left off by an earlier setup stay on the list.
        prefs(context).edit().putStringSet(KEY_HIDDEN, accountApps.toSet() + pausedApps(context)).commit()
        SetupAccount.start(context)
        val disable = shell(accountApps.joinToString("\n") { "pm disable-user --user 0 '$it' > /dev/null" })
        // Android notices the turned off apps a moment later, so a refusal over accounts is retried.
        var owner = setOwner(context)
        var attempts = 1
        while (!Protection.isDeviceOwner(context) && shouldRetryOwner(owner.output) && attempts < OWNER_ATTEMPTS) {
            SetupAccount.nudge(context)
            Thread.sleep(1_000L)
            owner = setOwner(context)
            attempts++
        }
        return Result(grant.ok && owner.ok, joinOutput(grant, disable, owner))
    }

    private fun setOwner(context: Context): Result {
        waitForAdminRemoval(context)
        return shell("dpm set-device-owner ${context.packageName}/.AdminReceiver")
    }

    private fun joinOutput(vararg results: Result) =
        results.map { it.output }.filter { it.isNotBlank() }.joinToString("\n")

    private fun shouldRetryOwner(output: String) =
        isAboutAccounts(output) || output.contains("being removed", ignoreCase = true)

    /**
     * Android 14 and newer check accounts twice. The first check reads a list Android only updates
     * when an account is added or removed, and a refusal there names accounts. The second reads
     * the accounts right then, and refuses with only "Can't set package ... as device owner". A
     * test build installed from Android Studio skips the second check, which is why setup could
     * work there and still fail in a release build.
     */
    private fun isAboutAccounts(output: String) =
        output.contains("account", ignoreCase = true) || output.contains("Can't set package", ignoreCase = true)

    /** Reads what Android said when it refused. Android checks accounts last, after everything else. */
    fun problem(context: Context, output: String): Problem = when {
        output.contains("several users", ignoreCase = true) -> Problem.OTHER_USERS
        // "already set" names another device owner. A profile owner blocks setup the same way.
        output.contains("already set", ignoreCase = true) || output.contains("profile owner", ignoreCase = true) ->
            if (isCurboxOwner(context)) Problem.CURBOX_OWNER else Problem.OTHER_OWNER
        isAboutAccounts(output) -> Problem.ACCOUNTS
        !isRunning() -> Problem.SHIZUKU_STOPPED
        // Xiaomi phones refuse these over USB debugging until a second switch is on.
        output.contains("Neither user", ignoreCase = true) -> Problem.BLOCKED_BY_PHONE
        else -> Problem.UNKNOWN
    }

    /** Curbox can make itself the device owner on its own, which leaves no room for this app. */
    private fun isCurboxOwner(context: Context): Boolean {
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        return Protection.CURBOX_PACKAGES.any { runCatching { dpm.isDeviceOwnerApp(it) }.getOrDefault(false) }
    }

    /**
     * A refused `dpm set-device-owner` removes the admin it just added, but Android only finishes
     * once [AdminReceiver] gets its disabled broadcast. Trying again before that fails with
     * "Trying to set an admin which is being removed".
     */
    private fun waitForAdminRemoval(context: Context) {
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
        val admin = ComponentName(context, AdminReceiver::class.java)
        val deadline = System.currentTimeMillis() + ADMIN_REMOVAL_WAIT_MS
        while (dpm.isAdminActive(admin) && System.currentTimeMillis() < deadline) {
            Thread.sleep(200L)
        }
    }

    /**
     * Undoes what a cut off setup left behind: turns the account apps back on and removes the
     * [SetupAccount] type. An app is only forgotten once Android says it is on again, or gone.
     * Blocking.
     */
    fun restoreHiddenApps(context: Context): Unit = synchronized(lock) {
        SetupAccount.finish(context)
        // Apps the user already turned back on in Settings need nothing more.
        var hidden = pausedApps(context)
        if (hidden.isNotEmpty() && isRunning() && hasPermission()) {
            val result = shell(
                hidden.joinToString("\n") { "pm enable --user 0 '$it' > /dev/null" } +
                    "\npm list packages -d --user 0"
            )
            if (result.ok) {
                val stillOff = result.output.lines().map { it.trim().removePrefix("package:") }.toSet()
                hidden = hidden.filter { it in stillOff }
            }
        }
        prefs(context).edit().apply {
            if (hidden.isEmpty()) remove(KEY_HIDDEN) else putStringSet(KEY_HIDDEN, hidden.toSet())
        }.commit()
    }

    /** The apps setup turned off that are still off, so the screen can say how to bring them back. */
    fun pausedApps(context: Context): List<String> =
        prefs(context).getStringSet(KEY_HIDDEN, null).orEmpty().filter { isOff(context, it) }

    private fun isOff(context: Context, pkg: String): Boolean = try {
        context.packageManager.getApplicationEnabledSetting(pkg).let {
            it != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && it != PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
    } catch (_: IllegalArgumentException) {
        // Android won't say, so it counts as off rather than be forgotten while it still is.
        true
    }

    fun restoreInBackground(context: Context) {
        val app = context.applicationContext
        if (isSettingUp) return
        if (prefs(app).getStringSet(KEY_HIDDEN, null).isNullOrEmpty() && !SetupAccount.isOn(app)) return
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
