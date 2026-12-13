package app.m0.billing

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import app.m0.core.data.entitlement.VerifiedPlayEntitlementStore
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Billing is deliberately unavailable until the application supplies the exact Play Console
 * in-app product ID. An empty value is safe: it cannot be used to unlock any paid feature.
 */
data class BillingConfiguration(
    val lifetimeProductId: String = ""
) {
    val isConfigured: Boolean
        get() = lifetimeProductId.isNotBlank()
}

enum class EntitlementSource {
    None,
    PlayPurchase,
    PlayCache
}

data class EntitlementState(
    val isProUser: Boolean = false,
    val purchaseToken: String? = null,
    val purchasedAtEpochMs: Long? = null,
    val source: EntitlementSource = EntitlementSource.None
)

enum class BillingConnectionState {
    ConfigurationRequired,
    Connecting,
    Ready,
    Disconnected,
    Error,
    Closed
}

data class BillingProduct(
    val productId: String,
    val title: String,
    val description: String,
    val formattedPrice: String?
)

data class BillingState(
    val connection: BillingConnectionState,
    val product: BillingProduct? = null,
    val isPurchasePending: Boolean = false,
    val message: String? = null
)

/**
 * Thin lifecycle owner for a single non-consumable Play in-app product.
 *
 * The only way this class persists an entitlement is after BillingClient reports a matching
 * PURCHASED purchase. There is intentionally no public "unlock" method and no consumption.
 */
class BillingManager(
    context: Context,
    private val configuration: BillingConfiguration = BillingConfiguration()
) : AutoCloseable {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(
        PLAY_CACHE_NAME,
        Context.MODE_PRIVATE
    )
    // Ingestion receives only this store's read interface; BillingManager is the sole writer.
    private val verifiedEntitlementStore = VerifiedPlayEntitlementStore(appContext)

    private val _entitlement = MutableStateFlow(loadCachedEntitlement())
    val entitlement: StateFlow<EntitlementState> = _entitlement.asStateFlow()

    private val _state = MutableStateFlow(
        if (configuration.isConfigured) {
            BillingState(BillingConnectionState.Connecting)
        } else {
            BillingState(
                connection = BillingConnectionState.ConfigurationRequired,
                message = "A Play Console product ID is required before purchases can be enabled."
            )
        }
    )
    val state: StateFlow<BillingState> = _state.asStateFlow()

    private var billingClient: BillingClient? = null
    private var productDetails: ProductDetails? = null
    private var connectionInProgress = false
    private var isClosed = false

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        when {
            billingResult.responseCode == BillingClient.BillingResponseCode.OK && purchases != null -> {
                applyPlayPurchases(purchases)
            }
            billingResult.responseCode == BillingClient.BillingResponseCode.USER_CANCELED -> {
                _state.value = _state.value.copy(
                    isPurchasePending = false,
                    message = "Purchase cancelled."
                )
            }
            else -> {
                publishBillingError("Purchase did not complete", billingResult)
            }
        }
    }

    init {
        if (configuration.isConfigured) {
            billingClient = BillingClient.newBuilder(appContext)
                .setListener(purchasesUpdatedListener)
                .enablePendingPurchases(
                    PendingPurchasesParams.newBuilder()
                        .enableOneTimeProducts()
                        .build()
                )
                .build()
            connectToPlay()
        }
    }

    /** Re-query owned purchases from Play. This is the restore-purchases operation. */
    fun restorePurchases() {
        if (!configuration.isConfigured) {
            publishConfigurationRequired()
            return
        }
        val client = billingClient ?: return
        if (client.isReady) {
            queryOwnedPurchases(client)
        } else {
            connectToPlay()
        }
    }

    /** Refreshes entitlement and product information once the Play client is connected. */
    fun refresh() {
        if (!configuration.isConfigured) {
            publishConfigurationRequired()
            return
        }
        val client = billingClient ?: return
        if (client.isReady) {
            queryOwnedPurchases(client)
            queryProductDetails(client)
        } else {
            connectToPlay()
        }
    }

    /** Starts Play's purchase UI. The final result is delivered to PurchasesUpdatedListener. */
    fun launchPurchase(activity: Activity) {
        if (!configuration.isConfigured) {
            publishConfigurationRequired()
            return
        }

        val client = billingClient
        val details = productDetails
        if (client == null || !client.isReady || details == null) {
            _state.value = _state.value.copy(
                message = "Google Play is still loading the product. Try again in a moment."
            )
            refresh()
            return
        }

        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .build()
                )
            )
            .build()
        val result = client.launchBillingFlow(activity, params)
        if (result.responseCode == BillingClient.BillingResponseCode.OK) {
            _state.value = _state.value.copy(isPurchasePending = true, message = null)
        } else {
            publishBillingError("Could not open Google Play purchase screen", result)
        }
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        connectionInProgress = false
        billingClient?.endConnection()
        billingClient = null
        productDetails = null
        _state.value = BillingState(BillingConnectionState.Closed)
    }

    private fun connectToPlay() {
        if (isClosed || !configuration.isConfigured || connectionInProgress) return
        val client = billingClient ?: return
        if (client.isReady) {
            queryOwnedPurchases(client)
            queryProductDetails(client)
            return
        }

        connectionInProgress = true
        _state.value = _state.value.copy(
            connection = BillingConnectionState.Connecting,
            message = null
        )
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(billingResult: BillingResult) {
                connectionInProgress = false
                if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                    publishBillingError("Could not connect to Google Play", billingResult)
                    return
                }

                _state.value = _state.value.copy(
                    connection = BillingConnectionState.Ready,
                    message = null
                )
                queryOwnedPurchases(client)
                queryProductDetails(client)
            }

            override fun onBillingServiceDisconnected() {
                connectionInProgress = false
                if (!isClosed) {
                    _state.value = _state.value.copy(
                        connection = BillingConnectionState.Disconnected,
                        message = "Google Play disconnected. Retry when the connection returns."
                    )
                }
            }
        })
    }

    private fun queryOwnedPurchases(client: BillingClient) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryPurchasesAsync(params) { billingResult, purchases ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                publishBillingError("Could not restore purchases", billingResult)
                return@queryPurchasesAsync
            }
            applyPlayPurchases(purchases)
        }
    }

    private fun queryProductDetails(client: BillingClient) {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(configuration.lifetimeProductId)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()
        client.queryProductDetailsAsync(params) { billingResult, result ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                publishBillingError("Could not load the Google Play product", billingResult)
                return@queryProductDetailsAsync
            }

            val details = result.productDetailsList.firstOrNull {
                it.productId == configuration.lifetimeProductId
            }
            if (details == null) {
                productDetails = null
                _state.value = _state.value.copy(
                    product = null,
                    message = "The configured product is not available in Google Play for this account."
                )
                return@queryProductDetailsAsync
            }

            productDetails = details
            _state.value = _state.value.copy(
                product = BillingProduct(
                    productId = details.productId,
                    title = details.title,
                    description = details.description,
                    formattedPrice = details.oneTimePurchaseOfferDetails?.formattedPrice
                ),
                message = null
            )
        }
    }

    private fun applyPlayPurchases(purchases: List<Purchase>) {
        val playPurchases = purchases.map { purchase ->
            VerifiedPlayPurchase(
                productIds = purchase.products,
                state = purchase.toVerifiedState(),
                purchaseToken = purchase.purchaseToken,
                purchaseTimeMillis = purchase.purchaseTime
            )
        }

        when (val resolution = BillingEntitlementResolver.resolve(
            configuredProductId = configuration.lifetimeProductId,
            purchases = playPurchases
        )) {
            is PlayEntitlementResolution.Purchased -> {
                persistPlayEntitlement(resolution.purchase)
                _entitlement.value = EntitlementState(
                    isProUser = true,
                    purchaseToken = resolution.purchase.purchaseToken,
                    purchasedAtEpochMs = resolution.purchase.purchaseTimeMillis,
                    source = EntitlementSource.PlayPurchase
                )
                _state.value = _state.value.copy(
                    connection = BillingConnectionState.Ready,
                    isPurchasePending = false,
                    message = null
                )
                acknowledgeUnacknowledgedPurchases(purchases)
            }
            PlayEntitlementResolution.Pending -> {
                clearCachedEntitlement()
                _entitlement.value = EntitlementState()
                _state.value = _state.value.copy(
                    connection = BillingConnectionState.Ready,
                    isPurchasePending = true,
                    message = "Purchase is pending approval in Google Play."
                )
            }
            PlayEntitlementResolution.None -> {
                clearCachedEntitlement()
                _entitlement.value = EntitlementState()
                _state.value = _state.value.copy(
                    connection = BillingConnectionState.Ready,
                    isPurchasePending = false,
                    message = null
                )
            }
            PlayEntitlementResolution.NotConfigured -> publishConfigurationRequired()
        }
    }

    private fun acknowledgeUnacknowledgedPurchases(purchases: List<Purchase>) {
        val client = billingClient ?: return
        purchases
            .filter {
                configuration.lifetimeProductId in it.products &&
                    it.purchaseState == Purchase.PurchaseState.PURCHASED &&
                    !it.isAcknowledged
            }
            .forEach { purchase ->
                val params = AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(purchase.purchaseToken)
                    .build()
                client.acknowledgePurchase(params) { billingResult ->
                    if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                        _state.value = _state.value.copy(
                            message = "Purchase verified, but Google Play acknowledgement will be retried: " +
                                billingResultMessage(billingResult)
                        )
                    }
                }
            }
    }

    private fun Purchase.toVerifiedState(): VerifiedPlayPurchaseState = when (purchaseState) {
        Purchase.PurchaseState.PURCHASED -> VerifiedPlayPurchaseState.Purchased
        Purchase.PurchaseState.PENDING -> VerifiedPlayPurchaseState.Pending
        else -> VerifiedPlayPurchaseState.Other
    }

    private fun loadCachedEntitlement(): EntitlementState {
        if (!configuration.isConfigured) {
            clearCachedEntitlement()
            return EntitlementState()
        }
        val productId = prefs.getString(KEY_PRODUCT_ID, null)
        val token = prefs.getString(KEY_PURCHASE_TOKEN, null)
        val purchaseTime = prefs.getLong(KEY_PURCHASE_TIME, 0L)
        if (productId != configuration.lifetimeProductId || token.isNullOrBlank() || purchaseTime <= 0L) {
            clearCachedEntitlement()
            return EntitlementState()
        }
        // This cache was itself written by BillingManager only after a matching PURCHASED result.
        // Mirroring it repairs the worker bridge after an application update without granting UI
        // code any ability to unlock Pro.
        verifiedEntitlementStore.recordVerifiedPurchase(productId, token, purchaseTime)
        return EntitlementState(
            isProUser = true,
            purchaseToken = token,
            purchasedAtEpochMs = purchaseTime,
            source = EntitlementSource.PlayCache
        )
    }

    private fun persistPlayEntitlement(purchase: VerifiedPlayPurchase) {
        prefs.edit()
            .putString(KEY_PRODUCT_ID, configuration.lifetimeProductId)
            .putString(KEY_PURCHASE_TOKEN, purchase.purchaseToken)
            .putLong(KEY_PURCHASE_TIME, purchase.purchaseTimeMillis)
            .apply()
        verifiedEntitlementStore.recordVerifiedPurchase(
            productId = configuration.lifetimeProductId,
            purchaseToken = purchase.purchaseToken,
            purchasedAtEpochMs = purchase.purchaseTimeMillis
        )
    }

    private fun clearCachedEntitlement() {
        prefs.edit().clear().apply()
        verifiedEntitlementStore.revoke()
    }

    private fun publishConfigurationRequired() {
        _state.value = BillingState(
            connection = BillingConnectionState.ConfigurationRequired,
            message = "A Play Console product ID is required before purchases can be enabled."
        )
    }

    private fun publishBillingError(prefix: String, result: BillingResult) {
        _state.value = _state.value.copy(
            connection = BillingConnectionState.Error,
            isPurchasePending = false,
            message = "$prefix: ${billingResultMessage(result)}"
        )
    }

    private fun billingResultMessage(result: BillingResult): String = when (result.responseCode) {
        BillingClient.BillingResponseCode.SERVICE_DISCONNECTED -> "Google Play service is disconnected."
        BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE -> "Google Play service is unavailable."
        BillingClient.BillingResponseCode.BILLING_UNAVAILABLE -> "Billing is unavailable for this device or account."
        BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> "This product is unavailable."
        BillingClient.BillingResponseCode.DEVELOPER_ERROR -> "Google Play product configuration is invalid."
        BillingClient.BillingResponseCode.ERROR -> "Google Play returned an error."
        else -> result.debugMessage.ifBlank { "Google Play error code ${result.responseCode}." }
    }

    private companion object {
        const val PLAY_CACHE_NAME = "m0_play_entitlement_cache_v2"
        const val KEY_PRODUCT_ID = "product_id"
        const val KEY_PURCHASE_TOKEN = "purchase_token"
        const val KEY_PURCHASE_TIME = "purchase_time"
    }
}
