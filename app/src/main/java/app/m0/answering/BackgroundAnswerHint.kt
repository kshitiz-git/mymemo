package app.m0.answering

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one-time chat notice that sends the reader to "Allow background activity" on phones whose
 * maker freezes apps behind Android's back.
 *
 * Measured on a OnePlus Nord CE4 (2026-11-11, docs/03-intelligence/SPEED_PLAN.md): the vendor
 * freezer stopped an answer about 12 s after the reader left M0, foreground service or not, and
 * only the reader's own "Allow background activity" switch exempted M0. An app cannot flip that
 * switch, so the notice explains it once, at the moment it matters: the reader left M0 while an
 * answer was still running. It shows on the next return to M0 and hides by itself once the switch
 * is on (Android then reports M0 as exempt from battery optimization).
 */
class BackgroundAnswerHint(
    private val context: Context,
    private val manufacturer: String = Build.MANUFACTURER.orEmpty(),
    private val isExempt: () -> Boolean = {
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true
    }
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val shown = MutableStateFlow(false)

    /** True while the chat screen should show the notice. */
    val visible: StateFlow<Boolean> = shown.asStateFlow()

    /** M0 left the screen. [answerRunning] is true when an answer was still in progress. */
    fun onLeftApp(answerRunning: Boolean) {
        if (answerRunning && appliesHere()) prefs.edit().putBoolean(PENDING, true).apply()
    }

    /** M0 is back on screen: show the notice if it is due, hide it if the switch is now on. */
    fun refresh() {
        shown.value = shouldShow(
            vendorFreezer = isVendorFreezerBrand(manufacturer),
            exempt = isExempt(),
            pending = prefs.getBoolean(PENDING, false),
            dismissed = prefs.getBoolean(DISMISSED, false)
        )
    }

    /** "Not now": the notice does not come back. */
    fun dismiss() {
        prefs.edit().putBoolean(DISMISSED, true).putBoolean(PENDING, false).apply()
        shown.value = false
    }

    /** M0's own page in system settings; its Battery entry holds the switch on these phones. */
    fun settingsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun appliesHere(): Boolean = isVendorFreezerBrand(manufacturer) && !isExempt()

    companion object {
        private const val PREFS = "m0_background_hint"
        private const val PENDING = "pending"
        private const val DISMISSED = "dismissed"

        /**
         * Makers whose own battery manager freezes or kills background apps that Android itself
         * would leave running (dontkillmyapp.com lists them). Measured only on OnePlus; the rest
         * share OnePlus's system (Oppo, Realme) or are known for the same behaviour.
         */
        private val VENDOR_FREEZER_BRANDS = setOf(
            "oneplus", "oppo", "realme", "vivo", "iqoo", "xiaomi", "redmi", "poco", "huawei", "honor"
        )

        fun isVendorFreezerBrand(manufacturer: String): Boolean =
            manufacturer.trim().lowercase() in VENDOR_FREEZER_BRANDS

        fun shouldShow(vendorFreezer: Boolean, exempt: Boolean, pending: Boolean, dismissed: Boolean): Boolean =
            vendorFreezer && !exempt && pending && !dismissed

        const val MESSAGE =
            "This phone pauses MyMemo soon after you leave it, so an answer can wait until you come back. " +
                "To let answers finish in the background, open Settings, then Battery, and turn on " +
                "Allow background activity."
    }
}
