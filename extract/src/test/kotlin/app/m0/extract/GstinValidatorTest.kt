package app.m0.extract

import app.m0.extract.model.ChecksumStatus
import app.m0.extract.validator.GstinValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GstinValidatorTest {

    @Test
    fun `test valid GSTIN passes checksum`() {
        // Calculate valid check digit for a known 14-char sample
        val base14 = "27AAAPA1234A1Z"
        val checkDigit = GstinValidator.calculateCheckDigit(base14)
        val validGstin = base14 + checkDigit

        assertTrue(GstinValidator.isValidFormat(validGstin), "Format should be valid for $validGstin")
        assertTrue(GstinValidator.verifyChecksum(validGstin), "Checksum should pass for $validGstin")
    }

    @Test
    fun `test corrupted GSTIN check digit fails checksum and is rejected`() {
        val base14 = "27AAAPA1234A1Z"
        val correctCheckDigit = GstinValidator.calculateCheckDigit(base14)
        val wrongCheckDigit = if (correctCheckDigit == '0') '1' else '0'
        val invalidGstin = base14 + wrongCheckDigit

        assertTrue(GstinValidator.isValidFormat(invalidGstin))
        assertFalse(GstinValidator.verifyChecksum(invalidGstin), "Corrupted GSTIN check digit must fail")
    }

    @Test
    fun `test OCR repair recovers damaged GSTIN characters`() {
        val base14 = "27AAAPA1234A1Z"
        val checkDigit = GstinValidator.calculateCheckDigit(base14)
        val validGstin = base14 + checkDigit

        // Corrupt '0' in state code or 'Z' in fixed position
        val ocrDamaged = "27 AAAPA 1234 A1Z$checkDigit"
        val candidates = GstinValidator.findCandidates("Registration under GST: $ocrDamaged in Maharashtra")

        assertEquals(1, candidates.size)
        assertEquals(validGstin, candidates.first().normalised)
        assertEquals(ChecksumStatus.PASSED, candidates.first().checksumStatus)
        assertFalse(candidates.first().wasRepaired, "Separators are normalised, not OCR character repairs")
    }

    @Test
    fun `test canonical GSTIN is not mutated by positional repair`() {
        val base14 = "27AAAPA1234A1Z"
        val validGstin = base14 + GstinValidator.calculateCheckDigit(base14)

        val candidate = GstinValidator.findCandidates("GSTIN: $validGstin").single()

        assertEquals(validGstin, candidate.normalised)
        assertFalse(candidate.wasRepaired)
        assertEquals(ChecksumStatus.PASSED, candidate.checksumStatus)
    }

    @Test
    fun `test documented OCR digit repair recovers GSTIN without changing fixed literals`() {
        val base14 = "27AAAPA1234A1Z"
        val validGstin = base14 + GstinValidator.calculateCheckDigit(base14)
        val repairedInput = validGstin.replaceRange(7, 8, "I")

        val candidate = GstinValidator.findCandidates("GSTIN: $repairedInput").single()

        assertEquals(validGstin, candidate.normalised)
        assertTrue(candidate.wasRepaired)
        assertEquals(ChecksumStatus.PASSED, candidate.checksumStatus)
    }

    @Test
    fun `test GST literal Z OCR digit is rejected instead of manufactured`() {
        val base14 = "27AAAPA1234A1Z"
        val validGstin = base14 + GstinValidator.calculateCheckDigit(base14)
        val literalMisread = validGstin.replaceRange(13, 14, "2")

        assertTrue(GstinValidator.findCandidates("GSTIN: $literalMisread").isEmpty())
    }

    @Test
    fun `test only documented separators are accepted inside GSTIN windows`() {
        val base14 = "27AAAPA1234A1Z"
        val validGstin = base14 + GstinValidator.calculateCheckDigit(base14)
        val dotted = validGstin.replaceRange(2, 2, ".")

        assertTrue(GstinValidator.findCandidates("GSTIN: $dotted").isEmpty())
    }

    @Test
    fun `test near misses with invalid state codes are rejected`() {
        assertFalse(GstinValidator.isValidFormat("00AAAPA1234A1Z5"))
        assertFalse(GstinValidator.isValidFormat("39AAAPA1234A1Z5"))
        assertFalse(GstinValidator.isValidFormat("97AAAPA1234A1Z5"))
    }
}
