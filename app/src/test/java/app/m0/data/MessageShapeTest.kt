package app.m0.data

import app.m0.core.data.identity.LiveDataDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Both of these were found by driving the real app on 2026-09-04, which is the slow way to find
 * them. They are here so the next one is found in a second.
 */
class MessageShapeTest {

    @Test
    fun `a real sentence containing a bank code is not gibberish`() {
        // The exact message that the app answered "I didn't quite catch that" to: stripping spaces
        // turned "IFSC is HDFC" into a five-consonant run.
        assertFalse(MessageShape.isGibberish("remember my IFSC is HDFC0000123 and my wifi password is blue42tiger"))
        assertFalse(MessageShape.isGibberish("mera GSTIN 27AAPFU0939F1ZV hai"))
        assertFalse(MessageShape.isGibberish("my PAN is ABCDE1234F"))
        assertFalse(MessageShape.isGibberish("kya tum kavita likh sakte ho"))
        assertFalse(MessageShape.isGibberish("what is my SBI bank account number?"))
    }

    @Test
    fun `an actual keyboard smash is still caught`() {
        assertTrue(MessageShape.isGibberish("asdfgh"))
        assertTrue(MessageShape.isGibberish("qwerty zxcvb"))
        assertTrue(MessageShape.isGibberish("aaaa"))
    }

    @Test
    fun `a question in Devanagari or another script is not gibberish`() {
        // Answered "I didn't quite catch that" on the phone, 2026-11-22: no word has a Latin vowel.
        assertFalse(MessageShape.isGibberish("राशन कार्ड में कितने सदस्य हैं?"))
        assertFalse(MessageShape.isGibberish("पिताजी के पत्र में रिया की शादी की तारीख क्या है?"))
        assertFalse(MessageShape.isGibberish("আমার প্যান নম্বর কী"))
        assertFalse(MessageShape.isGibberish("asdfgh राशन"))
    }

    @Test
    fun `a Devanagari question without a question mark is still a question`() {
        assertTrue(MessageShape.isQuestion("राशन कार्ड में कितने सदस्य हैं"))
        assertTrue(MessageShape.isQuestion("मेरा पैन नंबर क्या है"))
        assertFalse(MessageShape.isQuestion("मेरा पैन नंबर ABCDE1234F है"))
    }

    @Test
    fun `one odd word does not condemn a real sentence`() {
        assertFalse(MessageShape.isGibberish("remember the wifi is asdfgh please"))
    }

    @Test
    fun `a live-data-only question is recognised`() {
        listOf(
            "aaj ka mausam kaisa hai",
            "what is the weather today",
            "today's news",
            "bitcoin price",
            "pnr status",
            "ipl score"
        ).forEach { message ->
            val topics = LiveDataDetector.detect(message)
            assertTrue("no topic found in '$message'", topics.isNotEmpty())
            assertTrue("'$message' should be live-only", LiveDataDetector.isOnlyLiveData(message, topics))
        }
    }

    @Test
    fun `a mixed question still needs the model`() {
        // The screenshot that started this. Declining the weather must not discard the essay.
        val message = "tell me todays weather and write a essay on cow"
        val topics = LiveDataDetector.detect(message)
        assertEquals(1, topics.size)
        assertFalse(
            "a request with a second, answerable part must not be short-circuited",
            LiveDataDetector.isOnlyLiveData(message, topics)
        )
    }

    @Test
    fun `ordinary questions trigger no live-data handling at all`() {
        listOf(
            "what is my wifi password",
            "What is the PNR of my flight?",
            "what is my score in physics",
            "how many units of stock do I hold in my demat statement",
            "write a poem about rain",
            "explain kotlin coroutines",
            "remember my meeting is on Thursday"
        ).forEach { message ->
            assertTrue("'$message' should not look live", LiveDataDetector.detect(message).isEmpty())
        }
    }

    @Test
    fun `the answerable half of a mixed request survives on its own`() {
        val remainder = LiveDataDetector.answerableRemainder(
            "tell me todays weather and write a essay on cow"
        )
        assertEquals("write a essay on cow", remainder)
        // Nothing about the weather may reach the model, because telling it to decline does not work.
        assertTrue(LiveDataDetector.detect(remainder!!).isEmpty())
    }

    @Test
    fun `a live-only request has no answerable remainder`() {
        assertEquals(null, LiveDataDetector.answerableRemainder("what is the weather today"))
        assertEquals(null, LiveDataDetector.answerableRemainder("aaj ka mausam kaisa hai"))
    }

    @Test
    fun `only the impossible clause is dropped, the rest is kept in order`() {
        val remainder = LiveDataDetector.answerableRemainder(
            "what is the news today and remind me what a mutex is and write a haiku"
        )
        assertTrue(remainder!!.contains("mutex"))
        assertTrue(remainder.contains("haiku"))
        assertFalse(remainder.contains("news"))
    }

    @Test
    fun `the refusal names the topic and never carries a placeholder`() {
        val topics = LiveDataDetector.detect("what is the weather")
        val sentence = LiveDataDetector.refusalSentence(topics, "M0")
        assertTrue(sentence.contains("weather"))
        assertFalse(sentence.contains("["))
        assertFalse(sentence.contains("<"))
    }
}
