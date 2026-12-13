package app.m0.answering

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackgroundAnswerHintTest {

    @Test
    fun brandMatchIgnoresCaseAndSpaces() {
        assertTrue(BackgroundAnswerHint.isVendorFreezerBrand("OnePlus"))
        assertTrue(BackgroundAnswerHint.isVendorFreezerBrand(" Xiaomi "))
        assertFalse(BackgroundAnswerHint.isVendorFreezerBrand("Google"))
        assertFalse(BackgroundAnswerHint.isVendorFreezerBrand(""))
    }

    @Test
    fun showsOnlyAfterALeftAnswerOnAFreezerPhoneThatIsNotExempt() {
        assertTrue(BackgroundAnswerHint.shouldShow(vendorFreezer = true, exempt = false, pending = true, dismissed = false))
        // The switch is on: Android reports M0 as exempt, so the notice hides by itself.
        assertFalse(BackgroundAnswerHint.shouldShow(vendorFreezer = true, exempt = true, pending = true, dismissed = false))
        // No answer was left running yet.
        assertFalse(BackgroundAnswerHint.shouldShow(vendorFreezer = true, exempt = false, pending = false, dismissed = false))
        // "Not now" was tapped.
        assertFalse(BackgroundAnswerHint.shouldShow(vendorFreezer = true, exempt = false, pending = true, dismissed = true))
        // A phone without a vendor freezer never sees it.
        assertFalse(BackgroundAnswerHint.shouldShow(vendorFreezer = false, exempt = false, pending = true, dismissed = false))
    }
}
