package app.m0.intelligence

import app.m0.intelligence.engine.LabelledValues
import app.m0.intelligence.engine.QuestionQualifiers
import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Made-up files of the phone run of 2026-11-22, where the wrong one of two same-kind files won. */
class QuestionQualifiersTest {

    private fun chunk(id: Long, name: String, text: String) =
        RankedChunk(chunkId = id, documentId = id, documentName = name, page = 1, text = text, score = 1.0 / id)

    private val augSlip = chunk(1, "Salary_Slip_Aug2026.pdf", "Pay slip for the month of August 2026. Net Pay Rs. 96,770.00")
    private val sepSlip = chunk(2, "Salary_Slip_Sep2026.pdf", "Pay slip for the month of September 2026. Net Pay Rs. 1,08,270.00")

    @Test
    fun `months and kinds are read in English, Hinglish and Hindi`() {
        assertEquals(setOf(9), QuestionQualifiers.of("september ki salary slip mein net pay kitni hai").months)
        val bill = QuestionQualifiers.of("august ka bijli bill kitna tha")
        assertEquals(setOf(8), bill.months)
        assertEquals(setOf("electricity"), bill.kinds)
        assertEquals(setOf(9), QuestionQualifiers.of("सितंबर की सैलरी स्लिप").months)
        assertEquals(setOf("life"), QuestionQualifiers.of("What is the policy number of my life insurance?").kinds)
    }

    @Test
    fun `the file the question names by month goes first`() {
        val ordered = QuestionQualifiers.preferNamed(listOf(augSlip, sepSlip), "september ki salary slip mein net pay kitni hai")
        assertEquals(listOf(2L, 1L), ordered.map { it.chunkId })
    }

    @Test
    fun `the file name beats a month printed in another file's text`() {
        // A July bill prints its August due date; only the August bill is named "Aug".
        val july = chunk(1, "MSEDCL_Bill_Jul2026.pdf", "Bill month JUL-2026. Due date 05-AUG-2026. Amount 3,912")
        val august = chunk(2, "MSEDCL_Bill_Aug2026.pdf", "Bill month 2026-08. Amount 4,938")
        val ordered = QuestionQualifiers.preferNamed(listOf(july, august), "august ka bijli bill kitna tha")
        assertEquals(listOf(2L, 1L), ordered.map { it.chunkId })
    }

    @Test
    fun `nothing moves when the question names no month or kind`() {
        val ordered = QuestionQualifiers.preferNamed(listOf(augSlip, sepSlip), "what is my net pay")
        assertEquals(listOf(1L, 2L), ordered.map { it.chunkId })
    }

    private val health = chunk(1, "Health_Insurance_Policy.pdf", "Star Health Family Floater. Policy No: BKH/2026/0457812")
    private val car = chunk(2, "Car_Insurance_Policy.pdf", "Private Car Package Policy. Policy No: PMI/MH12/2026/778341")

    @Test
    fun `an identifier for a kind no file names is not copied from other kinds`() {
        assertNull(LabelledValues.find("What is the policy number of my life insurance?", listOf(health, car)))
    }

    @Test
    fun `an identifier for a named kind comes only from that kind's file`() {
        val found = LabelledValues.find("What is my car insurance policy number?", listOf(health, car))
        found as AnswerOutcome.Found
        assertEquals("PMI/MH12/2026/778341", found.value)
    }

    @Test
    fun `a Hinglish kind word matches the English words a bill uses`() {
        val bill = chunk(3, "IMG_0042.jpg", "MSEDCL Electricity Bill. Consumer No: 170012345678")
        val found = LabelledValues.find("bijli ka consumer number kya hai", listOf(bill))
        found as AnswerOutcome.Found
        assertEquals("170012345678", found.value)
    }
}
