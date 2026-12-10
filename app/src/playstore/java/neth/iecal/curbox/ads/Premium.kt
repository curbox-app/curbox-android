package neth.iecal.curbox.ads

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The one time "Remove ads" purchase in the Play Store build, sold through Google Play.
 * It only turns ads off. Every feature stays free for everyone.
 *
 * The purchase is saved on the phone so ads never flash in before Google Play answers, and
 * so an offline phone stays ad free. Each [refresh] checks it again with Google Play, which
 * restores it after a reinstall or on a new phone, and takes it back after a refund.
 * Runs in the main process only, like [Ads].
 */
object Premium {
    // The one time product in Play Console. Never rename it: people who bought it keep this ID.
    private const val PRODUCT_ID = "remove_ads"

    private const val PREFS = "AppPreferences"
    private const val KEY_AD_FREE = "premium_ad_free"

    private val _adFree = MutableStateFlow(false)

    /** True once the user owns "Remove ads". Ads stop as soon as it turns true. */
    val adFree: StateFlow<Boolean> = _adFree.asStateFlow()

    private val _price = MutableStateFlow<String?>(null)

    /** The price in the user's own currency, once Google Play has sent it. */
    val price: StateFlow<String?> = _price.asStateFlow()

    private val loaded = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var client: BillingClient? = null

    @Volatile
    private var product: ProductDetails? = null

    /** Reads the saved purchase. Cheap, and safe to call many times. */
    fun load(context: Context) {
        if (!loaded.compareAndSet(false, true)) return
        _adFree.value = prefs(context).getBoolean(KEY_AD_FREE, false)
    }

    /** Asks Google Play whether the user owns "Remove ads", and for its price. */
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
                        if (result.responseCode == BillingClient.BillingResponseCode.OK) query(appContext, billing)
                    }

                    override fun onBillingServiceDisconnected() = Unit
                })
            }
        } catch (e: Exception) {
            CrashLogger(appContext).logNonFatalError(e)
        }
    }

    /**
     * Opens Google Play's checkout. Returns false when Google Play cannot sell it right now,
     * for example while offline, and tries to reconnect for the next tap.
     */
    fun buy(activity: Activity): Boolean {
        val billing = client
        val details = product
        val offerToken = details?.oneTimePurchaseOfferDetails?.offerToken
        if (billing == null || !billing.isReady || details == null || offerToken == null) {
            refresh(activity)
            return false
        }
        return try {
            val params = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(
                    listOf(
                        BillingFlowParams.ProductDetailsParams.newBuilder()
                            .setProductDetails(details)
                            .setOfferToken(offerToken)
                            .build()
                    )
                )
                .build()
            billing.launchBillingFlow(activity, params).responseCode == BillingClient.BillingResponseCode.OK
        } catch (e: Exception) {
            CrashLogger(activity.applicationContext).logNonFatalError(e)
            false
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
        billing.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        ) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                handlePurchases(appContext, purchases, isFullList = true)
            }
        }

        if (product != null) return
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build()
                )
            )
            .build()
        billing.queryProductDetailsAsync(params) { result, details ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) return@queryProductDetailsAsync
            val found = details.productDetailsList.firstOrNull { it.productId == PRODUCT_ID } ?: return@queryProductDetailsAsync
            product = found
            _price.value = found.oneTimePurchaseOfferDetails?.formattedPrice
        }
    }

    private fun onPurchasesUpdated(appContext: Context, result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> handlePurchases(appContext, purchases.orEmpty(), isFullList = false)
            // Bought before, on another phone or before a reinstall.
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> refresh(appContext)
            else -> Unit
        }
    }

    /**
     * [isFullList] is true for Google Play's list of everything the user owns, where a missing
     * purchase means it was refunded. A purchase update only holds the new purchase.
     */
    private fun handlePurchases(appContext: Context, purchases: List<Purchase>, isFullList: Boolean) {
        val ours = purchases.filter { PRODUCT_ID in it.products }
        val owned = ours.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
        // Google Play refunds a purchase that is not acknowledged within three days.
        owned.filterNot { it.isAcknowledged }.forEach { acknowledge(appContext, it) }

        when {
            owned.isNotEmpty() -> setAdFree(appContext, true)
            isFullList -> setAdFree(appContext, false)
            // Some payment methods, like paying with cash at a shop, finish later.
            ours.any { it.purchaseState == Purchase.PurchaseState.PENDING } -> mainHandler.post {
                Toast.makeText(appContext, R.string.remove_ads_pending, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun acknowledge(appContext: Context, purchase: Purchase) {
        try {
            client?.acknowledgePurchase(
                AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
            ) { }
        } catch (e: Exception) {
            CrashLogger(appContext).logNonFatalError(e)
        }
    }

    private fun setAdFree(appContext: Context, adFree: Boolean) {
        prefs(appContext).edit().putBoolean(KEY_AD_FREE, adFree).apply()
        _adFree.value = adFree
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
