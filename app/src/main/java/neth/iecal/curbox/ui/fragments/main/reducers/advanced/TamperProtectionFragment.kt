package neth.iecal.curbox.ui.fragments.main.reducers.advanced

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.PendingSettingsChange
import neth.iecal.curbox.data.models.SettingsChangeDelayConfig
import neth.iecal.curbox.data.models.WaitClock
import neth.iecal.curbox.databinding.FragmentTamperProtectionBinding
import neth.iecal.curbox.databinding.ItemPendingSettingsChangeBinding
import neth.iecal.curbox.ui.views.WaitingChangeText
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.SettingsChangeDelayUtils
import neth.iecal.curbox.utils.ViewUtils

/**
 * Everything that makes Curbox harder to undo: the Curbox Anti Uninstall app that keeps it
 * installed, when a weaker settings change starts, and the changes waiting right now. A weaker
 * change can wait out a delay or that app's lock, which the user sees as one choice. That choice
 * goes through the same gate, so weakening it has to wait too. Since a stray tap could hold changes
 * back for days, a tapped choice is only a preview until it is saved.
 */
class TamperProtectionFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "tamper_protection"
    }

    private var _binding: FragmentTamperProtectionBinding? = null
    private val binding get() = _binding!!
    private lateinit var dataStore: DataStoreManager

    private var waitClock = WaitClock()
    /** The delay that is enforced right now. */
    private var liveDelay = SettingsChangeDelayConfig()
    /** Whether the Curbox Anti Uninstall app is locked. It can only change in that app, so it is read on resume. */
    private var isLocked = false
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
        isLocked = AntiUninstallBridge.isLocked(requireContext())

        binding.btnBack.setOnClickListener {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }
        binding.btnHelp.setOnClickListener { showHelp(it) }
        binding.switchAntiUninstall.setOnClickListener { onAntiUninstallClicked() }
        binding.chipsLoosen.children.forEach { chip -> chip.setOnClickListener { preview(chip.id) } }
        binding.btnCancelChoice.setOnClickListener { preview(View.NO_ID) }
        binding.btnSaveChoice.setOnClickListener { saveChoice() }
        binding.btnEscapeKey.setOnClickListener {
            EscapeKeyDialog.show(this) {
                isLocked = AntiUninstallBridge.isLocked(requireContext())
                renderAntiUninstall()
            }
        }

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, leaveCallback)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    dataStore.settings.collect { settings ->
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
        // The user may be back from the Curbox Anti Uninstall app, so check it again.
        isLocked = AntiUninstallBridge.isLocked(requireContext())
        renderAntiUninstall()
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

    private fun render() {
        val delay = requestedDelay ?: return
        val savedChip = savedChip(delay)
        if (unsavedChip == savedChip) unsavedChip = View.NO_ID
        val hasUnsaved = unsavedChip != View.NO_ID
        val shownChip = if (hasUnsaved) unsavedChip else savedChip
        leaveCallback.isEnabled = hasUnsaved

        showSections(
            loosenResult = shownChip != R.id.chip_now,
            unsaved = hasUnsaved,
            pending = pendingChanges.isNotEmpty()
        )

        if (shownChip != View.NO_ID) binding.chipsLoosen.check(shownChip) else binding.chipsLoosen.clearCheck()
        binding.textLoosenResult.text = if (shownChip == R.id.chip_unlock) {
            getString(R.string.tamper_loosen_result_unlock)
        } else {
            val wait = chipText(shownChip)
                ?: SettingsChangeDelayUtils.formatRemaining(requireContext(), delay.delayMinutes * 60_000L)
            getString(R.string.tamper_loosen_result_wait, wait)
        }
        renderPending()
    }

    /**
     * Shows whether Curbox Anti Uninstall is guarding Curbox right now. The switch only shows it,
     * since that app is where it is turned on and off.
     */
    private fun renderAntiUninstall() {
        binding.switchAntiUninstall.isChecked = isLocked
        binding.textAntiUninstallStatus.setText(
            if (isLocked) R.string.tamper_anti_uninstall_on else R.string.tamper_anti_uninstall_off
        )
    }

    /**
     * The chip that matches the saved settings, or [View.NO_ID] for a wait that has no chip. While
     * unlocked, "After I unlock" holds nothing, so the delay underneath it shows instead.
     */
    private fun savedChip(delay: SettingsChangeDelayConfig): Int = when {
        delay.isHeldByLock(isLocked) -> R.id.chip_unlock
        delay.isEnabled && delay.delayMinutes > 0 ->
            chipMinutes.entries.find { it.value == delay.delayMinutes }?.key ?: View.NO_ID
        else -> R.id.chip_now
    }

    private fun chipText(chipId: Int): CharSequence? = binding.chipsLoosen.findViewById<Chip>(chipId)?.text

    /** Opens and closes parts of the screen, with a transition only when something really moves. */
    private fun showSections(loosenResult: Boolean, unsaved: Boolean, pending: Boolean) {
        val sections = listOf(loosenResult, unsaved, pending)
        if (sections == renderedSections) return
        if (renderedSections != null) {
            TransitionManager.beginDelayedTransition(binding.content, AutoTransition().setDuration(200))
        }
        renderedSections = sections
        binding.textLoosenResult.isVisible = loosenResult
        binding.groupUnsaved.isVisible = unsaved
        binding.groupPending.isVisible = pending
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
        val heldByLock = liveDelay.isHeldByLock(isLocked)
        pendingChanges.forEach { change ->
            countdownViews[change.field]?.text = if (heldByLock) {
                getString(R.string.change_delay_held_by_lock)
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
        if (liveDelay.isHeldByLock(isLocked) || pendingChanges.none { it.appliesAtMs <= now }) return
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

    /**
     * Asks the gate to change when weaker changes start. Stricter values apply right away; anything
     * weaker is shown as requested while the current live value stays enforced until its deadline.
     * The preview ends by itself once the saved settings match it.
     */
    private fun saveChoice(onSaved: () -> Unit = {}) {
        val requested = requestedDelay ?: return
        // "After I unlock" means nothing until there is a lock, so the user locks first.
        if (unsavedChip == R.id.chip_unlock && !isLocked) {
            showAntiUninstallDialog(introRes = R.string.tamper_unlock_needs_lock)
            return
        }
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
            dataStore.updateSettingsChangeDelay(delay.isEnabled, delay.delayMinutes, delay.requireTamperProtectionOff)
            onSaved()
        }
    }

    private fun askToSave() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.tamper_unsaved_title)
            .setMessage(getString(R.string.tamper_unsaved_message, chipText(unsavedChip)))
            .setNegativeButton(R.string.tamper_unsaved_leave) { _, _ -> leave() }
            .setPositiveButton(R.string.save) { _, _ ->
                saveChoice(onSaved = ::leave)
            }
            .show()
    }

    private fun leave() {
        leaveCallback.isEnabled = false
        requireActivity().onBackPressedDispatcher.onBackPressed()
    }

    /** Points to the Curbox Anti Uninstall app, since the switch can't change it from here. */
    private fun onAntiUninstallClicked() {
        renderAntiUninstall()
        showAntiUninstallDialog()
    }

    /** Says how to get, lock or unlock the Curbox Anti Uninstall app, after [introRes] if given. */
    private fun showAntiUninstallDialog(introRes: Int? = null) {
        val context = requireContext()
        val openApp = AntiUninstallBridge.launchIntent(context)
        fun withIntro(message: String) = if (introRes == null) message else getString(introRes) + "\n\n" + message
        // The Play Store build may not link to an app from outside the store, so it only says what to search for.
        if (openApp == null && !BuildConfig.SUPPORTS_ANTI_UNINSTALL) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.tamper_anti_uninstall_title)
                .setMessage(withIntro(
                    getString(R.string.anti_uninstall_search_message, getString(R.string.anti_uninstall_search_query))
                ))
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val message = when {
            openApp == null -> R.string.anti_uninstall_get_message
            isLocked -> R.string.anti_uninstall_unlock_message
            else -> R.string.anti_uninstall_set_up_message
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.anti_uninstall_app_name)
            .setMessage(withIntro(getString(message)))
            .setNegativeButton(R.string.anti_uninstall_cancel, null)
            .setPositiveButton(if (openApp == null) R.string.anti_uninstall_download else R.string.anti_uninstall_open) { _, _ ->
                try {
                    startActivity(openApp ?: Intent(Intent.ACTION_VIEW, Uri.parse(AntiUninstallBridge.DOWNLOAD_URL)))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(context, R.string.anti_uninstall_cannot_open, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun showHelp(anchor: View) {
        // The tamper protection page covers getting Curbox Anti Uninstall, so Play Store builds keep the delay page.
        ViewUtils.showHelpPopup(
            anchor,
            getString(R.string.tamper_help_popup),
            if (BuildConfig.SUPPORTS_ANTI_UNINSTALL) "https://curbox.app/docs/reducers/tamper-protection/"
            else "https://curbox.app/docs/reducers/settings-change-delay/"
        )
    }
}
