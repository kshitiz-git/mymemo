package app.m0.billing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BillingEntitlementResolverTest {

    @Test
    fun `blank product configuration cannot produce entitlement`() {
        val result = BillingEntitlementResolver.resolve(
            configuredProductId = "",
            purchases = listOf(purchased("m0_lifetime", "token-1", 100L))
        )

        assertEquals(PlayEntitlementResolution.NotConfigured, result)
    }

    @Test
    fun `only exact configured product grants entitlement`() {
        val result = BillingEntitlementResolver.resolve(
            configuredProductId = "m0_lifetime",
            purchases = listOf(purchased("some_other_product", "token-1", 100L))
        )

        assertEquals(PlayEntitlementResolution.None, result)
    }

    @Test
    fun `latest matching purchased play item grants entitlement`() {
        val result = BillingEntitlementResolver.resolve(
            configuredProductId = "m0_lifetime",
            purchases = listOf(
                purchased("m0_lifetime", "older-token", 100L),
                purchased("m0_lifetime", "newer-token", 200L)
            )
        )

        assertEquals("newer-token", assertIs<PlayEntitlementResolution.Purchased>(result).purchase.purchaseToken)
    }

    @Test
    fun `pending purchase remains locked`() {
        val result = BillingEntitlementResolver.resolve(
            configuredProductId = "m0_lifetime",
            purchases = listOf(
                VerifiedPlayPurchase(
                    productIds = listOf("m0_lifetime"),
                    state = VerifiedPlayPurchaseState.Pending,
                    purchaseToken = "pending-token",
                    purchaseTimeMillis = 100L
                )
            )
        )

        assertEquals(PlayEntitlementResolution.Pending, result)
    }

    private fun purchased(productId: String, token: String, time: Long) = VerifiedPlayPurchase(
        productIds = listOf(productId),
        state = VerifiedPlayPurchaseState.Purchased,
        purchaseToken = token,
        purchaseTimeMillis = time
    )
}
