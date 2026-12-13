package app.m0.intelligence

import app.m0.intelligence.inference.PrefillStats
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Made-up counts only: the log carries numbers, never prompt text. */
class PrefillStatsTest {

    @Test
    fun `a valid pair is described as reused of total`() {
        assertEquals("prefixReused=250 of 490", PrefillStats.describe(intArrayOf(490, 250)))
        assertEquals("prefixReused=250 of 490", PrefillStats(promptTokens = 490, reusedTokens = 250).describe())
    }

    @Test
    fun `nothing reused is a real answer, not an unknown one`() {
        assertEquals("prefixReused=0 of 12", PrefillStats.describe(intArrayOf(12, 0)))
    }

    @Test
    fun `everything but the last token reused is allowed`() {
        assertEquals("prefixReused=11 of 12", PrefillStats.describe(intArrayOf(12, 11)))
    }

    @Test
    fun `no report from the native side is shown as n-a`() {
        assertEquals(PrefillStats.UNKNOWN, PrefillStats.describe(null))
        assertEquals("prefixReused=n/a", PrefillStats.UNKNOWN)
    }

    @Test
    fun `a pair that cannot be right is dropped rather than logged as a fact`() {
        assertNull(PrefillStats.fromNative(intArrayOf()))
        assertNull(PrefillStats.fromNative(intArrayOf(10)))
        assertNull(PrefillStats.fromNative(intArrayOf(10, 2, 3)))
        assertNull(PrefillStats.fromNative(intArrayOf(0, 0)))
        assertNull(PrefillStats.fromNative(intArrayOf(-5, 0)))
        assertNull(PrefillStats.fromNative(intArrayOf(10, -1)))
        assertNull(PrefillStats.fromNative(intArrayOf(10, 11)))
        assertEquals(PrefillStats.UNKNOWN, PrefillStats.describe(intArrayOf(10, 11)))
    }

    @Test
    fun `a pair read from the native side keeps its two numbers in order`() {
        assertEquals(PrefillStats(490, 250), PrefillStats.fromNative(intArrayOf(490, 250)))
    }
}
