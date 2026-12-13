package app.m0.core.data.entitlement

import android.content.Context
import android.content.SharedPreferences

/**
 * Read bridge for components, such as WorkManager workers, that must enforce an entitlement
 * without taking a dependency on the app or Play Billing modules.
 *
 * A true value is meaningful only after [VerifiedPlayEntitlementStore.recordVerifiedPurchase]
 * has been called by the billing boundary. Callers of this interface cannot grant entitlement.
 */
interface VerifiedEntitlementReader {
    fun hasVerifiedProEntitlement(): Boolean
}

/** A safe default for local workers when no verified Play entitlement has been supplied. */
object NoVerifiedEntitlement : VerifiedEntitlementReader {
    override fun hasVerifiedProEntitlement(): Boolean = false
}

/**
 * Explicit unlimited entitlement for the separate, non-commercial personal package. It is only
 * selected by the app flavor's WorkManager request; the normal Play package continues to accept
 * entitlement solely from a verified Google Play purchase.
 */
object PersonalBuildEntitlement : VerifiedEntitlementReader {
    override fun hasVerifiedProEntitlement(): Boolean = true
}

/**
 * Small durable hand-off from the Play Billing boundary to background local work.
 *
 * This is deliberately separate from the BillingClient cache. It exposes only a read interface
 * to consumers; [recordVerifiedPurchase] is invoked by BillingManager after its exact configured
 * product has been resolved as PURCHASED, and [revoke] is invoked when Play reports no match.
 */
class VerifiedPlayEntitlementStore(context: Context) : VerifiedEntitlementReader {

    private val preferences: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    override fun hasVerifiedProEntitlement(): Boolean =
        preferences.getBoolean(KEY_VERIFIED_PRO, false) &&
            !preferences.getString(KEY_PURCHASE_TOKEN, null).isNullOrBlank() &&
            preferences.getLong(KEY_PURCHASE_TIME, 0L) > 0L &&
            !preferences.getString(KEY_PRODUCT_ID, null).isNullOrBlank()

    /**
     * Persists entitlement evidence only for a purchase that BillingManager has already verified.
     * There is intentionally no generic "set pro" API for UI or ingestion code.
     */
    fun recordVerifiedPurchase(productId: String, purchaseToken: String, purchasedAtEpochMs: Long) {
        require(productId.isNotBlank()) { "A verified Play product ID is required" }
        require(purchaseToken.isNotBlank()) { "A verified Play purchase token is required" }
        require(purchasedAtEpochMs > 0L) { "A verified Play purchase time is required" }

        preferences.edit()
            .putBoolean(KEY_VERIFIED_PRO, true)
            .putString(KEY_PRODUCT_ID, productId)
            .putString(KEY_PURCHASE_TOKEN, purchaseToken)
            .putLong(KEY_PURCHASE_TIME, purchasedAtEpochMs)
            .apply()
    }

    /** Removes the background-worker grant after Play no longer reports a matching purchase. */
    fun revoke() {
        preferences.edit().clear().apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "m0_verified_play_entitlement_v1"
        const val KEY_VERIFIED_PRO = "verified_pro"
        const val KEY_PRODUCT_ID = "product_id"
        const val KEY_PURCHASE_TOKEN = "purchase_token"
        const val KEY_PURCHASE_TIME = "purchase_time"
    }
}
