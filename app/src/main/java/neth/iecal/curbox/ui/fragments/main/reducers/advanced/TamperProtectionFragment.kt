package neth.iecal.curbox.ui.fragments.main.reducers.advanced

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.text.SpannableStringBuilder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AntiUninstallConfig
import neth.iecal.curbox.data.models.AntiUninstallMode
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.PendingSettingsChange
import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.data.models.WaitClock
import neth.iecal.curbox.databinding.DialogAntiUninstallPasswordBinding
import neth.iecal.curbox.databinding.FragmentTamperProtectionBinding
import neth.iecal.curbox.databinding.ItemPendingSettingsChangeBinding
import neth.iecal.curbox.ui.views.WaitingChangeText
import neth.iecal.curbox.utils.AntiUninstallManager
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.ServiceProtectionManager
import neth.iecal.curbox.utils.SettingsChangeDelayUtils
import neth.iecal.curbox.utils.ViewUtils

/**
 * Everything that makes Curbox harder to undo: the lock that keeps it installed, when a weaker
 * settings change starts, and the changes waiting right now. A weaker change can wait out a delay
 * or the lock, which the user sees as one choice. That choice goes through the same gate, so
 * weakening it has to wait too. Since a stray tap could lock the user in for days, a tapped choice
 * is only a preview until it is saved.
 */
class TamperProtectionFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "tamper_protection"
    }

    private var _binding: FragmentTamperProtectionBinding? = null
    private val binding get() = _binding!!
    private lateinit var dataStore: DataStoreManager

    private var lockConfig = AntiUninstallConfig()
    private var waitClock = WaitClock()
    /** The delay that is enforced right now. */
    private var liveDelay = SettingsChangeDelayConfig()
    /** The delay as the user last asked for it, including changes that are still waiting. */
    private var requestedDelay: SettingsChangeDelayConfig? = null
    private var pendingChanges: List<PendingSettingsChange> = emptyList()
    /** What each waiting change will do, by the name of its field. */
    private var pendingDetails: Map<String, CharSequence> = emptyMap()
    /** The choice the user tapped but has not saved, or [View.NO_ID]. */
    private var unsavedChip = View.NO_ID

    private var renderedPendingKey = ""
    private var renderedSections: List<Boolean>? = null
    private val countdownViews = mutableMapOf<String, TextView>()
    private var unlockJob: Job? = null

    private val chipMinutes = mapOf(
        R.id.chip_10m to 10,
        R.id.chip_1h to 60,
        R.id.chip_4h to 240,
        R.id.chip_12h to 720,
        R.id.chip_1d to 1440,
        R.id.chip_2d to 2880
    )

    private val leaveCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = askToSave()
    }

    private val ticker = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            render()
            applyDueChanges()
            ticker.postDelayed(this, 1000)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTamperProtectionBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        dataStore = DataStoreManager(requireContext())

        binding.cardLock.isVisible = BuildConfig.SUPPORTS_ANTI_UNINSTALL
        binding.chipUnlock.isVisible = BuildConfig.SUPPORTS_ANTI_UNINSTALL

        binding.btnBack.setOnClickListener {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }
        binding.btnHelp.setOnClickListener { showHelp(it) }
        binding.switchLock.setOnClickListener { onLockSwitchClicked() }
        binding.btnKeepLocked.setOnClickListener { keepLocked() }
        binding.chipsLoosen.children.forEach { chip -> chip.setOnClickListener { preview(chip.id) } }
        binding.btnCancelChoice.setOnClickListener { preview(View.NO_ID) }
        binding.btnSaveChoice.setOnClickListener { saveChoice() }

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, leaveCallback)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    dataStore.settings.collect { settings ->
                        val config = settings.antiUninstallConfig2
                        // The user may have pulled the device admin from system settings. Keep our flag honest.
                        if (BuildConfig.SUPPORTS_ANTI_UNINSTALL && config.isEnabled &&
                            !AntiUninstallManager.isAdminActive(requireContext())
                        ) {
                            dataStore.updateAntiUninstallConfig { it.copy(isEnabled = false, unlockRequestedAtMs = 0L) }
                            return@collect
                        }
                        lockConfig = config
                        waitClock = settings.waitClock
                        liveDelay = settings.settingsChangeDelayConfig2
                        render()
                    }
                }
                val text = WaitingChangeText(requireContext())
                dataStore.liveAndRequested.map { settings ->
                    settings.requested.settingsChangeDelayConfig2 to GatedSettingsField.values().associate {
                        it.name to text.summary(it, settings).joinTo(SpannableStringBuilder(), "\n")
                    }
                }.flowOn(Dispatchers.Default).collect { (delay, details) ->
                    requestedDelay = delay
                    pendingDetails = details
                    pendingChanges = delay.pendingChanges.sortedBy { it.appliesAtMs }
                    render()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ticker.post(tickRunnable)
    }

    override fun onPause() {
        super.onPause()
        ticker.removeCallbacks(tickRunnable)
    }

    override fun onDestroyView() {
        renderedPendingKey = ""
        renderedSections = null
        countdownViews.clear()
        super.onDestroyView()
        _binding = null
    }

    private fun waitNowMs() = waitClock.now().timeMs

    /** Whether the lock holds waiting changes back right now. */
    private fun lockHoldsChanges() = lockConfig.isEnabled && liveDelay.requireTamperProtectionOff

    private fun render() {
        val delay = requestedDelay ?: return
        val unlocksAt = if (lockConfig.isEnabled) AntiUninstallManager.unlockCompletesAt(lockConfig) else null
        if (unlocksAt != null && waitNowMs() >= unlocksAt) {
            unlock()
        }

        val savedChip = savedChip(delay)
        if (unsavedChip == savedChip) unsavedChip = View.NO_ID
        val hasUnsaved = unsavedChip != View.NO_ID
        val shownChip = if (hasUnsaved) unsavedChip else savedChip
        leaveCallback.isEnabled = hasUnsaved

        showSections(
            keepLocked = unlocksAt != null,
            loosenResult = shownChip != R.id.chip_now,
            unsaved = hasUnsaved,
            pending = pendingChanges.isNotEmpty()
        )

        binding.switchLock.isChecked = lockConfig.isEnabled
        binding.switchLock.isEnabled = unlocksAt == null
        binding.textLockStatus.text = lockStatus(unlocksAt)

        if (shownChip != View.NO_ID) binding.chipsLoosen.check(shownChip) else binding.chipsLoosen.clearCheck()
        binding.textLoosenResult.text = if (shownChip == R.id.chip_unlock) {
            getString(R.string.tamper_loosen_result_unlock)
        } else {
            val wait = chipText(shownChip)
                ?: SettingsChangeDelayUtils.formatRemaining(requireContext(), delay.delayMinutes * 60_000L)
            getString(R.string.tamper_loosen_result_wait, wait)
        }
        binding.btnSaveChoice.setText(if (needsLockSetup()) R.string.tamper_unsaved_set_up_lock else R.string.save)
        renderPending()
    }

    /** The chip that matches the saved settings, or [View.NO_ID] for a wait that has no chip. */
    private fun savedChip(delay: SettingsChangeDelayConfig): Int = when {
        lockConfig.isEnabled && delay.requireTamperProtectionOff -> R.id.chip_unlock
        delay.isEnabled && delay.delayMinutes > 0 ->
            chipMinutes.entries.find { it.value == delay.delayMinutes }?.key ?: View.NO_ID
        else -> R.id.chip_now
    }

    private fun chipText(chipId: Int): CharSequence? = binding.chipsLoosen.findViewById<Chip>(chipId)?.text

    /** Opens and closes parts of the screen, with a transition only when something really moves. */
    private fun showSections(keepLocked: Boolean, loosenResult: Boolean, unsaved: Boolean, pending: Boolean) {
        val sections = listOf(keepLocked, loosenResult, unsaved, pending)
        if (sections == renderedSections) return
        if (renderedSections != null) {
            TransitionManager.beginDelayedTransition(binding.content, AutoTransition().setDuration(200))
        }
        renderedSections = sections
        binding.btnKeepLocked.isVisible = keepLocked
        binding.textLoosenResult.isVisible = loosenResult
        binding.groupUnsaved.isVisible = unsaved
        binding.groupPending.isVisible = pending
    }

    private fun lockStatus(unlocksAt: Long?): String = when {
        !lockConfig.isEnabled -> getString(R.string.tamper_lock_off)
        unlocksAt != null -> getString(
            R.string.tamper_lock_unlocking,
            SettingsChangeDelayUtils.formatRemaining(requireContext(), unlocksAt - waitNowMs())
        )
        lockConfig.mode == AntiUninstallMode.PASSWORD -> getString(R.string.tamper_lock_on_password)
        else -> AntiUninstallManager.unlockDays(lockConfig).let {
            resources.getQuantityString(R.plurals.tamper_lock_on_wait, it, it)
        }
    }

    private fun renderPending() {
        // Rows are only rebuilt when the set of waiting changes moves; other renders
        // just refresh the countdown text in place
        val key = pendingChanges.joinToString { "${it.field}@${it.appliesAtMs}:${pendingDetails[it.field]}" }
        if (key != renderedPendingKey) {
            renderedPendingKey = key
            binding.containerPending.removeAllViews()
            countdownViews.clear()
            pendingChanges.forEach { change ->
                val row = ItemPendingSettingsChangeBinding.inflate(layoutInflater, binding.containerPending, true)
                row.textPendingName.text = SettingsChangeDelayUtils.fieldLabel(requireContext(), change.field)
                row.textPendingDetails.text = pendingDetails[change.field]
                row.textPendingDetails.isVisible = !pendingDetails[change.field].isNullOrEmpty()
                row.btnCancelPending.setOnClickListener { cancelPending(change) }
                countdownViews[change.field] = row.textPendingCountdown
            }
        }

        val now = waitNowMs()
        pendingChanges.forEach { change ->
            countdownViews[change.field]?.text = if (lockHoldsChanges()) {
                getString(R.string.change_delay_blocked_by_tamper)
            } else {
                getString(
                    R.string.change_delay_applies_in,
                    SettingsChangeDelayUtils.formatRemaining(requireContext(), change.appliesAtMs - now)
                )
            }
        }
    }

    private fun applyDueChanges() {
        val now = waitNowMs()
        if (lockHoldsChanges() || pendingChanges.none { it.appliesAtMs <= now }) return
        viewLifecycleOwner.lifecycleScope.launch { dataStore.applyDuePendingChanges() }
    }

    private fun cancelPending(change: PendingSettingsChange) {
        viewLifecycleOwner.lifecycleScope.launch {
            dataStore.cancelPendingSettingsChange(change.field, change.appliesAtMs)
            Toast.makeText(requireContext(), R.string.change_delay_cancelled_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun preview(chipId: Int) {
        unsavedChip = chipId
        render()
    }

    /** "After I unlock" means nothing until there is a lock, so saving it sets one up first. */
    private fun needsLockSetup() = unsavedChip == R.id.chip_unlock && !lockConfig.isEnabled

    /**
     * Asks the gate to change when weaker changes start. Stricter values apply right away; anything
     * weaker is shown as requested while the current live value stays enforced until its deadline.
     * The preview ends by itself once the saved settings match it.
     */
    private fun saveChoice(onSaved: () -> Unit = {}) {
        if (needsLockSetup()) {
            showLockSetup(lockRules = true)
            return
        }
        val requested = requestedDelay ?: return
        val delay = when (unsavedChip) {
            View.NO_ID -> return
            R.id.chip_now -> requested.copy(isEnabled = false, requireTamperProtectionOff = false)
            // The live delay is kept, so this is only ever stricter and applies right away. It also
            // means the delay takes over again once the user unlocks.
            R.id.chip_unlock -> liveDelay.copy(requireTamperProtectionOff = true)
            else -> requested.copy(
                isEnabled = true,
                delayMinutes = chipMinutes.getValue(unsavedChip),
                requireTamperProtectionOff = false
            )
        }
        viewLifecycleOwner.lifecycleScope.launch {
            dataStore.updateSettingsChangeDelay(
                delay.isEnabled, delay.delayMinutes, delay.requireTamperProtectionOff
            )
            onSaved()
        }
    }

    private fun askToSave() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.tamper_unsaved_title)
            .setMessage(getString(R.string.tamper_unsaved_message, chipText(unsavedChip)))
            .setNegativeButton(R.string.tamper_unsaved_leave) { _, _ -> leave() }
            .setPositiveButton(if (needsLockSetup()) R.string.tamper_unsaved_set_up_lock else R.string.save) { _, _ ->
                saveChoice(onSaved = ::leave)
            }
            .show()
    }

    private fun leave() {
        leaveCallback.isEnabled = false
        requireActivity().onBackPressedDispatcher.onBackPressed()
    }

    private fun showLockSetup(lockRules: Boolean) {
        LockCurboxBottomSheet.newInstance(lockRules).show(childFragmentManager, LockCurboxBottomSheet.TAG)
    }

    private fun onLockSwitchClicked() {
        // Locking and unlocking both need another step, so the switch only moves once that is done.
        binding.switchLock.isChecked = lockConfig.isEnabled
        when {
            // Locking again brings back the rule choice from last time, so the setup mentions it.
            !lockConfig.isEnabled -> showLockSetup(lockRules = liveDelay.requireTamperProtectionOff)
            lockConfig.mode == AntiUninstallMode.PASSWORD -> askForPassword()
            else -> confirmUnlockWait()
        }
    }

    private fun askForPassword() {
        val dialogBinding = DialogAntiUninstallPasswordBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.anti_uninstall_enter_password_title)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.anti_uninstall_cancel, null)
            .setPositiveButton(R.string.tamper_unlock, null)
            .show()
        dialogBinding.inputPassword.doAfterTextChanged { dialogBinding.inputLayoutPassword.error = null }
        // Set after show so a wrong password keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val password = dialogBinding.inputPassword.text?.toString().orEmpty()
            if (AntiUninstallManager.hashPassword(password) == lockConfig.passwordHash) {
                dialog.dismiss()
                unlock()
            } else {
                dialogBinding.inputLayoutPassword.error = getString(R.string.anti_uninstall_wrong_password)
            }
        }
    }

    private fun confirmUnlockWait() {
        val days = AntiUninstallManager.unlockDays(lockConfig)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.tamper_unlock_title)
            .setMessage(resources.getQuantityString(R.plurals.tamper_unlock_wait_message, days, days))
            .setNegativeButton(R.string.tamper_lock_keep, null)
            .setPositiveButton(R.string.tamper_unlock_start) { _, _ -> startUnlockWait() }
            .show()
    }

    private fun startUnlockWait() {
        viewLifecycleOwner.lifecycleScope.launch { dataStore.startUnlockWait() }
    }

    private fun keepLocked() {
        viewLifecycleOwner.lifecycleScope.launch {
            dataStore.updateAntiUninstallConfig { it.copy(unlockRequestedAtMs = 0L) }
        }
    }

    private fun unlock() {
        if (unlockJob?.isActive == true) return
        unlockJob = viewLifecycleOwner.lifecycleScope.launch {
            dataStore.updateAntiUninstallConfig { it.copy(isEnabled = false, unlockRequestedAtMs = 0L) }
            try {
                ServiceProtectionManager.removeDeviceAdmin(requireContext())
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(requireContext(), R.string.service_protection_admin_removal_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showHelp(anchor: View) {
        if (BuildConfig.SUPPORTS_ANTI_UNINSTALL) {
            ViewUtils.showHelpPopup(
                anchor,
                getString(R.string.tamper_help_popup),
                "https://curbox.app/docs/reducers/tamper-protection/"
            )
        } else {
            ViewUtils.showHelpPopup(
                anchor,
                getString(R.string.change_delay_help_popup),
                "https://curbox.app/docs/reducers/settings-change-delay/"
            )
        }
    }
}
