package neth.iecal.curbox.antiuninstall

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.Process
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * Does the whole setup in one tap through Shizuku, which runs commands with the same rights as a
 * computer connected over USB.
 *
 * Granting WRITE_SECURE_SETTINGS is a plain shell command. Making this app the device owner needs
 * app code to run with those rights, so that part starts [ActivationMain] in its own process,
 * which does the work in [OwnerActivation].
 */
object ShizukuSetup {
    class Result(val ok: Boolean, val output: String)

    /** Why Android refused, so the screen can say what to do about it. */
    enum class Problem { ACCOUNTS, OTHER_USERS, CURBOX_OWNER, OTHER_OWNER, BLOCKED_BY_PHONE, SHIZUKU_STOPPED, UNKNOWN }

    private const val ADMIN_REMOVAL_WAIT_MS = 5_000L

    /** Held while setting up, so two taps never overlap. */
    private val lock = Any()

    @Volatile
    private var isSettingUp = false

    /** True while a setup runs, also for a screen made again since it started. */
    fun isBusy(): Boolean = isSettingUp

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)

    fun hasPermission(): Boolean =
        runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    fun label(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)).toString()
    }.getOrDefault(pkg)

    /** Grants WRITE_SECURE_SETTINGS and makes this app the device owner. Blocking. Two calls never overlap. */
    fun run(context: Context): Result = synchronized(lock) {
        isSettingUp = true
        try {
            setUp(context)
        } finally {
            isSettingUp = false
        }
    }

    private fun setUp(context: Context): Result {
        val grant = shell("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
        if (Protection.isDeviceOwner(context)) return grant
        val owner = setOwner(context)
        return Result(grant.ok && owner.ok, joinOutput(grant, owner))
    }

    private fun setOwner(context: Context): Result {
        waitForAdminRemoval(context)
        return activateOwner(context)
    }

    /**
     * Starts [ActivationMain] from this app's APK in a process Shizuku runs, the way Shizuku
     * starts its own code, and waits for it to make this app the device owner. Blocking.
     */
    private fun activateOwner(context: Context): Result = shell(
        "CLASSPATH='${context.packageCodePath}' /system/bin/app_process /system/bin " +
            "--nice-name=${context.packageName}:owner_activation " +
            "${ActivationMain::class.java.name} ${Process.myUserHandle().hashCode()}"
    )

    private fun joinOutput(vararg results: Result) =
        results.map { it.output }.filter { it.isNotBlank() }.joinToString("\n")

    /**
     * Android 14 and newer check accounts twice. The first check reads a list Android only updates
     * when an account is added or removed, and a refusal there names accounts. The second reads
     * the accounts right then, and refuses with only "Can't set package ... as device owner".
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
