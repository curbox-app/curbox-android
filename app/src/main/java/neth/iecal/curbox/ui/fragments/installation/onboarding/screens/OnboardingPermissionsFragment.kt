package neth.iecal.curbox.ui.fragments.installation.onboarding.screens

import android.Manifest
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.FragmentOnboardingPermissionsBinding
import neth.iecal.curbox.hardcoded.PermissionGuides
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.BackupViewModel
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingPage
import neth.iecal.curbox.ui.fragments.main.usage.AllAppsUsageFragment
import neth.iecal.curbox.ui.views.dots.DotStageView
import neth.iecal.curbox.utils.OnboardingState
import neth.iecal.curbox.utils.SystemPermission

/** One key on the ring for each permission. A key lights up when its permission is on. */
class OnboardingPermissionsFragment : OnboardingPage() {

    private var _binding: FragmentOnboardingPermissionsBinding? = null
    private val binding get() = _binding!!

    private val backupViewModel: BackupViewModel by viewModels()
    private var completingSetup = false

    /** What the screen shows for each permission. Null until it has been checked once. */
    private val shownGranted = arrayOfNulls<Boolean>(3)

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            updatePermissionsState()
        }

    private val shizukuPermissionListener = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == 1001 && grantResult == PackageManager.PERMISSION_GRANTED) {
            activity?.runOnUiThread {
                runShizukuGrantAllCommand()
            }
        }
    }

    private val restorePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && OnboardingState.canRestore(requireContext())) {
            backupViewModel.restore(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (neth.iecal.curbox.utils.PermissionUtils.isShizukuAvailable()) {
            try {
                rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentOnboardingPermissionsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        shownGranted.fill(null)
        binding.headline.reveal(HEADLINE_DELAY_MS)
        bindStage(binding.artSlot, binding.scroller) { it.show(DotStageView.Scene.KEYS) }
        pointOutNextKey()

        // Completed users also reach this screen when a required permission is lost.
        // Restore eligibility must not prevent them from granting it again.
        setupRestore()
        binding.btnAction.setOnClickListener {
            if (completingSetup || backupViewModel.status.value == BackupViewModel.Status.WORKING) {
                return@setOnClickListener
            }
            val next = nextPermission()
            if (next != null) {
                permissionRows()[next].performClick()
                return@setOnClickListener
            }
            completingSetup = true
            updatePermissionsState()
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    OnboardingState.complete(requireContext())
                    playOutro()
                    openMainScreen()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    CrashLogger(requireContext()).logNonFatalError(error)
                    Toast.makeText(requireContext(), R.string.onboarding_finish_failed, Toast.LENGTH_LONG).show()
                    // After a success this screen is on its way out, so leave it as it is.
                    completingSetup = false
                    updatePermissionsState()
                }
            }
        }

        binding.overlayPermRoot.setOnClickListener {
            if (Settings.canDrawOverlays(requireContext())) return@setOnClickListener
            PermissionDisclosure.OVERLAY.show(requireContext()) {
                SystemPermission.OVERLAY.open(requireContext())
            }
        }

        binding.notifPermRoot.setOnClickListener {
            if (neth.iecal.curbox.utils.PermissionUtils.isNotificationPermissionGiven(requireContext())) return@setOnClickListener
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PermissionDisclosure.NOTIFICATIONS.show(requireContext()) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }

        binding.blockerAccPermRoot.setOnClickListener {
            if (neth.iecal.curbox.utils.PermissionUtils.isAccessibilityServiceEnabled(requireContext(), AppBlockerService::class.java)) return@setOnClickListener
            PermissionDisclosure.ACCESSIBILITY.show(requireContext()) {
                SystemPermission.ACCESSIBILITY.open(requireContext())
            }
        }

        binding.btnShowRestrictedTutorial.setOnClickListener { showRestrictedSettingsGuide() }

        binding.btnShizukuGrantAll.setOnClickListener {
            val context = requireContext()
            val grantAll = {
                if (!neth.iecal.curbox.utils.PermissionUtils.hasShizukuPermission()) {
                    try {
                        rikka.shizuku.Shizuku.requestPermission(1001)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                } else {
                    runShizukuGrantAllCommand()
                }
            }
            // The command also turns on accessibility, so say why first, the same as the manual way.
            if (neth.iecal.curbox.utils.PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)) {
                grantAll()
            } else {
                PermissionDisclosure.ACCESSIBILITY.showReason(context, onProceed = grantAll)
            }
        }

        setupDescText()
        updatePermissionsState()
    }

    private fun setupRestore() {
        binding.btnRestoreBackup.setOnClickListener {
            if (!OnboardingState.canRestore(requireContext()) || completingSetup) return@setOnClickListener
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.restore_backup)
                .setMessage(R.string.backup_restore_confirmation)
                .setPositiveButton(R.string.restore_backup) { _, _ -> restorePicker.launch(arrayOf("*/*")) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                backupViewModel.status.collect { status ->
                    binding.restoreProgress.visibility =
                        if (status == BackupViewModel.Status.WORKING) View.VISIBLE else View.GONE
                    updatePermissionsState()
                    val message = when (status) {
                        BackupViewModel.Status.SUCCEEDED -> R.string.backup_restored
                        BackupViewModel.Status.FAILED -> R.string.backup_restore_failed
                        else -> null
                    }
                    if (message != null) {
                        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
                        backupViewModel.dismissResult()
                    }
                }
            }
        }
    }

    private suspend fun playOutro() {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val stage = stage ?: return
        binding.scroller.scrollTo(0, 0)
        binding.page.animate().alpha(0f).setDuration(220L).start()
        stage.show(DotStageView.Scene.LOGO)
        delay(LOGO_MS)
    }

    /** The key that is up next moves a little now and then. */
    private fun pointOutNextKey() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(NUDGE_EVERY_MS)
                    nextPermission()?.let { stage?.nudgeKey(it) }
                }
            }
        }
    }

    private fun openMainScreen() {
        val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
            putExtra("fragment", AllAppsUsageFragment.FRAGMENT_ID)
        }
        val fade = ActivityOptionsCompat.makeCustomAnimation(
            requireContext(), android.R.anim.fade_in, 0
        )
        startActivity(intent, fade.toBundle())
        activity?.finish()
    }

    private fun setupDescText() {
        val baseText = getString(R.string.to_create_friction_and_give_you)
        val actionText = getString(R.string.onboarding_read_documentation)
        val fullText = "$baseText $actionText"
        val spannableString = SpannableString(fullText)

        val clickableSpan = object : ClickableSpan() {
            override fun onClick(view: View) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://curbox.app/docs"))
                startActivity(intent)
            }
        }

        val start = fullText.indexOf(actionText)
        val end = start + actionText.length

        spannableString.setSpan(clickableSpan, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        spannableString.setSpan(
            ForegroundColorSpan(MaterialColors.getColor(binding.desc, com.google.android.material.R.attr.colorPrimary)),
            start,
            end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        spannableString.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        binding.desc.text = spannableString
        binding.desc.movementMethod = LinkMovementMethod.getInstance()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            updatePermissionsState()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        completingSetup = false
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (neth.iecal.curbox.utils.PermissionUtils.isShizukuAvailable()) {
            try {
                rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun showRestrictedSettingsGuide() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.onboarding_non_session_title)
            .setView(
                PermissionDisclosure.createGuide(
                    requireContext(),
                    getString(R.string.guide_restricted_why),
                    PermissionGuides.restrictedSettings(requireContext()),
                    getString(R.string.guide_restricted_try_first)
                )
            )
            .setPositiveButton(R.string.guide_open_app_info) { _, _ ->
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${requireContext().packageName}")
                    )
                )
            }
            .setNeutralButton(R.string.guide_find_video) { _, _ ->
                val query = Uri.encode("How to enable restricted setting on ${Build.MANUFACTURER} android 13")
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$query"))
                )
            }
            .show()
    }

    private fun runShizukuGrantAllCommand() {
        binding.btnShizukuGrantAll.isEnabled = false
        binding.btnShizukuGrantAll.text = getString(R.string.onboarding_granting_permissions)

        val pkg = requireContext().packageName
        val svc1 = "$pkg/${AppBlockerService::class.java.name}"

        // Full and fdroid also take WRITE_SECURE_SETTINGS here so grayscale keeps
        // working without Shizuku later on.
        val secureSettingsGrant = if (neth.iecal.curbox.BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS) {
            "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS"
        } else {
            ""
        }

        val command = """
            appops set $pkg SYSTEM_ALERT_WINDOW allow
            pm grant $pkg android.permission.POST_NOTIFICATIONS
            $secureSettingsGrant
            cmd notification allow_dnd $pkg

            CURRENT_ACC_SVCS=${'$'}(settings get secure enabled_accessibility_services)
            if [ "${'$'}CURRENT_ACC_SVCS" = "null" ] || [ -z "${'$'}CURRENT_ACC_SVCS" ]; then
                settings put secure enabled_accessibility_services "$svc1"
            else
                NEW_SVCS="${'$'}CURRENT_ACC_SVCS"
                case "${'$'}CURRENT_ACC_SVCS" in
                    *"$svc1"*) ;;
                    *) NEW_SVCS="${'$'}NEW_SVCS:$svc1" ;;
                esac
                settings put secure enabled_accessibility_services "${'$'}NEW_SVCS"
            fi
            settings put secure accessibility_enabled 1
        """.trimIndent()

        neth.iecal.curbox.utils.ShizukuRunner.executeCommand(command, object : neth.iecal.curbox.utils.ShizukuRunner.CommandResultListener {
            override fun onCommandResult(output: String, done: Boolean) {
                if (done) {
                    activity?.runOnUiThread {
                        binding.btnShizukuGrantAll.text = getString(R.string.onboarding_permissions_granted)
                        binding.btnShizukuGrantAll.isEnabled = true
                        updatePermissionsState()
                    }
                }
            }

            override fun onCommandError(error: String) {
                activity?.runOnUiThread {
                    binding.btnShizukuGrantAll.isEnabled = true
                    binding.btnShizukuGrantAll.text = getString(R.string.onboarding_error_tap_retry)
                    updatePermissionsState()
                }
            }
        })
    }

    private fun updatePermissionsState() {
        val hasOverlay = Settings.canDrawOverlays(requireContext())
        val hasNotif = neth.iecal.curbox.utils.PermissionUtils.isNotificationPermissionGiven(requireContext())
        val hasBlocker = neth.iecal.curbox.utils.PermissionUtils.isAccessibilityServiceEnabled(requireContext(), AppBlockerService::class.java)
        val hasShizuku = neth.iecal.curbox.utils.PermissionUtils.hasShizukuPermission()

        val isNonSession = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val info = requireContext().packageManager.getInstallSourceInfo(requireContext().packageName)
                val initiatingPackage = info.initiatingPackageName
                initiatingPackage != "com.android.vending" && initiatingPackage != "org.fdroid.fdroid"
            } catch (e: Exception) {
                false
            }
        } else {
            false
        }

        val showRestrictedWarning = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasBlocker && isNonSession
        binding.restrictedSettingsWarning.visibility = if (showRestrictedWarning) View.VISIBLE else View.GONE
        
        if (neth.iecal.curbox.utils.PermissionUtils.isShizukuAvailable()) {
            binding.btnShizukuGrantAll.visibility = View.VISIBLE
        } else {
            binding.btnShizukuGrantAll.visibility = View.GONE
        }

        showPermissions(listOf(hasOverlay, hasNotif, hasBlocker))

        val isRestoring = backupViewModel.status.value == BackupViewModel.Status.WORKING
        binding.btnAction.isEnabled = !isRestoring
        binding.btnAction.setText(
            if (nextPermission() == null) R.string.onboarding_curb_me else R.string.api_permission_allow
        )
        binding.btnRestoreBackup.isEnabled = !isRestoring && !completingSetup
        binding.btnRestoreBackup.isVisible = OnboardingState.canRestore(requireContext())
    }

    private fun permissionRows() =
        listOf(binding.overlayPermRoot, binding.notifPermRoot, binding.blockerAccPermRoot)

    /** Permissions are asked for in order. Null when all of them are on. */
    private fun nextPermission(): Int? = shownGranted.indexOfFirst { it != true }.takeIf { it >= 0 }

    private fun showPermissions(granted: List<Boolean>) {
        val marks = listOf(binding.overlayPermIcon, binding.notifPermIcon, binding.blockerAccPermIcon)
        granted.forEachIndexed { index, isGranted ->
            val before = shownGranted[index]
            if (before == isGranted) return@forEachIndexed
            shownGranted[index] = isGranted
            val justGranted = before == false && isGranted
            marks[index].setDone(isGranted, animate = before != null)
            stage?.setKeyGranted(index, isGranted, jingle = justGranted)
            if (justGranted) {
                binding.root.performHapticFeedback(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
                    else HapticFeedbackConstants.KEYBOARD_TAP
                )
            }
        }

        val next = nextPermission()
        permissionRows().forEachIndexed { index, row ->
            row.isEnabled = index == next
            row.animate().alpha(if (index == next || granted[index]) 1f else 0.4f).setDuration(250L).start()
            ViewCompat.setStateDescription(
                row, getString(if (granted[index]) R.string.onboarding_permission_on else R.string.onboarding_permission_off)
            )
        }
    }

    private companion object {
        const val HEADLINE_DELAY_MS = 150L
        const val NUDGE_EVERY_MS = 3200L
        const val LOGO_MS = 1350L
    }
}
