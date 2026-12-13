package app.m0.extract

import app.m0.extract.model.EntityType
import app.m0.extract.extractor.DateExtractor
import app.m0.extract.reconcile.EntityReconciler
import app.m0.extract.validator.GstinValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EntityExtractorPipelineTest {

    @Test
    fun `test end-to-end extraction on GST certificate document`() {
        val base14 = "27AAAPA1234A1Z"
        val checkDigit = GstinValidator.calculateCheckDigit(base14)
        val validGstin = base14 + checkDigit

        val docText = """
            FORM GST REG-06
            GOVERNMENT OF INDIA
            Registration Certificate
            Registration Number: $validGstin
            Legal Name: Demo Enterprise Pvt Ltd
            Date of Issue: 12/03/2026
            Principal Place of Business: Andheri East, Mumbai
            Contact: contact@demoenterprise.com | +91 9876543210
        """.trimIndent()

        val results = EntityExtractorPipeline.extract(docText, pageNumber = 1)

        val gstin = results.find { it.type == EntityType.GSTIN }
        val email = results.find { it.type == EntityType.EMAIL }
        val phone = results.find { it.type == EntityType.PHONE }

        assertTrue(gstin != null, "GSTIN must be extracted")
        assertEquals(validGstin, gstin!!.value)
        assertEquals(1, gstin.checksumOk)

        assertTrue(email != null, "Email must be extracted")
        assertEquals("contact@demoenterprise.com", email!!.value)

        assertTrue(phone != null, "Phone must be extracted")
        assertEquals("9876543210", phone!!.value)
    }

    @Test
    fun `test end-to-end extraction on Bank Passbook document`() {
        val docText = """
            STATE BANK OF INDIA
            Branch: Andheri East
            Account Number: 00123456789
            IFSC Code: SBIN0001234
            Date: 15/01/2026
        """.trimIndent()

        val results = EntityExtractorPipeline.extract(docText)

        val acc = results.find { it.type == EntityType.ACCOUNT_NO }
        val ifsc = results.find { it.type == EntityType.IFSC }

        assertTrue(acc != null, "Account number must be extracted")
        assertEquals("00123456789", acc!!.value)

        assertTrue(ifsc != null, "IFSC must be extracted")
        assertEquals("SBIN0001234", ifsc!!.value)
    }

    @Test
    fun `test labelled account can meet the strict storage gate`() {
        val results = EntityExtractorPipeline.extract(
            "Account Number: 00123456789\nIFSC Code: SBIN0001234"
        )
        val account = results.find { it.type == EntityType.ACCOUNT_NO }

        assertTrue(account != null, "A strongly labelled account corroborated by IFSC must be storable")
        assertTrue(account!!.confidence >= 0.80)
    }

    @Test
    fun `test a labelled account without IFSC remains below the strict storage gate`() {
        val results = EntityExtractorPipeline.extract("Account Number: 00123456789")

        assertTrue(results.none { it.type == EntityType.ACCOUNT_NO })
    }

    @Test
    fun `test pipeline emits ISO and month name dates with page and offsets`() {
        val text = "Issued: 2026-03-12; renewed: Mar 14, 2026"
        val results = EntityExtractorPipeline.extract(text, pageNumber = 7)
        val dates = results.filter { it.type == EntityType.DATE }

        assertEquals(2, dates.size)
        assertEquals(listOf("12/03/2026", "14 Mar 2026"), dates.map { it.value })
        assertEquals(listOf(8, 29), dates.map { it.charStart })
        assertEquals(listOf(18, 41), dates.map { it.charEnd })
        assertTrue(dates.all { it.page == 7 && it.checksumOk == -1 && it.validFrom != null })
    }

    @Test
    fun `test identifier uses its nearest unambiguous date instead of the first document date`() {
        val base14 = "27AAAPA1234A1Z"
        val validGstin = base14 + GstinValidator.calculateCheckDigit(base14)
        val text = "Date: 15/01/2024\n${"x".repeat(80)}\nGSTIN: $validGstin\nDate: 16/02/2026"
        val expectedEpoch = DateExtractor.findCandidates(text)
            .single { it.raw == "16/02/2026" }
            .epochMs

        val gstin = EntityExtractorPipeline.extract(text).single { it.type == EntityType.GSTIN }

        assertEquals(expectedEpoch, gstin.validFrom)
    }

    @Test
    fun `test ambiguous dates are not attached as validFrom metadata`() {
        val base14 = "27AAAPA1234A1Z"
        val validGstin = base14 + GstinValidator.calculateCheckDigit(base14)
        val gstin = EntityExtractorPipeline.extract("GSTIN: $validGstin\nDate: 03/04/2026")
            .single { it.type == EntityType.GSTIN }

        assertEquals(null, gstin.validFrom)
    }

    @Test
    fun `test nearby ambiguous date interpretations stay with identifier provenance`() {
        val base14 = "27AAAPA1234A1Z"
        val validGstin = base14 + GstinValidator.calculateCheckDigit(base14)

        val gstin = EntityExtractorPipeline.extract("GSTIN: $validGstin\nDate: 03/04/2026")
            .single { it.type == EntityType.GSTIN }

        assertEquals(null, gstin.validFrom)
        assertEquals(listOf("03/04/2026", "04/03/2026"), gstin.dateInterpretations.map { it.value })
        assertEquals(2, gstin.dateInterpretations.map { it.epochMs }.distinct().size)
    }

    @Test
    fun `test ambiguous DATE entity preserves both interpretations and provenance`() {
        val text = "Date: 03/04/2026"
        val date = EntityExtractorPipeline.extract(text, pageNumber = 3)
            .single { it.type == EntityType.DATE }

        assertTrue(date.isDateAmbiguous)
        assertEquals("03/04/2026", date.value)
        assertEquals(listOf("03/04/2026", "04/03/2026"), date.dateInterpretations.map { it.value })
        assertTrue(date.dateInterpretations.map { it.epochMs }.distinct().size == 2)
        assertEquals(3, date.page)
        assertEquals(6, date.charStart)
        assertEquals(16, date.charEnd)
        assertEquals(null, date.validFrom)
    }

    @Test
    fun `test invalid GSTIN PAN and IFSC candidates are discarded by the pipeline`() {
        val base14 = "27AAAPA1234A1Z"
        val validCheckDigit = GstinValidator.calculateCheckDigit(base14)
        val invalidGstin = base14 + if (validCheckDigit == '0') '1' else '0'
        val results = EntityExtractorPipeline.extract(
            "GSTIN: $invalidGstin\nPAN: ABCZE1234F\nIFSC: SBINA001234"
        )

        assertTrue(results.none { it.type == EntityType.GSTIN })
        assertTrue(results.none { it.type == EntityType.PAN })
        assertTrue(results.none { it.type == EntityType.IFSC })
    }

    @Test
    fun `test full width GSTIN keeps raw offsets after compatibility normalization`() {
        val base14 = "27AAAPA1234A1Z"
        val validGstin = base14 + GstinValidator.calculateCheckDigit(base14)
        val fullWidthGstin = validGstin.toFullWidth()
        // The fi ligature expands under NFKC before the candidate, proving that
        // normalized offsets are mapped back rather than copied directly.
        val text = "\uFB01 Certificate GSTIN: $fullWidthGstin"
        val expectedStart = text.indexOf(fullWidthGstin)

        val gstin = EntityExtractorPipeline.extract(text).single { it.type == EntityType.GSTIN }

        assertEquals(validGstin, gstin.value)
        assertEquals(expectedStart, gstin.charStart)
        assertEquals(expectedStart + fullWidthGstin.length, gstin.charEnd)
    }

    @Test
    fun `test entity reconciliation and versioning across two documents with different dates`() {
        val docText1 = """
            Policy Schedule (2024)
            Policy No: HDFC-ERGO-11029
            Date: 14/01/2024
        """.trimIndent()

        val docText2 = """
            Policy Renewal Schedule (2026)
            Policy No: HDFC-ERGO-99281
            Date: 15/02/2026
        """.trimIndent()

        val resultsDoc1 = EntityExtractorPipeline.extract(docText1)
        val resultsDoc2 = EntityExtractorPipeline.extract(docText2)

        val policy1 = resultsDoc1.find { it.type == EntityType.GENERIC_POLICY }
        val policy2 = resultsDoc2.find { it.type == EntityType.GENERIC_POLICY }

        assertTrue(policy1 != null && policy2 != null)

        var reconciled = EntityReconciler.reconcileEntities(emptyList(), policy1!!)
        assertEquals(1, reconciled.size)
        assertTrue(reconciled.first().isCurrent)

        reconciled = EntityReconciler.reconcileEntities(reconciled, policy2!!)
        assertEquals(2, reconciled.size)

        val updatedOldPolicy = reconciled.find { it.value == policy1.value }
        val updatedNewPolicy = reconciled.find { it.value == policy2.value }

        assertFalse(updatedOldPolicy!!.isCurrent, "Older policy should be marked as superseded (isCurrent = false)")
        assertTrue(updatedNewPolicy!!.isCurrent, "Newer policy should be current (isCurrent = true)")
    }

    private fun String.toFullWidth(): String = map { character ->
        if (character in '0'..'9' || character in 'A'..'Z' || character in 'a'..'z') {
            (character.code + 0xFEE0).toChar()
        } else {
            character
        }
    }.joinToString("")
}
