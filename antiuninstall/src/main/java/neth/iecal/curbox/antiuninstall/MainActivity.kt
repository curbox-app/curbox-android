package neth.iecal.curbox.antiuninstall

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.antiuninstall.databinding.ActivityMainBinding
import neth.iecal.curbox.antiuninstall.databinding.DialogPasswordBinding
import neth.iecal.curbox.antiuninstall.databinding.DialogTermsBinding
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var released = false
    /** From the tap until setup ends, including while the account dialog is open. */
    private var settingUp = false
    private val handler = Handler(Looper.getMainLooper())
    private val refreshLoop = object : Runnable {
        override fun run() {
            Lock.tick(this@MainActivity)
            refresh()
            handler.postDelayed(this, 1_000L)
        }
    }

    private val chipDays = mapOf(
        R.id.chipDays1 to 1,
        R.id.chipDays3 to 3,
        R.id.chipDays7 to 7,
        R.id.chipDays14 to 14,
        R.id.chipDays30 to 30
    )

    private val shizukuChanged = Shizuku.OnBinderReceivedListener { runOnUiThread { refresh() } }
    private val shizukuDead = Shizuku.OnBinderDeadListener { runOnUiThread { refresh() } }
    private val shizukuPermission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code != SHIZUKU_REQUEST) return@OnRequestPermissionResultListener
        runOnUiThread {
            if (result == PackageManager.PERMISSION_GRANTED) {
                startSetup()
            } else {
                Toast.makeText(this, R.string.setup_permission_denied, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 10 and older can't stop Curbox from being force stopped or cleared.
        binding.intro.setText(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) R.string.intro else R.string.intro_old_android
        )

        Shizuku.addBinderReceivedListenerSticky(shizukuChanged)
        Shizuku.addBinderDeadListener(shizukuDead)
        Shizuku.addRequestPermissionResultListener(shizukuPermission)

        binding.shizukuButton.setOnClickListener { onShizukuClicked() }
        binding.pausedButton.setOnClickListener {
            ShizukuSetup.pausedApps(this).firstOrNull()?.let { openAppSettings(it) }
        }
        binding.copyButton.setOnClickListener {
            val text = getString(R.string.command_setup)
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(text, text))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }

        binding.cardWait.setOnClickListener { selectPassword(false) }
        binding.cardPassword.setOnClickListener { selectPassword(true) }
        binding.chipsDays.children.forEach { chip -> chip.setOnClickListener { renderForm() } }
        binding.inputDays.doAfterTextChanged { binding.inputLayoutDays.error = null }
        binding.inputPassword.doAfterTextChanged { binding.inputLayoutPassword.error = null }
        binding.inputConfirm.doAfterTextChanged { binding.inputLayoutConfirm.error = null }
        binding.lockButton.setOnClickListener { onLockClicked() }
        binding.removeButton.setOnClickListener { confirmRemove() }

        binding.unlockButton.setOnClickListener {
            if (Lock.mode(this) == Lock.Mode.PASSWORD) askForPassword() else confirmUnlockWait()
        }
        binding.keepLockedButton.setOnClickListener {
            Lock.keepLocked(this)
            refresh()
        }
        renderForm()
        maybeShowTerms()
    }

    override fun onResume() {
        super.onResume()
        GuardService.start(this)
        ShizukuSetup.restoreInBackground(this)
        handler.post(refreshLoop)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshLoop)
        super.onPause()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(shizukuChanged)
        Shizuku.removeBinderDeadListener(shizukuDead)
        Shizuku.removeRequestPermissionResultListener(shizukuPermission)
        super.onDestroy()
    }

    private fun refresh() {
        val isOwner = Protection.isDeviceOwner(this)
        val setUp = Protection.isSetUp(this)
        val locked = Lock.isLocked(this)
        val busy = settingUp || ShizukuSetup.isBusy()

        binding.status.text = getString(
            when {
                locked -> R.string.status_locked
                !setUp -> R.string.status_not_set_up
                else -> R.string.status_unlocked
            }
        )
        binding.releasedText.isVisible = released && !isOwner
        binding.setupCard.isVisible = !setUp && !released
        refreshPausedApps(busy)
        if (!setUp) refreshSetup(busy)
        // Shown while locked even if a grant was taken back since, so the lock can always be opened.
        val showLock = setUp || locked
        binding.curboxMissing.isVisible = showLock && Protection.installedCurbox(this).isEmpty()
        binding.lockSection.isVisible = showLock
        if (!showLock) return

        binding.lockedGroup.isVisible = locked
        binding.unlockedGroup.isVisible = !locked
        if (!locked) {
            binding.lockStatus.text = getString(R.string.unlocked_help)
            return
        }

        val left = Lock.timeLeft(this)
        binding.lockStatus.text = when {
            left != null -> getString(R.string.unlocking, formatRemaining(left))
            Lock.mode(this) == Lock.Mode.PASSWORD -> getString(R.string.locked_password)
            else -> Lock.waitDays(this).let { resources.getQuantityString(R.plurals.locked_wait, it, it) }
        }
        binding.unlockButton.isVisible = left == null
        binding.keepLockedButton.isVisible = left != null
        // USB debugging is only chosen while setting the lock, so a stray tap here can't cut off adb.
        binding.adbLockedText.text =
            getString(if (Lock.blocksAdb(this)) R.string.adb_locked else R.string.adb_open)
    }

    private fun refreshSetup(busy: Boolean) {
        val running = ShizukuSetup.isRunning()
        binding.setupText.text = getString(
            when {
                busy -> R.string.setup_running
                running -> R.string.setup_shizuku_ready
                else -> R.string.setup_shizuku_missing
            }
        )
        binding.shizukuButton.text = getString(
            when {
                running -> R.string.setup_shizuku
                isShizukuInstalled() -> R.string.setup_shizuku_start
                else -> R.string.setup_shizuku_get
            }
        )
        binding.shizukuButton.isEnabled = !busy
        binding.setupProgress.isVisible = busy
        val failure = if (busy) null else lastFailure
        binding.setupError.isVisible = failure != null
        binding.setupError.text = failure
    }

    /**
     * Warns about account apps a cut off setup left turned off. Android does not turn them back on
     * by itself, and one of them is often Google Play services.
     */
    private fun refreshPausedApps(busy: Boolean) {
        val paused = if (busy) emptyList() else ShizukuSetup.pausedApps(this)
        binding.pausedGroup.isVisible = paused.isNotEmpty()
        if (paused.isNotEmpty()) {
            binding.pausedText.text = getString(
                R.string.paused_apps,
                paused.joinToString(", ") { ShizukuSetup.label(this, it) }
            )
        }
    }

    private fun openAppSettings(pkg: String) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
        } catch (_: ActivityNotFoundException) {
        }
    }

    // Terms

    private fun maybeShowTerms() {
        val prefs = getSharedPreferences(PREFS_APP, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ACCEPTED_TERMS, false)) {
            maybeShowTryFirst()
            return
        }

        val termsBinding = DialogTermsBinding.inflate(layoutInflater)
        termsBinding.termsLink.setOnClickListener { openUrl(getString(R.string.terms_url)) }
        termsBinding.privacyLink.setOnClickListener { openUrl(getString(R.string.privacy_url)) }

        MaterialAlertDialogBuilder(this)
            .setView(termsBinding.root)
            .setCancelable(false)
            .setPositiveButton(R.string.terms_agree) { _, _ ->
                prefs.edit().putBoolean(KEY_ACCEPTED_TERMS, true).apply()
                maybeShowTryFirst()
            }
            .setNegativeButton(R.string.terms_exit) { _, _ -> finishAffinity() }
            .show()
    }

    /** Warns before setup that a lock can't be taken back quickly. The button waits so it gets read. */
    private fun maybeShowTryFirst() {
        val prefs = getSharedPreferences(PREFS_APP, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SAW_TRY_FIRST, false) || Protection.isSetUp(this)) return

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.try_first_title)
            .setMessage(R.string.try_first_message)
            .setCancelable(false)
            .setPositiveButton(R.string.try_first_agree) { _, _ ->
                prefs.edit().putBoolean(KEY_SAW_TRY_FIRST, true).apply()
            }
            .setNegativeButton(R.string.terms_exit) { _, _ -> finishAffinity() }
            .show()
        countDown(dialog.getButton(AlertDialog.BUTTON_POSITIVE), TRY_FIRST_SECONDS)
    }

    private fun countDown(button: Button, secondsLeft: Int) {
        button.isEnabled = secondsLeft <= 0
        button.text = if (secondsLeft <= 0) {
            getString(R.string.try_first_agree)
        } else {
            getString(R.string.try_first_agree_wait, secondsLeft)
        }
        if (secondsLeft > 0) button.postDelayed({ countDown(button, secondsLeft - 1) }, 1_000L)
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
        }
    }

    // Setup

    private fun onShizukuClicked() {
        when {
            ShizukuSetup.isRunning() && ShizukuSetup.hasPermission() -> startSetup()
            // Shizuku may stop between the check and the request.
            ShizukuSetup.isRunning() -> runCatching { Shizuku.requestPermission(SHIZUKU_REQUEST) }
            isShizukuInstalled() ->
                packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)?.let { startActivity(it) }
            else -> try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_DOWNLOAD)))
            } catch (_: ActivityNotFoundException) {
            }
        }
    }

    private fun isShizukuInstalled() = try {
        packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun startSetup() {
        if (settingUp || ShizukuSetup.isBusy()) return
        lastFailure = null
        setSettingUp(true)
        val app = applicationContext
        Thread {
            // Tried first without pausing anything, so a problem that pausing can't fix shows up
            // before any app is paused.
            val first = ShizukuSetup.run(app, emptyList())
            val blockedByAccounts = !Protection.isSetUp(app) &&
                ShizukuSetup.problem(app, first.output) == ShizukuSetup.Problem.ACCOUNTS
            val apps = if (blockedByAccounts) ShizukuSetup.accountApps(app) else emptyList()
            if (apps.isEmpty()) {
                finishSetup(app, first)
                return@Thread
            }
            val labels = apps.map { ShizukuSetup.label(app, it) }.distinct()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.setup_accounts_title)
                    .setMessage(getString(R.string.setup_accounts_message, labels.joinToString("\n")))
                    .setNegativeButton(R.string.cancel) { _, _ -> setSettingUp(false) }
                    .setOnCancelListener { setSettingUp(false) }
                    .setPositiveButton(R.string.setup_accounts_go) { _, _ -> runSetup(apps) }
                    .show()
            }
        }.start()
    }

    private fun runSetup(accountApps: List<String>) {
        setSettingUp(true)
        val app = applicationContext
        Thread { finishSetup(app, ShizukuSetup.run(app, accountApps)) }.start()
    }

    /** Runs on the setup thread. The failure is kept for a screen made again in the meantime. */
    private fun finishSetup(app: Context, result: ShizukuSetup.Result) {
        val done = Protection.isSetUp(app)
        lastFailure = if (done) null else failureText(app, result)
        if (done) GuardService.start(app)
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            setSettingUp(false)
            if (done) Toast.makeText(this, R.string.setup_done, Toast.LENGTH_LONG).show()
        }
    }

    /** What Android said, after what to do about it when that is known. */
    private fun failureText(context: Context, result: ShizukuSetup.Result): String {
        val hint = when (ShizukuSetup.problem(context, result.output)) {
            ShizukuSetup.Problem.ACCOUNTS -> R.string.setup_problem_accounts
            ShizukuSetup.Problem.OTHER_USERS -> R.string.setup_problem_users
            ShizukuSetup.Problem.CURBOX_OWNER -> R.string.setup_problem_curbox_owner
            ShizukuSetup.Problem.OTHER_OWNER -> R.string.setup_problem_other_owner
            ShizukuSetup.Problem.BLOCKED_BY_PHONE -> R.string.setup_problem_blocked
            ShizukuSetup.Problem.SHIZUKU_STOPPED -> R.string.setup_problem_shizuku
            ShizukuSetup.Problem.UNKNOWN -> return context.getString(R.string.setup_failed, result.output)
        }
        if (result.output.isBlank()) return context.getString(hint)
        return context.getString(hint) + "\n\n" + context.getString(R.string.setup_android_said, result.output)
    }

    private fun setSettingUp(value: Boolean) {
        settingUp = value
        refresh()
    }

    // Locking

    private fun selectPassword(usePassword: Boolean) {
        binding.radioPassword.isChecked = usePassword
        binding.radioWait.isChecked = !usePassword
        renderForm()
    }

    private fun renderForm() {
        val usePassword = binding.radioPassword.isChecked
        binding.groupPassword.isVisible = usePassword
        binding.groupWait.isVisible = !usePassword
        binding.inputLayoutDays.isVisible = binding.chipDaysOther.isChecked
    }

    private fun selectedDays(): Int =
        chipDays[binding.chipsDays.checkedChipId] ?: binding.inputDays.text?.toString()?.toIntOrNull() ?: 0

    private fun onLockClicked() {
        binding.inputLayoutDays.error = null
        binding.inputLayoutPassword.error = null
        binding.inputLayoutConfirm.error = null
        val usePassword = binding.radioPassword.isChecked
        val password = binding.inputPassword.text?.toString().orEmpty()
        when {
            !usePassword && selectedDays() < 1 -> {
                binding.inputLayoutDays.error = getString(R.string.days_error)
                return
            }
            usePassword && password.length < MIN_PASSWORD_LENGTH -> {
                binding.inputLayoutPassword.error = getString(R.string.password_too_short)
                return
            }
            usePassword && password != binding.inputConfirm.text?.toString().orEmpty() -> {
                binding.inputLayoutConfirm.error = getString(R.string.password_mismatch)
                return
            }
        }
        Lock.lock(
            this,
            if (usePassword) Lock.Mode.PASSWORD else Lock.Mode.WAIT,
            selectedDays().coerceAtLeast(1),
            password,
            binding.adbSwitch.isChecked
        )
        binding.inputPassword.text = null
        binding.inputConfirm.text = null
        refresh()
    }

    private fun confirmRemove() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.remove_title)
            .setMessage(R.string.remove_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.remove) { _, _ ->
                if (Protection.release(this)) {
                    released = true
                } else {
                    Toast.makeText(this, R.string.remove_failed, Toast.LENGTH_LONG).show()
                }
                refresh()
            }
            .show()
    }

    // Unlocking

    private fun askForPassword() {
        val dialogBinding = DialogPasswordBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.enter_password_title)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.unlock, null)
            .show()
        dialogBinding.inputPassword.doAfterTextChanged { dialogBinding.inputLayoutPassword.error = null }
        // Set after show so a wrong password keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (Lock.checkPassword(this, dialogBinding.inputPassword.text?.toString().orEmpty())) {
                dialog.dismiss()
                Lock.unlock(this)
                refresh()
            } else {
                dialogBinding.inputLayoutPassword.error = getString(R.string.wrong_password)
            }
        }
    }

    private fun confirmUnlockWait() {
        val days = Lock.waitDays(this)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.unlock_title)
            .setMessage(resources.getQuantityString(R.plurals.unlock_wait_message, days, days))
            .setNegativeButton(R.string.keep_locked, null)
            .setPositiveButton(R.string.unlock_start) { _, _ ->
                Lock.startUnlockWait(this)
                refresh()
            }
            .show()
    }

    private fun formatRemaining(ms: Long): String {
        val totalSeconds = (ms + 999) / 1000
        val days = (totalSeconds / 86_400).toInt()
        val hours = (totalSeconds % 86_400 / 3_600).toInt()
        val minutes = (totalSeconds % 3_600 / 60).toInt()
        val seconds = (totalSeconds % 60).toInt()
        return if (days > 0) {
            getString(R.string.remaining_with_days, days, hours, minutes, seconds)
        } else {
            getString(R.string.remaining, hours, minutes, seconds)
        }
    }

    private companion object {
        /** Why the last setup did not work. Kept here so a screen made again during setup still shows it. */
        @Volatile
        var lastFailure: String? = null

        const val SHIZUKU_REQUEST = 1
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SHIZUKU_DOWNLOAD = "https://shizuku.rikka.app/download/"
        const val MIN_PASSWORD_LENGTH = 4
        const val PREFS_APP = "app"
        const val KEY_ACCEPTED_TERMS = "hasAcceptedTerms"
        const val KEY_SAW_TRY_FIRST = "sawTryFirst"
        const val TRY_FIRST_SECONDS = 20
    }
}
