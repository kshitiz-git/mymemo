package app.m0.intelligence

import android.content.ContentValues
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.db.Schema
import app.m0.intelligence.engine.LocalKeywordFtsQuery
import app.m0.intelligence.engine.RetrievalPipeline
import app.m0.intelligence.model.AnswerOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalRetrievalInstrumentedTest {

    @Test
    fun hindiFtsQueryMatchesIndexedDevanagariText() = withFreshDatabase { database, _ ->
        val documentId = insertDocument(database, "hindi-fts")
        val text = "\u092c\u0940\u092e\u093e \u092a\u0949\u0932\u093f\u0938\u0940 \u0926\u0938\u094d\u0924\u093e\u0935\u0947\u091c"
        database.insertOrThrow("chunks", null, ContentValues().apply {
            put("document_id", documentId)
            put("ordinal", 0)
            put("text", text)
            put("char_start", 0)
            put("char_end", text.length)
        })

        val match = LocalKeywordFtsQuery.prepare(
            "\u092e\u0947\u0930\u093e \u092c\u0940\u092e\u093e \u092a\u0949\u0932\u093f\u0938\u0940 \u0915\u0939\u093e\u0901 \u0939\u0948\u0964"
        )
        assertEquals(1, database.rawQuery(
            "SELECT COUNT(*) FROM chunks_fts WHERE chunks_fts MATCH ?",
            arrayOf(match)
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        })
    }

    @Test
    fun qrLookupDeduplicatesScannerRowsAndCarriesPersistedBounds() = withFreshDatabase { database, helper ->
        val documentId = insertDocument(database, "qr-bounds")
        val bounds = "{\"left\":10,\"top\":20,\"right\":30,\"bottom\":40}"
        repeat(2) {
            database.insertOrThrow("qr_codes", null, ContentValues().apply {
                put("document_id", documentId)
                put("page", 2)
                put("format", "QR_CODE")
                put("raw_value", "https://example.test/qr")
                put("parsed_kind", "url")
                put("parsed_label", "Example QR")
                put("bounds", bounds)
            })
        }

        val outcome = runBlocking { RetrievalPipeline(helper).processQuery("qr") }
        assertTrue(outcome is AnswerOutcome.Found)
        val found = outcome as AnswerOutcome.Found
        assertEquals(documentId, found.documentId)
        assertEquals(2, found.page)
        assertEquals(bounds, found.qrBoundsJson)
    }

    private fun withFreshDatabase(block: (android.database.sqlite.SQLiteDatabase, M0DatabaseHelper) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(Schema.DB_NAME)
        val helper = M0DatabaseHelper(context)
        try {
            block(helper.writableDatabase, helper)
        } finally {
            helper.close()
            context.deleteDatabase(Schema.DB_NAME)
        }
    }

    private fun insertDocument(database: android.database.sqlite.SQLiteDatabase, token: String): Long {
        val now = System.currentTimeMillis()
        return database.insertOrThrow("documents", null, ContentValues().apply {
            put("uri", "content://test/$token")
            put("display_name", "$token.txt")
            put("mime_type", "text/plain")
            put("sha256", "sha-$token")
            put("size_bytes", 32)
            put("source_kind", "file")
            put("category", "Business")
            put("added_at", now)
            put("pass_a_done_at", now)
        })
    }
}
