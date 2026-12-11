package neth.iecal.curbox.tipjar

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.StringRes
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingFlowParams.SubscriptionUpdateParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.utils.DonationPrompt
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The tip jar in the Play Store build, paid through Google Play. One time tips and monthly
 * tips unlock nothing: every feature stays free for everyone.
 *
 * Curbox never goes online for this. It talks to the Google Play app on the phone, which takes
 * the payment, so prices only show once Google Play answers.
 *
 * One time tips are consumed as soon as they land, so the same tip can be given again. Google
 * Play refunds a purchase that is not consumed or acknowledged within three days, and a payment
 * can finish while Curbox is closed, so [refresh] runs each time the main screen opens.
 * Runs in the main process only.
 */
object TipJar {
    private const val PREFS = "AppPreferences"
    private const val KEY_TIPS_GIVEN = "tip_jar_tips_given"
    private const val KEY_MONTHLY = "tip_jar_monthly_product"
    private const val MONTHLY_PERIOD = "P1M"
    private const val PLAY_STORE = "com.android.vending"

    private val _prices = MutableStateFlow<Map<TipTier, String>>(emptyMap())

    /** Each tier's price in the user's own currency, once Google Play has sent it. */
    val prices: StateFlow<Map<TipTier, String>> = _prices.asStateFlow()

    private val _unavailable = MutableStateFlow(false)

    /** True when Google Play did not answer the last time it was asked. */
    val unavailable: StateFlow<Boolean> = _unavailable.asStateFlow()

    private val _tipsGiven = MutableStateFlow(0)

    /** How many one time tips this phone has sent. */
    val tipsGiven: StateFlow<Int> = _tipsGiven.asStateFlow()

    private val _monthly = MutableStateFlow<TipTier?>(null)

    /** The monthly tip the user pays now, if any. Saved on the phone so it shows while offline. */
    val monthly: StateFlow<TipTier?> = _monthly.asStateFlow()

    private val _thanks = MutableSharedFlow<TipTier>(extraBufferCapacity = 4)

    /** Each tip once Google Play confirms it, so an open tip jar can say thank you. */
    val thanks: SharedFlow<TipTier> = _thanks.asSharedFlow()

    private class Offer(val details: ProductDetails, val offerToken: String, val price: String)

    private val offers = ConcurrentHashMap<TipTier, Offer>()

    // Purchases being consumed or acknowledged, so one seen twice is only counted once.
    private val finishing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val loaded = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var client: BillingClient? = null

    @Volatile
    private var monthlyToken: String? = null

    private fun load(context: Context) {
        if (!loaded.compareAndSet(false, true)) return
        val prefs = prefs(context)
        _tipsGiven.value = prefs.getInt(KEY_TIPS_GIVEN, 0)
        _monthly.value = prefs.getString(KEY_MONTHLY, null)?.let(TipTier::forProduct)
    }

    /** Asks Google Play for prices, and finishes any tip whose payment went through. */
    fun refresh(context: Context) {
        val appContext = context.applicationContext
        load(appContext)
        try {
            val billing = client(appContext)
            when {
                billing.isReady -> query(appContext, billing)
                billing.connectionState == BillingClient.ConnectionState.CONNECTING -> Unit
                else -> billing.startConnection(object : BillingClientStateListener {
                    override fun onBillingSetupFinished(result: BillingResult) {
                        if (result.responseCode == BillingResponseCode.OK) {
                            query(appContext, billing)
                        } else {
                            _unavailable.value = true
                        }
                    }

                    override fun onBillingServiceDisconnected() = Unit
                })
            }
        } catch (e: Exception) {
            CrashLogger(appContext).logNonFatalError(e)
        }
    }

    /**
     * Opens Google Play's checkout for [tier]. Returns false when Google Play cannot take it right
     * now, for example while it has not sent prices yet, and tries to reconnect for the next tap.
     */
    fun buy(activity: Activity, tier: TipTier): Boolean {
        val billing = client
        val offer = offers[tier]
        if (billing == null || !billing.isReady || offer == null) {
            refresh(activity)
            return false
        }
        return try {
            val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(offer.details)
                        .setOfferToken(offer.offerToken)
                        .build()
                )
            )
            val oldToken = monthlyToken
            // Picking another monthly tip changes the plan rather than adding a second one.
            if (tier.kind == TipTier.Kind.MONTHLY && oldToken != null && _monthly.value != tier) {
                params.setSubscriptionUpdateParams(
                    SubscriptionUpdateParams.newBuilder()
                        .setOldPurchaseToken(oldToken)
                        .setSubscriptionReplacementMode(SubscriptionUpdateParams.ReplacementMode.WITH_TIME_PRORATION)
                        .build()
                )
            }
            billing.launchBillingFlow(activity, params.build()).responseCode == BillingResponseCode.OK
        } catch (e: Exception) {
            CrashLogger(activity.applicationContext).logNonFatalError(e)
            false
        }
    }

    /** Opens the Google Play page where the user can change or stop their monthly tip. */
    fun manage(activity: Activity) {
        val uri = Uri.parse("https://play.google.com/store/account/subscriptions").buildUpon().apply {
            _monthly.value?.let {
                appendQueryParameter("sku", it.productId)
                appendQueryParameter("package", activity.packageName)
            }
        }.build()
        try {
            // Opened in the Google Play app, never a browser.
            activity.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(PLAY_STORE))
        } catch (e: Exception) {
            CrashLogger(activity.applicationContext).logNonFatalError(e)
        }
    }

    private fun client(appContext: Context): BillingClient {
        client?.let { return it }
        synchronized(this) {
            client?.let { return it }
            return BillingClient.newBuilder(appContext)
                .setListener { result, purchases -> onPurchasesUpdated(appContext, result, purchases) }
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection()
                .build()
                .also { client = it }
        }
    }

    private fun query(appContext: Context, billing: BillingClient) {
        for (type in listOf(ProductType.INAPP, ProductType.SUBS)) {
            billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build()) { result, purchases ->
                if (result.responseCode == BillingResponseCode.OK) handlePurchases(appContext, purchases, fullListOf = type)
            }
        }
        if (offers.size == TipTier.entries.size) return
        queryOffers(billing, ProductType.INAPP, TipTier.Kind.ONE_TIME)
        queryOffers(billing, ProductType.SUBS, TipTier.Kind.MONTHLY)
    }

    private fun queryOffers(billing: BillingClient, type: String, kind: TipTier.Kind) {
        val products = TipTier.of(kind).map {
            QueryProductDetailsParams.Product.newBuilder().setProductId(it.productId).setProductType(type).build()
        }
        billing.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(products).build()) { result, found ->
            if (result.responseCode == BillingResponseCode.OK) {
                for (details in found.productDetailsList) {
                    val tier = TipTier.forProduct(details.productId) ?: continue
                    offerFor(details)?.let { offers[tier] = it }
                }
                _prices.value = offers.mapValues { it.value.price }
            }
            _unavailable.value = offers.isEmpty()
        }
    }

    private fun offerFor(details: ProductDetails): Offer? {
        details.oneTimePurchaseOfferDetails?.let { offer ->
            return offer.offerToken?.let { Offer(details, it, offer.formattedPrice) }
        }
        // The base plan, skipping trials and other special offers, and only if it renews each month.
        val plan = details.subscriptionOfferDetails.orEmpty().firstOrNull {
            it.offerId == null && it.pricingPhases.pricingPhaseList.lastOrNull()?.billingPeriod == MONTHLY_PERIOD
        } ?: return null
        return Offer(details, plan.offerToken, plan.pricingPhases.pricingPhaseList.last().formattedPrice)
    }

    private fun onPurchasesUpdated(appContext: Context, result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingResponseCode.OK -> handlePurchases(appContext, purchases.orEmpty(), fullListOf = null)
            BillingResponseCode.USER_CANCELED -> Unit
            // An earlier tip of the same size was never finished. Finishing it frees the tier again.
            BillingResponseCode.ITEM_ALREADY_OWNED -> refresh(appContext)
            else -> toast(appContext, R.string.tip_jar_unavailable)
        }
    }

    /**
     * [fullListOf] names the product type when this is Google Play's list of everything the user
     * owns of it, where a missing monthly tip means it ended. A purchase update only holds new ones.
     */
    private fun handlePurchases(appContext: Context, purchases: List<Purchase>, fullListOf: String?) {
        var activeMonthly: Purchase? = null
        for (purchase in purchases) {
            val tier = purchase.products.firstNotNullOfOrNull(TipTier::forProduct) ?: continue
            when (purchase.purchaseState) {
                Purchase.PurchaseState.PURCHASED -> when (tier.kind) {
                    TipTier.Kind.ONE_TIME -> consume(appContext, purchase, tier)
                    TipTier.Kind.MONTHLY -> {
                        if (!purchase.isAcknowledged) acknowledge(appContext, purchase, tier)
                        // Prefer a plan that still renews over one the user already stopped.
                        if (activeMonthly == null || purchase.isAutoRenewing) activeMonthly = purchase
                    }
                }
                // Some payment methods, like paying with cash at a shop, finish later.
                Purchase.PurchaseState.PENDING -> if (fullListOf == null) toast(appContext, R.string.tip_jar_pending)
            }
        }
        if (activeMonthly != null || fullListOf == ProductType.SUBS) setMonthly(appContext, activeMonthly)
    }

    private fun consume(appContext: Context, purchase: Purchase, tier: TipTier) {
        val token = purchase.purchaseToken
        val billing = client ?: return
        if (!finishing.add(token)) return
        try {
            billing.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(token).build()) { result, _ ->
                if (result.responseCode == BillingResponseCode.OK) {
                    onTipLanded(appContext, tier, tips = purchase.quantity)
                } else {
                    // The next refresh tries again.
                    finishing.remove(token)
                }
            }
        } catch (e: Exception) {
            finishing.remove(token)
            CrashLogger(appContext).logNonFatalError(e)
        }
    }

    private fun acknowledge(appContext: Context, purchase: Purchase, tier: TipTier) {
        val token = purchase.purchaseToken
        val billing = client ?: return
        if (!finishing.add(token)) return
        try {
            billing.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()) { result ->
                if (result.responseCode == BillingResponseCode.OK) {
                    onTipLanded(appContext, tier, tips = 0)
                } else {
                    finishing.remove(token)
                }
            }
        } catch (e: Exception) {
            finishing.remove(token)
            CrashLogger(appContext).logNonFatalError(e)
        }
    }

    private fun onTipLanded(appContext: Context, tier: TipTier, tips: Int) {
        if (tips > 0) {
            synchronized(this) {
                val prefs = prefs(appContext)
                val count = prefs.getInt(KEY_TIPS_GIVEN, 0) + tips
                prefs.edit().putInt(KEY_TIPS_GIVEN, count).apply()
                _tipsGiven.value = count
            }
        }
        // A monthly tip counts once, when it starts. Google Play renews it without telling Curbox.
        DonationPrompt.recordGiven(appContext, points = if (tier.kind == TipTier.Kind.MONTHLY) tier.weight else tier.weight * tips)
        // An open tip jar says thank you itself. Otherwise the payment finished in the background.
        if (_thanks.subscriptionCount.value == 0) toast(appContext, R.string.tip_jar_thanks_toast)
        _thanks.tryEmit(tier)
    }

    private fun setMonthly(appContext: Context, purchase: Purchase?) {
        val tier = purchase?.products?.firstNotNullOfOrNull(TipTier::forProduct)
        monthlyToken = purchase?.purchaseToken
        prefs(appContext).edit().putString(KEY_MONTHLY, tier?.productId).apply()
        _monthly.value = tier
        DonationPrompt.setMonthlyTipper(appContext, tier != null)
        // After a reinstall or on a new phone, the plan is already acknowledged, so onTipLanded never runs.
        if (purchase?.isAcknowledged == true && tier != null) DonationPrompt.recordGivenIfNew(appContext, tier.weight)
    }

    private fun toast(appContext: Context, @StringRes message: Int) {
        mainHandler.post { Toast.makeText(appContext, message, Toast.LENGTH_LONG).show() }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
