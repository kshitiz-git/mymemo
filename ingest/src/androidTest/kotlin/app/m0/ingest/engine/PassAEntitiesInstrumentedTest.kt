package app.m0.ingest.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.db.Schema
import app.m0.extract.model.OcrSpanConfidence
import app.m0.ingest.extractor.OcrConfidenceMapper
import app.m0.ingest.extractor.OcrElement
import app.m0.ingest.model.ExtractedDocument
import app.m0.ingest.model.ExtractedPage
import app.m0.ingest.model.ScannedFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pass A end to end against the real SQLite schema: ingest -> entities rows (B9). The pure
 * extraction half also runs on the JVM in PassAEntityExtractionTest.
 */
@RunWith(AndroidJUnit4::class)
class PassAEntitiesInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var helper: M0DatabaseHelper
    private lateinit var engine: TwoPassIngestionEngine

    private data class EntityRow(val type: String, val value: String?, val confidence: Double, val checksumOk: Int)

    private val passbook = "STATE BANK OF INDIA\nAccount Number: 00123456789\nIFSC Code: SBIN0001234"

    @Before
    fun setUp() {
        context.deleteDatabase(Schema.DB_NAME)
        helper = M0DatabaseHelper(context)
        engine = TwoPassIngestionEngine(helper)
    }

    @After
    fun tearDown() {
        helper.close()
        context.deleteDatabase(Schema.DB_NAME)
    }

    private fun file(name: String, mime: String, sha: Char) = ScannedFile(
        uri = "content://test/$name",
        displayName = name,
        mimeType = mime,
        sha256 = sha.toString().repeat(64),
        sizeBytes = 1L
    )

    private fun photoPage(text: String, confidenceOf: (String) -> Float): ExtractedPage {
        val elements = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            .map { OcrElement(it, confidenceOf(it)) }
        val mapped = OcrConfidenceMapper.map(text, elements)
        return ExtractedPage(
            pageNumber = 1,
            text = text,
            hasTextLayer = false,
            ocrConfidence = mapped.pageConfidence,
            ocrSpans = mapped.spans
        )
    }

    private fun entityRows(documentId: Long): List<EntityRow> = helper.readableDatabase.rawQuery(
        "SELECT type, value, confidence, checksum_ok FROM entities WHERE document_id = ? ORDER BY id",
        arrayOf(documentId.toString())
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    EntityRow(
                        type = cursor.getString(0),
                        value = if (cursor.isNull(1)) null else cursor.getString(1),
                        confidence = cursor.getDouble(2),
                        checksumOk = cursor.getInt(3)
                    )
                )
            }
        }
    }

    private fun ingest(file: ScannedFile, vararg pages: ExtractedPage): Long = runBlocking {
        engine.executePassA(file, ExtractedDocument(pages.toList()))
    }

    @Test
    fun photographedPassbookPersistsAccountNumberAndIfscRows() {
        val documentId = ingest(file("passbook.jpg", "image/jpeg", 'a'), photoPage(passbook) { 0.94f })

        val rows = entityRows(documentId)
        val account = rows.singleOrNull { it.type == "ACCOUNT_NO" }
        assertNotNull("account number from a clear photo must reach the entities table", account)
        assertEquals("00123456789", account!!.value)
        assertTrue("stored at or above the 0.80 gate", account.confidence >= 0.80)
        assertEquals("SBIN0001234", rows.singleOrNull { it.type == "IFSC" }?.value)

        helper.readableDatabase.rawQuery(
            "SELECT ocr_confidence FROM documents WHERE id = ?",
            arrayOf(documentId.toString())
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue("real OCR confidence is stored", !cursor.isNull(0) && cursor.getDouble(0) > 0.9)
        }
    }

    @Test
    fun doubtfulDigitRunIsNotPersistedButTheIfscIs() {
        val documentId = ingest(
            file("blurred.jpg", "image/jpeg", 'b'),
            photoPage(passbook) { if (it == "00123456789") 0.55f else 0.97f }
        )

        val rows = entityRows(documentId)
        assertTrue(rows.none { it.type == "ACCOUNT_NO" })
        assertEquals("SBIN0001234", rows.singleOrNull { it.type == "IFSC" }?.value)
    }

    @Test
    fun ocrWithoutAnyConfidenceNeverPersistsAnUnchecksummedAccountNumber() {
        val page = ExtractedPage(pageNumber = 1, text = passbook, hasTextLayer = false, ocrConfidence = null)

        val documentId = ingest(file("unscored.jpg", "image/jpeg", 'c'), page)

        assertTrue(entityRows(documentId).none { it.type == "ACCOUNT_NO" })
    }

    @Test
    fun spanListSurvivesAsAnEmptyDefaultForTextLayerPages() {
        val page = ExtractedPage(pageNumber = 1, text = passbook, hasTextLayer = true)
        assertEquals(emptyList<OcrSpanConfidence>(), page.ocrSpans)

        val documentId = ingest(file("statement.pdf", "application/pdf", 'd'), page)

        assertEquals("00123456789", entityRows(documentId).singleOrNull { it.type == "ACCOUNT_NO" }?.value)
    }

    @Test
    fun ddlFixtureDocumentsPersistExactlyThreeDateRowsAndNothingElse() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val names = assets.list("")!!.filter { it.endsWith(".txt") }.sorted()
        assertEquals(
            listOf(
                "delhi_summer_weather_report_2026.txt",
                "global_semiconductor_market_analysis.txt",
                "himalayan_winter_climate_survey.txt",
                "india_macroeconomic_survey_fy26.txt"
            ),
            names
        )

        val pages = names.mapIndexed { index, name ->
            val text = assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }
            ExtractedPage(pageNumber = index + 1, text = text, hasTextLayer = true)
        }
        val documentId = ingest(file("ddl.txt", "text/plain", 'e'), *pages.toTypedArray())

        val rows = entityRows(documentId)
        assertEquals(setOf("DATE"), rows.map { it.type }.toSet())
        assertEquals(
            setOf("28 May 2026", "29 May 2026", "16 Jan 2026"),
            rows.mapNotNull { it.value }.toSet()
        )
        assertEquals(3, rows.size)
    }
}
