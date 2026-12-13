package app.m0.billing

/**
 * Pure purchase filtering kept separate from BillingClient so entitlement rules can be
 * exercised without a Play Store connection.
 */
internal object BillingEntitlementResolver {

    fun resolve(
        configuredProductId: String,
        purchases: List<VerifiedPlayPurchase>
    ): PlayEntitlementResolution {
        if (configuredProductId.isBlank()) {
            return PlayEntitlementResolution.NotConfigured
        }

        val matchingPurchases = purchases.filter { configuredProductId in it.productIds }
        val purchased = matchingPurchases
            .filter { it.state == VerifiedPlayPurchaseState.Purchased }
            .maxByOrNull { it.purchaseTimeMillis }

        if (purchased != null) {
            return PlayEntitlementResolution.Purchased(purchased)
        }

        return if (matchingPurchases.any { it.state == VerifiedPlayPurchaseState.Pending }) {
            PlayEntitlementResolution.Pending
        } else {
            PlayEntitlementResolution.None
        }
    }
}

internal data class VerifiedPlayPurchase(
    val productIds: List<String>,
    val state: VerifiedPlayPurchaseState,
    val purchaseToken: String,
    val purchaseTimeMillis: Long
)

internal enum class VerifiedPlayPurchaseState {
    Purchased,
    Pending,
    Other
}

internal sealed interface PlayEntitlementResolution {
    data object NotConfigured : PlayEntitlementResolution
    data class Purchased(val purchase: VerifiedPlayPurchase) : PlayEntitlementResolution
    data object Pending : PlayEntitlementResolution
    data object None : PlayEntitlementResolution
}
