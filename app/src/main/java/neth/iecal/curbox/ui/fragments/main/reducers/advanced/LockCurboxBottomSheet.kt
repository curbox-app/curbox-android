package neth.iecal.curbox.ui.fragments.main.reducers.advanced

import android.app.Dialog
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Bundle
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AntiUninstallMode
import neth.iecal.curbox.databinding.BottomSheetLockCurboxBinding
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.utils.AntiUninstallManager
import neth.iecal.curbox.utils.DataStoreManager

/**
 * The whole lock setup in one place: pick how to unlock later, then lock. The sheet stays open
 * behind the device admin prompt, so saying no there does not lose what the user picked.
 */
class LockCurboxBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "lock_curbox"
        private const val MIN_PASSWORD_LENGTH = 4
        private const val ARG_LOCK_RULES = "lock_rules"

        /** [lockRules] also makes looser rules wait until the user unlocks Curbox. */
        fun newInstance(lockRules: Boolean) = LockCurboxBottomSheet().apply {
            arguments = Bundle().apply { putBoolean(ARG_LOCK_RULES, lockRules) }
        }
    }

    private val lockRules get() = arguments?.getBoolean(ARG_LOCK_RULES) == true

    private var _binding: BottomSheetLockCurboxBinding? = null
    private val binding get() = _binding!!
    private lateinit var dataStore: DataStoreManager

    private val chipDays = mapOf(
        R.id.chip_days_1 to 1,
        R.id.chip_days_3 to 3,
        R.id.chip_days_7 to 7,
        R.id.chip_days_14 to 14,
        R.id.chip_days_30 to 30
    )

    private val adminLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (AntiUninstallManager.isAdminActive(requireContext())) {
            lock()
        } else {
            Toast.makeText(requireContext(), R.string.anti_uninstall_admin_needed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetLockCurboxBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        dataStore = DataStoreManager(requireContext())

        binding.textRulesNote.isVisible = lockRules
        binding.cardWait.setOnClickListener { selectPassword(false) }
        binding.cardPassword.setOnClickListener { selectPassword(true) }
        binding.chipsDays.children.forEach { chip -> chip.setOnClickListener { renderForm(animate = true) } }
        binding.btnLock.setOnClickListener { onLockClicked() }
        binding.inputDays.doAfterTextChanged { binding.inputLayoutDays.error = null }
        binding.inputPassword.doAfterTextChanged { binding.inputLayoutPassword.error = null }
        binding.inputConfirm.doAfterTextChanged { binding.inputLayoutConfirm.error = null }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        renderForm(animate = false)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return super.onCreateDialog(savedInstanceState).apply {
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun selectPassword(usePassword: Boolean) {
        binding.radioPassword.isChecked = usePassword
        binding.radioWait.isChecked = !usePassword
        renderForm(animate = true)
    }

    private fun renderForm(animate: Boolean) {
        if (animate) {
            (binding.root.parent?.parent as? ViewGroup)?.let {
                TransitionManager.beginDelayedTransition(it, AutoTransition().setDuration(200))
            }
        }
        val usePassword = binding.radioPassword.isChecked
        binding.groupPassword.isVisible = usePassword
        binding.groupWait.isVisible = !usePassword
        binding.inputLayoutDays.isVisible = binding.chipDaysOther.isChecked
    }

    private fun selectedDays(): Int =
        chipDays[binding.chipsDays.checkedChipId] ?: binding.inputDays.text?.toString()?.toIntOrNull() ?: 0

    private fun onLockClicked() {
        if (!isFormValid()) return
        if (AntiUninstallManager.isAdminActive(requireContext())) {
            lock()
            return
        }
        PermissionDisclosure.DEVICE_ADMIN.show(requireContext()) {
            adminLauncher.launch(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AntiUninstallManager.adminComponent(requireContext()))
                putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.anti_uninstall_admin_explanation))
            })
        }
    }

    private fun isFormValid(): Boolean {
        binding.inputLayoutDays.error = null
        binding.inputLayoutPassword.error = null
        binding.inputLayoutConfirm.error = null
        if (!binding.radioPassword.isChecked) {
            if (selectedDays() >= 1) return true
            binding.inputLayoutDays.error = getString(R.string.anti_uninstall_days_error)
            return false
        }
        val password = binding.inputPassword.text?.toString().orEmpty()
        if (password.length < MIN_PASSWORD_LENGTH) {
            binding.inputLayoutPassword.error = getString(R.string.anti_uninstall_password_too_short)
            return false
        }
        if (password != binding.inputConfirm.text?.toString().orEmpty()) {
            binding.inputLayoutConfirm.error = getString(R.string.anti_uninstall_password_mismatch)
            return false
        }
        return true
    }

    private fun lock() {
        // The admin prompt can outlive this process. Never lock with a password that did not survive it.
        if (!isFormValid()) return
        val usePassword = binding.radioPassword.isChecked
        val passwordHash = if (usePassword) {
            AntiUninstallManager.hashPassword(binding.inputPassword.text.toString())
        } else ""
        val days = selectedDays()

        lifecycleScope.launch {
            if (lockRules) {
                // The live delay is kept, so this is only ever stricter and applies right away.
                val delay = dataStore.settings.first().settingsChangeDelayConfig2
                dataStore.updateSettingsChangeDelay(delay.isEnabled, delay.delayMinutes, true)
            }
            dataStore.updateAntiUninstallConfig {
                // A setup sheet left open in another window must not swap the lock that is already on.
                if (it.isEnabled) it else it.copy(
                    isEnabled = true,
                    mode = if (usePassword) AntiUninstallMode.PASSWORD else AntiUninstallMode.TIMED,
                    passwordHash = passwordHash,
                    timedUnlockDays = if (usePassword) it.timedUnlockDays else days,
                    unlockRequestedAtMs = 0L
                )
            }
            dismissAllowingStateLoss()
        }
    }
}
