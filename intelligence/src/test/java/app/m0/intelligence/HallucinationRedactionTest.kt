package app.m0.intelligence

import app.m0.intelligence.safety.HallucinationDetector
import app.m0.intelligence.safety.HallucinationDetector.REDACTION
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HallucinationRedactionTest {

    private fun redact(generated: String, grounding: String = "", complete: Boolean = true) =
        HallucinationDetector.redactUngroundedIdentifiers(generated, grounding, complete)

    private val rentAgreement = "Monthly Rent: Rs. 28,000.00 (Rupees Twenty Eight Thousand only)"

    @Test
    fun `an invented phone or account number is masked`() {
        assertEquals("Call Ravi on $REDACTION.", redact("Call Ravi on 98765 43210.", "Ravi is my brother"))
        assertEquals("Account $REDACTION is yours.", redact("Account 000123456789 is yours."))
        assertEquals("Card $REDACTION", redact("Card 1234-5678-9012"))
    }

    @Test
    fun `an invented code such as a PAN or GSTIN is masked`() {
        assertEquals("Your PAN is $REDACTION", redact("Your PAN is ABCPE1234F", "my PAN card is in the drawer"))
        assertEquals("GSTIN $REDACTION", redact("GSTIN 29ABCPE1234F1Z7"))
    }

    @Test
    fun `an identifier present in the grounding passes, ignoring spaces, hyphens and case`() {
        val grounding = "Fact: phone 9876543210; PAN abcpe1234f"
        assertEquals("Phone 98765-43210, PAN ABCPE1234F", redact("Phone 98765-43210, PAN ABCPE1234F", grounding))
    }

    @Test
    fun `years, short numbers and ordinary words pass`() {
        val text = "In 2019 you stayed 3 nights in room 1204; Gemma3 and COVID19 are fine."
        assertEquals(text, redact(text))
        assertEquals("No digits at all", redact("No digits at all"))
    }

    @Test
    fun `an amount that is not in the passages is masked`() {
        // q30 on the phone, 2026-11-22: Gemma answered 30,000; the agreement says 28,000.
        assertEquals("The rent is $REDACTION. [1]", redact("The rent is ₹30,000. [1]", rentAgreement))
        assertEquals("Pay $REDACTION by the 5th", redact("Pay Rs 30,000 by the 5th", rentAgreement))
        assertEquals("Pay $REDACTION now", redact("Pay 30000 now", rentAgreement))
        assertEquals("Total $REDACTION", redact("Total 1,00,000", rentAgreement))
    }

    @Test
    fun `an amount from the passages passes in any format`() {
        listOf("The rent is ₹28,000.", "The rent is Rs. 28,000.00", "The rent is 28000.", "The rent is INR 28,000")
            .forEach { assertEquals(it, redact(it, rentAgreement)) }
    }

    @Test
    fun `a general answer without the user's files keeps its amounts but not invented identifiers`() {
        val answer = "15% of Rs 2,000 is Rs 300. Call 9876543210."
        assertEquals("15% of Rs 2,000 is Rs 300. Call $REDACTION.",
            HallucinationDetector.redactUngroundedIdentifiers(answer, "what is 15% of 2000", checkAmounts = false))
    }

    @Test
    fun `an amount still streaming is judged only when more text follows`() {
        assertEquals("The rent is Rs 28,", redact("The rent is Rs 28,", rentAgreement, complete = false))
        assertEquals("The rent is Rs 28,000.", redact("The rent is Rs 28,000.", rentAgreement, complete = false))
        assertEquals("The rent is $REDACTION, paid", redact("The rent is Rs 30,000, paid", rentAgreement, complete = false))
    }
}
