package app.m0.ingest.extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OcrConfidenceMapperTest {

    private val page = "Account Number: 00123456789\nIFSC Code: SBIN0001234"
    private val words = listOf(
        OcrElement("Account", 0.98f),
        OcrElement("Number:", 0.97f),
        OcrElement("00123456789", 0.91f),
        OcrElement("IFSC", 0.99f),
        OcrElement("Code:", 0.96f),
        OcrElement("SBIN0001234", 0.62f)
    )

    @Test
    fun `each element becomes a span at its own offsets`() {
        val result = OcrConfidenceMapper.map(page, words)

        assertEquals(words.size, result.spans.size)
        result.spans.zip(words).forEach { (span, word) ->
            assertEquals(word.text, page.substring(span.charStart, span.charEnd))
            assertEquals(word.confidence.toDouble(), span.confidence, 1e-6)
        }
    }

    @Test
    fun `a repeated word is attributed in reading order not to its first occurrence`() {
        val text = "Total 100\nTotal 200"
        val result = OcrConfidenceMapper.map(
            text,
            listOf(OcrElement("Total", 0.9f), OcrElement("100", 0.9f), OcrElement("Total", 0.4f), OcrElement("200", 0.8f))
        )

        assertEquals(listOf(0, 6, 10, 16), result.spans.map { it.charStart })
        assertEquals(0.4, result.spans[2].confidence, 1e-6)
    }

    @Test
    fun `page confidence is the length weighted mean of element confidences`() {
        val result = OcrConfidenceMapper.map("ab 123456789", listOf(OcrElement("ab", 0.5f), OcrElement("123456789", 1.0f)))

        // (0.5 * 2 + 1.0 * 9) / 11
        assertEquals(10.0 / 11.0, assertNotNull(result.pageConfidence), 1e-9)
    }

    @Test
    fun `an engine that reports no confidence gives none rather than a made up value`() {
        listOf(0f, Float.NaN, -1f).forEach { missing ->
            val result = OcrConfidenceMapper.map(page, words.map { it.copy(confidence = missing) })
            assertNull(result.pageConfidence, "confidence $missing")
            assertTrue(result.spans.isEmpty())
        }
    }

    @Test
    fun `a zero element is honoured once the engine proves it reports confidence`() {
        val result = OcrConfidenceMapper.map(page, words.map { if (it.text == "SBIN0001234") it.copy(confidence = 0f) else it })

        assertEquals(0.0, result.spans.last().confidence)
    }

    @Test
    fun `an element missing from the page text is skipped and the others still map`() {
        val result = OcrConfidenceMapper.map(
            page,
            listOf(OcrElement("ghost", 0.9f), OcrElement("00123456789", 0.91f))
        )

        assertEquals(1, result.spans.size)
        assertEquals("00123456789", page.substring(result.spans[0].charStart, result.spans[0].charEnd))
    }

    @Test
    fun `blank elements and empty text are harmless`() {
        assertEquals(OcrConfidence.NONE, OcrConfidenceMapper.map("", emptyList()))
        assertEquals(OcrConfidence.NONE, OcrConfidenceMapper.map(" ", listOf(OcrElement(" ", 0.9f))))
    }
}
