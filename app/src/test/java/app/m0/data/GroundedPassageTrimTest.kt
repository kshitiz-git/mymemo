package app.m0.data

import app.m0.core.data.identity.AssistantIdentity
import app.m0.core.data.identity.SystemPromptBuilder
import app.m0.intelligence.model.RankedChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone reads the whole system prompt before it writes a word: 1,344 tokens took 28.5 s on the
 * OnePlus Nord CE4 (2026-11-11). These checks keep a grounded prompt near 600 tokens, about 1,900
 * characters, without losing the passage that holds the answer. All text here is made up.
 */
class GroundedPassageTrimTest {

    // ---- the acceptance case: five passages of about 600 characters ----

    /** About 600 characters of statement lines; [extra] is inserted as one more line in the middle. */
    private fun passage(seed: Int, extra: String): String {
        val lines = (1..8).map { "Entry $seed-$it: monthly household purchase, ref ${seed}00$it, amount ${seed * 100 + it}.00, paid" }
        return (lines.take(4) + extra + lines.drop(4)).joinToString("\n")
    }

    private val chunks = listOf(
        RankedChunk(1, 10, "statement_march.pdf", 1, passage(1, "Name of the shop: Corner Store"), 0.03),
        RankedChunk(2, 10, "statement_march.pdf", 2, passage(2, "Name of the branch: Central"), 0.03),
        RankedChunk(3, 20, "profile_notes.txt", null, passage(3, "Account holder name: Asha Verma"), 0.02),
        RankedChunk(4, 30, "statement_april.pdf", 1, passage(4, "Name of the shop: Mill Road Store"), 0.02),
        RankedChunk(5, 30, "statement_april.pdf", 2, passage(5, "Name of the branch: East"), 0.02)
    )
    private val identity = AssistantIdentity(userName = "Asha")

    private fun systemPromptFor(question: String, passages: List<RankedChunk>): String {
        val facts = GroundedText.passageFacts(passages, question, factCharacters = 900)
        return SystemPromptBuilder.build(identity, groundingFacts = facts, maxFacts = passages.size, maxFactCharacters = 900)
    }

    @Test
    fun `the fixture really is five passages of about 600 characters`() {
        chunks.forEach { assertTrue("passage length ${it.text.length}", it.text.length in 560..660) }
    }

    @Test
    fun `a grounded system prompt from five 600-character passages is at most 2200 characters`() {
        val prompt = systemPromptFor("what is my name", chunks)

        // Before the prompt diet: 5,154 characters (2,139 fixed + five whole passages), this fixture.
        // The diet cut it to 1,900 with a 750-character passage budget; the budget is 1,500 since
        // 2026-11-22 it is 1,000 (one passage was too little to answer from), so the bound is the
        // fixed part plus that budget and the headings.
        assertTrue("prompt is ${prompt.length} characters", prompt.length <= 2200)
    }

    @Test
    fun `the passage that holds the answer survives trimming with the line that answers`() {
        val facts = GroundedText.passageFacts(chunks, "what is my name", factCharacters = 900)

        assertEquals(chunks.size, facts.size)
        assertTrue(facts[2].contains("Account holder name: Asha Verma"))
        // Passage n of the prompt is chunk n - 1: the heading names the right file.
        assertTrue(facts[2].startsWith("(profile_notes.txt) "))
        assertTrue(facts[1].startsWith("(statement_march.pdf, page 2) "))
    }

    @Test
    fun `the answer is still in the prompt that is sent to the model`() {
        val prompt = systemPromptFor("what is my name", chunks)

        assertTrue(prompt.contains("[3] (profile_notes.txt) "))
        assertTrue(prompt.contains("Account holder name: Asha Verma"))
    }

    @Test
    fun `fewer passages get a larger share of the same budget`() {
        val one = GroundedText.passageFacts(chunks.take(1), "what is my name", factCharacters = 900).single()
        val five = GroundedText.passageFacts(chunks, "what is my name", factCharacters = 900).first()

        assertTrue(one.length > five.length)
        assertEquals(200, GroundedText.passageCap(count = 5, factCharacters = 900))
        assertEquals(900, GroundedText.passageCap(count = 1, factCharacters = 900))
        // A small context window caps a passage lower still, and many passages never go below the floor.
        assertEquals(400, GroundedText.passageCap(count = 1, factCharacters = 400))
        assertEquals(120, GroundedText.passageCap(count = 20, factCharacters = 900))
    }

    @Test
    fun `a long file name is shortened in the heading`() {
        val name = "Screenshot_2025-10-14-13-22-45-123_com.example.app.jpg"
        val long = RankedChunk(1, 1, name, 3, "Name: Asha", 0.03)

        val fact = GroundedText.passageFacts(listOf(long), "what is my name", 900).single()

        assertTrue(fact.startsWith("(" + name.take(GroundedText.MAX_NAME_CHARACTERS) + ", page 3) Name: Asha"))
    }

    // ---- trimPassage ----

    private val lines = (1..12).joinToString("\n") { "Line $it of the sheet with plain unrelated words" }

    private fun withLine(index: Int, line: String) =
        lines.lines().mapIndexed { i, l -> if (i == index) line else l }.joinToString("\n")

    @Test
    fun `a passage already inside the cap is returned whole`() {
        assertEquals("Name: Asha\nCity: Pune", GroundedText.trimPassage("  Name: Asha\nCity: Pune \n", listOf("name"), 100))
    }

    @Test
    fun `only the matching line and one neighbour each side are kept`() {
        val text = withLine(6, "Full name: Asha Verma")

        val trimmed = GroundedText.trimPassage(text, listOf("name"), 150)

        assertEquals(
            "Line 6 of the sheet with plain unrelated words\n" +
                "Full name: Asha Verma\n" +
                "Line 8 of the sheet with plain unrelated words",
            trimmed
        )
    }

    @Test
    fun `two separate matches are joined with a gap marker`() {
        val text = withLine(1, "Rent: 20000").lines().toMutableList().also { it[9] = "Rent due on the 5th" }.joinToString("\n")

        val trimmed = GroundedText.trimPassage(text, listOf("rent"), 400)

        assertTrue(trimmed.contains("Rent: 20000"))
        assertTrue(trimmed.contains("Rent due on the 5th"))
        assertTrue(trimmed.contains(" … "))
        assertFalse(trimmed.contains("Line 5 of the sheet"))
    }

    @Test
    fun `nothing matching falls back to the head of the passage`() {
        val trimmed = GroundedText.trimPassage(lines, listOf("passport"), 100)

        assertTrue(trimmed.startsWith("Line 1 of the sheet"))
        assertTrue(trimmed.length <= 100)
        assertFalse(trimmed.contains("Line 12"))
    }

    @Test
    fun `a question with no usable word falls back to the head`() {
        val trimmed = GroundedText.trimPassage(lines, emptyList(), 100)

        assertTrue(trimmed.startsWith("Line 1 of the sheet"))
        assertTrue(trimmed.length <= 100)
    }

    @Test
    fun `the result never exceeds the cap and the match survives a small cap`() {
        val text = withLine(8, "Account holder name: Asha Verma")

        val trimmed = GroundedText.trimPassage(text, listOf("name"), 40)

        assertTrue(trimmed.length <= 40)
        assertTrue(trimmed.contains("name: Asha"))
    }

    @Test
    fun `when only one match fits, the line with more question words wins`() {
        val text = withLine(2, "Rent is paid monthly").lines().toMutableList()
            .also { it[9] = "Rent deposit amount: 40000" }.joinToString("\n")

        val trimmed = GroundedText.trimPassage(text, listOf("rent", "deposit", "amount"), 40)

        assertTrue(trimmed.contains("Rent deposit amount: 40000"))
    }

    @Test
    fun `one long paragraph is cut by sentence, not at the start`() {
        val sentences = (1..14).map { "Sentence number $it talks about nothing in particular here." }
        val paragraph = sentences.take(9).joinToString(" ") + " The tenant name is Asha Verma. " + sentences.drop(9).joinToString(" ")

        val trimmed = GroundedText.trimPassage(paragraph, listOf("name"), 150)

        assertTrue(trimmed.contains("The tenant name is Asha Verma."))
        assertTrue(trimmed.length <= 150)
        assertFalse(trimmed.contains("Sentence number 1 "))
    }

    @Test
    fun `a single matching line longer than the cap is windowed around the match`() {
        val long = "x ".repeat(200) + "the name is Asha Verma " + "y ".repeat(200)

        val trimmed = GroundedText.trimPassage(long, listOf("name"), 100)

        assertTrue(trimmed.length <= 100)
        assertTrue(trimmed.contains("name is Asha"))
    }

    @Test
    fun `matching is on word starts and ignores case, so pan does not match company`() {
        val text = withLine(5, "Company registration: 12345").lines().toMutableList()
            .also { it[9] = "PAN: ABCDE1234F" }.joinToString("\n")

        val trimmed = GroundedText.trimPassage(text, listOf("pan"), 100)

        assertTrue(trimmed.contains("PAN: ABCDE1234F"))
        assertFalse(trimmed.contains("Company registration"))
    }

    @Test
    fun `a two-letter word matches only as a whole word`() {
        val text = withLine(3, "Roll No: 4455").lines().toMutableList()
            .also { it[9] = "Normal course load" }.joinToString("\n")

        val trimmed = GroundedText.trimPassage(text, listOf("roll", "no"), 100)

        assertTrue(trimmed.contains("Roll No: 4455"))
        assertFalse(trimmed.contains("Normal course load"))
    }

    @Test
    fun `a plural question word matches the singular in the passage`() {
        val text = withLine(5, "Account No: 998877")

        val trimmed = GroundedText.trimPassage(text, listOf("accounts"), 120)

        assertTrue(trimmed.contains("Account No: 998877"))
    }

    // ---- questionTerms ----

    @Test
    fun `question filler is dropped and short identifiers are kept`() {
        assertEquals(listOf("name"), GroundedText.questionTerms("what is my name"))
        assertEquals(listOf("pan"), GroundedText.questionTerms("What is my PAN?"))
        assertEquals(listOf("roll", "no"), GroundedText.questionTerms("what is my roll no"))
        assertEquals(listOf("naam"), GroundedText.questionTerms("mera naam kya hai"))
        assertEquals(listOf("rent", "due", "date"), GroundedText.questionTerms("when is the rent due date"))
    }

    @Test
    fun `a question of only filler has no terms`() {
        assertTrue(GroundedText.questionTerms("what is it").isEmpty())
    }

    @Test
    fun `a Devanagari question keeps its content word`() {
        // "mera naam kya hai" in Devanagari; only "naam" (name) is a content word.
        val terms = GroundedText.questionTerms("मेरा नाम क्या है")

        assertEquals(listOf("नाम"), terms)
    }
}
