package app.m0.extract

import app.m0.extract.validator.PanValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PanValidatorTest {

    @Test
    fun `test valid PAN format with valid holder types`() {
        val validIndividualPan = "ABCDE1234F" // 4th char 'D' -> wait, 'D' is not holder type! P, C, H, F, A, T, B, L, J, G
        val validIndividual = "ABCPE1234F" // 'P' = individual
        val validCompany = "ABCCE1234G" // 'C' = company

        assertTrue(PanValidator.isValidFormat(validIndividual))
        assertTrue(PanValidator.isValidFormat(validCompany))
    }

    @Test
    fun `test invalid holder type is rejected`() {
        val invalidHolderPan = "ABCZE1234F" // 'Z' is not a valid PAN holder type
        assertFalse(PanValidator.isValidFormat(invalidHolderPan))
    }

    @Test
    fun `test OCR repair on PAN characters`() {
        val ocrDamaged = "ABCPE l234 F" // lowercase 'l' in a digit position
        val candidates = PanValidator.findCandidates("Income Tax PAN: $ocrDamaged")

        assertEquals(1, candidates.size)
        assertEquals("ABCPE1234F", candidates.first().normalised)
        assertEquals('P', candidates.first().holderType)
    }

    @Test
    fun `test PAN is discovered across documented whitespace and hyphen separators`() {
        val candidates = PanValidator.findCandidates("PAN: A B C P E-1 2 3 4-F")

        assertEquals(1, candidates.size)
        assertEquals("ABCPE1234F", candidates.first().normalised)
        assertFalse(candidates.first().wasRepaired)
    }

    @Test
    fun `test digit in a PAN letter position is never manufactured into a letter`() {
        val candidates = PanValidator.findCandidates("PAN: A0CPE1234F")

        assertTrue(candidates.isEmpty())
    }
}
