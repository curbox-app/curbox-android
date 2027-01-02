package neth.iecal.curbox.ui.fragments.main

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.databinding.FragmentInfoBinding
import neth.iecal.curbox.databinding.ItemThemeOptionBinding
import neth.iecal.curbox.tipjar.TipJar
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import neth.iecal.curbox.ui.fragments.BackupViewModel
import neth.iecal.curbox.ui.fragments.main.share.RuleSharePicker
import neth.iecal.curbox.ui.views.dots.DotMotion
import neth.iecal.curbox.utils.AppIcon
import neth.iecal.curbox.utils.AppIcons
import neth.iecal.curbox.utils.AppThemes
import neth.iecal.curbox.utils.CommunityPrompt
import neth.iecal.curbox.utils.CrashLogPreview
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.DonationPrompt
import neth.iecal.curbox.utils.LanguageUtils
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.SystemPermission
import neth.iecal.curbox.utils.WellbeingUsageImporter
import rikka.shizuku.Shizuku
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageArchive
import neth.iecal.curbox.ui.openScreen
import java.time.LocalDate

class InfoFragment : Fragment() {

    companion object {
        private const val LAUNCHER_SUSPENSION_SHIZUKU_REQUEST = 2001
        private const val THEME_RING_SETTLE_MS = 200L
        private const val PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=neth.iecal.curbox"
    }

    private var _binding: FragmentInfoBinding? = null
    private val binding get() = _binding!!
    private val dataStore by lazy { DataStoreManager(requireContext()) }
    private var renderingTrackingSettings = false
    private var usageStatsChosen = false
    private var awaitingUsageAccess = false
    private var renderingLauncherSuspension = false
    private var artAnimationsChoice: Boolean? = null

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != LAUNCHER_SUSPENSION_SHIZUKU_REQUEST) return@OnRequestPermissionResultListener
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            lifecycleScope.launch { dataStore.updateLauncherSuspensionEnabled(true) }
        }
    }

    private val backupViewModel: BackupViewModel by viewModels()
    private val backupPicker = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) backupViewModel.export(uri)
    }
    private var exportIncludesSettings = true
    private val ruleSharePicker = RuleSharePicker(this)
    private val usageExportPicker = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) backupViewModel.exportWithUsage(uri, exportIncludesSettings)
    }

    private var ghostApps: List<String> = emptyList()
    private val selectGhostAppsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val apps = result.data?.getStringArrayListExtra("SELECTED_APPS") ?: return@registerForActivityResult
        lifecycleScope.launch { dataStore.updateGhostApps(apps) }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentInfoBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.textAppVersion.text = getString(R.string.app_version, BuildConfig.VERSION_NAME)
        setupUsageTrackingSettings()
        setupLauncherSuspension()
        setupThemePicker(restoring = savedInstanceState != null)
        setupIconPicker(restoring = savedInstanceState != null)
        setupArtAnimations()
        setupAskAi()
        setupGhostApps()
        setupClickListeners()
        setupBackup()
        setupGiving()
        LanguageUtils.bindLanguageSelector(binding.languageSelector, binding.textCurrentLanguage)
    }

    private fun setupGiving() {
        binding.cardDonate.isVisible = DonationPrompt.canGive
        if (!DonationPrompt.canGive) return
        binding.textDonateTitle.setText(DonationPrompt.giveText(R.string.donate_title, R.string.tip_jar_title))
        binding.textDonatePitch.setText(DonationPrompt.giveText(R.string.donate_pitch, R.string.tip_jar_pitch))
        binding.btnDonate.setText(DonationPrompt.giveText(R.string.btn_donate, R.string.btn_tip))
        binding.btnShare.setText(DonationPrompt.giveText(R.string.cannot_donate_share, R.string.cannot_tip_share))
        binding.btnDonate.setOnClickListener { DonationPrompt.give(requireActivity()) }
        if (!BuildConfig.SUPPORTS_TIP_JAR) return

        TipJar.refresh(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            combine(TipJar.tipsGiven, TipJar.monthly) { tips, monthly -> tips to monthly }.collect { (tips, monthly) ->
                binding.textTipsGiven.isVisible = tips > 0 || monthly != null
                binding.textTipsGiven.text = if (monthly != null) {
                    getString(R.string.tip_jar_monthly_supporter)
                } else {
                    resources.getQuantityString(R.plurals.tip_jar_tips_given, tips, tips)
                }
            }
        }
    }

    private fun setupBackup() {
        binding.btnBackup.setOnClickListener { showBackupChoicesDialog() }
        binding.btnShareRules.setOnClickListener { ruleSharePicker.show() }
        binding.btnOpenSharedRules.setOnClickListener { ruleSharePicker.openFile() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                backupViewModel.status.collect { status ->
                    binding.btnBackup.isEnabled = status != BackupViewModel.Status.WORKING
                    binding.backupProgress.visibility =
                        if (status == BackupViewModel.Status.WORKING) View.VISIBLE else View.GONE
                    val message = when (status) {
                        BackupViewModel.Status.SUCCEEDED -> R.string.backup_saved
                        BackupViewModel.Status.FAILED -> R.string.backup_save_failed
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

    private fun showBackupChoicesDialog() {
        val choices = arrayOf(
            getString(R.string.backup_choice_settings),
            getString(R.string.backup_choice_usage_history)
        )
        val selected = booleanArrayOf(true, true)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.backup_choices_title)
            .setMultiChoiceItems(choices, selected) { _, which, checked -> selected[which] = checked }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.backup_save) { _, _ ->
                val today = LocalDate.now()
                when {
                    selected[1] -> {
                        exportIncludesSettings = selected[0]
                        val name = if (selected[0]) "curbox_backup_$today.zip" else "curbox_usage_history_$today.zip"
                        usageExportPicker.launch(name)
                    }
                    selected[0] -> backupPicker.launch("curbox_settings_$today.json")
                }
            }
            .show()
    }

    private fun setupUsageTrackingSettings() {
        binding.switchAppUsageTracking.setOnCheckedChangeListener { _, checked ->
            if (renderingTrackingSettings) return@setOnCheckedChangeListener
            // These switches show what works right now, so they only move once the change is live.
            binding.switchAppUsageTracking.isChecked = !checked
            viewLifecycleOwner.lifecycleScope.launch { dataStore.updateAppUsageTrackingEnabled(checked) }
        }
        binding.switchAppUsageFromUsageStats.setOnCheckedChangeListener { _, checked ->
            if (renderingTrackingSettings) return@setOnCheckedChangeListener
            binding.switchAppUsageFromUsageStats.isChecked = !checked
            if (checked && !WellbeingUsageImporter.hasUsageAccess(requireContext())) {
                askForUsageAccess()
            } else {
                viewLifecycleOwner.lifecycleScope.launch { dataStore.updateUseUsageStatsForAppUsage(checked) }
            }
        }
        binding.textAppUsageNeedsUsageAccess.setOnClickListener { askForUsageAccess() }
        binding.switchWebsiteUsageTracking.setOnCheckedChangeListener { _, checked ->
            if (renderingTrackingSettings) return@setOnCheckedChangeListener
            binding.switchWebsiteUsageTracking.isChecked = !checked
            viewLifecycleOwner.lifecycleScope.launch { dataStore.updateWebsiteUsageTrackingEnabled(checked) }
        }
        binding.waitingAppUsageTracking.bindTo(viewLifecycleOwner, GatedSettingsField.APP_USAGE_TRACKING)
        binding.waitingAppUsageFromUsageStats.bindTo(viewLifecycleOwner, GatedSettingsField.APP_USAGE_SOURCE)
        binding.waitingWebsiteUsageTracking.bindTo(viewLifecycleOwner, GatedSettingsField.WEBSITE_USAGE_TRACKING)
        binding.btnClearUsageHistory.setOnClickListener { showClearUsageHistoryDialog() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                dataStore.settings.collect { settings ->
                    renderingTrackingSettings = true
                    binding.switchAppUsageTracking.isChecked = settings.isAppUsageTrackingEnabled
                    binding.switchAppUsageFromUsageStats.isChecked = settings.useUsageStatsForAppUsage
                    binding.switchAppUsageFromUsageStats.isEnabled = settings.isAppUsageTrackingEnabled
                    binding.switchWebsiteUsageTracking.isChecked = settings.isWebsiteUsageTrackingEnabled
                    renderingTrackingSettings = false
                    usageStatsChosen = settings.useUsageStatsForAppUsage
                    renderUsageAccessHint()
                    binding.textUsageTrackingWarning.isVisible =
                        !settings.isAppUsageTrackingEnabled || !settings.isWebsiteUsageTrackingEnabled
                }
            }
        }
    }

    // Without usage access the tracker keeps counting through accessibility, so say why.
    private fun renderUsageAccessHint() {
        binding.textAppUsageNeedsUsageAccess.isVisible =
            usageStatsChosen && !WellbeingUsageImporter.hasUsageAccess(requireContext())
    }

    private fun askForUsageAccess() {
        PermissionDisclosure.USAGE_TRACKING.show(requireContext()) {
            awaitingUsageAccess = SystemPermission.USAGE_ACCESS.open(requireContext())
        }
    }

    override fun onResume() {
        super.onResume()
        renderUsageAccessHint()
        if (!awaitingUsageAccess) return
        awaitingUsageAccess = false
        if (WellbeingUsageImporter.hasUsageAccess(requireContext())) {
            viewLifecycleOwner.lifecycleScope.launch { dataStore.updateUseUsageStatsForAppUsage(true) }
        }
    }

    private fun setupLauncherSuspension() {
        // The Play Store build pauses apps only through the Commitment Lock app.
        if (!BuildConfig.SUPPORTS_SHIZUKU_SUSPENSION && !AntiUninstallBridge.canPauseApps(requireContext())) {
            binding.cardLauncherSuspension.isVisible = false
            return
        }
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        binding.checkboxLauncherSuspension.setOnCheckedChangeListener { _, checked ->
            if (renderingLauncherSuspension) return@setOnCheckedChangeListener
            // The checkbox shows what works right now, so it only moves once the change is live.
            renderLauncherSuspension(!checked)
            when {
                !checked -> viewLifecycleOwner.lifecycleScope.launch {
                    dataStore.updateLauncherSuspensionEnabled(false)
                }
                AntiUninstallBridge.canPauseApps(requireContext()) -> viewLifecycleOwner.lifecycleScope.launch {
                    dataStore.updateLauncherSuspensionEnabled(true)
                }
                !BuildConfig.SUPPORTS_SHIZUKU_SUSPENSION -> Unit
                !PermissionUtils.isShizukuAvailable() ->
                    Toast.makeText(requireContext(), R.string.launcher_suspension_needs_shizuku, Toast.LENGTH_LONG).show()
                // Checked again by the permission listener once the user allows it.
                !PermissionUtils.hasShizukuPermission() ->
                    Shizuku.requestPermission(LAUNCHER_SUSPENSION_SHIZUKU_REQUEST)
                else -> viewLifecycleOwner.lifecycleScope.launch {
                    dataStore.updateLauncherSuspensionEnabled(true)
                }
            }
        }
        binding.waitingLauncherSuspension.bindTo(viewLifecycleOwner, GatedSettingsField.LAUNCHER_SUSPENSION)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                dataStore.settings
                    .map { it.isLauncherSuspensionEnabled }
                    .distinctUntilChanged()
                    .collect(::renderLauncherSuspension)
            }
        }
    }

    private fun renderLauncherSuspension(enabled: Boolean) {
        renderingLauncherSuspension = true
        binding.checkboxLauncherSuspension.isChecked = enabled
        renderingLauncherSuspension = false
        binding.textLauncherSuspensionWarning.setText(
            if (AntiUninstallBridge.canPauseApps(requireContext())) {
                R.string.launcher_suspension_warning_device_owner
            } else {
                R.string.launcher_suspension_warning
            }
        )
    }

    private fun setupThemePicker(restoring: Boolean) {
        val picked = AppThemes.current(requireContext())
        val options = AppThemes.available().map { theme ->
            val item = ItemThemeOptionBinding.inflate(layoutInflater, binding.themeOptions, false)
            val colors = AppThemes.wrap(requireContext(), theme)
            item.swatch.setColors(
                MaterialColors.getColor(colors, androidx.appcompat.R.attr.colorPrimary, 0),
                MaterialColors.getColor(colors, com.google.android.material.R.attr.colorSecondaryContainer, 0),
                MaterialColors.getColor(colors, com.google.android.material.R.attr.colorTertiaryContainer, 0)
            )
            item.swatch.setPicked(theme == picked, animate = false)
            item.label.setText(theme.label)
            item.root.contentDescription = getString(theme.label)
            item.root.isSelected = theme == picked
            binding.themeOptions.addView(item.root)
            theme to item
        }

        for ((theme, item) in options) {
            item.root.setOnClickListener {
                if (theme == AppThemes.current(requireContext())) return@setOnClickListener
                for ((other, otherItem) in options) {
                    otherItem.swatch.setPicked(other == theme, animate = true)
                    otherItem.root.isSelected = other == theme
                }
                AppThemes.choose(requireContext(), theme)
                // Lets the ring settle before the screen is rebuilt in the new colors.
                item.root.postDelayed({ activity?.recreate() }, THEME_RING_SETTLE_MS)
            }
        }

        // A rebuilt screen keeps its own scroll. A fresh one shows the picked theme.
        val pickedItem = options.firstOrNull { it.first == picked }?.second?.root
        if (!restoring && pickedItem != null) {
            binding.themeScroll.post {
                binding.themeScroll.scrollTo(pickedItem.left - (binding.themeScroll.width - pickedItem.width) / 2, 0)
            }
        }
    }

    private fun setupIconPicker(restoring: Boolean) {
        val picked = AppIcons.current(requireContext())
        val options = AppIcon.values().map { icon ->
            val item = ItemThemeOptionBinding.inflate(layoutInflater, binding.iconOptions, false)
            ContextCompat.getDrawable(requireContext(), icon.icon)?.let(item.swatch::setIcon)
            item.swatch.setPicked(icon == picked, animate = false)
            item.label.setText(icon.label)
            item.root.contentDescription = getString(icon.label)
            item.root.isSelected = icon == picked
            binding.iconOptions.addView(item.root)
            icon to item
        }

        fun showPicked(picked: AppIcon) {
            for ((icon, item) in options) {
                item.swatch.setPicked(icon == picked, animate = true)
                item.root.isSelected = icon == picked
            }
        }

        for ((icon, item) in options) {
            item.root.setOnClickListener {
                if (item.root.isSelected) return@setOnClickListener
                showPicked(icon)
                // On the main thread, so two quick taps cannot switch icons at the same time.
                try {
                    AppIcons.choose(requireContext(), icon)
                } catch (e: Exception) {
                    CrashLogger(requireContext()).logNonFatalError(e)
                    showPicked(AppIcons.current(requireContext()))
                    Toast.makeText(requireContext(), R.string.app_icon_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }

        val pickedItem = options.firstOrNull { it.first == picked }?.second?.root
        if (!restoring && pickedItem != null) {
            binding.iconScroll.post {
                binding.iconScroll.scrollTo(pickedItem.left - (binding.iconScroll.width - pickedItem.width) / 2, 0)
            }
        }
    }

    private fun setupArtAnimations() {
        // A click listener, so filling in the box does not count as a choice.
        binding.checkboxArtAnimationsOff.setOnClickListener {
            val isOn = !binding.checkboxArtAnimationsOff.isChecked
            viewLifecycleOwner.lifecycleScope.launch { dataStore.updateArtAnimationsChoice(isOn) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                dataStore.settings
                    .map { it.artAnimationsChoice }
                    .distinctUntilChanged()
                    .collect { choice ->
                        artAnimationsChoice = choice
                        renderArtAnimations()
                    }
            }
        }
    }

    private fun setupAskAi() {
        // A click listener, so filling in the box does not count as a choice.
        binding.checkboxAskAiHidden.setOnClickListener {
            val hidden = binding.checkboxAskAiHidden.isChecked
            viewLifecycleOwner.lifecycleScope.launch { dataStore.updateAskAiHidden(hidden) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                dataStore.settings
                    .map { it.isAskAiHidden }
                    .distinctUntilChanged()
                    .collect { binding.checkboxAskAiHidden.isChecked = it }
            }
        }
    }

    private fun renderArtAnimations() {
        val choice = artAnimationsChoice
        val isTooSlow = DotMotion.isTooSlow(requireContext())
        binding.checkboxArtAnimationsOff.isChecked = !(choice ?: !isTooSlow)
        binding.textArtAnimationsSlow.isVisible = choice == null && isTooSlow
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        // The art may have turned out too slow since this tab was last open.
        if (!hidden && _binding != null) renderArtAnimations()
    }

    private fun setupGhostApps() {
        binding.waitingGhostApps.bindTo(viewLifecycleOwner, GatedSettingsField.GHOST_APPS)
        binding.btnChooseGhostApps.setOnClickListener {
            val intent = Intent(requireContext(), SelectAppsActivity::class.java)
            intent.putStringArrayListExtra("PRE_SELECTED_APPS", ArrayList(ghostApps))
            selectGhostAppsLauncher.launch(intent)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                dataStore.settingsForEditing
                    .map { it.ghostAppsConfig.ghostApps }
                    .distinctUntilChanged()
                    .collect { apps ->
                        ghostApps = apps
                        renderGhostApps(apps)
                    }
            }
        }
    }

    private suspend fun renderGhostApps(apps: List<String>) {
        val packageManager = requireContext().packageManager
        val labeledApps = withContext(Dispatchers.IO) {
            apps.map { packageName ->
                packageName to runCatching {
                    packageManager.getApplicationLabel(
                        packageManager.getApplicationInfo(packageName, 0)
                    ).toString()
                }.getOrDefault(packageName)
            }.sortedBy { it.second.lowercase() }
        }
        val chipGroup = binding.chipGroupGhostApps
        chipGroup.removeAllViews()
        labeledApps.forEach { (packageName, label) ->
            chipGroup.addView(Chip(requireContext()).apply {
                text = label
                isCloseIconVisible = true
                closeIconContentDescription = getString(R.string.ghost_apps_remove, label)
                setOnCloseIconClickListener {
                    viewLifecycleOwner.lifecycleScope.launch {
                        dataStore.updateGhostApps(ghostApps - packageName)
                    }
                }
            })
        }
        chipGroup.isVisible = apps.isNotEmpty()
        binding.textGhostAppsEmpty.isVisible = apps.isEmpty()
    }

    private fun showClearUsageHistoryDialog() {
        val choices = arrayOf(
            getString(R.string.clear_app_usage_history),
            getString(R.string.clear_website_usage_history)
        )
        val selected = booleanArrayOf(true, true)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.clear_usage_history)
            .setMultiChoiceItems(choices, selected) { _, which, checked -> selected[which] = checked }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.clear) { _, _ ->
                clearUsageHistory(clearApps = selected[0], clearWebsites = selected[1])
            }
            .show()
    }

    // Today's rows stay because usage limits are measured from them.
    private fun clearUsageHistory(clearApps: Boolean, clearWebsites: Boolean) {
        if (!clearApps && !clearWebsites) return
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val cleared = withContext(Dispatchers.IO) {
                runCatching {
                    val db = AppDatabase.getInstance(context)
                    val today = TimeTools.dayKey(LocalDate.now())
                    if (clearApps) db.appUsageDao().deleteAllExceptDate(today)
                    if (clearWebsites) db.websiteStatsDao().deleteAllExceptDate(today)
                    UsageArchive.clear(context, apps = clearApps, websites = clearWebsites)
                }.isSuccess
            }
            if (cleared) {
                Toast.makeText(context, R.string.usage_history_cleared, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun setupClickListeners() {
        binding.btnReplayTour.setOnClickListener {
            val host = activity as? neth.iecal.curbox.ui.activity.FragmentActivity ?: return@setOnClickListener
            if (host.startAppTour()) neth.iecal.curbox.ui.tour.AppTours.replayed(host)
        }

        binding.btnDocs.setOnClickListener {
            openUrl("https://curbox.app/docs/")
        }

        binding.btnFollowGithub.setOnClickListener {
            openUrl("https://github.com/nethical6")
        }

        binding.btnFollowX.setOnClickListener {
            openUrl("https://x.com/nethical6")
        }

        binding.cardContributors.setOnClickListener {
            parentFragmentManager.openScreen(ContributorsFragment())
        }

        binding.btnShare.setOnClickListener {
            shareProject()
        }

        binding.cardDiscord.setOnClickListener {
            CommunityPrompt.openDiscord(requireContext())
        }

        binding.cardInstagram.setOnClickListener {
            openUrl("https://instagram.com/curbox.app")
        }

        binding.cardGithub.setOnClickListener {
            CommunityPrompt.openRepo(requireContext())
        }

        binding.cardBrowserExtension.setOnClickListener {
            openUrl("https://github.com/curbox-app/curbox-extension")
        }

        binding.btnActionCrashLogs.setOnClickListener {
            showCrashLogs()
        }

        // Some banking apps refuse to open while an accessibility app from outside the Play Store is on.
        binding.cardBankingApp.isVisible = BuildConfig.FLAVOR != "playstore"
        binding.btnBankingApp.setOnClickListener {
            showBankingAppHelp()
        }
    }

    private fun showBankingAppHelp() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.banking_app_title)
            .setMessage(R.string.banking_app_message)
            .setNegativeButton(R.string.close, null)
            .setPositiveButton(R.string.banking_app_open_play_store) { _, _ -> openPlayStore() }
            .show()
    }

    // The F-Droid app also answers market links, so ask for the Play Store by name.
    private fun openPlayStore() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(PLAY_STORE_URL)).setPackage("com.android.vending")
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            openUrl(PLAY_STORE_URL)
        }
    }

    private fun shareProject() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, getString(R.string.share_curbox_message))
        }
        startActivity(Intent.createChooser(intent, null))
    }

    private fun openUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun showCrashLogs() {
        val logFile = File(requireContext().filesDir, "crash_log.txt")
        viewLifecycleOwner.lifecycleScope.launch {
            val preview = withContext(Dispatchers.IO) {
                runCatching { if (logFile.exists()) CrashLogPreview.read(logFile) else null }
            }
            val content = preview.fold(
                onSuccess = { it ?: getString(R.string.crash_logs_none_available) },
                onFailure = { getString(R.string.crash_logs_read_error) }
            )

            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.crash_logs_title)
                .setMessage(content)
                .setPositiveButton(R.string.share) { _, _ ->
                    shareCrashLogs(logFile)
                }
                .setNegativeButton(R.string.close, null)
                .setNeutralButton(R.string.clear) { _, _ ->
                    if (logFile.exists() && logFile.delete()) {
                        Toast.makeText(requireContext(), getString(R.string.crash_logs_cleared), Toast.LENGTH_SHORT).show()
                    }
                }
                .show()
        }
    }

    private fun shareCrashLogs(logFile: File) {
        if (!logFile.exists() || logFile.length() == 0L) {
            Toast.makeText(requireContext(), getString(R.string.nothing_to_share), Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val context = requireContext()
            val logUri = FileProvider.getUriForFile(
                context,
                "${BuildConfig.APPLICATION_ID}.provider",
                logFile
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Curbox Crash Logs")
                putExtra(Intent.EXTRA_STREAM, logUri)
                clipData = ClipData.newUri(context.contentResolver, "Curbox Crash Logs", logUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share Crash Logs"))
        } catch (_: Exception) {
            Toast.makeText(requireContext(), R.string.unable_to_share_crash_logs, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        _binding = null
    }
}
