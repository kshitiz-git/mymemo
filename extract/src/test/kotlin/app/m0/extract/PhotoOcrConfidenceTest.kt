package app.m0.extract

import app.m0.extract.model.EntityType
import app.m0.extract.model.OcrSpanConfidence
import app.m0.extract.validator.GstinValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Photographed passbooks and cards (B9). The storage gates are unchanged: an identifier with no
 * checksum is stored only with a label (and, for an account number, a valid IFSC) AND a trusted
 * OCR reading. What these tests pin is that a trusted reading now unlocks the gate and an
 * untrusted one does not, per identifier rather than per page.
 */
class PhotoOcrConfidenceTest {

    private val passbook = "Account Number: 00123456789\nIFSC Code: SBIN0001234"

    private fun spanOf(text: String, value: String, confidence: Double): OcrSpanConfidence {
        val start = text.indexOf(value)
        require(start >= 0) { "$value not in text" }
        return OcrSpanConfidence(start, start + value.length, confidence)
    }

    private fun extract(text: String, page: Double, spans: List<OcrSpanConfidence> = emptyList()) =
        EntityExtractorPipeline.extract(text, pageNumber = 1, ocrConfidence = page, ocrSpans = spans)

    // --- Account number: label + IFSC corroboration is the only way in, and it needs a good read.

    @Test
    fun `account number with IFSC from a clear photo is stored`() {
        val account = extract(passbook, page = 0.90).singleOrNull { it.type == EntityType.ACCOUNT_NO }

        assertNotNull(account, "0.675 + 0.15 x 0.90 = 0.81 clears the 0.80 gate")
        assertEquals("00123456789", account!!.value)
        assertEquals(1, account.page)
    }

    @Test
    fun `account number from a photo with unknown OCR confidence is not stored`() {
        // 0.5 is the fallback score for OCR output with no confidence at all.
        assertNull(extract(passbook, page = 0.50).singleOrNull { it.type == EntityType.ACCOUNT_NO })
    }

    @Test
    fun `account number from a mediocre photo is not stored`() {
        assertNull(extract(passbook, page = 0.80).singleOrNull { it.type == EntityType.ACCOUNT_NO })
    }

    @Test
    fun `account number without IFSC is not stored even at perfect OCR`() {
        assertNull(extract("Account Number: 00123456789", page = 1.0).singleOrNull { it.type == EntityType.ACCOUNT_NO })
    }

    @Test
    fun `a weak digit run is rejected even when the page average is high`() {
        val spans = listOf(spanOf(passbook, "00123456789", 0.60))

        val results = extract(passbook, page = 0.97, spans = spans)

        assertNull(results.singleOrNull { it.type == EntityType.ACCOUNT_NO }, "one doubtful read must not hide in the page mean")
        assertNotNull(results.singleOrNull { it.type == EntityType.IFSC }, "the IFSC is a different, confident unit")
    }

    @Test
    fun `a crisp digit run is stored even when the rest of the page is noisy`() {
        val spans = listOf(
            spanOf(passbook, "00123456789", 0.96),
            spanOf(passbook, "SBIN0001234", 0.95)
        )

        val account = extract(passbook, page = 0.50, spans = spans).singleOrNull { it.type == EntityType.ACCOUNT_NO }

        assertNotNull(account)
        assertEquals("00123456789", account!!.value)
    }

    @Test
    fun `spans that miss the candidate fall back to the page confidence`() {
        val spans = listOf(spanOf(passbook, "Account Number:", 0.99))

        assertNull(extract(passbook, page = 0.50, spans = spans).singleOrNull { it.type == EntityType.ACCOUNT_NO })
        assertNotNull(extract(passbook, page = 0.90, spans = spans).singleOrNull { it.type == EntityType.ACCOUNT_NO })
    }

    // --- PAN: no checksum, so a label is mandatory; the weakest signal here is the OCR read.

    @Test
    fun `PAN beside its label from a clear photo is stored`() {
        val pan = extract("PAN: ABCPE1234F", page = 0.90).singleOrNull { it.type == EntityType.PAN }

        assertNotNull(pan)
        assertEquals("ABCPE1234F", pan!!.value)
    }

    @Test
    fun `PAN on a card layout with the label on the previous line needs a trusted read`() {
        val card = "INCOME TAX DEPARTMENT\nPermanent Account Number\nABCPE1234F\nName: A B Sharma"

        assertNotNull(extract(card, page = 0.95).singleOrNull { it.type == EntityType.PAN })
        assertNull(extract(card, page = 0.50).singleOrNull { it.type == EntityType.PAN })
    }

    @Test
    fun `PAN without any label is never stored`() {
        val unlabelled = "Ref no ABCPE1234F dated today"

        assertNull(extract(unlabelled, page = 1.0).singleOrNull { it.type == EntityType.PAN })
        assertNull(extract(unlabelled, page = 0.95).singleOrNull { it.type == EntityType.PAN })
    }

    // --- GSTIN: the checksum is the evidence, so it clears the gate at any plausible OCR read.

    private val gstin = "27AAAPA1234A1Z".let { it + GstinValidator.calculateCheckDigit(it) }

    @Test
    fun `GSTIN with a valid checksum is stored from a photo`() {
        listOf(0.50, 0.90).forEach { page ->
            val found = extract("GSTIN: $gstin", page).singleOrNull { it.type == EntityType.GSTIN }
            assertNotNull(found, "page confidence $page")
            assertEquals(gstin, found!!.value)
            assertEquals(1, found.checksumOk)
        }
    }

    @Test
    fun `GSTIN with a misread character fails its checksum and is never stored`() {
        val check = gstin.last()
        val misread = gstin.dropLast(1) + if (check == '0') '1' else '0'

        listOf(1.0, 0.95, 0.50).forEach { page ->
            assertNull(extract("GSTIN: $misread", page).singleOrNull { it.type == EntityType.GSTIN }, "page $page")
        }
    }

    @Test
    fun `OCR confidence never rescues a failed checksum`() {
        val check = gstin.last()
        val misread = gstin.dropLast(1) + if (check == '0') '1' else '0'
        val text = "GSTIN: $misread"

        val results = extract(text, page = 1.0, spans = listOf(spanOf(text, misread, 1.0)))

        assertEquals(0, results.count { it.type == EntityType.GSTIN })
    }
}
