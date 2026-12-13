package app.m0.extract

import app.m0.extract.extractor.DateExtractor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DateExtractorTest {

    @Test
    fun `test documented ISO and month name forms retain source offsets`() {
        val text = "ISO 2026-03-12; day first 12 March 2026; month first Mar 14, 2026"
        val candidates = DateExtractor.findCandidates(text)

        assertEquals(
            listOf("2026-03-12", "12 March 2026", "Mar 14, 2026"),
            candidates.map { it.raw }
        )
        assertEquals(listOf(4, 26, 53), candidates.map { it.charStart })
        assertEquals(listOf(14, 39, 65), candidates.map { it.charEnd })
        assertFalse(candidates.any { it.isAmbiguous })
    }

    @Test
    fun `test invalid calendar dates are rejected`() {
        val candidates = DateExtractor.findCandidates("Not dates: 2026-02-29 and 31 Apr 2026")

        assertEquals(emptyList<Any>(), candidates)
    }

    @Test
    fun `test ambiguous numeric date retains both day month interpretations`() {
        val candidate = DateExtractor.findCandidates("Date: 03/04/2026").single()

        assertEquals("03/04/2026", candidate.formatted)
        assertTrue(candidate.isAmbiguous)
        assertEquals("04/03/2026", candidate.alternateFormatted)
        assertTrue(candidate.alternateEpochMs != null && candidate.alternateEpochMs != candidate.epochMs)
    }
}
