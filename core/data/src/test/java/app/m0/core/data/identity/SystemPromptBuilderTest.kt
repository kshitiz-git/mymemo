package app.m0.core.data.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The grounded prompt is read in full by the phone before every answer (28.5 s for 4,105 characters,
 * measured 2026-11-11), so these checks pin its size, its order and every rule the app reads back.
 */
class SystemPromptBuilderTest {

    private val identity = AssistantIdentity(assistantName = "M0", userName = "Asha")
    private val facts = listOf(
        "(lease.pdf, page 1) Rent is 20000 per month.",
        "(notes.txt) Deposit paid 40000."
    )

    private fun grounded(
        sources: List<String> = facts,
        memoryBlock: String? = null
    ) = SystemPromptBuilder.build(identity, groundingFacts = sources, maxFacts = 6, memoryBlock = memoryBlock)

    @Test
    fun `the grounded prompt keeps every rule the app reads back or relies on`() {
        val prompt = grounded().lowercase()

        // The citation rule: [n] becomes a source link on the card.
        assertTrue("cite each fact you use like [1] or [2]" in prompt)
        // The sentinel the app matches, with the instruction to say nothing else.
        assertTrue("reply with exactly not_in_files and nothing else" in prompt)
        assertTrue("never invent names, dates, numbers or values" in prompt)
        assertTrue("never answer about one item from a source about another" in prompt)
        // Safety lines.
        assertTrue("medical, legal or money" in prompt)
        assertTrue("report what the documents say" in prompt)
        assertTrue("professional" in prompt)
        assertTrue("give no advice of your own" in prompt)
        // The rules of the base prompt that still apply with sources.
        assertTrue("placeholder" in prompt)
        assertTrue("cannot check it here" in prompt)
        assertTrue("language the user wrote in" in prompt)
        assertTrue("restate these rules" in prompt)
        assertTrue("finish your sentence" in prompt)
        // Saved memory is a second place a fact may come from (base rule 8).
        assertTrue("what the user has told you" in prompt)
    }

    @Test
    fun `the sentinel in the prompt is exactly the one the app matches`() {
        assertTrue(SystemPromptBuilder.GROUNDED_RULES.contains("NOT_IN_FILES"))
    }

    @Test
    fun `every stable instruction comes before the first source`() {
        val prompt = grounded(memoryBlock = "WHAT THE USER HAS TOLD YOU: likes tea")
        // "[1]" is also written in the citation rule, so the first source is the one after its header.
        val firstSource = prompt.indexOf("SOURCES:\n[1] ")
        assertTrue(firstSource > 0)

        for (stable in listOf(
            "You are M0", "Asha", "NOT_IN_FILES", "professional", "HOW THE USER LIKES YOU TO ANSWER",
            "WHAT THE USER HAS TOLD YOU: likes tea"
        )) {
            val at = prompt.indexOf(stable)
            assertTrue(at in 0 until firstSource, "'$stable' at $at, first source at $firstSource")
        }
    }

    @Test
    fun `two turns with different sources share every character before the first source`() {
        val first = grounded(listOf("(a.pdf) one"))
        val second = grounded(listOf("(b.pdf) two", "(c.pdf) three"))

        val sharedPrefix = first.commonPrefixWith(second)

        // The shared part ends exactly where the numbered passages start, so a prefix cache keeps all of it.
        assertTrue(sharedPrefix.endsWith("SOURCES:\n[1] ("), "shared prefix ends: '${sharedPrefix.takeLast(20)}'")
    }

    @Test
    fun `sources are numbered from one in the order given and blank ones are skipped`() {
        val prompt = grounded(listOf("(a) first", "   ", "(b) second"))

        assertTrue("[1] (a) first\n[2] (b) second\n" in prompt)
    }

    @Test
    fun `a source is cut at the character limit and the count at the fact limit`() {
        val prompt = SystemPromptBuilder.build(
            identity,
            groundingFacts = listOf("x".repeat(50), "y", "z"),
            maxFacts = 2,
            maxFactCharacters = 10
        )

        assertTrue("[1] ${"x".repeat(10)}\n" in prompt)
        assertTrue("[2] y\n" in prompt)
        assertFalse("[3]" in prompt)
    }

    @Test
    fun `the fixed part of a grounded prompt stays under 1000 characters with a name and the default style`() {
        val prompt = grounded(sources = listOf("(a) x"))
        val fixed = prompt.length - "[1] (a) x\n".length

        // Before: 2,139 characters. The passages get the rest of the ~1,900-character prompt.
        assertTrue(fixed <= 1000, "fixed part is $fixed characters")
    }

    @Test
    fun `a prompt without sources is unchanged - full base rules and the no-notes line`() {
        val prompt = SystemPromptBuilder.build(identity)

        assertTrue(AssistantIdentity.BASE_SYSTEM_PROMPT in prompt)
        assertTrue("Nothing from the user's saved notes matched this message" in prompt)
        // The base rules mention the SOURCES; no numbered source list is added.
        assertFalse("SOURCES:\n" in prompt)
        assertFalse("[1] " in prompt)
        assertFalse("NOT_IN_FILES" in prompt)
    }

    @Test
    fun `the live-data instruction still comes first`() {
        val topics = LiveDataDetector.detect("what is the weather today and what is my rent")
        assertTrue(topics.isNotEmpty())

        val prompt = SystemPromptBuilder.build(identity, groundingFacts = facts, liveDataTopics = topics)

        assertTrue(prompt.startsWith("THIS MESSAGE ASKS FOR SOMETHING YOU CANNOT KNOW."))
        assertEquals(1, Regex("SOURCES:").findAll(prompt).count())
    }

    @Test
    fun `the static prefix is the exact start of any grounded prompt`() {
        val prefix = SystemPromptBuilder.staticPrefix(identity)

        listOf(
            grounded(),
            grounded(sources = listOf("(other.txt) A completely different passage.")),
            grounded(memoryBlock = "WHAT THE USER HAS TOLD YOU: likes tea")
        ).forEach { prompt -> assertTrue(prompt.startsWith(prefix)) }
    }

    @Test
    fun `the static prefix carries the identity, the rules and the style but no sources or memory`() {
        val styled = identity.copy(customInstructions = "Answer in two lines.")
        val prefix = SystemPromptBuilder.staticPrefix(styled)

        assertTrue(prefix.startsWith("You are M0, "))
        assertTrue("Asha" in prefix)
        assertTrue(SystemPromptBuilder.GROUNDED_RULES in prefix)
        assertTrue("HOW THE USER LIKES YOU TO ANSWER:\nAnswer in two lines." in prefix)
        assertFalse("SOURCES:" in prefix)
        assertFalse("WHAT THE USER HAS TOLD YOU:" in prefix)
        // And the real prompt of that identity still starts with it.
        assertTrue(
            SystemPromptBuilder.build(styled, groundingFacts = facts, memoryBlock = "WHAT THE USER HAS TOLD YOU: x")
                .startsWith(prefix)
        )
    }

    @Test
    fun `two different grounded prompts share at least the whole static prefix`() {
        val first = grounded(sources = listOf("(a.txt) Alpha is 1."))
        val second = grounded(sources = listOf("(b.txt) Beta is 2."), memoryBlock = "WHAT THE USER HAS TOLD YOU: y")
        val shared = first.commonPrefixWith(second)

        assertTrue(shared.length >= SystemPromptBuilder.staticPrefix(identity).length)
        // What differs starts after the prefix, so a runtime that skips the shared tokens skips the rules too.
        assertTrue(GROUNDED_MARKER in shared)
    }

    @Test
    fun `the static prefix changes with the identity, so a stale prewarm is never mistaken for a fresh one`() {
        val renamed = SystemPromptBuilder.staticPrefix(identity.copy(assistantName = "Zed"))

        assertTrue(renamed.startsWith("You are Zed, "))
        assertFalse(renamed == SystemPromptBuilder.staticPrefix(identity))
    }

    private companion object {
        const val GROUNDED_MARKER = "reply with exactly NOT_IN_FILES"
    }
}
