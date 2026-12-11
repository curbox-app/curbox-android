package neth.iecal.curbox.antiuninstall

import android.annotation.SuppressLint
import android.app.admin.IDevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.Process
import androidx.annotation.Keep
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.system.exitProcess

/**
 * Runs in its own process that [ShizukuSetup] starts through Shizuku with `app_process`, so it
 * has the rights of a computer connected over USB. It only makes this app the device owner.
 * It prints what Android said and exits with 0 when that worked.
 *
 * This is not a Shizuku user service. On MediaTek phones, Android crashes while Shizuku's
 * starter prepares the app for one, and Shizuku never reports it, so setup only timed out.
 */
@Keep
object ActivationMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val userId = args.firstOrNull()?.toIntOrNull()
        val result = when {
            userId == null -> OwnerActivation.Result(false, "Setup did not say which user to set up.")
            Process.myUid() !in intArrayOf(0, 2000) ->
                OwnerActivation.Result(false, "Setup needs Shizuku's shell or root access.")
            else -> try {
                OwnerActivation(
                    Build.VERSION.SDK_INT,
                    ComponentName(BuildConfig.APPLICATION_ID, AdminReceiver::class.java.name)
                        .flattenToString(),
                    ::runCommand,
                    ::refreshSetupState,
                ).activate(userId)
            } catch (e: Throwable) {
                // OwnerActivation catches exceptions, but a missing hidden method is an Error.
                OwnerActivation.Result(false, e.toString())
            }
        }
        println(result.output)
        System.out.flush()
        exitProcess(if (result.ok) 0 else 1)
    }

    /**
     * Forces the device policy service to reread the setup flag. Absent or a no-op on
     * production builds before Android 12, so the toggle is only used from there.
     */
    @SuppressLint("PrivateApi")
    private fun refreshSetupState(userId: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, Context.DEVICE_POLICY_SERVICE) as IBinder
        IDevicePolicyManager.Stub.asInterface(binder).forceUpdateUserSetupComplete(userId)
    }
}

/** Drains output while the command runs and bounds how long it may take. */
internal fun runCommand(arguments: List<String>): CommandResult {
    val process = ProcessBuilder(arguments).redirectErrorStream(true).start()
    val workers = Executors.newFixedThreadPool(2)
    try {
        val output = workers.submit<String> {
            val saved = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            process.inputStream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    val retain = minOf(read, 32_768 - saved.size())
                    if (retain > 0) saved.write(buffer, 0, retain)
                }
            }
            saved.toString("UTF-8")
        }
        // Future.get also works before Process.waitFor(timeout) on API 23 to 25.
        val exit = workers.submit<Int> { process.waitFor() }.get(30, TimeUnit.SECONDS)
        return CommandResult(exit, output.get(2, TimeUnit.SECONDS))
    } catch (e: TimeoutException) {
        throw IllegalStateException("${arguments.first()} command timed out", e)
    } finally {
        process.destroy()
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        runCatching { process.outputStream.close() }
        workers.shutdownNow()
    }
}
