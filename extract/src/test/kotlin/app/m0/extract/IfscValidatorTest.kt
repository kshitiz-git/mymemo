package app.m0.extract

import app.m0.extract.validator.IfscValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IfscValidatorTest {

    @Test
    fun `test valid IFSC formats`() {
        val validSbi = "SBIN0001234"
        val validHdfc = "HDFC0000001"
        val validIcici = "ICIC0006789"

        assertTrue(IfscValidator.isValidFormat(validSbi))
        assertTrue(IfscValidator.isValidFormat(validHdfc))
        assertTrue(IfscValidator.isValidFormat(validIcici))
    }

    @Test
    fun `test invalid IFSC 5th character is rejected`() {
        val invalid5thChar = "SBINA001234" // 5th char must be '0'
        assertFalse(IfscValidator.isValidFormat(invalid5thChar))
    }

    @Test
    fun `test OCR repair on IFSC characters`() {
        val ocrDamaged = "SBIN O 001234" // 'O' in 5th position
        val candidates = IfscValidator.findCandidates("Bank Branch IFSC: $ocrDamaged")

        assertEquals(1, candidates.size)
        assertEquals("SBIN0001234", candidates.first().normalised)
        assertEquals("SBIN", candidates.first().bankCode)
        assertTrue(candidates.first().wasRepaired)
    }

    @Test
    fun `test IFSC is discovered across documented whitespace and hyphen separators`() {
        val candidates = IfscValidator.findCandidates("IFSC: S B I N-0-0 0 1 2 3 4")

        assertEquals(1, candidates.size)
        assertEquals("SBIN0001234", candidates.first().normalised)
        assertFalse(candidates.first().wasRepaired)
    }
}
