package app.m0.core.data.memory

import app.m0.core.domain.model.ChatProvenance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.assertNotNull

class ChatProvenanceMapperTest {

    private val sent = Instant.parse("2026-03-12T10:00:00Z").toEpochMilli()
    private val saved = Instant.parse("2026-03-13T08:30:00Z").toEpochMilli()

    private fun provenance(
        sourceKind: String? = "chat",
        messageId: Long? = 7,
        chatId: Long? = 3,
        chatDeletedAt: Long? = null,
        text: String? = "remember my wifi password is hunter2",
        messageCreatedAt: Long? = sent,
        memoryCreatedAt: Long = saved
    ): ChatProvenance? = chatProvenanceOf(
        sourceKind = sourceKind,
        messageId = messageId,
        chatId = chatId,
        chatDeletedAt = chatDeletedAt,
        messageText = text,
        messageCreatedAt = messageCreatedAt,
        memoryCreatedAt = memoryCreatedAt,
        zone = ZoneOffset.UTC,
        locale = Locale.ENGLISH
    )

    // ---- excerpt ---------------------------------------------------------------------------------

    @Test
    fun `a short message is its own excerpt`() {
        assertEquals("remember my GST number", chatExcerpt("remember my GST number"))
    }

    @Test
    fun `whitespace runs collapse so a pasted block reads on one line`() {
        assertEquals("remember a b c", chatExcerpt("  remember\n\n a\t b   c \n"))
    }

    @Test
    fun `nothing to show is an empty excerpt`() {
        assertEquals("", chatExcerpt(null))
        assertEquals("", chatExcerpt("   \n\t "))
    }

    @Test
    fun `a message of exactly 120 characters is kept whole`() {
        val text = "a".repeat(120)
        assertEquals(text, chatExcerpt(text))
    }

    @Test
    fun `a longer message is cut to 120 characters with an ellipsis`() {
        val excerpt = chatExcerpt("word ".repeat(60))
        assertTrue(excerpt.length <= CHAT_EXCERPT_MAX_CHARS)
        assertTrue(excerpt.endsWith("…"))
        assertFalse(excerpt.contains("  "))
        assertEquals("hello wor…", chatExcerpt("hello world foo", maxChars = 10))
    }

    @Test
    fun `a cut that lands after a space does not leave the space before the ellipsis`() {
        assertEquals("abcd…", chatExcerpt("abcd efghij", maxChars = 6))
    }

    @Test
    fun `a cut never splits an emoji into a lone surrogate`() {
        // 118 letters, then a two-char emoji straddling the cut at index 119.
        val text = "a".repeat(118) + "😀" + "tail"
        val excerpt = chatExcerpt(text)
        assertTrue(excerpt.length <= CHAT_EXCERPT_MAX_CHARS)
        assertEquals("a".repeat(118) + "…", excerpt)
        assertFalse(excerpt.any { it.isSurrogate() })
    }

    // ---- provenance ------------------------------------------------------------------------------

    @Test
    fun `a typed or document memory has no chat provenance`() {
        assertNull(provenance(sourceKind = "manual", messageId = null, chatId = null, text = null, messageCreatedAt = null))
        assertNull(provenance(sourceKind = null, messageId = null, chatId = null, text = null, messageCreatedAt = null))
    }

    @Test
    fun `a memory from a live chat carries the chat id, message id, excerpt and send date`() {
        val chat = assertNotNull(provenance())
        assertEquals("chat_3", chat.sessionId)
        assertEquals("message_7", chat.messageId)
        assertEquals("remember my wifi password is hunter2", chat.excerpt)
        assertEquals("12 Mar 2026", chat.dateFormatted)
        assertTrue(chat.isChatAvailable)
    }

    @Test
    fun `the excerpt of a long message is capped`() {
        val chat = assertNotNull(provenance(text = "x".repeat(500)))
        assertEquals(CHAT_EXCERPT_MAX_CHARS, chat.excerpt.length)
    }

    @Test
    fun `a chat marked deleted keeps its excerpt but cannot be opened`() {
        val chat = assertNotNull(provenance(chatDeletedAt = 99L))
        assertNull(chat.sessionId)
        assertEquals("message_7", chat.messageId)
        assertEquals("remember my wifi password is hunter2", chat.excerpt)
        assertFalse(chat.isChatAvailable)
    }

    @Test
    fun `a chat deleted with its memories kept leaves only the memory date`() {
        // memories.message_id was set to NULL by the delete cascade; source_kind still says chat.
        val chat = assertNotNull(provenance(messageId = null, chatId = null, text = null, messageCreatedAt = null))
        assertNull(chat.sessionId)
        assertNull(chat.messageId)
        assertEquals("", chat.excerpt)
        assertEquals("13 Mar 2026", chat.dateFormatted)
        assertFalse(chat.isChatAvailable)
    }

    @Test
    fun `an unknown date is blank, not 1 Jan 1970`() {
        val chat = assertNotNull(provenance(messageCreatedAt = 0L, memoryCreatedAt = 0L))
        assertEquals("", chat.dateFormatted)
    }
}
