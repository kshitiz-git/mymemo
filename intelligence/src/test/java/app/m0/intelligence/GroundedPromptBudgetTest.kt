package app.m0.intelligence

import app.m0.intelligence.device.RuntimeConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Chat answers cite up to [RuntimeConfig.maxGroundingFacts] numbered passages. These checks keep
 * that many passages, the system prompt and a multi-sentence cited reply inside one context window.
 */
class GroundedPromptBudgetTest {

    // Four characters a token is the usual rule of thumb for English text.
    private fun passageTokens(config: RuntimeConfig) = config.maxGroundingFacts * config.maxFactCharacters / 4

    @Test
    fun `the legacy default leaves room for a multi source cited answer`() {
        val legacy = RuntimeConfig.LEGACY_DEFAULT

        assertEquals(256, legacy.groundedTokenLimit)
        assertEquals(6, legacy.maxGroundingFacts)
        assertEquals(600, legacy.maxFactCharacters)
        assertTrue(passageTokens(legacy) < legacy.contextTokens / 2)
    }

    @Test
    fun `six passages take at most half of the window the policy picks`() {
        val config = selectConfig(phone(12.0, 8.0))

        if (config.contextTokens == 2048) {
            assertTrue(config.maxFactCharacters <= 600, "fact length ${config.maxFactCharacters}")
        }
        assertTrue(passageTokens(config) <= config.contextTokens / 2, "passages ${passageTokens(config)} of ${config.contextTokens}")
        assertTrue(config.groundedTokenLimit >= 128)
    }
}
