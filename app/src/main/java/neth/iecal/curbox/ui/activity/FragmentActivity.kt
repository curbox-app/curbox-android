package neth.iecal.curbox.ui.activity

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import neth.iecal.curbox.R
import neth.iecal.curbox.tipjar.TipJar
import neth.iecal.curbox.ui.fragments.installation.AccessibilityGuide
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingFragment
import neth.iecal.curbox.ui.fragments.main.focus.FocusFragment
import neth.iecal.curbox.ui.fragments.main.reducers.ReducersFragment
import neth.iecal.curbox.ui.fragments.main.reducers.analytics.AdvancedAnalyticsFragment
import neth.iecal.curbox.ui.fragments.main.reducers.analytics.BlockLogFragment
import neth.iecal.curbox.ui.fragments.main.reducers.analytics.IntentsLogFragment
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale.CreateGrayscaleGroupFragment
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale.GrayscaleFragment
import neth.iecal.curbox.ui.fragments.main.usage.AllAppsUsageFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.AppBlockerGroupsFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.CreateAppGroupFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.autodnd.AutoDndFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.autodnd.CreateAutoDndGroupFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.reelBlocker.ReelBlockerFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider.UiHiderFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider.UiHiderEditorFragment
import neth.iecal.curbox.ui.fragments.main.reducers.advanced.ServiceProtectionFragment
import neth.iecal.curbox.ui.fragments.main.reducers.advanced.TamperProtectionFragment
import androidx.core.view.isVisible
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.utils.ExtensionPromo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusAchievement
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusAchievementDialog
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusTimelapse
import neth.iecal.curbox.utils.CommunityPrompt
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.ui.moveBack
import neth.iecal.curbox.ui.moveForward
import neth.iecal.curbox.utils.OnboardingState
import neth.iecal.curbox.ui.tour.AppTours
import neth.iecal.curbox.ui.tour.TourOverlay
import android.view.ViewTreeObserver
import java.time.ZoneId

class FragmentActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val selectedFragment = intent.getStringExtra("fragment") ?: if (OnboardingState.shouldShow(this)) OnboardingFragment.FRAGMENT_ID else AllAppsUsageFragment.FRAGMENT_ID

        if (selectedFragment == OnboardingFragment.FRAGMENT_ID) {
            setTheme(R.style.Theme_Curbox_Onboarding)
        }

        super.onCreate(savedInstanceState)

        // Screens for features this flavor does not ship stay unreachable even
        // through shortcuts or external intents.
        val strippedFromFlavor =
            (!neth.iecal.curbox.BuildConfig.SUPPORTS_UI_HIDER &&
                (selectedFragment == UiHiderFragment.FRAGMENT_ID || selectedFragment == UiHiderEditorFragment.FRAGMENT_ID))
        if (strippedFromFlavor) {
            finish()
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.activity_fragment)

        maybeShowTermsConsent()
        // One dialog per launch. The extension announcement follows the changelog
        // when both are due, and the community and donation prompts wait for a quieter launch.
        val showedAnnouncement = maybeShowWhatsNew() || ExtensionPromo.maybeShow(this)

        val bottomNav = findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottom_nav)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            // If bottom navigation is visible, it handles the bottom system bar inset itself.
            // We only apply the bottom padding from system bars if the bottom nav is hidden.
            val bottomPadding = if (bottomNav.isVisible) {
                ime.bottom // Only pad for keyboard if nav is visible
            } else {
                maxOf(systemBars.bottom, ime.bottom)
            }

            v.setPadding(systemBars.left, systemBars.top, systemBars.right, bottomPadding)
            insets
        }

        when (selectedFragment) {
            OnboardingFragment.FRAGMENT_ID,
            AccessibilityGuide.FRAGMENT_ID,
            AppBlockerGroupsFragment.FRAGMENT_ID,
            CreateAppGroupFragment.FRAGMENT_ID,
            ReelBlockerFragment.FRAGMENT_ID,
            AutoDndFragment.FRAGMENT_ID,
            CreateAutoDndGroupFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.reel_counter.ReelCounterFragment.FRAGMENT_ID,
            GrayscaleFragment.FRAGMENT_ID,
            CreateGrayscaleGroupFragment.FRAGMENT_ID,
                UiHiderFragment.FRAGMENT_ID,
                UiHiderEditorFragment.FRAGMENT_ID,
                IntentsLogFragment.FRAGMENT_ID,
                BlockLogFragment.FRAGMENT_ID,
                AdvancedAnalyticsFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages.MindfulMessagesFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.sip_stretch.SipStretchFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.nudges.NudgesFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.scheduled_notifications.ScheduledNotificationsFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.urge_surf.UrgeSurfFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.api.ApiFragment.FRAGMENT_ID,
            TamperProtectionFragment.FRAGMENT_ID,
            ServiceProtectionFragment.FRAGMENT_ID -> {
                // Hide bottom nav for these standalone fragments
                bottomNav.visibility = android.view.View.GONE
                
                val fragment = when (selectedFragment) {
                    OnboardingFragment.FRAGMENT_ID -> OnboardingFragment()
                    AppBlockerGroupsFragment.FRAGMENT_ID -> AppBlockerGroupsFragment()
                    CreateAppGroupFragment.FRAGMENT_ID -> CreateAppGroupFragment()
                    ReelBlockerFragment.FRAGMENT_ID -> ReelBlockerFragment()
                    UiHiderFragment.FRAGMENT_ID -> UiHiderFragment()
                    UiHiderEditorFragment.FRAGMENT_ID -> UiHiderEditorFragment()
                    AutoDndFragment.FRAGMENT_ID -> AutoDndFragment()
                    CreateAutoDndGroupFragment.FRAGMENT_ID -> CreateAutoDndGroupFragment()
                    neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.reel_counter.ReelCounterFragment.FRAGMENT_ID -> neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.reel_counter.ReelCounterFragment()
                    GrayscaleFragment.FRAGMENT_ID -> GrayscaleFragment()
                    CreateGrayscaleGroupFragment.FRAGMENT_ID -> CreateGrayscaleGroupFragment()
                    neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages.MindfulMessagesFragment.FRAGMENT_ID -> neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages.MindfulMessagesFragment()
                    neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.sip_stretch.SipStretchFragment.FRAGMENT_ID -> neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.sip_stretch.SipStretchFragment()
                    neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.nudges.NudgesFragment.FRAGMENT_ID -> neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.nudges.NudgesFragment()
                    neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.scheduled_notifications.ScheduledNotificationsFragment.FRAGMENT_ID -> neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.scheduled_notifications.ScheduledNotificationsFragment()
                    neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.urge_surf.UrgeSurfFragment.FRAGMENT_ID -> neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.urge_surf.UrgeSurfFragment()
                    IntentsLogFragment.FRAGMENT_ID -> IntentsLogFragment()
                    BlockLogFragment.FRAGMENT_ID -> BlockLogFragment()
                    AdvancedAnalyticsFragment.FRAGMENT_ID -> AdvancedAnalyticsFragment()
                    neth.iecal.curbox.ui.fragments.main.reducers.api.ApiFragment.FRAGMENT_ID -> neth.iecal.curbox.ui.fragments.main.reducers.api.ApiFragment()
                    // Sync removed
                    TamperProtectionFragment.FRAGMENT_ID -> TamperProtectionFragment()
                    ServiceProtectionFragment.FRAGMENT_ID -> ServiceProtectionFragment()
                    else -> AccessibilityGuide()
                }
                fragment.arguments = intent.extras

                supportFragmentManager.beginTransaction()
                    .replace(R.id.fragment_holder, fragment)
                    .commit()
            }
            else -> {
                // Show bottom nav for main fragments
                bottomNav.visibility = android.view.View.VISIBLE

                // The last tab is "Info" on F-Droid. The Play Store build also
                // hosts account and sync here, so it reads "Settings" instead.
                if (!neth.iecal.curbox.BuildConfig.FDROID_VARIANT) {
                    bottomNav.menu.findItem(R.id.nav_info)?.apply {
                        title = getString(R.string.settings)
                        setIcon(R.drawable.baseline_settings_24)
                    }
                }

                // Finishes tips whose payment went through while Curbox was closed. Google Play
                // refunds any it is not told about within three days.
                if (savedInstanceState == null) TipJar.refresh(this)

                // A rotation or a theme change recreates the activity but is not a new launch.
                if (savedInstanceState == null) {
                    lifecycleScope.launch {
                        // Comes before the other prompts, since the user's protection is off until they act.
                        if (maybeAskToSetUpLockAgain() || showedAnnouncement) return@launch
                        // The tour is offered once the usage screen is ready, and is enough for one launch.
                        if (AppTours.shouldOfferMain(this@FragmentActivity)) return@launch
                        val showedCommunity = CommunityPrompt.maybeShow(this@FragmentActivity)
                        if (!showedCommunity) neth.iecal.curbox.utils.DonationPrompt.maybeShow(this@FragmentActivity)
                    }
                }
                watchFocusAchievements()
                if (savedInstanceState == null) maybeShowDebugFocusCard()

                if (savedInstanceState == null) {
                    val firstTab = if (selectedFragment == FocusFragment.FRAGMENT_ID) R.id.nav_focus else R.id.nav_usage
                    bottomNav.selectedItemId = firstTab
                    showTab(firstTab)
                }

                bottomNav.setOnItemSelectedListener { item ->
                    if (item.itemId == bottomNav.selectedItemId) return@setOnItemSelectedListener false

                    showTab(item.itemId, fromItemId = bottomNav.selectedItemId)
                    true
                }
            }
        }
    }

    /**
     * Debug builds only. Shows the focus card with sample numbers, without running a session:
     * adb shell am start -n neth.iecal.curbox.debug/neth.iecal.curbox.ui.activity.FragmentActivity
     *     --ez debug_focus_card true [--ei minutes 45] [--ez pomodoro true]
     *     [--ez timelapse true] [--ez breaks true] [--ez tip true]
     * The timelapse extras draw a sample timelapse first, so the video card can be tried without recording.
     * The tip extra shows the donation ask once the focus card closes.
     */
    private fun maybeShowDebugFocusCard() {
        if (!neth.iecal.curbox.BuildConfig.DEBUG) return
        if (!intent.getBooleanExtra(EXTRA_DEBUG_FOCUS_CARD, false)) return
        val minutes = intent.getIntExtra("minutes", 45).coerceAtLeast(1)
        val isPomodoro = intent.getBooleanExtra("pomodoro", false)
        neth.iecal.curbox.utils.DonationPrompt.forceNextFocusAsk = intent.getBooleanExtra("tip", false)
        val sample = FocusAchievement(
            endMs = System.currentTimeMillis(),
            focusMs = minutes * 60_000L,
            groupName = intent.getStringExtra("group") ?: "Study",
            isPomodoro = isPomodoro,
            rounds = if (isPomodoro) 4 else 1,
            streakDays = intent.getIntExtra("streak", 6),
            todayMs = (minutes + 35) * 60_000L,
            totalMs = 42 * 60 * 60_000L
        )
        if (!intent.getBooleanExtra("timelapse", false)) {
            FocusAchievementDialog.newInstance(sample).show(supportFragmentManager, FocusAchievementDialog.TAG)
            return
        }
        val withBreaks = intent.getBooleanExtra("breaks", false)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                FocusTimelapse.writeDebugSample(this@FragmentActivity, sample.endMs - sample.focusMs, sample.endMs, withBreaks)
            }
            if (supportFragmentManager.isStateSaved) return@launch
            FocusAchievementDialog.newInstance(sample).show(supportFragmentManager, FocusAchievementDialog.TAG)
        }
    }

    // Room and DataStore both notify across processes, so a session the service finishes
    // while the app is open shows its card right away.
    private fun watchFocusAchievements() {
        lifecycleScope.launch(Dispatchers.IO) {
            FocusTimelapse.deleteStale(this@FragmentActivity, System.currentTimeMillis())
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val prefs = getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)
                combine(
                    AppDatabase.getInstance(this@FragmentActivity).focusStatsDao().getAllSessionsFlow(),
                    DataStoreManager(this@FragmentActivity).settings
                ) { rows, settings ->
                    FocusAchievement.findNew(
                        rows,
                        settings,
                        prefs.getLong(FocusAchievement.PREF_LAST_CELEBRATED_END, 0L),
                        System.currentTimeMillis(),
                        ZoneId.systemDefault()
                    )
                }.flowOn(Dispatchers.Default).collect { achievement ->
                    if (achievement == null || !prefs.getBoolean("hasAcceptedTerms", false)) return@collect
                    if (supportFragmentManager.isStateSaved) return@collect
                    if (supportFragmentManager.findFragmentByTag(FocusAchievementDialog.TAG) != null) return@collect
                    prefs.edit().putLong(FocusAchievement.PREF_LAST_CELEBRATED_END, achievement.endMs).apply()
                    FocusAchievementDialog.newInstance(achievement)
                        .show(supportFragmentManager, FocusAchievementDialog.TAG)
                }
            }
        }
    }

    private companion object {
        const val EXTRA_DEBUG_FOCUS_CARD = "debug_focus_card"
    }

    private fun maybeShowTermsConsent() {
        val prefs = getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)
        if (prefs.getBoolean("hasAcceptedTerms", false)) return

        val view = layoutInflater.inflate(R.layout.dialog_terms_consent, null)
        view.findViewById<TextView>(R.id.terms_link).setOnClickListener {
            openUrl(getString(R.string.terms_url))
        }
        view.findViewById<TextView>(R.id.privacy_link).setOnClickListener {
            openUrl(getString(R.string.privacy_url))
        }

        MaterialAlertDialogBuilder(this)
            .setView(view)
            .setCancelable(false)
            .setPositiveButton(R.string.terms_consent_agree) { _, _ ->
                prefs.edit().putBoolean("hasAcceptedTerms", true).apply()
            }
            .setNegativeButton(R.string.terms_consent_exit) { _, _ ->
                finishAffinity()
            }
            .show()
    }

    // The changelog shown here is the same file fastlane ships to the stores,
    // copied into assets/changelogs/<versionCode>.txt at build time. The Play build's own code
    // runs ahead, so the file is picked by the shared code.
    // Returns true when the dialog was shown.
    private fun maybeShowWhatsNew(): Boolean {
        val prefs = getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)
        val currentVersion = neth.iecal.curbox.BuildConfig.VERSION_CODE

        // An app that was never updated since install has nothing new to show. Record the
        // version now, since the terms and onboarding launches below skip recording it.
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        if (packageInfo.firstInstallTime == packageInfo.lastUpdateTime) {
            prefs.edit().putInt("lastSeenVersionCode", currentVersion).apply()
            return false
        }

        // A user who has not agreed to the terms yet is looking at that dialog.
        // Leave the version unrecorded so the changelog shows on the next launch.
        if (!prefs.getBoolean("hasAcceptedTerms", false)) return false

        // Existing users who are shown onboarding again get the changelog after it.
        val isFirstLaunchComplete = prefs.getBoolean("isFirstLaunchComplete", false)
        if (isFirstLaunchComplete && OnboardingState.shouldShow(this)) return false

        if (prefs.getInt("lastSeenVersionCode", 0) == currentVersion) return false
        prefs.edit().putInt("lastSeenVersionCode", currentVersion).apply()

        // Someone still in onboarding just installed the app, so nothing is new to them.
        if (!isFirstLaunchComplete) return false

        val changelog = try {
            assets.open("changelogs/${neth.iecal.curbox.BuildConfig.CHANGELOG_VERSION_CODE}.txt").bufferedReader().use { it.readText() }.trim()
        } catch (e: Exception) {
            return false
        }
        if (changelog.isEmpty()) return false

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.whats_new_title)
            .setMessage(changelog)
            .setPositiveButton(R.string.whats_new_dismiss, null)
            .setOnDismissListener { if (!isFinishing) ExtensionPromo.maybeShow(this) }
            .show()
        return true
    }

    // Asked once after the update that undid the old built in lock. Returns true when shown.
    private suspend fun maybeAskToSetUpLockAgain(): Boolean {
        val dataStoreManager = DataStoreManager(this)
        if (!dataStoreManager.settings.first().askToSetUpLockAgain) return false
        dataStoreManager.updateAskToSetUpLockAgain(false)
        if (isFinishing) return false
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.old_lock_removed_title)
            .setMessage(R.string.old_lock_removed_message)
            .setNegativeButton(R.string.old_lock_removed_later, null)
            .setPositiveButton(R.string.old_lock_removed_set_up) { _, _ ->
                startActivity(Intent(this, FragmentActivity::class.java).apply {
                    putExtra("fragment", TamperProtectionFragment.FRAGMENT_ID)
                })
            }
            .show()
        return true
    }

    /** Called by the usage screen once it shows, so a new user is offered the tour there. */
    fun onUsageScreenReady() {
        if (!AppTours.shouldOfferMain(this)) return
        val decor = window.decorView
        // Waits for the terms or any other dialog to close first.
        if (decor.hasWindowFocus()) {
            offerTourNow()
            return
        }
        decor.viewTreeObserver.addOnWindowFocusChangeListener(object : ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (!hasFocus) return
                if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                offerTourNow()
            }
        })
    }

    private fun offerTourNow() {
        if (isFinishing || isDestroyed || !AppTours.shouldOfferMain(this)) return
        if (startAppTour()) AppTours.markMainSeen(this)
    }

    /** Shows the tour of the main tabs. Returns false when the tabs aren't on screen. */
    fun startAppTour(): Boolean {
        val bottomNav = findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottom_nav)
        if (!bottomNav.isVisible) return false
        val steps = AppTours.mainSteps(
            navItem = { id -> bottomNav.findViewById<android.view.View>(id)?.takeIf { it.isShown } },
            selectTab = { id ->
                if (bottomNav.selectedItemId != id && !supportFragmentManager.isStateSaved) {
                    bottomNav.selectedItemId = id
                    supportFragmentManager.executePendingTransactions()
                }
            },
            findInTab = { tab, id ->
                val fragment = tabTags[tab]?.let { supportFragmentManager.findFragmentByTag(it) }
                fragment?.takeIf { it.isVisible }?.view?.findViewById<android.view.View>(id)?.takeIf { it.isShown }
            }
        )
        return TourOverlay.show(this, steps, startLabel = R.string.tour_show_me)
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // Tags used to keep each bottom nav tab's fragment (and its ViewModel/cached
    // data) alive across switches, instead of recreating it every time. Recreating
    // used to force a full reload (and its loading flash) on every tab revisit.
    private val tabTags = mapOf(
        R.id.nav_usage to "tab_usage",
        R.id.nav_focus to "tab_focus",
        R.id.nav_reducers to "tab_reducers",
        R.id.nav_info to "tab_info",
    )

    private fun createTabFragment(itemId: Int): Fragment = when (itemId) {
        R.id.nav_usage -> AllAppsUsageFragment()
        R.id.nav_focus -> FocusFragment()
        R.id.nav_reducers -> ReducersFragment()
        R.id.nav_info -> neth.iecal.curbox.ui.fragments.main.InfoFragment()
        else -> AllAppsUsageFragment()
    }

    /** Moves from [fromItemId] in the direction of the new tab, or shows it at once when there is none. */
    private fun showTab(itemId: Int, fromItemId: Int? = null) {
        val tag = tabTags[itemId] ?: return
        val fm = supportFragmentManager

        // A tab from a tap moments ago may still be waiting to be added. Until it is, it can't
        // be found by tag, so it would stay on screen under this one or be added twice.
        fm.executePendingTransactions()

        // Runs together with the transaction below, so a screen opened on top of
        // the old tab moves straight to the new one.
        fm.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)

        val transaction = fm.beginTransaction().setReorderingAllowed(true)
        if (fromItemId != null) {
            val order = tabTags.keys
            if (order.indexOf(itemId) > order.indexOf(fromItemId)) transaction.moveForward() else transaction.moveBack()
        }

        for ((id, otherTag) in tabTags) {
            if (id != itemId) {
                fm.findFragmentByTag(otherTag)?.let { transaction.hide(it) }
            }
        }

        val target = fm.findFragmentByTag(tag)
        if (target == null) {
            transaction.add(R.id.fragment_holder, createTabFragment(itemId), tag)
        } else {
            transaction.show(target)
        }

        transaction.commit()
    }
}
