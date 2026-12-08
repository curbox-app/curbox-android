package neth.iecal.curbox.ui.fragments.main.usage

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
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
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.core.util.Pair
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

import com.google.android.material.color.MaterialColors
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.utils.ViewUtils
import neth.iecal.curbox.R
import neth.iecal.curbox.data.db.WebsiteStatsEntity
import neth.iecal.curbox.data.db.ReelUsageStatsEntity
import neth.iecal.curbox.databinding.AppUsageItemBinding

import neth.iecal.curbox.databinding.FragmentAllAppUsageBinding
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingFragment
import neth.iecal.curbox.ui.widgets.ReelsWidgetProvider
import neth.iecal.curbox.ui.widgets.ScreentimeWidgetProvider
import neth.iecal.curbox.ui.views.WeeklyBarGraphView
import neth.iecal.curbox.ui.views.dots.DotStageView
import neth.iecal.curbox.utils.ColorUtils
import neth.iecal.curbox.utils.BlurFadeAnimator
import neth.iecal.curbox.data.models.UsageRecapConfig
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.DonationPrompt
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageStatsHelper
import neth.iecal.curbox.utils.WellbeingUsageImporter
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import neth.iecal.curbox.utils.AsciiArt
import neth.iecal.curbox.utils.setAsciiArt

class AllAppsUsageFragment : Fragment() {

        companion object {
            const val FRAGMENT_ID = "all_app_usage"

            // The fragment is rebuilt on tab switches, so remember for the whole app session.
            private var welcomeDismissed = false

            /** Gives the screen time to fade in over the logo onboarding ends with. */
            private const val WELCOME_LOGO_MS = 350L
            private const val WELCOME_TITLE_DELAY_MS = 1250L
        }

        private var _binding: FragmentAllAppUsageBinding? = null
        private val binding get() = _binding!!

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
                val hasHistory = withContext(Dispatchers.IO) {
                    usageStatsHelper.hasUsageBeforeToday() ||
                        DataStoreManager(appContext).settings.first().wellbeingUsageImported
                }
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
                val selectedArt = DataStoreManager(requireContext()).settings.first().usageBackgroundArt
                applyBackgroundArt(selectedArt)
            }
            binding.asciiArt.foreground = createAsciiFade()

            if (!PermissionUtils.hasAllRequiredPermissions(requireContext())) {
                val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                    putExtra("fragment", OnboardingFragment.FRAGMENT_ID)
                }
                startActivity(intent)

            }

            val adapter = AppUsageAdapter(emptyList())
            binding.appUsageRecyclerView.layoutManager = LinearLayoutManager(requireContext())
            binding.appUsageRecyclerView.adapter = adapter

            binding.wellbeingImportCard.btnImportWellbeing.setOnClickListener { startWellbeingImport() }
            binding.missedUsageCard.btnMissedUsageYes.setOnClickListener { startMissedUsageImport() }
            binding.missedUsageCard.btnMissedUsageNo.setOnClickListener { viewModel.dismissMissedUsage() }
            setupDonateCard()

            binding.langowageLink.setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://langowage.site")))
            }


            observeViewModel(adapter)
            setupSmartGroupsButton()

            binding.btnPrevWeek.setOnClickListener {
                viewModel.goToPreviousPeriod()
            }
            binding.btnNextWeek.setOnClickListener {
                viewModel.goToNextPeriod()
            }

            binding.weeklyBarGraph.setOnBarSelectedListener { barData ->
                val index =
                    viewModel.chartData.value?.indexOf(barData) ?: return@setOnBarSelectedListener
                viewModel.selectPeriod(index)
            }
            binding.weeklyBarGraph.enableZoom { zoomLevel ->
                val scale = when (zoomLevel) {
                    WeeklyBarGraphView.ZoomLevel.DAYS -> AppUsageChartScale.DAYS
                    WeeklyBarGraphView.ZoomLevel.WEEKS -> AppUsageChartScale.WEEKS
                }
                viewModel.setChartScale(scale)
            }

            binding.openMenu.setOnClickListener {
                val popupMenu = PopupMenu(requireContext(), binding.openMenu)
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
                                    selectIgnoredAppsLauncher.launch(
                                        intent,
                                        ActivityOptionsCompat.makeCustomAnimation(
                                            requireContext(),
                                            R.anim.fade_in,
                                            R.anim.fade_out
                                        )
                                    )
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
                                val options = arrayOf(getString(R.string.usage_widget_screentime), getString(R.string.usage_widget_reels))
                                MaterialAlertDialogBuilder(requireContext())
                                    .setTitle(R.string.usage_widget_pin_title)
                                    .setItems(options) { dialog, which ->
                                        val myProvider = if (which == 0) {
                                            ComponentName(
                                                requireContext(),
                                                ScreentimeWidgetProvider::class.java
                                            )
                                        } else {
                                            ComponentName(
                                                requireContext(),
                                                ReelsWidgetProvider::class.java
                                            )
                                        }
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
                                binding.openMenu,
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
                    button.post { button.layoutParams = params }
                }
            }
            fab.alpha = 0f
            fab.visibility = View.VISIBLE
            fab.animate().alpha(1f).setDuration(250)
            fab.setOnClickListener {
                if (childFragmentManager.findFragmentByTag(SmartGroupsBottomSheet.TAG) == null) {
                    SmartGroupsBottomSheet().show(childFragmentManager, SmartGroupsBottomSheet.TAG)
                }
            }
            binding.main.setOnScrollChangeListener { _: View, _: Int, scrollY: Int, _: Int, oldScrollY: Int ->
                if (scrollY > oldScrollY) fab.shrink() else if (scrollY < oldScrollY) fab.extend()
            }
        }

        private fun setupDonateCard() {
            val card = DonationPrompt.pickCard(requireContext().applicationContext) ?: return
            val donateCard = binding.donateCard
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
            val donateCard = binding.donateCard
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
            val root = _binding?.donateCard?.root ?: return
            root.animate().cancel()
            root.animate().alpha(0f).setDuration(200).withEndAction {
                _binding?.donateCard?.root?.visibility = View.GONE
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
                b.wellbeingImportCard.btnImportWellbeing.isEnabled = !importing
                b.wellbeingImportCard.btnImportWellbeing.setText(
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
                // Enough history means suggestions can be made now, which is the natural next step.
                if (importedDays >= SmartGroupSuggester.MIN_DAYS) {
                    showSmartGroupsAfterImport(importedDays)
                } else {
                    showWellbeingImportResult(importedDays)
                }
            }
        }

        private fun showSmartGroupsAfterImport(importedDays: Int) {
            if (childFragmentManager.isStateSaved) {
                showWellbeingImportResult(importedDays)
                return
            }
            if (childFragmentManager.findFragmentByTag(SmartGroupsBottomSheet.TAG) == null) {
                SmartGroupsBottomSheet.afterImport(importedDays)
                    .show(childFragmentManager, SmartGroupsBottomSheet.TAG)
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
                val b = _binding ?: return@observe
                val selectedIdx = viewModel.selectedPeriodIndex.value ?: data.lastIndex
                b.weeklyBarGraph.setData(data, selectedIdx)
            }

            viewModel.selectedPeriodIndex.observe(viewLifecycleOwner) { index ->
                val b = _binding ?: return@observe
                b.weeklyBarGraph.setSelectedIndex(index)
            }

            viewModel.selectedPeriodAnalytics.observe(viewLifecycleOwner) { analytics ->
                val b = _binding ?: return@observe
                adapter.updateData(analytics.apps, analytics.websites, analytics.reels)
                b.totalUsage.text = TimeTools.formatTimeForWidget(analytics.totalTime)
                b.dateSublabel.text = analytics.totalLabel
            }

            viewModel.chartRangeLabel.observe(viewLifecycleOwner) { label ->
                val b = _binding ?: return@observe
                b.tvWeekRange.text = label
            }

            viewModel.chartScale.observe(viewLifecycleOwner) { scale ->
                val b = _binding ?: return@observe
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
                val card = _binding?.missedUsageCard ?: return@observe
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
                        _binding?.missedUsageCard?.root?.visibility = View.GONE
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
                val card = _binding?.wellbeingImportCard?.root ?: return@observe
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
                        _binding?.wellbeingImportCard?.root?.visibility = View.GONE
                    }
                }
            }

            viewModel.canGoNext.observe(viewLifecycleOwner) { canGo ->
                val b = _binding ?: return@observe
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
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.usage_import_wellbeing_access_title)
                .setMessage(R.string.usage_import_wellbeing_access_message)
                .setPositiveButton(R.string.usage_import_wellbeing_open_settings) { _, _ ->
                    awaitingUsageAccess = true
                    openUsageAccessSettings()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        private fun openUsageAccessSettings() {
            val packageUri = Uri.parse("package:${requireContext().packageName}")
            try {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, packageUri))
            } catch (_: ActivityNotFoundException) {
                // Some systems only open the full list, not the page for one app.
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    awaitingUsageAccess = false
                    awaitingMissedUsageAccess = false
                }
            }
        }

        private fun startMissedUsageImport() {
            if (WellbeingUsageImporter.hasUsageAccess(requireContext())) {
                viewModel.importMissedUsage()
                return
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.usage_import_wellbeing_access_title)
                .setMessage(R.string.usage_missed_import_access_message)
                .setPositiveButton(R.string.usage_import_wellbeing_open_settings) { _, _ ->
                    awaitingMissedUsageAccess = true
                    openUsageAccessSettings()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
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

        // Softens the top and bottom edges of the background ascii art so tall
        // pieces (like ascii_god) melt into the surface instead of looking cut off.
        // The overlay fades to the surface color, which is the same color drawn
        // behind the art, so it stays clean even through the view's 0.5 alpha.
        private fun createAsciiFade(): Drawable {
            val surface = MaterialColors.getColor(
                binding.root,
                com.google.android.material.R.attr.colorSurface
            )
            val transparent = surface and 0x00FFFFFF
            val fadeHeight = (48 * resources.displayMetrics.density).toInt()

            val top = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(surface, transparent)
            )
            val bottom = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(surface, transparent)
            )

            return LayerDrawable(arrayOf(top, bottom)).apply {
                setLayerGravity(0, Gravity.TOP)
                setLayerHeight(0, fadeHeight)
                setLayerGravity(1, Gravity.BOTTOM)
                setLayerHeight(1, fadeHeight)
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

        inner class AppUsageViewHolder(private val binding: AppUsageItemBinding) :
            RecyclerView.ViewHolder(binding.root) {

            fun bind(
                stats: AppUsageStat,
                websiteStats: List<WebsiteStatsEntity>,
                reelUsageStats: List<ReelUsageStatsEntity>
            ) {
                val metadata = viewModel.getAppMetadata(stats.packageName)
                binding.appIcon.setImageDrawable(
                    metadata.icon ?: ContextCompat.getDrawable(
                        binding.root.context,
                        R.drawable.baseline_warning_24
                    )
                )
                binding.root.setOnClickListener {
                    val destination = if (stats.packageName == neth.iecal.curbox.data.sync.SYNCED_WEB_PACKAGE) {
                        // There's no single app behind synced browsing, so per app
                        // stats don't apply here. Go straight to the website list.
                        WebsiteUsageFragment.newInstance(stats.packageName)
                    } else {
                        AppUsageBreakdown.newInstance(
                            stat = stats,
                            websites = websiteStats.filter { it.packageName == stats.packageName },
                            reelUsage = reelUsageStats.find { it.packageName == stats.packageName },
                            periodLabel = viewModel.selectedPeriodAnalytics.value?.totalLabel,
                            periodEnd = viewModel.selectedPeriod()?.endInclusive
                        )
                    }
                    activity?.supportFragmentManager?.beginTransaction()
                        ?.setCustomAnimations(R.anim.fade_in, R.anim.fade_out)
                        ?.replace(R.id.fragment_holder, destination)
                        ?.addToBackStack(null)
                        ?.commit()
                }
                binding.root.setOnLongClickListener {

                    MaterialAlertDialogBuilder(binding.root.context)
                        .setTitle(R.string.usage_ignore_title)
                        .setMessage(R.string.usage_ignore_message)
                        .setCancelable(true)
                        .setPositiveButton(R.string.okay) { _, _ ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                val dataStore = DataStoreManager(binding.root.context)
                                val ignoredAppsSP =
                                    dataStore.settings.first().usageTrackerIgnoredApps.toMutableList()
                                if (!ignoredAppsSP.contains(stats.packageName)) {
                                    ignoredAppsSP.add(stats.packageName)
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
                    true
                }

                binding.appName.text = metadata.label
                binding.appUsage.text = TimeTools.formatTimeForWidget(stats.totalTime)
                binding.appCategory.text = metadata.category

                binding.threadContainer.removeAllViews()
                val browserWebsites = websiteStats.filter { it.packageName == stats.packageName }
                    .groupBy { it.domain }
                    .map { (domain, stats) ->
                        domain to stats.sumOf { it.totalTime }
                    }
                    .sortedByDescending { it.second }
                val reelUsage = reelUsageStats.find {
                    it.packageName == stats.packageName && (it.totalTime > 0L || it.reelCount > 0)
                }

                if (BuildConfig.DEBUG) Log.d("website stats", browserWebsites.toString())
                if (browserWebsites.isNotEmpty()) {
                    binding.threadContainer.visibility = View.VISIBLE
                    val top5 = browserWebsites.take(5)
                    for (i in top5.indices) {
                        val (domain, time) = top5[i]
                        val prefix =
                            if (i == top5.size - 1 && browserWebsites.size <= 5 && reelUsage == null) "└" else "├"
                        val tv = TextView(binding.root.context).apply {
                            text = "$prefix  $domain • ${TimeTools.formatDuration(time)}"
                            textSize = 12f
                            setTextColor(
                                MaterialColors.getColor(
                                    binding.root,
                                    com.google.android.material.R.attr.colorOnSurfaceVariant
                                )
                            )
                            setPadding(0, 4, 0, 4)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        binding.threadContainer.addView(tv)
                    }

                    if (browserWebsites.size > 5) {
                        val seeMoreTv = TextView(binding.root.context).apply {
                            text = if (reelUsage == null) {
                                "└  See more websites..."
                            } else {
                                "├  See more websites..."
                            }
                            textSize = 12f
                            setTextColor(
                                MaterialColors.getColor(
                                    binding.root,
                                    com.google.android.material.R.attr.colorPrimary
                                )
                            )
                            setPadding(0, 4, 0, 12)
                            setOnClickListener {
                                activity?.supportFragmentManager?.beginTransaction()
                                    ?.setCustomAnimations(R.anim.fade_in, R.anim.fade_out)
                                    ?.replace(
                                        R.id.fragment_holder,
                                        WebsiteUsageFragment.newInstance(stats.packageName)
                                    )
                                    ?.addToBackStack(null)
                                    ?.commit()
                            }
                        }
                        binding.threadContainer.addView(seeMoreTv)
                    }
                } else if (reelUsage == null) {
                    binding.threadContainer.visibility = View.GONE
                }

                if (reelUsage != null) {
                    binding.threadContainer.visibility = View.VISIBLE
                    val averageAttentionSpan = reelUsage.totalTime / maxOf(reelUsage.reelCount, 1)
                    val shortFormVideoRows = listOf(
                        binding.root.context.getString(
                            R.string.usage_short_form_videos_scrolled,
                            reelUsage.reelCount
                        ),
                        binding.root.context.getString(
                            R.string.usage_short_form_video_duration,
                            TimeTools.formatDuration(reelUsage.totalTime)
                        ),
                        binding.root.context.getString(
                            R.string.usage_short_form_video_average_attention,
                            TimeTools.formatTimeInHHMM(averageAttentionSpan)
                        )
                    )
                    shortFormVideoRows.forEachIndexed { index, row ->
                        val prefix = if (index == shortFormVideoRows.lastIndex) "└" else "├"
                        val reelText = TextView(binding.root.context).apply {
                            text = "$prefix  $row"
                            textSize = 12f
                            setTextColor(
                                MaterialColors.getColor(
                                    binding.root,
                                    com.google.android.material.R.attr.colorOnSurfaceVariant
                                )
                            )
                            setPadding(0, 4, 0, 4)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        binding.threadContainer.addView(reelText)
                    }
                }
            }
        }

        inner class AppUsageAdapter(
            private var appUsageStats: List<AppUsageStat>,
            private var websiteStats: List<WebsiteStatsEntity> = emptyList(),
            private var reelUsageStats: List<ReelUsageStatsEntity> = emptyList()
        ) : RecyclerView.Adapter<AppUsageViewHolder>() {

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppUsageViewHolder {
                val binding =
                    AppUsageItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                return AppUsageViewHolder(binding)
            }

            override fun onBindViewHolder(holder: AppUsageViewHolder, position: Int) {
                holder.bind(appUsageStats[position], websiteStats, reelUsageStats)
            }

            @SuppressLint("NotifyDataSetChanged")
            fun updateData(
                newAppUsageStats: List<AppUsageStat>,
                newWebsiteStats: List<WebsiteStatsEntity> = emptyList(),
                newReelUsageStats: List<ReelUsageStatsEntity> = emptyList()
            ) {
                appUsageStats = newAppUsageStats
                websiteStats = newWebsiteStats
                reelUsageStats = newReelUsageStats
                notifyDataSetChanged()
            }

            override fun getItemCount(): Int = appUsageStats.size
        }


        private val backgroundArts by lazy { AsciiArt.names(requireContext()) }
        private var backgroundArtDialog: androidx.appcompat.app.AlertDialog? = null

        private fun applyBackgroundArt(artName: String) {
            val art = artName.takeIf { it in backgroundArts }
                ?: backgroundArts.randomOrNull()
                ?: return
            _binding?.asciiArt?.setAsciiArt(art)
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
                    backgroundArts.map { name ->
                        name to name.removePrefix("ascii_").replace('_', ' ')
                            .replaceFirstChar { it.titlecase(Locale.getDefault()) }
                    }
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
            _binding = null
        }
    }
