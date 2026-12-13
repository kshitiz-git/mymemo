package app.m0.intelligence

import app.m0.intelligence.engine.LabelledValues
import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** "When does X expire?" copies the date printed after "Expiry Date" / "Valid Till" (2026-11-27). */
class ExpiryDateTest {

    private fun chunk(id: Long, name: String, text: String) =
        RankedChunk(chunkId = id, documentId = id, documentName = name, page = 1, text = text, score = 1.0)

    // Made-up text in the shape of the evaluation corpus and the PUC photo's OCR.
    private val degree = chunk(1, "Degree_Certificate_BE.pdf", "DEGREE CERTIFICATE\nCGPA: 8.62\nDate of Convocation: 18/09/2021")
    private val puc = chunk(
        2, "PUC_Certificate_Nov2026.jpg",
        "POLLUTION UNDER CONTROL CERTIFICATE\nPUC Certificate No.:  PUCIMH12/2026/0098431\nValid Till:  23/11/2027"
    )
    private val car = chunk(3, "Car_Insurance_Policy.pdf", "MOTOR POLICY\nPolicy Period: 02/04/2026 to 01/04/2027\nExpiry Date: 01/04/2027")
    private val gym = chunk(4, "Gym_Membership.md", "# Gym membership\n- Plan: Annual\n- Expiry Date: 04/01/2027")

    @Test
    fun `expiry questions in English and Hinglish name the family`() {
        assertEquals("EXPIRY DATE", LabelledValues.familyNameAsked("When does my PUC certificate expire?"))
        assertEquals("EXPIRY DATE", LabelledValues.familyNameAsked("meri car ki insurance kab expire hoti hai"))
        assertEquals("EXPIRY DATE", LabelledValues.familyNameAsked("mere PUC certificate ki validity kab tak hai"))
        assertEquals("EXPIRY DATE", LabelledValues.familyNameAsked("What is the expiry date of my passport?"))
    }

    @Test
    fun `a certificate number question still reaches the certificate number`() {
        assertEquals("CERTIFICATE NO", LabelledValues.familyNameAsked("What is my PUC certificate number?"))
        assertNull(LabelledValues.familyNameAsked("When is my health insurance due for renewal?"))
    }

    @Test
    fun `the PUC expiry comes from the PUC file, not the degree certificate`() {
        val found = LabelledValues.find("When does my PUC certificate expire?", listOf(degree, puc))
        found as AnswerOutcome.Found
        assertEquals("23/11/2027", found.value)
        assertEquals("EXPIRY DATE", found.label)
        assertEquals("PUC_Certificate_Nov2026.jpg", found.documentName)
    }

    @Test
    fun `the car insurance expiry comes from the car policy`() {
        val found = LabelledValues.find("meri car ki insurance kab expire hoti hai", listOf(gym, car, degree))
        found as AnswerOutcome.Found
        assertEquals("01/04/2027", found.value)
    }

    @Test
    fun `a file with no printed expiry gives no copied answer`() {
        assertNull(LabelledValues.find("When does my PUC certificate expire?", listOf(degree)))
        assertEquals(listOf("04/01/2027"), LabelledValues.valuesIn(gym.text, "EXPIRY DATE"))
    }
}
