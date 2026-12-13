package app.m0.core.data.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ForgetTopicMatcherTest {

    private fun matches(topic: String, text: String, subject: String? = null, objectText: String? = null) =
        ForgetTopicMatcher.matches(topic, text, subject, objectText)

    @Test
    fun `a topic word matches the memory text as a whole word, in any letter case`() {
        assertTrue(matches("cricket", "I love watching Cricket on weekends"))
        assertTrue(matches("CRICKET", "cricket scores"))
        assertTrue(matches("tea", "I prefer tea."))
    }

    @Test
    fun `a word inside another word does not match`() {
        assertFalse(matches("cat", "I work on the category tree"))
        assertFalse(matches("tea", "my team is large"))
        assertFalse(matches("art", "start of the plan"))
    }

    @Test
    fun `it matches the object column when the text no longer says it`() {
        assertTrue(matches("raj", "call me R", subject = "user", objectText = "Raj"))
    }

    @Test
    fun `it matches a named subject but never the generic user subject`() {
        assertTrue(matches("rohan", "likes cricket", subject = "Rohan"))
        assertFalse(matches("user", "my name is Kshitiz", subject = "user", objectText = "Kshitiz"))
        assertFalse(matches("USER", "I prefer tea", subject = "user"))
    }

    @Test
    fun `every word of a multi-word topic must be present`() {
        assertTrue(matches("wifi password", "my wifi password is 32010"))
        assertFalse(matches("wifi password", "my wifi is fast"))
        assertTrue(matches("password wifi", "my wifi password is 32010"))
    }

    @Test
    fun `a blank, filler-only or one-letter topic matches nothing`() {
        assertFalse(matches("", "anything at all"))
        assertFalse(matches("   ", "anything at all"))
        assertFalse(matches("the", "the quick brown fox"))
        assertFalse(matches("my the", "my quick brown fox the"))
        assertFalse(matches("x", "x marks the spot"))
        assertFalse(matches("???", "what?"))
    }

    @Test
    fun `punctuation around the topic does not matter and an apostrophe ends a word`() {
        assertTrue(matches("  cricket!! ", "I like cricket, football."))
        assertTrue(matches("rohan's", "meeting at rohan's place"))
        assertTrue(matches("rohan", "meeting at Rohan's place"))
        assertFalse(matches("rohan", "meeting at Rohana's place"))
    }

    @Test
    fun `topic words drop fillers and duplicates`() {
        assertEquals(listOf("wifi", "password"), ForgetTopicMatcher.topicWords("my WiFi password wifi"))
        assertEquals(emptyList<String>(), ForgetTopicMatcher.topicWords("the of my"))
    }

    @Test
    fun `non-latin words match whole too`() {
        assertTrue(matches("चाय", "मुझे चाय पसंद है"))
        assertFalse(matches("चा", "मुझे चाय पसंद है"))
    }
}
