package com.dextral.fileshare.billing

import android.app.Activity
import android.content.Context
import android.util.Log
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import com.dextral.fileshare.BuildConfig
import com.dextral.fileshare.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One-time "remove ads" purchase. [adsRemoved] is cached in SharedPreferences and refreshed from Play on start. */
class BillingManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("billing", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _adsRemoved = MutableStateFlow(prefs.getBoolean(KEY_ADS_REMOVED, false))
    val adsRemoved: StateFlow<Boolean> = _adsRemoved.asStateFlow()

    private val _price = MutableStateFlow<String?>(null)

    /** Localised price once product details are loaded. */
    val price: StateFlow<String?> = _price.asStateFlow()

    /** One-off string resource ids for the UI to show (snackbar). */
    private val _messages = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    val messages: SharedFlow<Int> = _messages.asSharedFlow()

    private var productDetails: ProductDetails? = null

    private val client: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(PurchasesUpdatedListener { result, purchases -> onPurchasesUpdated(result, purchases) })
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    /** Connects (the library reconnects automatically afterwards), loads the product and restores purchases. */
    fun start() {
        if (client.isReady) {
            refresh()
            return
        }
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) refresh()
                else Log.w(TAG, "billing setup: ${result.responseCode} ${result.debugMessage}")
            }

            override fun onBillingServiceDisconnected() = Unit // auto service reconnection is enabled
        })
    }

    private fun refresh() {
        scope.launch {
            val details = client.queryProductDetails(
                QueryProductDetailsParams.newBuilder().setProductList(
                    listOf(
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(BuildConfig.IAP_REMOVE_ADS_ID)
                            .setProductType(BillingClient.ProductType.INAPP)
                            .build()
                    )
                ).build()
            )
            productDetails = details.productDetailsList?.firstOrNull()
            _price.value = productDetails?.oneTimePurchaseOfferDetails?.formattedPrice

            val owned = client.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
            )
            if (owned.billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                setAdsRemoved(owned.purchasesList.map { handle(it) }.any { it })
            }
        }
    }

    /** Starts the Play purchase sheet. */
    fun purchase(activity: Activity) {
        val details = productDetails
        if (!client.isReady || details == null) {
            _messages.tryEmit(R.string.billing_unavailable)
            start()
            return
        }
        val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(
            listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).build())
        ).build()
        val result = client.launchBillingFlow(activity, params)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) _messages.tryEmit(R.string.billing_unavailable)
    }

    private fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> if (purchases?.map { handle(it) }?.any { it } == true) setAdsRemoved(true)
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> refresh()
            BillingClient.BillingResponseCode.USER_CANCELED -> Unit
            else -> _messages.tryEmit(R.string.billing_failed)
        }
    }

    /** Returns true if [purchase] grants the entitlement (purchased state); acknowledges it if needed. */
    private fun handle(purchase: Purchase): Boolean {
        if (BuildConfig.IAP_REMOVE_ADS_ID !in purchase.products) return false
        if (purchase.purchaseState == Purchase.PurchaseState.PENDING) {
            _messages.tryEmit(R.string.billing_pending)
            return false
        }
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) return false
        if (!purchase.isAcknowledged) {
            scope.launch {
                client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build())
            }
        }
        return true
    }

    private fun setAdsRemoved(value: Boolean) {
        _adsRemoved.value = value
        prefs.edit().putBoolean(KEY_ADS_REMOVED, value).apply()
    }

    private companion object {
        const val TAG = "BillingManager"
        const val KEY_ADS_REMOVED = "ads_removed"
    }
}
