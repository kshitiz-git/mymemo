package app.m0.feature.chat

import app.m0.core.design.component.THINKING_DOTS_AFTER_MS
import app.m0.core.design.component.THINKING_LABEL_AFTER_MS
import app.m0.core.design.component.ThinkingStage
import app.m0.core.design.component.thinkingDotAlpha
import app.m0.core.design.component.thinkingStageAt
import app.m0.core.domain.model.AnswerPayload
import app.m0.core.domain.model.ChatMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatLogicTest {

    private fun user(id: String, text: String) =
        ChatMessage(id = id, sessionId = "s", isUser = true, timestampFormatted = "", userText = text)

    private fun answer(id: String, payload: AnswerPayload) =
        ChatMessage(id = id, sessionId = "s", isUser = false, timestampFormatted = "", answerPayload = payload)

    @Test
    fun `retry asks the question closest before the failed answer`() {
        val messages = listOf(
            user("1", "mera gst kya hai"),
            answer("2", AnswerPayload.Conversation("ok")),
            user("3", "what is my pan"),
            answer("4", AnswerPayload.Error())
        )
        assertEquals("what is my pan", failedQuestionFor(messages, "4"))
    }

    @Test
    fun `retry has nothing to ask when the message is unknown or came first`() {
        val messages = listOf(answer("1", AnswerPayload.Error()), user("2", "hi"))
        assertNull(failedQuestionFor(messages, "1"))
        assertNull(failedQuestionFor(messages, "missing"))
    }

    @Test
    fun `retry ignores blank user turns`() {
        val messages = listOf(user("1", "  "), answer("2", AnswerPayload.Error()))
        assertNull(failedQuestionFor(messages, "2"))
    }

    @Test
    fun `thinking shows nothing for a fast answer, dots after 150 ms, the words after 800 ms`() {
        assertEquals(ThinkingStage.Hidden, thinkingStageAt(0))
        assertEquals(ThinkingStage.Hidden, thinkingStageAt(THINKING_DOTS_AFTER_MS - 1))
        assertEquals(ThinkingStage.Dots, thinkingStageAt(THINKING_DOTS_AFTER_MS))
        assertEquals(ThinkingStage.Dots, thinkingStageAt(THINKING_LABEL_AFTER_MS - 1))
        assertEquals(ThinkingStage.DotsWithLabel, thinkingStageAt(THINKING_LABEL_AFTER_MS))
        assertEquals(800L, THINKING_LABEL_AFTER_MS)
    }

    @Test
    fun `the thinking dots pulse in a 6-step wave, each dot one step behind`() {
        // Dot 0 runs dim to bright to dim over 6 steps (1.2 s at 200 ms a step).
        assertEquals(listOf(0.25f, 0.5f, 0.75f, 1f, 0.75f, 0.5f), (0..5).map { thinkingDotAlpha(it, 0) })
        // Each later dot is the same wave one step later, and the wave repeats.
        assertEquals(thinkingDotAlpha(3, 0), thinkingDotAlpha(4, 1))
        assertEquals(thinkingDotAlpha(3, 0), thinkingDotAlpha(5, 2))
        assertEquals(thinkingDotAlpha(1, 0), thinkingDotAlpha(7, 0))
        assertEquals(0.25f, thinkingDotAlpha(0, 0))
        assertEquals(0.5f, thinkingDotAlpha(0, 1))
    }

    @Test
    fun `a stream that is only the start of NOT_IN_FILES is hidden`() {
        assertTrue(isSentinelPrefix("N"))
        assertTrue(isSentinelPrefix("NOT_IN"))
        assertTrue(isSentinelPrefix(" NOT_IN_FILES\n"))
        assertFalse(isSentinelPrefix(""))
        assertFalse(isSentinelPrefix("   "))
        assertFalse(isSentinelPrefix("Note that the invoice"))
        assertFalse(isSentinelPrefix("NOT_IN_FILES because"))
    }
}
