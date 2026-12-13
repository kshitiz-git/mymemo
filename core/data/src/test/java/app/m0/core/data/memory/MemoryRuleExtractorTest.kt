package app.m0.core.data.memory

import app.m0.core.domain.model.MemoryType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MemoryRuleExtractorTest {

    private fun fact(message: String): RuleMemory {
        val result = MemoryRuleExtractor.extract(message)
        assertNotNull(result, "expected a rule to match: $message")
        return result!!
    }

    private fun assertNoMatch(vararg messages: String) {
        messages.forEach { message ->
            assertNull(MemoryRuleExtractor.extract(message), "must not match: $message")
        }
    }

    // ---- identity -------------------------------------------------------------------------------

    @Test
    fun `my name is X is an identity fact about the user`() {
        val found = fact("my name is Kshitiz")
        assertEquals(MemoryType.Identity, found.type)
        assertEquals("user", found.subject)
        assertEquals("name", found.predicate)
        assertEquals("Kshitiz", found.objectText)
        assertEquals("my name is Kshitiz", found.text)
    }

    @Test
    fun `identity keeps a full name, ignores a greeting and trailing punctuation, and accepts the contraction`() {
        assertEquals("Kshitiz Kumar", fact("Hi, my name is Kshitiz Kumar.").objectText)
        assertEquals("ravi", fact("MY NAME IS ravi!").objectText)
        assertEquals("Asha", fact("my name's Asha").objectText)
    }

    @Test
    fun `hinglish identity forms match`() {
        assertEquals("Kshitiz", fact("mera naam Kshitiz hai").objectText)
        assertEquals("Ravi Shah", fact("Mera naam Ravi Shah hai.").objectText)
        assertEquals("Asha", fact("mera name Asha h").objectText)
    }

    @Test
    fun `a denied or vague name never matches`() {
        assertNoMatch(
            "my name is not Raj",
            "my name is not what you think",
            "my name is on the list",
            "my name is Kshitiz and I like tea",
            "my name is Kshitiz but call me K",
            "my name is",
            "my name is 12345",
            "mera naam nahi hai",
            "mera naam hai Kshitiz"
        )
    }

    // ---- project --------------------------------------------------------------------------------

    @Test
    fun `work and build statements are project facts`() {
        listOf(
            "I work on M0" to "M0",
            "I'm working on the M0 Android app" to "the M0 Android app",
            "I am working on a personal memory layer" to "a personal memory layer",
            "I'm building a CRM for small shops." to "a CRM for small shops",
            "i am building M0" to "M0"
        ).forEach { (message, expected) ->
            val found = fact(message)
            assertEquals(MemoryType.Project, found.type, message)
            assertEquals("user", found.subject)
            assertEquals("works_on", found.predicate)
            assertEquals(expected, found.objectText, message)
        }
    }

    @Test
    fun `hinglish project forms match`() {
        assertEquals("M0", fact("main M0 pe kaam kar raha hoon").objectText)
        assertEquals("ek naya app", fact("mai ek naya app par kaam kar rahi hu").objectText)
        assertEquals("M0", fact("main M0 bana raha hoon").objectText)
    }

    @Test
    fun `schedules, vague targets and second clauses are not projects`() {
        assertNoMatch(
            "I work on weekends",
            "I work on Saturdays",
            "I'm working on it",
            "I'm working on this",
            "I work on something",
            "I'm building a house tomorrow",
            "I work on M0 and I prefer tea",
            "I'm building M0 because it is fun",
            "I don't work on M0",
            "I'm not building M0",
            "if I work on M0 I will ship",
            "when I work on M0"
        )
    }

    // ---- preference -----------------------------------------------------------------------------

    @Test
    fun `prefer, dislike and avoid statements are preference facts`() {
        listOf(
            Triple("I prefer short answers", "prefers", "short answers"),
            Triple("i prefer dark mode.", "prefers", "dark mode"),
            Triple("I don't like long replies", "dislikes", "long replies"),
            Triple("I do not like emojis", "dislikes", "emojis"),
            Triple("I dislike formal language", "dislikes", "formal language"),
            Triple("don't use emojis", "avoids", "use emojis"),
            Triple("Please don't explain too much", "avoids", "explain too much"),
            Triple("never repeat the question", "avoids", "repeat the question"),
            Triple("don't be verbose", "avoids", "be verbose")
        ).forEach { (message, predicate, expected) ->
            val found = fact(message)
            assertEquals(MemoryType.Preference, found.type, message)
            assertEquals("user", found.subject)
            assertEquals(predicate, found.predicate, message)
            assertEquals(expected, found.objectText, message)
        }
    }

    @Test
    fun `hinglish preference forms match`() {
        val likes = fact("mujhe chai pasand hai")
        assertEquals("prefers", likes.predicate)
        assertEquals("chai", likes.objectText)
        assertEquals("prefers", fact("mujhe short answers pasand hain").predicate)

        val dislikes = fact("mujhe lambe jawab pasand nahi hai")
        assertEquals("dislikes", dislikes.predicate)
        assertEquals("lambe jawab", dislikes.objectText)
        assertEquals("dislikes", fact("mujhe emojis nahi pasand").predicate)
    }

    @Test
    fun `reminders, idioms and second clauses are not preferences`() {
        assertNoMatch(
            "don't forget to buy milk",
            "don't worry about it",
            "don't know",
            "don't call me tomorrow",
            "don't ask me again",
            "I don't like it",
            "I don't like it when you repeat",
            "I don't like how you answer",
            "I prefer not to say",
            "I prefer tea but coffee is fine",
            "I prefer tea today",
            "I dislike this",
            "mujhe ye pasand hai",
            "mujhe bahut pasand hai",
            "mujhe chai pasand hai aur coffee bhi"
        )
    }

    // ---- never a question, never noise ----------------------------------------------------------

    @Test
    fun `questions never match, even in a known shape`() {
        assertNoMatch(
            "what is my name?",
            "my name is Kshitiz?",
            "do I prefer short answers?",
            "do you know that I work on M0",
            "does mera naam Kshitiz hai",
            "is my name Kshitiz",
            "what do I prefer",
            "kya mera naam Kshitiz hai",
            "kya mujhe chai pasand hai",
            "mera naam kya hai",
            "mera name kaun sa hai",
            "मेरा नाम क्या है",
            "mujhe kya pasand hai",
            "can you remember I prefer short answers",
            "how do I work on M0"
        )
    }

    @Test
    fun `ordinary chat, commands and long or multi-line text never match`() {
        assertNoMatch(
            "",
            "   ",
            "hi",
            "hello there",
            "I am tired",
            "I like tea",
            "remember my wifi pass is 32010",
            "my wifi pass is 32010",
            "mera GST number 29ABCDE1234F1Z5 hai",
            "my name is Kshitiz\nI work on M0",
            "I prefer " + "very long ".repeat(30)
        )
    }

    @Test
    fun `a leading greeting is ignored but a question after it still fails`() {
        assertEquals("Ravi", fact("hello my name is Ravi").objectText)
        assertNoMatch("hello what is my name")
    }
}
