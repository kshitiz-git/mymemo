package app.m0.core.data.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The 2026-11-27 rename to MyMemo and the switch to English-only answers. */
class IdentityMigrationTest {

    @Test
    fun `an identity saved with the old default name loads as MyMemo`() {
        val migrated = migrateLegacy(AssistantIdentity(assistantName = "M0", updatedAt = 1L))
        assertEquals("MyMemo", migrated.assistantName)
    }

    @Test
    fun `a name the user chose is kept`() {
        val migrated = migrateLegacy(AssistantIdentity(assistantName = "Zed", updatedAt = 1L))
        assertEquals("Zed", migrated.assistantName)
    }

    @Test
    fun `the retired Hinglish preset loads as the default instructions`() {
        val stored = AssistantIdentity(customInstructions = AssistantIdentity.LEGACY_PRESET_HINGLISH, updatedAt = 1L)
        assertEquals(AssistantIdentity.DEFAULT_INSTRUCTIONS, migrateLegacy(stored).customInstructions)
    }

    @Test
    fun `instructions the user wrote are kept`() {
        val stored = AssistantIdentity(customInstructions = "Answer like a pirate.", updatedAt = 1L)
        assertEquals("Answer like a pirate.", migrateLegacy(stored).customInstructions)
    }

    @Test
    fun `a current identity is returned unchanged`() {
        val current = AssistantIdentity(updatedAt = 1L)
        assertEquals(current, migrateLegacy(current))
    }

    @Test
    fun `answers are English only and no Hinglish preset is offered`() {
        assertTrue(AssistantIdentity.BASE_SYSTEM_PROMPT.contains("Always reply in English"))
        assertFalse(AssistantIdentity.BASE_SYSTEM_PROMPT.contains("Hinglish gets Hinglish"))
        assertFalse(AssistantIdentity.PRESETS.containsKey("Hinglish"))
        assertFalse(AssistantIdentity.PRESETS.containsValue(AssistantIdentity.LEGACY_PRESET_HINGLISH))
    }
}
