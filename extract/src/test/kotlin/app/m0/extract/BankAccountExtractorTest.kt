package app.m0.extract

import app.m0.extract.extractor.BankAccountExtractor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BankAccountExtractorTest {

    @Test
    fun `test account number with preceding label is extracted with high confidence`() {
        val text = "STATE BANK OF INDIA - Savings A/c No: 00123456789 - IFSC: SBIN0001234"
        val candidates = BankAccountExtractor.findCandidates(text)

        assertEquals(1, candidates.size)
        assertEquals("00123456789", candidates.first().normalised)
        assertTrue(candidates.first().contextScore >= 0.85, "Context score should be high near label")
    }

    @Test
    fun `test bare digit run without label or IFSC is discarded`() {
        val text = "Some random tracking number 998877665544 in warehouse"
        val candidates = BankAccountExtractor.findCandidates(text, hasIfscOnDocument = false)

        assertTrue(candidates.isEmpty(), "Bare digit run without account label must be discarded")
    }

    @Test
    fun `test IFSC corroboration never turns a bare digit run into an account candidate`() {
        val text = "IFSC: SBIN0001234; random tracking number 998877665544"
        val candidates = BankAccountExtractor.findCandidates(text, hasIfscOnDocument = true)

        assertTrue(candidates.isEmpty(), "IFSC may corroborate a labelled account, never replace its label")
    }

    @Test
    fun `test Hindi Devanagari label extracts account number`() {
        val text = "खाता संख्या: 987654321098 शाखा अंधेरी"
        val candidates = BankAccountExtractor.findCandidates(text)

        assertEquals(1, candidates.size)
        assertEquals("987654321098", candidates.first().normalised)
    }
}
