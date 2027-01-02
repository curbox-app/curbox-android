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
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.ListView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.antiuninstall.databinding.ActivityMainBinding
import neth.iecal.curbox.antiuninstall.databinding.DialogDocumentBinding
import neth.iecal.curbox.antiuninstall.databinding.DialogEscapeKeyBinding
import neth.iecal.curbox.antiuninstall.databinding.DialogPasswordBinding
import neth.iecal.curbox.antiuninstall.databinding.DialogTermsBinding
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var released = false
    /** From the tap until setup ends, including while the account dialog is open. */
    private var settingUp = false
    /** The picked apps on the screen and whether they are locked, so their names load only on a change. */
    private var shownApps: Pair<Set<String>, Boolean>? = null
    /** Android 10 and older can't stop an app from being force stopped or cleared, only from being uninstalled. */
    private val blocksForceStop = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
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
        binding.intro.setText(if (blocksForceStop) R.string.intro else R.string.intro_old_android)
        binding.appsHelp.setText(if (blocksForceStop) R.string.apps_help else R.string.apps_help_old_android)

        Shizuku.addBinderReceivedListenerSticky(shizukuChanged)
        Shizuku.addBinderDeadListener(shizukuDead)
        Shizuku.addRequestPermissionResultListener(shizukuPermission)

        binding.shizukuButton.setOnClickListener { onShizukuClicked() }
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
        binding.inputLayoutConfirm.helperText = getString(R.string.password_note, Lock.FORGOT_PASSWORD_DAYS)
        binding.dnsSwitch.setOnCheckedChangeListener { _, _ ->
            renderForm()
            renderDns()
        }
        binding.inputDns.doAfterTextChanged { renderDns() }
        if (savedInstanceState == null) PrivateDns.currentHost(this)?.let { binding.inputDns.setText(it) }
        binding.lockButton.setOnClickListener { onLockClicked() }
        binding.addDnsButton.setOnClickListener { onAddDnsClicked() }
        binding.appsButton.setOnClickListener { onPickAppsClicked() }
        binding.removeButton.setOnClickListener { confirmRemove() }
        binding.termsButton.setOnClickListener { showTerms() }
        binding.privacyButton.setOnClickListener { showPrivacy() }

        binding.unlockButton.setOnClickListener {
            if (Lock.mode(this) == Lock.Mode.PASSWORD) askForPassword() else confirmUnlockWait()
        }
        binding.keepLockedButton.setOnClickListener { confirmKeepLocked() }
        binding.escapeButton.setOnClickListener { showEscapeKey() }
        renderForm()
        maybeShowTerms()
    }

    override fun onResume() {
        super.onResume()
        GuardService.start(this)
        // One of them may have been uninstalled in the meantime.
        shownApps = null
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
        if (!setUp) refreshSetup(busy)
        // Shown while locked even if a grant was taken back since, so the lock can always be opened.
        val showLock = setUp || locked
        binding.curboxMissing.isVisible = showLock && Protection.installedCurbox(this).isEmpty()
        binding.lockSection.isVisible = showLock
        if (!showLock) return

        binding.lockedGroup.isVisible = locked
        binding.unlockedGroup.isVisible = !locked
        binding.lockButton.isVisible = !locked
        binding.removeButton.isVisible = !locked
        val canAddDns = Lock.canAddDns(this)
        val canAddApps = Lock.canAddApps(this)
        binding.newOptionsGroup.isVisible = canAddDns || canAddApps
        binding.dnsGroup.isVisible = if (locked) canAddDns else PrivateDns.isSupported()
        binding.appsGroup.isVisible = if (locked) canAddApps else Protection.isDeviceOwner(this)
        renderDns()
        renderApps(locked)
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
        // The password still works during the wait for a lost one.
        binding.unlockButton.isVisible = left == null || Lock.mode(this) == Lock.Mode.PASSWORD
        binding.keepLockedButton.isVisible = left != null
        // USB debugging is only chosen while setting the lock, so a stray tap here can't cut off adb.
        binding.adbLockedText.text =
            getString(if (Lock.blocksAdb(this)) R.string.adb_locked else R.string.adb_open)
        val dnsHost = Lock.dnsHost(this)
        binding.dnsLockedText.isVisible = dnsHost != null
        if (dnsHost != null) binding.dnsLockedText.text = getString(R.string.dns_locked, dnsHost)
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

    // Terms

    private fun maybeShowTerms() {
        val prefs = getSharedPreferences(PREFS_APP, MODE_PRIVATE)
        if (prefs.getInt(KEY_TERMS_VERSION, 0) >= TERMS_VERSION) {
            maybeShowTryFirst()
            return
        }

        val termsBinding = DialogTermsBinding.inflate(layoutInflater)
        termsBinding.termsLink.setOnClickListener { showTerms() }
        termsBinding.privacyLink.setOnClickListener { showPrivacy() }

        MaterialAlertDialogBuilder(this)
            .setView(termsBinding.root)
            .setCancelable(false)
            .setPositiveButton(R.string.terms_agree) { _, _ ->
                prefs.edit().putInt(KEY_TERMS_VERSION, TERMS_VERSION).apply()
                maybeShowTryFirst()
            }
            .setNegativeButton(R.string.terms_exit) { _, _ ->
                // Refusing newer terms must not take away the way to unlock and remove the app.
                if (!Protection.isSetUp(this) && !Lock.isLocked(this)) finishAffinity()
            }
            .show()
    }

    private fun showTerms() = showDocument(R.string.terms_of_use, R.string.terms_full)

    private fun showPrivacy() = showDocument(R.string.privacy_policy, R.string.privacy_full)

    private fun showDocument(@StringRes title: Int, @StringRes text: Int) {
        val documentBinding = DialogDocumentBinding.inflate(layoutInflater)
        documentBinding.documentText.text = getText(text)
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(documentBinding.root)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    /** Warns before setup that a lock can't be taken back quickly. */
    private fun maybeShowTryFirst() =
        showSetupWarning(KEY_SAW_TRY_FIRST, R.string.try_first_title, R.string.try_first_message) {
            maybeShowBackUp()
        }

    /** Setup can delete a work profile or Secure Folder, with everything in it. */
    private fun maybeShowBackUp() =
        showSetupWarning(KEY_SAW_BACK_UP, R.string.back_up_title, R.string.back_up_message) {}

    /** Shows a warning once before setup, then [next]. The button waits so it gets read. */
    private fun showSetupWarning(key: String, @StringRes title: Int, @StringRes message: Int, next: () -> Unit) {
        if (Protection.isSetUp(this)) return
        val prefs = getSharedPreferences(PREFS_APP, MODE_PRIVATE)
        if (prefs.getBoolean(key, false)) {
            next()
            return
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(R.string.try_first_agree) { _, _ ->
                prefs.edit().putBoolean(key, true).apply()
                next()
            }
            .setNegativeButton(R.string.terms_exit) { _, _ -> finishAffinity() }
            .show()
        countDown(dialog.getButton(AlertDialog.BUTTON_POSITIVE), WARNING_SECONDS)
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
        Thread { finishSetup(app, ShizukuSetup.run(app)) }.start()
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
        binding.inputLayoutDns.isVisible = binding.dnsSwitch.isChecked
    }

    /** Shows the DNS check while it runs, and why it failed for as long as the same name is typed. */
    private fun renderDns() {
        val checking = checkingDns
        val failure = dnsFailure?.takeIf { it.first == binding.inputDns.text?.toString().orEmpty() }
        val error = if (checking || failure == null) null else getString(failure.second)
        val helper = getString(if (checking) R.string.dns_checking else R.string.dns_helper)
        // Set only when changed, since this runs every second and each set restarts the animation.
        // The helper goes first: setting it takes the place of an error already shown.
        if (binding.inputLayoutDns.helperText?.toString() != helper) binding.inputLayoutDns.helperText = helper
        if (binding.inputLayoutDns.error?.toString() != error) binding.inputLayoutDns.error = error
        binding.dnsProgress.isVisible = checking
        binding.lockButton.isEnabled = !checking
        binding.lockButton.setText(if (checking) R.string.lock_checking else R.string.lock)
        binding.addDnsButton.isVisible = binding.dnsSwitch.isChecked && Lock.canAddDns(this)
        binding.addDnsButton.isEnabled = !checking
        binding.addDnsButton.setText(if (checking) R.string.lock_checking else R.string.dns_add)
    }

    private fun renderApps(locked: Boolean) {
        binding.appsButton.setText(if (locked) R.string.apps_add else R.string.apps_pick)
        val apps = Lock.apps(this) to locked
        if (apps == shownApps) return
        shownApps = apps
        val labels = OtherApps.labels(this, apps.first)
        val names = OtherApps.join(labels)
        binding.appsText.isVisible = labels.isNotEmpty()
        binding.appsText.text = getString(R.string.apps_picked, names)
        binding.appsLockedText.isVisible = labels.isNotEmpty() && Protection.isDeviceOwner(this)
        binding.appsLockedText.text = getString(R.string.apps_locked, names)
    }

    private fun selectedDays(): Int =
        chipDays[binding.chipsDays.checkedChipId] ?: binding.inputDays.text?.toString()?.toIntOrNull() ?: 0

    private fun onLockClicked() {
        if (checkingDns) return
        binding.inputLayoutDays.error = null
        binding.inputLayoutPassword.error = null
        binding.inputLayoutConfirm.error = null
        val usePassword = binding.radioPassword.isChecked
        val password = binding.inputPassword.text?.toString().orEmpty()
        val lockDns = PrivateDns.isSupported() && binding.dnsSwitch.isChecked
        val dnsText = binding.inputDns.text?.toString().orEmpty()
        val dnsHost = if (lockDns) PrivateDns.parseHost(dnsText) else null
        when {
            !usePassword && selectedDays() < 1 -> {
                binding.inputLayoutDays.error = getString(R.string.days_error)
                return
            }
            !usePassword && selectedDays() > Lock.MAX_WAIT_DAYS -> {
                binding.inputLayoutDays.error = getString(R.string.days_too_many, Lock.MAX_WAIT_DAYS)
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
            lockDns && dnsHost == null -> {
                dnsFailure = dnsText to R.string.dns_error_name
                renderDns()
                return
            }
        }
        val mode = if (usePassword) Lock.Mode.PASSWORD else Lock.Mode.WAIT
        val days = selectedDays().coerceAtLeast(1)
        val blockAdb = binding.adbSwitch.isChecked
        if (dnsHost == null) {
            Lock.lock(this, mode, days, password, blockAdb, null)
            onLocked()
            return
        }

        checkDnsThenLock(dnsHost, dnsText) { app ->
            Lock.lock(app, mode, days, password, blockAdb, dnsHost)
        }
    }

    /** Adds the DNS to a lock that is already on. It can't be taken back until unlocking, so it asks first. */
    private fun onAddDnsClicked() {
        if (checkingDns) return
        val dnsText = binding.inputDns.text?.toString().orEmpty()
        val dnsHost = PrivateDns.parseHost(dnsText)
        if (dnsHost == null) {
            dnsFailure = dnsText to R.string.dns_error_name
            renderDns()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dns_add_title)
            .setMessage(getString(R.string.dns_add_message, dnsHost))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.dns_add) { _, _ ->
                checkDnsThenLock(dnsHost, dnsText) { app -> Lock.addDns(app, dnsHost) }
            }
            .show()
    }

    /** Moves the phone to the new DNS first, and runs [lock] only if its internet still works on it. */
    private fun checkDnsThenLock(dnsHost: String, dnsText: String, lock: (Context) -> Unit) {
        checkingDns = true
        dnsFailure = null
        renderDns()
        val app = applicationContext
        Thread {
            val check = PrivateDns.tryHost(app, dnsHost)
            if (check == PrivateDns.Check.WORKS) lock(app)
            dnsFailure = when (check) {
                PrivateDns.Check.WORKS -> null
                PrivateDns.Check.UNREACHABLE -> dnsText to R.string.dns_error_unreachable
                PrivateDns.Check.REFUSED -> dnsText to R.string.dns_error_refused
            }
            checkingDns = false
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (check == PrivateDns.Check.WORKS) onLocked() else refresh()
            }
        }.start()
    }

    private fun onPickAppsClicked() {
        // Reading every name and icon can take a moment.
        binding.appsButton.isEnabled = false
        val app = applicationContext
        Thread {
            val apps = OtherApps.load(app)
            runOnUiThread {
                binding.appsButton.isEnabled = true
                if (!isFinishing && !isDestroyed) showAppPicker(apps)
            }
        }.start()
    }

    private fun showAppPicker(apps: List<OtherApps.App>) {
        val locked = Lock.isLocked(this)
        // The phone may have been locked while the list was loading.
        if (locked && !Lock.canAddApps(this)) return
        val kept = Lock.apps(this)
        if (apps.isEmpty()) {
            Toast.makeText(this, R.string.apps_none, Toast.LENGTH_LONG).show()
            return
        }
        val adapter = object : ArrayAdapter<OtherApps.App>(this, R.layout.item_app, apps) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent) as CheckedTextView
                row.text = apps[position].label
                row.setCompoundDrawablesRelative(apps[position].icon, null, null, null)
                return row
            }
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (locked) R.string.apps_add else R.string.apps_pick)
            .setAdapter(adapter, null)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(if (locked) R.string.apps_next else R.string.apps_done) { dialog, _ ->
                val checked = (dialog as AlertDialog).listView.checkedItemPositions
                val picked = apps.filterIndexed { index, _ -> checked[index] }
                if (locked) {
                    confirmAddApps(picked)
                } else {
                    Lock.keepApps(this, picked.map { it.packageName }.toSet())
                    refresh()
                }
            }
            .show()
        // Set after show, since showing the list clears what is checked.
        dialog.listView.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        apps.forEachIndexed { index, app -> dialog.listView.setItemChecked(index, app.packageName in kept) }
    }

    /** The list is final until unlocking, so it asks first. */
    private fun confirmAddApps(picked: List<OtherApps.App>) {
        if (picked.isEmpty()) return
        val message = if (blocksForceStop) R.string.apps_add_message else R.string.apps_add_message_old_android
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.apps_add_title)
            .setMessage(getString(message, OtherApps.join(picked.map { it.label })))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.apps_add) { _, _ ->
                Lock.keepApps(this, picked.map { it.packageName }.toSet())
                refresh()
            }
            .show()
    }

    private fun onLocked() {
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
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.enter_password_title)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.unlock, null)
        // Hidden once the wait for a lost password runs.
        if (Lock.timeLeft(this) == null) {
            builder.setNeutralButton(R.string.forgot_password) { _, _ -> confirmForgotPassword() }
        }
        val dialog = builder.show()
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

    private fun confirmForgotPassword() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.forgot_title)
            .setMessage(getString(R.string.forgot_message, Lock.FORGOT_PASSWORD_DAYS))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.unlock_start) { _, _ ->
                Lock.startUnlockWait(this)
                refresh()
            }
            .show()
    }

    /** Stopping throws away all the time already waited, so it asks first. */
    private fun confirmKeepLocked() {
        val left = Lock.timeLeft(this) ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.keep_locked_title)
            .setMessage(getString(R.string.keep_locked_message, formatRemaining(left)))
            .setNegativeButton(R.string.keep_waiting, null)
            .setPositiveButton(R.string.keep_locked) { _, _ ->
                Lock.keepLocked(this)
                refresh()
            }
            .show()
    }

    /**
     * Shows the request code to send to the Curbox developer, and takes the key they send back.
     * Curbox has the same screen, but this one still works when Curbox can't be opened.
     */
    private fun showEscapeKey() {
        val dialogBinding = DialogEscapeKeyBinding.inflate(layoutInflater)
        val shown = EscapeKey.requestCode(this).chunked(5).joinToString("-")
        dialogBinding.textRequest.text = shown
        dialogBinding.copyButton.setOnClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(shown, shown))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }
        dialogBinding.sendButton.setOnClickListener { EscapeKeyRequest.openForm(this, shown) }
        dialogBinding.inputKey.doAfterTextChanged { dialogBinding.inputLayoutKey.error = null }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.escape_key_title)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.escape_key_use, null)
            .show()
        // Set after show so a wrong key keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            when (EscapeKey.unlock(this, dialogBinding.inputKey.text?.toString().orEmpty())) {
                EscapeKey.Check.VALID -> {
                    dialog.dismiss()
                    refresh()
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.escape_key_done_title)
                        .setMessage(R.string.escape_key_done)
                        .setPositiveButton(R.string.close, null)
                        .show()
                }
                EscapeKey.Check.WRONG ->
                    dialogBinding.inputLayoutKey.error = getString(R.string.escape_key_wrong)
                EscapeKey.Check.EXPIRED ->
                    dialogBinding.inputLayoutKey.error = getString(R.string.escape_key_expired)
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

        /** Whether the DNS is being checked before locking, which outlasts a screen made again. */
        @Volatile
        var checkingDns = false

        /** The text typed when the last DNS check failed, and why it failed. */
        @Volatile
        var dnsFailure: Pair<String, Int>? = null

        const val SHIZUKU_REQUEST = 1
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SHIZUKU_DOWNLOAD = "https://shizuku.rikka.app/download/"
        const val MIN_PASSWORD_LENGTH = 4
        const val PREFS_APP = "app"
        const val KEY_TERMS_VERSION = "acceptedTermsVersion"
        /** Raise this when the terms or privacy policy change, so everyone agrees to the new ones. */
        const val TERMS_VERSION = 5
        const val KEY_SAW_TRY_FIRST = "sawTryFirst"
        const val KEY_SAW_BACK_UP = "sawBackUp"
        const val WARNING_SECONDS = 20
    }
}
