package app.m0.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The text rules behind a grounded chat answer: citation clean-up and the NOT_IN_FILES sentinel. */
class GroundedTextTest {

    @Test
    fun `citations that point at a real source are kept as written`() {
        val text = "Rent is 20000 [1] and the deposit was 40000 [2]."

        assertEquals(text, GroundedText.cleanCitations(text, sourceCount = 2))
    }

    @Test
    fun `a citation above the source count or below one is removed with its space`() {
        assertEquals(
            "Rent is 20000 [1]. The deposit was paid.",
            GroundedText.cleanCitations("Rent is 20000 [1]. The deposit was paid [5].", sourceCount = 2)
        )
        assertEquals("Rent is 20000.", GroundedText.cleanCitations("Rent is 20000 [0].", sourceCount = 2))
    }

    @Test
    fun `a list of citations becomes one number each and drops the invalid ones`() {
        assertEquals("Both agree [1][2].", GroundedText.cleanCitations("Both agree [1, 2].", sourceCount = 3))
        assertEquals("Both agree [2].", GroundedText.cleanCitations("Both agree [2, 9].", sourceCount = 3))
        assertEquals("Both agree.", GroundedText.cleanCitations("Both agree [8, 9].", sourceCount = 3))
    }

    @Test
    fun `text in brackets that is not a number is left alone`() {
        val text = "See the [Rent] clause [1]."

        assertEquals(text, GroundedText.cleanCitations(text, sourceCount = 1))
    }

    @Test
    fun `the sentinel is found in any case and inside other words`() {
        assertTrue(GroundedText.isNotInFiles("NOT_IN_FILES"))
        assertTrue(GroundedText.isNotInFiles("  not_in_files.\n"))
        assertTrue(GroundedText.isNotInFiles("Answer: NOT_IN_FILES"))
    }

    @Test
    fun `a stopped reply that is only the start of the sentinel counts, a plain No does not`() {
        assertTrue(GroundedText.isNotInFiles("NOT_IN"))
        assertFalse(GroundedText.isNotInFiles("No"))
        assertFalse(GroundedText.isNotInFiles("Not"))
        assertFalse(GroundedText.isNotInFiles("Your rent is 20000 [1]."))
    }

    @Test
    fun `the live bubble hides the sentinel from its first letter and shows a normal answer`() {
        assertTrue(GroundedText.hidesWhileStreaming("N"))
        assertTrue(GroundedText.hidesWhileStreaming("NOT_IN"))
        assertTrue(GroundedText.hidesWhileStreaming("not_in_files"))
        assertTrue(GroundedText.hidesWhileStreaming("NOT_IN_FILES and some more words"))
        assertFalse(GroundedText.hidesWhileStreaming("Your rent"))
        assertFalse(GroundedText.hidesWhileStreaming("Not available in 2024"))
        assertFalse(GroundedText.hidesWhileStreaming(""))
    }

    @Test
    fun `bracketed years and reference numbers are not citations`() {
        val text = "Invoice [12345] was paid in [2024] [1]."

        assertEquals(text, GroundedText.cleanCitations(text, sourceCount = 2))
    }

    @Test
    fun `a prompt that fits is left alone`() {
        val start = GroundedText.PromptFit(factCount = 6, factCharacters = 600)

        val fit = GroundedText.fitToContext(start, contextTokens = 4096, replyTokens = 384, otherCharacters = 300) {
            1500 + it.factCount * (it.factCharacters + 20)
        }

        assertEquals(start, fit)
    }

    @Test
    fun `passages shrink first, then the lowest-ranked are dropped, and the result fits`() {
        val prompt = { f: GroundedText.PromptFit -> 2400 + f.factCount * (f.factCharacters + 20) }

        val fit = GroundedText.fitToContext(
            GroundedText.PromptFit(factCount = 6, factCharacters = 600),
            contextTokens = 2048,
            replyTokens = 384,
            otherCharacters = 1200
        ) { prompt(it) }

        assertTrue(fit.factCount in 1..6)
        assertTrue(fit.factCharacters >= 160)
        assertTrue((prompt(fit) + 1200) / 3 + 384 + 64 <= 2048)
    }

    @Test
    fun `at least one passage is always kept`() {
        val fit = GroundedText.fitToContext(
            GroundedText.PromptFit(factCount = 3, factCharacters = 400),
            contextTokens = 512,
            replyTokens = 384,
            otherCharacters = 5000
        ) { 3000 }

        assertEquals(1, fit.factCount)
        assertEquals(160, fit.factCharacters)
    }

    // ---- which sources the card shows ----

    // The phone run of 2026-11-11: an uncited bare number, six passages, two repeats, three unrelated.
    private val passages = listOf(
        "University One View Student Result. Roll No: 1111222233334 Name: TEST STUDENT",
        "Session : 2025-26 Semesters : 3,4 Result : PASS Marks : 1000/1500",
        "Lab report. Age : 20 Yrs. / MALE",
        "BCS452 Object Oriented Programming Lab 44 A+",
        "On 1/160, sample collected",
        "Diagnostic method"
    )
    private val keys = listOf<Any>("result" to 1, "result" to 2, "img1" to 1, "result" to 2, "img1" to 1, "img2" to 1)

    @Test
    fun `an uncited answer shows only the passage that contains its number`() {
        val attribution = GroundedText.attribute("1111222233334", passages, keys)

        assertEquals(listOf(0), attribution.shown)
        assertEquals("1111222233334", attribution.answer)
    }

    @Test
    fun `cited passages are shown in citation order and repeats of one page collapse to one row`() {
        val attribution = GroundedText.attribute("Marks 1000/1500 [4], result PASS [2], roll [1].", passages, keys)

        // [4] and [2] are both result page 2, so they become row 1; [1] is row 2.
        assertEquals(listOf(3, 0), attribution.shown)
        assertEquals("Marks 1000/1500 [1], result PASS [1], roll [2].", attribution.answer)
    }

    @Test
    fun `two citations that land on one row are written once`() {
        assertEquals("Marks [1].", GroundedText.attribute("Marks [2][4].", passages, keys).answer)
    }

    @Test
    fun `with nothing to go on every passage is kept, one row per page`() {
        val attribution = GroundedText.attribute("", passages, keys)

        assertEquals(listOf(0, 1, 2, 5), attribution.shown)
    }

    @Test
    fun `a snippet starts near the first match, at a word boundary`() {
        val text = "A".repeat(10) + " header line that is long enough to push the value past the lead " +
            "Roll No: 1111222233334 Name"

        val snippet = GroundedText.snippetAround(text, listOf("1111222233334"), maxCharacters = 300)

        assertTrue(snippet, snippet.startsWith("…"))
        assertTrue(snippet, snippet.contains("1111222233334"))
        assertFalse(snippet, snippet.startsWith("…" + text.first()))
        assertEquals(text.take(300), GroundedText.snippetAround(text, listOf("absent"), 300))
    }

    @Test
    fun `evidence tokens are the parts of the answer that carry a digit`() {
        assertEquals(listOf("1111222233334", "1000/1500"), GroundedText.evidenceTokens("Roll 1111222233334 [1], marks 1000/1500."))
        assertEquals(listOf("roll", "number", "result", "aktu"), GroundedText.queryNeedles("What is my roll number in my result? aktu"))
    }
}
