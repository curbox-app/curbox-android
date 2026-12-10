package neth.iecal.curbox.ads

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.CrashLogger
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Ads for the Play Store build: banners in [AdSlotView] and a full screen ad at natural breaks.
 * Nothing loads until Google's consent form, which only shows where the law asks for it, says
 * ads may be requested. Nothing loads at all once the user owns [Premium].
 *
 * Ad requests carry no targeting from Curbox. Screen time, app lists and anything the
 * accessibility service sees never reach the ad SDK, as Play's accessibility policy requires.
 * Runs in the main process only: the blocker service process never touches ads or WebView.
 */
object Ads {
    private const val SAMPLE_BANNER_ID = "ca-app-pub-3940256099942544/9214589741"
    private const val SAMPLE_INTERSTITIAL_ID = "ca-app-pub-3940256099942544/1033173712"

    private const val HOUR_MS = 60 * 60 * 1000L
    private const val BREAK_AD_GAP_MS = 3 * HOUR_MS
    // A new user gets a day with Curbox before the first full screen ad.
    private const val BREAK_AD_GRACE_MS = 24 * HOUR_MS
    // Google stops serving a loaded full screen ad after an hour.
    private const val BREAK_AD_LIFETIME_MS = 55 * 60 * 1000L

    private const val PREFS = "AppPreferences"
    private const val KEY_LAST_BREAK_AD = "ads_last_break_ad_ms"

    private val _ready = MutableStateFlow(false)

    /** True once the ad SDK has started and ads may be requested. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _privacyOptionsRequired = MutableStateFlow(false)

    /** True where the law requires a way to change ad consent later. Settings shows a button for it. */
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired.asStateFlow()

    private val initStarted = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    // Main thread only.
    private var breakAd: InterstitialAd? = null
    private var breakAdLoadedAt = 0L
    private var breakAdLoading = false

    val bannerUnitId: String
        get() = if (BuildConfig.DEBUG) SAMPLE_BANNER_ID else BuildConfig.ADMOB_BANNER_ID

    private val interstitialUnitId: String
        get() = if (BuildConfig.DEBUG) SAMPLE_INTERSTITIAL_ID else BuildConfig.ADMOB_INTERSTITIAL_ID

    /** Refreshes consent and shows Google's form when it is needed. Call each time the main screen opens. */
    fun start(activity: Activity) {
        val appContext = activity.applicationContext
        Premium.refresh(appContext)
        // An ad free user never sees the consent form either, since no ad is ever requested.
        if (Premium.adFree.value) return
        try {
            UserMessagingPlatform.getConsentInformation(activity).requestConsentInfoUpdate(
                activity,
                ConsentRequestParameters.Builder().build(),
                {
                    if (activity.isFinishing || activity.isDestroyed) {
                        afterConsent(appContext)
                    } else {
                        UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { afterConsent(appContext) }
                    }
                },
                { afterConsent(appContext) }
            )
            // Consent given on an earlier launch lets ads load while the update runs.
            afterConsent(appContext)
        } catch (e: Exception) {
            CrashLogger(appContext).logNonFatalError(e)
        }
    }

    fun showPrivacyOptions(activity: Activity) {
        val appContext = activity.applicationContext
        try {
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { afterConsent(appContext) }
        } catch (e: Exception) {
            CrashLogger(appContext).logNonFatalError(e)
        }
    }

    /**
     * Shows one full screen ad at a natural break, such as closing the focus card, then runs [then].
     * Only call it after the user finishes something, never while they are in the middle of it,
     * and never on opening or leaving the app. Without a loaded ad, or when one showed in the last
     * few hours, it runs [then] right away.
     */
    fun showBreakAd(activity: Activity, then: () -> Unit = {}) {
        val ad = breakAd
        val now = System.currentTimeMillis()
        if (ad == null || Premium.adFree.value || now - breakAdLoadedAt > BREAK_AD_LIFETIME_MS ||
            !breakAdAllowed(activity, now) || activity.isFinishing || activity.isDestroyed
        ) {
            then()
            return
        }
        breakAd = null
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_BREAK_AD, now).apply()

        var finished = false
        val finish = {
            if (!finished) {
                finished = true
                then()
            }
        }
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() = finish()
            override fun onAdFailedToShowFullScreenContent(error: AdError) = finish()
        }
        try {
            ad.show(activity)
        } catch (e: Exception) {
            CrashLogger(activity.applicationContext).logNonFatalError(e)
            finish()
        }
    }

    private fun breakAdAllowed(context: Context, now: Long): Boolean {
        val lastShown = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_BREAK_AD, 0L)
        val installedAt = try {
            context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
        } catch (e: Exception) {
            now
        }
        return now - lastShown >= BREAK_AD_GAP_MS && now - installedAt >= BREAK_AD_GRACE_MS
    }

    /** Loads the full screen ad ahead of time, so a break never waits on the network. */
    private fun preloadBreakAd(context: Context) {
        val now = System.currentTimeMillis()
        if (!_ready.value || Premium.adFree.value || breakAdLoading || !breakAdAllowed(context, now)) return
        if (breakAd != null && now - breakAdLoadedAt <= BREAK_AD_LIFETIME_MS) return
        breakAd = null
        breakAdLoading = true
        try {
            InterstitialAd.load(context, interstitialUnitId, AdRequest.Builder().build(), object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    breakAdLoading = false
                    breakAd = ad
                    breakAdLoadedAt = System.currentTimeMillis()
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    breakAdLoading = false
                }
            })
        } catch (e: Exception) {
            breakAdLoading = false
            CrashLogger(context).logNonFatalError(e)
        }
    }

    private fun afterConsent(context: Context) {
        val consent = UserMessagingPlatform.getConsentInformation(context)
        _privacyOptionsRequired.value =
            consent.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        if (!consent.canRequestAds()) return
        // Each later launch of the main screen gets a fresh full screen ad ready.
        if (_ready.value) {
            preloadBreakAd(context)
            return
        }
        if (!initStarted.compareAndSet(false, true)) return

        // A screen time app should not show mature ads.
        MobileAds.setRequestConfiguration(
            RequestConfiguration.Builder()
                .setMaxAdContentRating(RequestConfiguration.MAX_AD_CONTENT_RATING_PG)
                .build()
        )
        thread(name = "AdsInit") {
            try {
                MobileAds.initialize(context) {
                    mainHandler.post {
                        _ready.value = true
                        preloadBreakAd(context)
                    }
                }
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
            }
        }
    }
}
