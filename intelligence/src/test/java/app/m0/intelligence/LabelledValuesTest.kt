package app.m0.intelligence

import app.m0.intelligence.engine.LabelledValues
import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LabelledValuesTest {

    private fun chunk(id: Long, doc: Long, text: String, page: Int = 1) =
        RankedChunk(chunkId = id, documentId = doc, documentName = "file$doc.pdf", page = page, text = text, score = 1.0)

    // The phone question of 2026-11-11, with a made-up number.
    private val result = chunk(1, 4, "University One View Student Result\nRoll No : 1111222233334\nName : TEST STUDENT")
    private val lab = chunk(2, 3, "Lab report. Age : 20 Yrs. / MALE. Sample No 55")

    @Test
    fun `the value after the label is copied, with its file and page`() {
        val found = LabelledValues.find("What is my roll number in my result? aktu", listOf(lab, result))

        found as AnswerOutcome.Found
        assertEquals("1111222233334", found.value)
        assertEquals("ROLL NO", found.label)
        assertEquals(4L, found.documentId)
        assertEquals(1, found.page)
        assertTrue(found.confidence < 0.9, "a copied value is not checksum-confirmed")
    }

    @Test
    fun `questions in Hinglish and with no-number words still name the family`() {
        assertEquals("ROLL NO", LabelledValues.familyNameAsked("mera roll no kya hai"))
        assertEquals("ROLL NO", LabelledValues.familyNameAsked("roll नंबर बताओ"))
        assertEquals("PNR", LabelledValues.familyNameAsked("pnr kya tha"))
        assertEquals("POLICY NO", LabelledValues.familyNameAsked("policy number of my car insurance"))
    }

    @Test
    fun `a question that asks for no identifier is left to the normal answer`() {
        assertNull(LabelledValues.familyNameAsked("how did I do in my result"))
        assertNull(LabelledValues.familyNameAsked("what is the insurance policy about"))
        assertNull(LabelledValues.find("summarise my result", listOf(result)))
    }

    @Test
    fun `label spellings and separators found on real documents`() {
        assertEquals(listOf("1111222233334"), LabelledValues.valuesIn("Roll No.: 1111222233334", "ROLL NO"))
        assertEquals(listOf("1111222233334"), LabelledValues.valuesIn("ROLL NUMBER\n1111222233334", "ROLL NO"))
        assertEquals(listOf("AB12/3456"), LabelledValues.valuesIn("Enrolment No - ab12/3456", "ENROLLMENT NO"))
    }

    @Test
    fun `a label without a digit-bearing value, or inside another word, is not a value`() {
        assertEquals(emptyList<String>(), LabelledValues.valuesIn("Roll No Name Father's Name", "ROLL NO"))
        assertEquals(emptyList<String>(), LabelledValues.valuesIn("Payroll no 123456", "ROLL NO"))
        assertNull(LabelledValues.find("roll number", listOf(lab)), "no passage prints the label")
    }

    @Test
    fun `two different values are both shown, the same value twice is one answer`() {
        val other = chunk(3, 9, "Roll No: 9999888877776")
        val again = chunk(4, 4, "Roll No: 1111222233334", page = 2)

        val ambiguous = LabelledValues.find("roll number", listOf(result, other))
        ambiguous as AnswerOutcome.Ambiguous
        assertEquals(listOf("1111222233334", "9999888877776"), ambiguous.candidates.map { it.value })

        assertTrue(LabelledValues.find("roll number", listOf(result, again)) is AnswerOutcome.Found)
    }
}
