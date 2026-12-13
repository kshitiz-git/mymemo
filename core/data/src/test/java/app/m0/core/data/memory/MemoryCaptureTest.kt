package app.m0.core.data.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MemoryCaptureTest {

    /** A stand-in for the chat's own "remember ..." matcher. */
    private val explicit: (String) -> String? = { message ->
        message.removePrefix("remember ").takeIf { it != message }
    }

    /** A stand-in for the chat's sentence-shape matcher: any line that mentions a wifi password. */
    private val sentenceShape: (String) -> String? = { message -> message.takeIf { "wifi" in it } }

    private fun decide(message: String, learn: Boolean) =
        MemoryCapture.decide(message, learn, explicit, sentenceShape)

    @Test
    fun `a remember command is saved whether or not learning is on`() {
        assertEquals(MemoryCapture.Explicit("my wifi is 1"), decide("remember my wifi is 1", learn = true))
        assertEquals(MemoryCapture.Explicit("my wifi is 1"), decide("remember my wifi is 1", learn = false))
        // Even a sentence a rule would learn is a command first, so it is shown as a Saved card.
        assertEquals(MemoryCapture.Explicit("my name is Ravi"), decide("remember my name is Ravi", learn = false))
        assertEquals(MemoryCapture.Explicit("my name is Ravi"), decide("remember my name is Ravi", learn = true))
    }

    @Test
    fun `learning off stops both the rules and the sentence-shape save`() {
        assertEquals(MemoryCapture.None, decide("my name is Ravi", learn = false))
        assertEquals(MemoryCapture.None, decide("I prefer short answers", learn = false))
        assertEquals(MemoryCapture.None, decide("my wifi pass is 32010", learn = false))
    }

    @Test
    fun `learning on lets a rule win, then the sentence shape, then nothing`() {
        val learned = decide("my name is Ravi", learn = true)
        assertTrue(learned is MemoryCapture.Learned)
        assertEquals("Ravi", (learned as MemoryCapture.Learned).fact.objectText)

        assertEquals(MemoryCapture.SentenceShape("my wifi pass is 32010"), decide("my wifi pass is 32010", learn = true))
        assertEquals(MemoryCapture.None, decide("good morning", learn = true))
    }

    @Test
    fun `a question is never captured by a rule`() {
        assertEquals(MemoryCapture.None, decide("what is my name?", learn = true))
        assertEquals(MemoryCapture.None, decide("do I prefer short answers?", learn = true))
    }

    @Test
    fun `a message is captured at most once`() {
        // A rule shape that the sentence-shape matcher would also take: the rule wins, no second save.
        val both: (String) -> String? = { it }
        val result = MemoryCapture.decide("my name is Ravi", true, { null }, both)
        assertTrue(result is MemoryCapture.Learned)
    }
}
