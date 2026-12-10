package neth.iecal.curbox.ui.fragments.main.usage

import android.animation.ValueAnimator
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity.RESULT_OK
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.core.util.Pair
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

import com.google.android.material.color.MaterialColors
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.utils.ViewUtils
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.AppUsageItemBinding

import neth.iecal.curbox.databinding.FragmentAllAppUsageBinding
import neth.iecal.curbox.databinding.ViewUsageFooterBinding
import neth.iecal.curbox.databinding.ViewUsageHeaderBinding
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingFragment
import neth.iecal.curbox.ui.fragments.main.usage.story.StoryCard
import neth.iecal.curbox.ui.fragments.main.usage.story.StoryCardDialog
import neth.iecal.curbox.ui.widgets.ArtWidgetProvider
import neth.iecal.curbox.ui.widgets.ReelsWidgetProvider
import neth.iecal.curbox.ui.widgets.ScreentimeWidgetProvider
import neth.iecal.curbox.ui.views.WeeklyBarGraphView
import neth.iecal.curbox.ui.views.dots.DotArt
import neth.iecal.curbox.ui.views.dots.DotIdeaView
import neth.iecal.curbox.ui.views.dots.DotStageView
import neth.iecal.curbox.utils.ColorUtils
import neth.iecal.curbox.utils.BlurFadeAnimator
import neth.iecal.curbox.data.models.UsageRecapConfig
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.DonationPrompt
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.SystemPermission
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.WellbeingUsageImporter
import neth.iecal.curbox.ui.openScreen
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

class AllAppsUsageFragment : Fragment() {

        companion object {
            const val FRAGMENT_ID = "all_app_usage"

            // The fragment is rebuilt on tab switches, so remember for the whole app session.
            private var welcomeDismissed = false

            /** Set after an import, until the user answers the card that offers ideas. */
            private var offerSmartGroups = false

            /** Gives the screen time to fade in over the logo onboarding ends with. */
            private const val WELCOME_LOGO_MS = 350L
            private const val WELCOME_TITLE_DELAY_MS = 1250L

            private const val SMART_GROUPS_BUTTON_HEIGHT_DP = 56
            private const val BANNER_CLEARANCE_DP = 48
        }

        private var _binding: FragmentAllAppUsageBinding? = null
        private val binding get() = _binding!!

        // Everything above the list of apps. It scrolls along as the first item of the list.
        private var _header: ViewUsageHeaderBinding? = null
        private val header get() = _header!!

        // False while the Smart groups card offers the same ideas.
        private var smartGroupsButtonWanted = false

        private lateinit var viewModel: AllAppsUsageViewModel
        private lateinit var usageStatsHelper: UsageStatsHelper
        private var welcomeStage: DotStageView? = null
        private var chartTransitionAnimator: ValueAnimator? = null
        private var chartTransitionActive = false
        private var chartTransitionHidden = false
        private var chartTransitionDataReady = false

        val selectIgnoredAppsLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) {
                    val selectedApps = result.data?.getStringArrayListExtra("SELECTED_APPS")
                    selectedApps?.let {
                        lifecycleScope.launch(Dispatchers.IO) {
                            DataStoreManager(requireContext()).updateUsageTrackerIgnoredApps(it)
                        }
                        viewModel.ignoredPackages.addAll(it)
                        viewModel.reload()
                    }
                }
            }

        private var csvDataToExport: String = ""

        private val createCsvLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
                uri?.let {
                    lifecycleScope.launch(Dispatchers.IO) {
                        try {
                            requireContext().contentResolver.openOutputStream(it)?.use { stream ->
                                stream.write(csvDataToExport.toByteArray())
                            }
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    requireContext(),
                                    getString(R.string.data_exported_successfully),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        } catch (e: Exception) {
                            Log.e("ExportCSV", "Error writing file", e)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    requireContext(),
                                    getString(R.string.failed_to_export_data),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            }

        override fun onCreateView(
            inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
        ): View {
            _binding = FragmentAllAppUsageBinding.inflate(inflater, container, false)
            _header = ViewUsageHeaderBinding.inflate(inflater, binding.main, false)
            return binding.root
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            usageScreenReady = false

            viewModel =ViewModelProvider(this)[AllAppsUsageViewModel::class.java]
            usageStatsHelper = UsageStatsHelper(requireContext().applicationContext)
            observeWellbeingImport()

            if (welcomeDismissed || !isFreshInstall()) {
                setupUsageScreen()
                return
            }
            // Right after install there are no stats to show yet, so greet the user instead,
            // unless they already imported past usage.
            binding.main.visibility = View.INVISIBLE
            prepareWelcomeState()
            val appContext = requireContext().applicationContext
            viewLifecycleOwner.lifecycleScope.launch {
                val settings = DataStoreManager(appContext).settings.first()
                welcomeStage?.setMotion(settings.artAnimationsChoice)
                val hasHistory = settings.wellbeingUsageImported ||
                    withContext(Dispatchers.IO) { usageStatsHelper.hasUsageBeforeToday() }
                if (_binding == null) return@launch
                if (hasHistory) {
                    welcomeDismissed = true
                    binding.welcomeState.visibility = View.GONE
                    binding.main.visibility = View.VISIBLE
                    setupUsageScreen()
                } else {
                    showWelcomeState()
                }
            }
        }

        private fun setupUsageScreen() {
            usageScreenReady = true
            viewLifecycleOwner.lifecycleScope.launch {
                val settings = DataStoreManager(requireContext()).settings.first()
                _header?.backgroundArt?.setMotion(settings.artAnimationsChoice)
                applyBackgroundArt(settings.usageBackgroundArt)
            }
            // This screen stays alive while the user changes the setting on the info screen.
            viewLifecycleOwner.lifecycleScope.launch {
                DataStoreManager(requireContext()).settings
                    .map { it.artAnimationsChoice }
                    .distinctUntilChanged()
                    .collect {
                        _header?.backgroundArt?.setMotion(it)
                        _header?.smartGroupsCard?.smartGroupsPicture?.setMotion(it)
                    }
            }

            if (!PermissionUtils.hasAllRequiredPermissions(requireContext())) {
                val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                    putExtra("fragment", OnboardingFragment.FRAGMENT_ID)
                }
                startActivity(intent)

            }

            val adapter = AppUsageAdapter()
            val footer = ViewUsageFooterBinding.inflate(layoutInflater, binding.main, false)
            binding.main.setHasFixedSize(true)
            // Another day changes most rows, and moving them all around would only slow it down.
            binding.main.itemAnimator = null
            binding.main.adapter = ConcatAdapter(
                FixedViewAdapter(header.root),
                adapter,
                FixedViewAdapter(footer.root)
            )

            header.wellbeingImportCard.btnImportWellbeing.setOnClickListener { startWellbeingImport() }
            header.missedUsageCard.btnMissedUsageYes.setOnClickListener { startMissedUsageImport() }
            header.missedUsageCard.btnMissedUsageNo.setOnClickListener { viewModel.dismissMissedUsage() }
            setupDonateCard()

            footer.btnFooterDonate.setOnClickListener { DonationPrompt.openDonatePage(requireContext()) }
            footer.textFooterDonate.isVisible = BuildConfig.SUPPORTS_DONATIONS
            footer.btnFooterDonate.isVisible = BuildConfig.SUPPORTS_DONATIONS

            observeViewModel(adapter)
            setupSmartGroupsButton()
            if (offerSmartGroups) showSmartGroupsCard()

            header.btnPrevWeek.setOnClickListener {
                viewModel.goToPreviousPeriod()
            }
            header.btnNextWeek.setOnClickListener {
                viewModel.goToNextPeriod()
            }

            header.backgroundArt.alsoFollowTouchesOn(header.weeklyBarGraph)
            header.weeklyBarGraph.canSelect = viewModel::canSelect
            header.weeklyBarGraph.setOnBarSelectedListener { barData ->
                val index =
                    viewModel.chartData.value?.indexOf(barData) ?: return@setOnBarSelectedListener
                viewModel.selectPeriod(index)
            }
            header.weeklyBarGraph.enableZoom { zoomLevel ->
                val scale = when (zoomLevel) {
                    WeeklyBarGraphView.ZoomLevel.DAYS -> AppUsageChartScale.DAYS
                    WeeklyBarGraphView.ZoomLevel.WEEKS -> AppUsageChartScale.WEEKS
                }
                viewModel.setChartScale(scale)
            }

            header.openStoryCard.setOnClickListener { openStoryCard() }
            TooltipCompat.setTooltipText(header.openStoryCard, header.openStoryCard.contentDescription)

            header.openMenu.setOnClickListener {
                val popupMenu = PopupMenu(requireContext(), header.openMenu)
                popupMenu.menuInflater.inflate(R.menu.usage_tracker_options, popupMenu.menu)
                popupMenu.menu.findItem(R.id.show_weekly_usage).isChecked =
                    viewModel.chartScale.value == AppUsageChartScale.WEEKS

                popupMenu.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        R.id.show_weekly_usage -> {
                            viewModel.setChartScale(
                                if (item.isChecked) AppUsageChartScale.DAYS
                                else AppUsageChartScale.WEEKS
                            )
                            true
                        }

                        R.id.open_advanced_analytics -> {
                            startActivity(
                                Intent(requireContext(), FragmentActivity::class.java).putExtra(
                                    "fragment",
                                    neth.iecal.curbox.ui.fragments.main.reducers.analytics.AdvancedAnalyticsFragment.FRAGMENT_ID
                                )
                            )
                            true
                        }

                        R.id.select_background_art -> {
                            showBackgroundArtDialog()
                            true
                        }

                        R.id.select_ignored -> {
                            lifecycleScope.launch(Dispatchers.IO) {
                                val ignoredApps =
                                    DataStoreManager(requireContext()).settings.first().usageTrackerIgnoredApps
                                withContext(Dispatchers.Main) {
                                    val intent =
                                        Intent(requireContext(), SelectAppsActivity::class.java)
                                    intent.putStringArrayListExtra(
                                        "PRE_SELECTED_APPS",
                                        ArrayList(ignoredApps)
                                    )
                                    selectIgnoredAppsLauncher.launch(intent)
                                }
                            }
                            true
                        }

                        R.id.export_as_csv -> {

                            val dateRangePicker = MaterialDatePicker.Builder.dateRangePicker()
                                .setTitleText(getString(R.string.dialog_title_select_export_range))
                                .setSelection(
                                    Pair(
                                        MaterialDatePicker.thisMonthInUtcMilliseconds(),
                                        MaterialDatePicker.todayInUtcMilliseconds()
                                    )
                                )
                                .build()

                            dateRangePicker.addOnPositiveButtonClickListener { selection ->
                                val startDateMs = selection.first
                                val endDateMs = selection.second

                                val options =
                                    arrayOf(
                                        getString(R.string.usage_export_daily_breakdown),
                                        getString(R.string.usage_export_total_summary),
                                        getString(R.string.usage_export_both)
                                    )
                                MaterialAlertDialogBuilder(requireContext())
                                    .setTitle(R.string.usage_export_format_title)
                                    .setSingleChoiceItems(options, 0) { dialog, which ->
                                        generateAndExportCsv(startDateMs, endDateMs, which)
                                        dialog.dismiss()
                                    }
                                    .show()
                            }
                            dateRangePicker.show(childFragmentManager, "EXPORT_DATE_picker")
                            true
                        }

                        R.id.refresh_usage_stats -> {
                            viewModel.refresh()
                            true
                        }

                        R.id.usage_recaps -> {
                            showUsageRecapDialog()
                            true
                        }

                        R.id.add_widget_usage_tracker -> {
                            val appWidgetManager = AppWidgetManager.getInstance(requireContext())

                            if (appWidgetManager.isRequestPinAppWidgetSupported) {
                                val options = arrayOf(
                                    getString(R.string.usage_widget_screentime),
                                    getString(R.string.usage_widget_reels),
                                    getString(R.string.art_widget_label)
                                )
                                MaterialAlertDialogBuilder(requireContext())
                                    .setTitle(R.string.usage_widget_pin_title)
                                    .setItems(options) { dialog, which ->
                                        val provider = when (which) {
                                            0 -> ScreentimeWidgetProvider::class.java
                                            1 -> ReelsWidgetProvider::class.java
                                            else -> ArtWidgetProvider::class.java
                                        }
                                        val myProvider = ComponentName(requireContext(), provider)
                                        appWidgetManager.requestPinAppWidget(myProvider, null, null)
                                        dialog.dismiss()
                                    }
                                    .show()
                            } else {
                                Toast.makeText(
                                    requireContext(),
                                    getString(R.string.pinning_widgets_is_not_supported_on),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            true
                        }

                        R.id.action_help -> {
                            ViewUtils.showHelpPopup(
                                header.openMenu,
                                getString(R.string.help_usage),
                                "https://curbox.app/docs/usage/usage-stats/"
                            )
                            true
                        }

                        else -> false
                    }
                }

                popupMenu.show()
            }

            viewModel.initialize()
        }


        private var bottomNav: View? = null
        private var bottomNavLayoutListener: View.OnLayoutChangeListener? = null

        /**
         * This screen draws behind the bottom navigation, which grows once it pads itself for the
         * gesture bar. Changing layout from inside [onLayout] must wait a frame.
         */
        private fun followBottomNav(onLayout: (nav: View) -> Unit) {
            stopFollowingBottomNav()
            val nav = requireActivity().findViewById<View>(R.id.bottom_nav)
            val listener = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> onLayout(view) }
            bottomNav = nav
            bottomNavLayoutListener = listener
            nav.addOnLayoutChangeListener(listener)
            if (nav.isLaidOut) onLayout(nav)
        }

        private fun stopFollowingBottomNav() {
            bottomNavLayoutListener?.let { bottomNav?.removeOnLayoutChangeListener(it) }
            bottomNavLayoutListener = null
            bottomNav = null
        }

        private fun setupSmartGroupsButton() {
            val fab = binding.fabSmartGroups
            val baseMargin = (fab.layoutParams as ViewGroup.MarginLayoutParams).marginEnd
            followBottomNav { nav ->
                val button = _binding?.fabSmartGroups ?: return@followBottomNav
                val params = button.layoutParams as ViewGroup.MarginLayoutParams
                val margin = baseMargin + if (nav.isShown) nav.height else 0
                if (params.bottomMargin != margin) {
                    params.bottomMargin = margin
                    button.post {
                        button.layoutParams = params
                        updateSmartGroupsButton()
                    }
                }
            }
            smartGroupsButtonWanted = true
            if (!bannerNearSmartGroupsButton()) {
                fab.alpha = 0f
                fab.visibility = View.VISIBLE
                fab.animate().alpha(1f).setDuration(250)
            }
            fab.setOnClickListener { openSmartGroups() }
            binding.main.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 0) fab.shrink() else if (dy < 0) fab.extend()
                    updateSmartGroupsButton()
                }
            })
            // The banner takes space only once an ad loads, and leaves when the user buys Remove ads.
            header.adSlot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateSmartGroupsButton() }
        }

        private fun updateSmartGroupsButton() {
            val fab = _binding?.fabSmartGroups ?: return
            if (smartGroupsButtonWanted && !bannerNearSmartGroupsButton()) fab.show() else fab.hide()
        }

        // AdMob counts taps that land on an ad by mistake, so the button steps aside while the
        // banner is close to it, and comes back once the banner scrolls away.
        private fun bannerNearSmartGroupsButton(): Boolean {
            val slot = _header?.adSlot ?: return false
            val root = _binding?.root ?: return false
            if (!slot.isAttachedToWindow || !slot.isShown || slot.height == 0) return false
            val slotLocation = IntArray(2).also(slot::getLocationInWindow)
            val rootLocation = IntArray(2).also(root::getLocationInWindow)
            val slotBottom = slotLocation[1] - rootLocation[1] + slot.height
            val density = resources.displayMetrics.density
            val buttonBottomMargin = (binding.fabSmartGroups.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
            val buttonTop = root.height - buttonBottomMargin - SMART_GROUPS_BUTTON_HEIGHT_DP * density
            return slotBottom + BANNER_CLEARANCE_DP * density > buttonTop
        }

        private fun setupDonateCard() {
            val card = DonationPrompt.pickCard(requireContext().applicationContext) ?: return
            val donateCard = header.donateCard
            bindDonateCard(card)
            donateCard.btnDonateCardClose.setOnClickListener {
                DonationPrompt.onCardDismissed(requireContext())
                hideDonateCard()
            }
            if (BuildConfig.DEBUG) {
                donateCard.btnDonateCardDebugNext.visibility = View.VISIBLE
                donateCard.btnDonateCardDebugNext.setOnClickListener {
                    bindDonateCard(DonationPrompt.debugCard(requireContext(), 1))
                }
            }
            donateCard.root.alpha = 0f
            donateCard.root.visibility = View.VISIBLE
            donateCard.root.animate().alpha(1f).setDuration(250)
        }

        private fun bindDonateCard(card: DonationPrompt.Card) {
            val donateCard = header.donateCard
            donateCard.tvDonateCardTitle.text = card.title
            donateCard.tvDonateCardBody.text = card.body
            donateCard.btnDonateCardAction.setText(
                if (card.kind == DonationPrompt.CardKind.DONATE) R.string.donate_card_donate
                else R.string.donate_card_share
            )
            donateCard.btnDonateCardAction.setOnClickListener {
                DonationPrompt.onCardAction(requireActivity(), card)
                hideDonateCard()
            }
        }

        private fun hideDonateCard() {
            val root = _header?.donateCard?.root ?: return
            root.animate().cancel()
            root.animate().alpha(0f).setDuration(200).withEndAction {
                _header?.donateCard?.root?.visibility = View.GONE
            }
        }

        private fun isFreshInstall(): Boolean {
            return try {
                val firstInstall = requireContext().packageManager
                    .getPackageInfo(requireContext().packageName, 0).firstInstallTime
                System.currentTimeMillis() - firstInstall < 10 * 60 * 1000L
            } catch (e: Exception) {
                false
            }
        }

        /** Picks up the logo where onboarding left it, while we find out if there is anything to show. */
        private fun prepareWelcomeState() {
            val stage = binding.welcomeStageStub.inflate() as DotStageView
            welcomeStage = stage
            val slot = binding.welcomeArtSlot
            var placed = false
            slot.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                if (right <= left || bottom <= top) return@addOnLayoutChangeListener
                stage.setSlot(RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()))
                if (!placed) {
                    placed = true
                    stage.startWith(
                        if (ValueAnimator.areAnimatorsEnabled()) DotStageView.Scene.LOGO
                        else DotStageView.Scene.BOUQUET
                    )
                }
            }
            stage.followTouchesOn(slot)
            followBottomNav { nav ->
                val content = _binding?.welcomeContent ?: return@followBottomNav
                val padding = nav.height + content.paddingTop / 2
                if (content.paddingBottom != padding) content.post { content.updatePadding(bottom = padding) }
            }
            binding.welcomeContent.visibility = View.INVISIBLE
            binding.welcomeState.visibility = View.VISIBLE

            // On short screens the art pushes the buttons below the bottom bar, so drop it there.
            val welcomeState = binding.welcomeState
            welcomeState.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (welcomeState.viewTreeObserver.isAlive) {
                        welcomeState.viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    val b = _binding ?: return true
                    if (b.welcomeContent.measuredHeight <= welcomeState.height) return true
                    slot.visibility = View.GONE
                    stage.visibility = View.GONE
                    // Skip this frame so the screen is laid out again without the art.
                    return false
                }
            })
        }

        /** The logo turns into flowers, and the greeting follows. */
        private fun playWelcome() {
            val b = _binding ?: return
            b.welcomeContent.visibility = View.VISIBLE
            b.welcomeTitle.reveal(WELCOME_TITLE_DELAY_MS)
            var delayMs = WELCOME_TITLE_DELAY_MS + 250L
            b.welcomeContent.children
                .filter { it !== b.welcomeArtSlot && it !== b.welcomeTitle }
                .forEach {
                    it.alpha = 0f
                    it.animate().alpha(1f).setStartDelay(delayMs).setDuration(380L).start()
                    delayMs += 60L
                }
            viewLifecycleOwner.lifecycleScope.launch {
                delay(WELCOME_LOGO_MS)
                welcomeStage?.show(DotStageView.Scene.BOUQUET)
            }
        }

        /** Runs [action] once no dialog, such as the changelog, covers the screen. */
        private fun whenNothingIsInFront(view: View, action: () -> Unit) {
            if (view.hasWindowFocus()) {
                action()
                return
            }
            view.viewTreeObserver.addOnWindowFocusChangeListener(object : ViewTreeObserver.OnWindowFocusChangeListener {
                override fun onWindowFocusChanged(hasFocus: Boolean) {
                    if (!hasFocus) return
                    view.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                    action()
                }
            })
        }

        private fun waveFromWelcomeButton(button: View) {
            val stage = welcomeStage ?: return
            stage.wave(button.left + button.width / 2f, button.top + button.height / 2f, 0.35f)
        }

        private fun showWelcomeState() {
            binding.main.visibility = View.GONE
            binding.loadingOverlay.visibility = View.GONE
            binding.btnWelcomeImport.setOnClickListener {
                waveFromWelcomeButton(it)
                startWellbeingImport()
            }
            binding.btnWelcomeSkip.setOnClickListener {
                if (!usageScreenReady) leaveWelcomeState()
            }
            binding.btnReadDocs.setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://curbox.app/docs")))
            }

            binding.btnStarRepo.setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/nethical6/curbox")))
            }

            binding.btnJoinDiscord.setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://discord.com/invite/Vs9mwUtuCN")))
            }
            // The first frame puts the logo in place. Until then there is nothing to turn into flowers.
            val welcomeState = binding.welcomeState
            welcomeState.doOnPreDraw { whenNothingIsInFront(welcomeState) { playWelcome() } }
        }

        // Shared by the welcome screen and the usage screen, since both offer the import.
        private fun observeWellbeingImport() {
            viewModel.isImportingWellbeing.observe(viewLifecycleOwner) { importing ->
                val b = _binding ?: return@observe
                header.wellbeingImportCard.btnImportWellbeing.isEnabled = !importing
                header.wellbeingImportCard.btnImportWellbeing.setText(
                    if (importing) R.string.usage_import_wellbeing_importing
                    else R.string.usage_import_wellbeing_button
                )
                b.btnWelcomeImport.isEnabled = !importing
                b.btnWelcomeSkip.isEnabled = !importing
                b.btnWelcomeImport.setText(
                    if (importing) R.string.usage_import_wellbeing_importing
                    else R.string.usage_welcome_import
                )
            }

            viewModel.wellbeingImportResult.observe(viewLifecycleOwner) { importedDays ->
                importedDays ?: return@observe
                viewModel.consumeWellbeingImportResult()
                // A failed import keeps the welcome screen so the user can try again.
                if (importedDays >= 0 && !usageScreenReady) leaveWelcomeState()
                showWellbeingImportResult(importedDays)
                // The charts are what the user asked for, so ideas wait below them.
                if (importedDays >= SmartGroupSuggester.MIN_DAYS) {
                    offerSmartGroups = true
                    showSmartGroupsCard()
                }
            }
        }

        /** Offers ideas below the chart, but only once there is something to suggest. */
        private fun showSmartGroupsCard() {
            val ideas = ViewModelProvider(this)[SmartGroupsViewModel::class.java]
            ideas.state.observe(viewLifecycleOwner) { state ->
                if (state !is SmartGroupsViewModel.State.Ready || !offerSmartGroups) return@observe
                val card = _header?.smartGroupsCard ?: return@observe
                card.smartGroupsPicture.show(DotIdeaView.Picture.LIMIT, kept = 0.75f)
                card.btnSmartGroupsLater.setOnClickListener { hideSmartGroupsCard() }
                card.btnSmartGroupsOpen.setOnClickListener {
                    hideSmartGroupsCard()
                    openSmartGroups(fromIntro = true)
                }
                card.root.alpha = 0f
                card.root.visibility = View.VISIBLE
                card.root.animate().alpha(1f).setDuration(250)
                // The button opens the same ideas and would cover the card.
                smartGroupsButtonWanted = false
                updateSmartGroupsButton()
            }
        }

        private fun hideSmartGroupsCard() {
            offerSmartGroups = false
            smartGroupsButtonWanted = true
            updateSmartGroupsButton()
            val root = _header?.smartGroupsCard?.root ?: return
            root.animate().cancel()
            root.animate().alpha(0f).setDuration(200).withEndAction {
                _header?.smartGroupsCard?.root?.visibility = View.GONE
            }
        }

        private fun openSmartGroups(fromIntro: Boolean = false) {
            if (childFragmentManager.findFragmentByTag(SmartGroupsBottomSheet.TAG) == null) {
                val sheet = if (fromIntro) SmartGroupsBottomSheet.forIntro() else SmartGroupsBottomSheet()
                sheet.show(childFragmentManager, SmartGroupsBottomSheet.TAG)
            }
        }

        private fun leaveWelcomeState() {
            welcomeDismissed = true
            val b = _binding ?: return
            b.welcomeState.animate().alpha(0f).setDuration(250).withEndAction {
                _binding?.welcomeState?.visibility = View.GONE
            }
            b.main.alpha = 0f
            b.main.visibility = View.VISIBLE
            setupUsageScreen()
        }

        private fun observeViewModel(adapter: AppUsageAdapter) {
            viewModel.chartData.observe(viewLifecycleOwner) { data ->
                val b = _header ?: return@observe
                val selectedIdx = viewModel.selectedPeriodIndex.value ?: data.lastIndex
                b.weeklyBarGraph.setData(data, selectedIdx)
            }

            viewModel.selectedPeriodIndex.observe(viewLifecycleOwner) { index ->
                val b = _header ?: return@observe
                b.weeklyBarGraph.setSelectedIndex(index)
            }

            viewModel.selectedPeriodAnalytics.observe(viewLifecycleOwner) { analytics ->
                val b = _header ?: return@observe
                adapter.submitList(analytics.rows)
                b.totalUsage.text = TimeTools.formatTimeForWidget(analytics.totalTime)
                b.dateSublabel.text = analytics.totalLabel
                b.openStoryCard.isEnabled = analytics.totalTime > 0L
            }

            viewModel.chartRangeLabel.observe(viewLifecycleOwner) { label ->
                val b = _header ?: return@observe
                b.tvWeekRange.text = label
            }

            viewModel.chartScale.observe(viewLifecycleOwner) { scale ->
                val b = _header ?: return@observe
                val isWeekly = scale == AppUsageChartScale.WEEKS
                b.weeklyBarGraph.setZoomLevel(
                    if (isWeekly) WeeklyBarGraphView.ZoomLevel.WEEKS
                    else WeeklyBarGraphView.ZoomLevel.DAYS
                )
                b.weeklyBarGraph.setContentDescription(
                    getString(
                        if (isWeekly) R.string.usage_weekly_chart_description
                        else R.string.usage_daily_chart_description
                    )
                )
                b.btnPrevWeek.setContentDescription(
                    getString(
                        if (isWeekly) R.string.desc_earlier_weeks
                        else R.string.desc_previous_week
                    )
                )
                b.btnNextWeek.setContentDescription(
                    getString(
                        if (isWeekly) R.string.desc_later_weeks
                        else R.string.desc_next_week
                    )
                )
            }

            viewModel.isChartTransitioning.observe(viewLifecycleOwner) { transitioning ->
                if (transitioning) beginChartTransition() else markChartDataReady()
            }

            viewModel.missedUsageGaps.observe(viewLifecycleOwner) { gaps ->
                val card = _header?.missedUsageCard ?: return@observe
                if (gaps.isNotEmpty()) {
                    val offTime = TimeTools.formatDuration(gaps.sumOf { it.endMs - it.startMs })
                    card.tvMissedUsageBody.text = getString(R.string.usage_missed_import_message, offTime)
                }
                val root = card.root
                val show = gaps.isNotEmpty()
                root.animate().cancel()
                if (show) {
                    if (root.visibility != View.VISIBLE) {
                        root.alpha = 0f
                        root.visibility = View.VISIBLE
                    }
                    // A cancelled fade can leave the card half see through, so always finish at full.
                    root.animate().alpha(1f).setDuration(250)
                } else if (root.visibility == View.VISIBLE) {
                    root.animate().alpha(0f).setDuration(200).withEndAction {
                        _header?.missedUsageCard?.root?.visibility = View.GONE
                    }
                }
            }

            viewModel.missedUsageImportResult.observe(viewLifecycleOwner) { result ->
                result ?: return@observe
                viewModel.consumeMissedUsageImportResult()
                val message = when (result) {
                    AllAppsUsageViewModel.MissedUsageImportResult.ADDED -> R.string.usage_missed_import_done
                    AllAppsUsageViewModel.MissedUsageImportResult.NOTHING -> R.string.usage_missed_import_nothing
                    AllAppsUsageViewModel.MissedUsageImportResult.FAILED -> R.string.usage_missed_import_failed
                }
                Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
            }

            viewModel.showWellbeingImport.observe(viewLifecycleOwner) { show ->
                val card = _header?.wellbeingImportCard?.root ?: return@observe
                card.animate().cancel()
                if (show) {
                    if (card.visibility != View.VISIBLE) {
                        card.alpha = 0f
                        card.visibility = View.VISIBLE
                    }
                    // A cancelled fade can leave the card half see through, so always finish at full.
                    card.animate().alpha(1f).setDuration(250)
                } else if (card.visibility == View.VISIBLE) {
                    card.animate().alpha(0f).setDuration(200).withEndAction {
                        _header?.wellbeingImportCard?.root?.visibility = View.GONE
                    }
                }
            }

            viewModel.canGoNext.observe(viewLifecycleOwner) { canGo ->
                val b = _header ?: return@observe
                b.btnNextWeek.alpha = if (canGo) 1f else 0.3f
                b.btnNextWeek.isEnabled = canGo
            }

            viewModel.isLoading.observe(viewLifecycleOwner) { isLoading ->
                val b = _binding ?: return@observe

                b.loadingOverlay.animate().cancel()
                b.main.animate().cancel()

                if (isLoading) {
                    b.loadingOverlay.animate().alpha(1f).setDuration(250).withStartAction {
                        val bInner = _binding ?: return@withStartAction
                        bInner.loadingOverlay.visibility = View.VISIBLE
                    }
                    b.main.animate().alpha(0f).setDuration(250).withEndAction {
                        val bInner = _binding ?: return@withEndAction
                        bInner.main.visibility = View.INVISIBLE
                    }
                } else {
                    b.loadingOverlay.animate().alpha(0f).setDuration(350).withEndAction {
                        val bInner = _binding ?: return@withEndAction
                        bInner.loadingOverlay.visibility = View.GONE
                    }
                    b.main.animate().alpha(1f).setDuration(350).withStartAction {
                        val bInner = _binding ?: return@withStartAction
                        bInner.main.visibility = View.VISIBLE
                    }
                }
            }
        }

        override fun onResume() {
            super.onResume()
            if (::viewModel.isInitialized) {
                if (usageScreenReady) viewModel.reload()
                if (awaitingUsageAccess) {
                    awaitingUsageAccess = false
                    if (WellbeingUsageImporter.hasUsageAccess(requireContext())) {
                        viewModel.importFromWellbeing()
                    }
                }
                if (awaitingMissedUsageAccess) {
                    awaitingMissedUsageAccess = false
                    if (WellbeingUsageImporter.hasUsageAccess(requireContext())) {
                        viewModel.importMissedUsage()
                    }
                }
            }
        }

        private var awaitingUsageAccess = false
        private var awaitingMissedUsageAccess = false
        private var usageScreenReady = false

        private fun startWellbeingImport() {
            if (WellbeingUsageImporter.hasUsageAccess(requireContext())) {
                viewModel.importFromWellbeing()
                return
            }
            PermissionDisclosure.USAGE_IMPORT.show(requireContext()) {
                awaitingUsageAccess = true
                openUsageAccessSettings()
            }
        }

        private fun openUsageAccessSettings() {
            if (SystemPermission.USAGE_ACCESS.open(requireContext())) return
            awaitingUsageAccess = false
            awaitingMissedUsageAccess = false
        }

        private fun startMissedUsageImport() {
            if (WellbeingUsageImporter.hasUsageAccess(requireContext())) {
                viewModel.importMissedUsage()
                return
            }
            PermissionDisclosure.USAGE_MISSED.show(requireContext()) {
                awaitingMissedUsageAccess = true
                openUsageAccessSettings()
            }
        }

        private fun showWellbeingImportResult(importedDays: Int) {
            val message = when {
                importedDays > 0 -> resources.getQuantityString(
                    R.plurals.usage_import_wellbeing_done, importedDays, importedDays
                )
                importedDays == 0 -> getString(R.string.usage_import_wellbeing_nothing)
                else -> getString(R.string.usage_import_wellbeing_failed)
            }
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        }

        private fun beginChartTransition() {
            val content = _binding?.main ?: return
            chartTransitionAnimator?.cancel()
            chartTransitionActive = true
            chartTransitionHidden = false
            chartTransitionDataReady = false
            chartTransitionAnimator = BlurFadeAnimator.fadeOut(content) {
                chartTransitionHidden = true
                revealChartIfReady()
            }
        }

        private fun markChartDataReady() {
            if (!chartTransitionActive) return
            chartTransitionDataReady = true
            revealChartIfReady()
        }

        private fun revealChartIfReady() {
            if (!chartTransitionActive || !chartTransitionHidden || !chartTransitionDataReady) return
            val content = _binding?.main ?: return
            chartTransitionAnimator = BlurFadeAnimator.fadeIn(content) {
                chartTransitionActive = false
            }
        }

        private fun generateAndExportCsv(startMs: Long, endMs: Long, mode: Int) {
            Toast.makeText(
                requireContext(),
                getString(R.string.generating_analysis_csv),
                Toast.LENGTH_SHORT
            ).show()

            lifecycleScope.launch(Dispatchers.IO) {
                val sb = StringBuilder()
                val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

                val header =
                    "Date,App Name,Package Name,Category,Duration (ms),Duration (mins),Is System App,Install Date,Last Update,Sessions\n"

                suspend fun processStatsForRange(
                    start: Long,
                    end: Long,
                    dateLabel: String
                ): String {
                    val rangeSb = StringBuilder()
                    val statsMap = usageStatsHelper.getForegroundStatsByTimestamps(start, end)

                    statsMap.forEach { it ->
                        if (it.totalTime > 0) {
                            val metadata = viewModel.getAppMetadata(it.packageName)
                            val appName = metadata.label.toString().replace(",", " ")
                            val category = when (metadata.category) {
                                "GAME" -> "Game"
                                "SOCIAL NETWORKING" -> "Social"
                                "PRODUCTIVITY" -> "Productivity"
                                "VIDEO" -> "Video"
                                "AUDIO" -> "Audio"
                                else -> "Other"
                            }
                            val isSystem = if (metadata.isSystemApp) "Yes" else "No"
                            val installDate = metadata.installDate
                            val lastUpdate = metadata.lastUpdate

                            val minutes = it.totalTime / 1000 / 60

                            rangeSb.append("$dateLabel,$appName,${it.packageName},$category,${it.totalTime},$minutes,$isSystem,$installDate,$lastUpdate,${it.sessions}\n")
                        }
                    }
                    return rangeSb.toString()
                }

                if (mode == 0 || mode == 2) {
                    sb.append("--- DAILY BREAKDOWN ---\n")
                    sb.append(header)

                    val startInstant =
                        Instant.ofEpochMilli(startMs).atZone(ZoneId.systemDefault()).toLocalDate()
                    val endInstant =
                        Instant.ofEpochMilli(endMs).atZone(ZoneId.systemDefault()).toLocalDate()

                    var current = startInstant
                    while (!current.isAfter(endInstant)) {
                        val dayStart =
                            current.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                        val dayEnd = current.atTime(23, 59, 59).atZone(ZoneId.systemDefault())
                            .toInstant().toEpochMilli()

                        sb.append(processStatsForRange(dayStart, dayEnd, current.toString()))
                        current = current.plusDays(1)
                    }
                    sb.append("\n")
                }

                if (mode == 1 || mode == 2) {
                    sb.append(
                        "--- TOTAL SUMMARY (${dateFormat.format(Date(startMs))} to ${
                            dateFormat.format(
                                Date(endMs)
                            )
                        }) ---\n"
                    )
                    sb.append(header)
                    sb.append(processStatsForRange(startMs, endMs, "TOTAL RANGE"))
                }

                csvDataToExport = sb.toString()

                withContext(Dispatchers.Main) {
                    val name = "UsageData_${dateFormat.format(Date(startMs))}.csv"
                    createCsvLauncher.launch(name)
                }
            }
        }

        private fun resizeIcon(icon: Drawable, width: Int, height: Int): Drawable {
            val bitmap = if (icon is BitmapDrawable) {
                icon.bitmap
            } else {
                val bitmap = Bitmap.createBitmap(
                    icon.intrinsicWidth,
                    icon.intrinsicHeight,
                    Bitmap.Config.ARGB_8888
                )
                val canvas = Canvas(bitmap)
                icon.setBounds(0, 0, canvas.width, canvas.height)
                icon.draw(canvas)
                bitmap
            }

            val density = Resources.getSystem().displayMetrics.density
            val targetWidth = (width * density).toInt()
            val targetHeight = (height * density).toInt()

            val scaledBitmap = Bitmap.createScaledBitmap(
                bitmap,
                targetWidth,
                targetHeight,
                true
            )

            return BitmapDrawable(Resources.getSystem(), scaledBitmap)
        }

        private fun openStoryCard() {
            val analytics = viewModel.selectedPeriodAnalytics.value ?: return
            val period = viewModel.selectedPeriod() ?: return
            val end = minOf(period.endInclusive, LocalDate.now())
            // Ignored apps are not in the list of apps, so their videos stay out too. An app with only a
            // count or only a time would skew the average.
            val shownApps = analytics.apps.mapTo(hashSetOf()) { it.packageName }
            val reels = analytics.reels.filter { it.packageName in shownApps && it.reelCount > 0 && it.totalTime > 0L }
            viewLifecycleOwner.lifecycleScope.launch {
                val days = viewModel.dailyTotals(end, StoryCard.DAYS)
                StoryCardDialog.show(
                    childFragmentManager,
                    StoryCard(
                        packageName = null,
                        totalMs = analytics.totalTime,
                        start = period.start,
                        end = end,
                        days = days,
                        topApps = analytics.apps.take(StoryCard.TOP_COUNT).map { it.packageName to it.totalTime },
                        videos = reels.sumOf { it.reelCount },
                        videoMs = reels.sumOf { it.totalTime }
                    )
                )
            }
        }

        private fun openAppUsage(packageName: String) {
            val analytics = viewModel.selectedPeriodAnalytics.value ?: return
            val stat = analytics.apps.find { it.packageName == packageName } ?: return
            if (packageName == neth.iecal.curbox.data.sync.SYNCED_WEB_PACKAGE) {
                // There's no single app behind synced browsing, so per app
                // stats don't apply here. Go straight to the website list.
                openFragment(WebsiteUsageFragment.newInstance(packageName))
                return
            }
            openFragment(
                AppUsageBreakdown.newInstance(
                    stat = stat,
                    websites = analytics.websites.filter { it.packageName == packageName },
                    reelUsage = analytics.reels.find { it.packageName == packageName },
                    periodLabel = analytics.totalLabel,
                    periodStart = viewModel.selectedPeriod()?.start,
                    periodEnd = viewModel.selectedPeriod()?.endInclusive
                )
            )
        }

        private fun openFragment(destination: Fragment) {
            activity?.supportFragmentManager?.openScreen(destination)
        }

        private fun askToIgnoreApp(packageName: String) {
            val context = requireContext()
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.usage_ignore_title)
                .setMessage(R.string.usage_ignore_message)
                .setCancelable(true)
                .setPositiveButton(R.string.okay) { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        val dataStore = DataStoreManager(context)
                        val ignoredAppsSP =
                            dataStore.settings.first().usageTrackerIgnoredApps.toMutableList()
                        if (!ignoredAppsSP.contains(packageName)) {
                            ignoredAppsSP.add(packageName)
                            dataStore.updateUsageTrackerIgnoredApps(ignoredAppsSP)
                            withContext(Dispatchers.Main) {
                                if (_binding != null) {
                                    viewModel.ignoredPackages.addAll(ignoredAppsSP)
                                    viewModel.reload()
                                }
                            }
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        inner class AppUsageViewHolder(private val binding: AppUsageItemBinding) :
            RecyclerView.ViewHolder(binding.root) {

            private var packageName = ""
            private var metadataJob: Job? = null
            private val threadTextColor = MaterialColors.getColor(
                binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant
            )
            private val threadLinkColor = MaterialColors.getColor(
                binding.root, com.google.android.material.R.attr.colorPrimary
            )

            init {
                binding.root.setOnClickListener { openAppUsage(packageName) }
                binding.root.setOnLongClickListener {
                    askToIgnoreApp(packageName)
                    true
                }
            }

            fun bind(row: AppUsageRow) {
                packageName = row.packageName
                binding.appUsage.text = row.usage
                bindMetadata()
                bindThread(row)
            }

            fun recycle() {
                metadataJob?.cancel()
            }

            private fun bindMetadata() {
                metadataJob?.cancel()
                val ready = viewModel.cachedAppMetadata(packageName)
                showMetadata(ready)
                if (ready != null) return
                val wanted = packageName
                metadataJob = viewLifecycleOwner.lifecycleScope.launch {
                    showMetadata(withContext(Dispatchers.IO) { viewModel.getAppMetadata(wanted) })
                }
            }

            /** Null leaves the place of the name and icon empty until they are loaded. */
            private fun showMetadata(metadata: AllAppsUsageViewModel.AppMetadata?) {
                binding.appName.text = metadata?.label
                binding.appCategory.text = metadata?.category
                when {
                    metadata == null -> binding.appIcon.setImageDrawable(null)
                    metadata.icon == null -> binding.appIcon.setImageResource(R.drawable.baseline_warning_24)
                    else -> binding.appIcon.setImageDrawable(metadata.icon)
                }
            }

            private fun bindThread(row: AppUsageRow) {
                val lines = ArrayList<String>(row.websites)
                val seeMoreIndex = if (row.hasMoreWebsites) lines.size else -1
                if (row.hasMoreWebsites) lines += getString(R.string.usage_see_more_websites)
                if (row.reelCount > 0 || row.reelTime > 0L) {
                    lines += getString(R.string.usage_short_form_videos_scrolled, row.reelCount)
                    lines += getString(
                        R.string.usage_short_form_video_duration,
                        TimeTools.formatDuration(row.reelTime)
                    )
                    lines += getString(
                        R.string.usage_short_form_video_average_attention,
                        TimeTools.formatTimeInHHMM(row.reelTime / maxOf(row.reelCount, 1))
                    )
                }

                val container = binding.threadContainer
                container.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
                while (container.childCount < lines.size) container.addView(createThreadLine())
                container.children.forEachIndexed { index, view ->
                    val line = lines.getOrNull(index)
                    view.visibility = if (line == null) View.GONE else View.VISIBLE
                    if (line == null) return@forEachIndexed
                    val isSeeMore = index == seeMoreIndex
                    (view as TextView).text = "${if (index == lines.lastIndex) "└" else "├"}  $line"
                    view.setTextColor(if (isSeeMore) threadLinkColor else threadTextColor)
                    view.setPadding(0, 4, 0, if (isSeeMore) 12 else 4)
                    if (isSeeMore) {
                        view.setOnClickListener { openFragment(WebsiteUsageFragment.newInstance(packageName)) }
                    } else {
                        // A reused line would otherwise keep taps away from the row.
                        view.setOnClickListener(null)
                        view.isClickable = false
                    }
                }
            }

            private fun createThreadLine() = TextView(binding.root.context).apply {
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        }

        inner class AppUsageAdapter : ListAdapter<AppUsageRow, AppUsageViewHolder>(AppUsageRowDiff) {

            init {
                // Waits for the stats before going back to where the user had scrolled to.
                stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
            }

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppUsageViewHolder {
                val binding =
                    AppUsageItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                return AppUsageViewHolder(binding)
            }

            override fun onBindViewHolder(holder: AppUsageViewHolder, position: Int) {
                holder.bind(getItem(position))
            }

            override fun onViewRecycled(holder: AppUsageViewHolder) = holder.recycle()
        }

        private object AppUsageRowDiff : DiffUtil.ItemCallback<AppUsageRow>() {
            override fun areItemsTheSame(oldItem: AppUsageRow, newItem: AppUsageRow) =
                oldItem.packageName == newItem.packageName

            override fun areContentsTheSame(oldItem: AppUsageRow, newItem: AppUsageRow) = oldItem == newItem
        }

        private var backgroundArtDialog: androidx.appcompat.app.AlertDialog? = null
        private var backgroundArtJob: Job? = null

        /** Shows the art with this id, or a random one if there is none. */
        private fun applyBackgroundArt(artId: String) {
            val view = _header?.backgroundArt ?: return
            val art = DotArt.find(artId) ?: DotArt.values().random()
            backgroundArtJob?.cancel()
            backgroundArtJob = viewLifecycleOwner.lifecycleScope.launch {
                val loaded = withContext(Dispatchers.Default) {
                    try {
                        view.load(art)
                    } catch (e: OutOfMemoryError) {
                        // The stats matter more than what is behind them.
                        Log.w("BackgroundArt", "Not enough memory for ${art.id}", e)
                        null
                    }
                }
                loaded?.let(view::show)
            }
        }

        private fun showUsageRecapDialog() {
        val dataStore = DataStoreManager(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            val config = dataStore.settings.first().usageRecapConfig
            val checked = booleanArrayOf(config.isDailyOn, config.isWeeklyOn, config.isMonthlyOn)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.usage_recap_settings)
                .setMultiChoiceItems(
                    arrayOf(
                        getString(R.string.usage_recap_daily_option),
                        getString(R.string.usage_recap_weekly_option),
                        getString(R.string.usage_recap_monthly_option)
                    ),
                    checked
                ) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton(R.string.save) { _, _ ->
                    lifecycleScope.launch {
                        dataStore.updateUsageRecapConfig(
                            UsageRecapConfig(checked[0], checked[1], checked[2])
                        )
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun showBackgroundArtDialog() {
            viewLifecycleOwner.lifecycleScope.launch {
                val dataStore = DataStoreManager(requireContext())
                val selectedArt = dataStore.settings.first().usageBackgroundArt
                val choices = listOf("" to getString(R.string.usage_background_art_random)) +
                    DotArt.values().map { it.id to getString(it.title) }
                var selectedIndex = choices.indexOfFirst { it.first == selectedArt }.coerceAtLeast(0)
                backgroundArtDialog?.dismiss()
                backgroundArtDialog = MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.usage_select_background_art)
                    .setSingleChoiceItems(choices.map { it.second }.toTypedArray(), selectedIndex) { _, which ->
                        selectedIndex = which
                        applyBackgroundArt(choices[which].first)
                    }
                    .setPositiveButton(R.string.okay) { _, _ ->
                        val artName = choices[selectedIndex].first
                        viewLifecycleOwner.lifecycleScope.launch {
                            dataStore.updateUsageBackgroundArt(artName)
                        }
                    }
                    .setNegativeButton(R.string.cancel) { _, _ -> applyBackgroundArt(selectedArt) }
                    .setOnCancelListener { applyBackgroundArt(selectedArt) }
                    .show()
            }
        }

        override fun onDestroyView() {
            stopFollowingBottomNav()
            backgroundArtDialog?.dismiss()
            backgroundArtDialog = null
            chartTransitionAnimator?.cancel()
            _binding?.main?.let(BlurFadeAnimator::reset)
            chartTransitionActive = false
            super.onDestroyView()
            welcomeStage = null
            _header = null
            _binding = null
        }
    }
