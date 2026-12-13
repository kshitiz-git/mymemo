package app.m0.ingest.engine

import app.m0.extract.model.EntityType
import app.m0.extract.validator.GstinValidator
import app.m0.ingest.extractor.OcrConfidenceMapper
import app.m0.ingest.extractor.OcrElement
import app.m0.ingest.model.ExtractedPage
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pass A's extraction step on page models, i.e. the entity list that executePassA persists.
 * The SQLite half is in ingest/src/androidTest.
 */
class PassAEntityExtractionTest {

    private val passbook = "STATE BANK OF INDIA\nAccount Number: 00123456789\nIFSC Code: SBIN0001234"

    /** What MlKitImageExtractor produces: word elements with their own confidence. */
    private fun photoPage(text: String, confidenceOf: (String) -> Float): ExtractedPage {
        val elements = text.split(Regex("\\s+")).filter { it.isNotBlank() }.map { OcrElement(it, confidenceOf(it)) }
        val mapped = OcrConfidenceMapper.map(text, elements)
        return ExtractedPage(
            pageNumber = 1,
            text = text,
            hasTextLayer = false,
            ocrConfidence = mapped.pageConfidence,
            ocrSpans = mapped.spans
        )
    }

    private fun byType(pages: List<ExtractedPage>) = extractPassAEntities(pages).groupBy { it.type }

    @Test
    fun `photographed passbook yields account number and IFSC`() {
        val entities = byType(listOf(photoPage(passbook) { 0.94f }))

        assertEquals("00123456789", entities[EntityType.ACCOUNT_NO]?.single()?.value)
        assertEquals("SBIN0001234", entities[EntityType.IFSC]?.single()?.value)
        assertTrue(entities.getValue(EntityType.ACCOUNT_NO).single().confidence >= 0.80)
    }

    @Test
    fun `photographed passbook with a doubtful account number drops only the account number`() {
        val entities = byType(listOf(photoPage(passbook) { if (it == "00123456789") 0.55f else 0.97f }))

        assertNull(entities[EntityType.ACCOUNT_NO])
        assertEquals("SBIN0001234", entities[EntityType.IFSC]?.single()?.value)
    }

    @Test
    fun `OCR text with no reported confidence cannot promote an unchecksummed account number`() {
        val page = ExtractedPage(pageNumber = 1, text = passbook, hasTextLayer = false, ocrConfidence = null)

        val entities = byType(listOf(page))

        assertNull(entities[EntityType.ACCOUNT_NO])
        assertNotNull(entities[EntityType.IFSC])
    }

    @Test
    fun `the same passbook as a text layer PDF yields the account number`() {
        val page = ExtractedPage(pageNumber = 1, text = passbook, hasTextLayer = true)

        assertEquals("00123456789", byType(listOf(page))[EntityType.ACCOUNT_NO]?.single()?.value)
    }

    @Test
    fun `photographed PAN card and GST certificate are both stored with page numbers`() {
        val base14 = "27AAAPA1234A1Z"
        val gstin = base14 + GstinValidator.calculateCheckDigit(base14)
        val pan = ExtractedPage(1, "Permanent Account Number\nABCPE1234F", false, 0.93)
        val gst = ExtractedPage(2, "Registration Number: $gstin", false, 0.88)

        val entities = byType(listOf(pan, gst))

        assertEquals("ABCPE1234F", entities[EntityType.PAN]?.single()?.value)
        assertEquals(1, entities[EntityType.PAN]?.single()?.page)
        assertEquals(gstin, entities[EntityType.GSTIN]?.single()?.value)
        assertEquals(2, entities[EntityType.GSTIN]?.single()?.page)
    }

    @Test
    fun `DDL fixture documents persist only the three dates`() {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "DDL").isDirectory) dir = dir.parentFile
        val files = File(assertNotNull(dir, "DDL folder not found"), "DDL")
            .listFiles { f -> f.extension == "txt" }.orEmpty().sortedBy { it.name }
        assertEquals(4, files.size)

        val pages = files.mapIndexed { index, file ->
            ExtractedPage(pageNumber = index + 1, text = file.readText(Charsets.UTF_8), hasTextLayer = true)
        }
        val entities = extractPassAEntities(pages)

        assertEquals(setOf(EntityType.DATE), entities.map { it.type }.toSet())
        assertEquals(listOf("28 May 2026", "29 May 2026", "16 Jan 2026"), entities.map { it.value })
    }
}
