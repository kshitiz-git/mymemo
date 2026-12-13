package app.m0.extract

import app.m0.extract.model.EntityType
import app.m0.extract.validator.AadhaarValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AadhaarValidatorTest {

    @Test
    fun `test valid Aadhaar with Verhoeff check digit`() {
        val base11 = "23456789012"
        val checkDigit = AadhaarValidator.calculateVerhoeffCheckDigit(base11)
        val validAadhaar = base11 + checkDigit

        assertTrue(AadhaarValidator.isValidFormat(validAadhaar))
        assertTrue(AadhaarValidator.verifyVerhoeff(validAadhaar), "Verhoeff check should pass for $validAadhaar")
    }

    @Test
    fun `test corrupted Aadhaar check digit is rejected`() {
        val base11 = "23456789012"
        val correctCheckDigit = AadhaarValidator.calculateVerhoeffCheckDigit(base11)
        val wrongCheckDigit = (correctCheckDigit + 1) % 10
        val invalidAadhaar = base11 + wrongCheckDigit

        assertFalse(AadhaarValidator.verifyVerhoeff(invalidAadhaar), "Corrupted Aadhaar check digit must fail")
    }

    @Test
    fun `test strict privacy masking property - full number is never persisted`() {
        val base11 = "34567890123"
        val checkDigit = AadhaarValidator.calculateVerhoeffCheckDigit(base11)
        val validAadhaar = base11 + checkDigit

        val text = "UIDAI Aadhaar: $validAadhaar registered"
        val extracted = EntityExtractorPipeline.extract(text)

        val aadhaarEntity = extracted.find { it.type == EntityType.AADHAAR }
        assertTrue(aadhaarEntity != null, "Aadhaar entity should be extracted")

        // CRITICAL PRIVACY ASSERTION: value must be NULL and valueMasked must be masked
        assertNull(aadhaarEntity!!.value, "Full Aadhaar number must NEVER be stored in value")
        assertEquals("XXXX XXXX ${validAadhaar.takeLast(4)}", aadhaarEntity.valueMasked)
    }

    @Test
    fun `test generated valid Aadhaar range remains masked in every extracted entity`() {
        val values = (20_000_000_000L..20_000_000_127L)
            .map { it.toString() }
            .map { base -> base + AadhaarValidator.calculateVerhoeffCheckDigit(base) }
        val results = EntityExtractorPipeline.extract(values.joinToString("\n") { "Aadhaar: $it" })
        val aadhaarEntities = results.filter { it.type == EntityType.AADHAAR }

        assertEquals(values.size, aadhaarEntities.size)
        assertTrue(aadhaarEntities.all { it.value == null })
        assertEquals(
            values.map { "XXXX XXXX ${it.takeLast(4)}" },
            aadhaarEntities.map { it.valueMasked }
        )
    }

    @Test
    fun `test invalid checksum Aadhaar is discarded by the pipeline`() {
        val base = "23456789012"
        val validCheckDigit = AadhaarValidator.calculateVerhoeffCheckDigit(base)
        val invalidAadhaar = base + ((validCheckDigit + 1) % 10)

        val results = EntityExtractorPipeline.extract("Aadhaar: $invalidAadhaar")

        assertTrue(results.none { it.type == EntityType.AADHAAR })
    }
}
