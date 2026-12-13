package app.m0.core.data.db

import android.content.ContentValues
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.m0.core.data.repository.LocalDataPurger
import app.m0.core.data.repository.SqliteSearchRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class M0DatabaseHelperInstrumentedTest {

    @Test
    fun opensAndInitializesAFreshDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(Schema.DB_NAME)

        val helper = M0DatabaseHelper(context)
        try {
            val database = helper.writableDatabase
            assertTrue(database.isWriteAheadLoggingEnabled)
            database.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'documents'",
                null
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
            }
        } finally {
            helper.close()
            context.deleteDatabase(Schema.DB_NAME)
        }
    }

    @Test
    fun localFtsIndexesAndKeepsChunksInSync() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(Schema.DB_NAME)

        val helper = M0DatabaseHelper(context)
        try {
            val database = helper.writableDatabase
            val now = System.currentTimeMillis()
            val documentId = database.insertOrThrow("documents", null, ContentValues().apply {
                put("uri", "content://test/fts")
                put("display_name", "fts.txt")
                put("mime_type", "text/plain")
                put("sha256", "fts-schema-test-sha")
                put("size_bytes", 18)
                put("source_kind", "manual")
                put("category", "Notes")
                put("added_at", now)
                put("pass_a_done_at", now)
            })
            database.insertOrThrow("chunks", null, ContentValues().apply {
                put("document_id", documentId)
                put("ordinal", 0)
                put("text", "passport renewal note")
                put("char_start", 0)
                put("char_end", 21)
            })

            database.rawQuery(
                "SELECT rowid FROM chunks_fts WHERE chunks_fts MATCH ?",
                arrayOf("pass*")
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(documentId, database.rawQuery(
                    "SELECT document_id FROM chunks WHERE id = ?",
                    arrayOf(cursor.getLong(0).toString())
                ).use { chunkCursor ->
                    assertTrue(chunkCursor.moveToFirst())
                    chunkCursor.getLong(0)
                })
            }
            val chunkId = database.rawQuery(
                "SELECT id FROM chunks WHERE document_id = ?",
                arrayOf(documentId.toString())
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getLong(0)
            }
            database.execSQL("UPDATE chunks SET text = ? WHERE id = ?", arrayOf("driving licence note", chunkId))
            database.rawQuery(
                "SELECT COUNT(*) FROM chunks_fts WHERE chunks_fts MATCH ?",
                arrayOf("pass*")
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            database.rawQuery(
                "SELECT COUNT(*) FROM chunks_fts WHERE chunks_fts MATCH ?",
                arrayOf("licen*")
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
            database.delete("chunks", "id = ?", arrayOf(chunkId.toString()))
            database.rawQuery(
                "SELECT COUNT(*) FROM chunks_fts WHERE chunks_fts MATCH ?",
                arrayOf("licen*")
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            database.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'entity_date_interpretations'",
                null
            ).use { cursor -> assertTrue(cursor.moveToFirst()) }
        } finally {
            helper.close()
            context.deleteDatabase(Schema.DB_NAME)
        }
    }

    @Test
    fun purgePromotesLiveDuplicateEntitySourceBeforeCanonicalDocumentCascade() {
        withFreshDatabase { database, helper ->
            val deletedDocumentId = insertDocument(database, "deleted-source")
            val liveDocumentId = insertDocument(database, "live-source")
            val deletedChunkId = insertChunk(database, deletedDocumentId, "original GST value")
            val liveChunkId = insertChunk(database, liveDocumentId, "duplicate GST value")
            val entityId = insertEntity(database, deletedDocumentId, deletedChunkId, "GSTIN", "27AAAPA1234A1Z5")
            insertEntitySource(database, entityId, deletedDocumentId, deletedChunkId)
            insertEntitySource(database, entityId, liveDocumentId, liveChunkId)
            val deletedAt = System.currentTimeMillis()
            database.insertOrThrow("memories", null, ContentValues().apply {
                put("text", "deleted backing note")
                put("kind", "note")
                put("source_kind", "manual")
                put("document_id", deletedDocumentId)
                put("created_at", deletedAt)
                put("deleted_at", deletedAt)
            })
            database.execSQL("UPDATE documents SET deleted_at = ? WHERE id = ?", arrayOf(deletedAt, deletedDocumentId))

            assertEquals(1, runBlocking { SqliteSearchRepository(helper).purgeDeletedDocuments() })

            database.rawQuery("SELECT document_id, chunk_id FROM entities WHERE id = ?", arrayOf(entityId.toString())).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(liveDocumentId, cursor.getLong(0))
                assertEquals(liveChunkId, cursor.getLong(1))
            }
            assertZeroDerivedRows(database, deletedDocumentId, deletedChunkId)
            database.rawQuery("SELECT COUNT(*) FROM memories WHERE document_id = ?", arrayOf(deletedDocumentId.toString())).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun purgeClearsSupersededReferenceWhenReferencedVersionDisappears() {
        withFreshDatabase { database, helper ->
            val liveDocumentId = insertDocument(database, "old-version")
            val deletedDocumentId = insertDocument(database, "new-version")
            val liveChunkId = insertChunk(database, liveDocumentId, "old account")
            val deletedChunkId = insertChunk(database, deletedDocumentId, "new account")
            val oldEntityId = insertEntity(database, liveDocumentId, liveChunkId, "ACCOUNT_NO", "00123456789")
            val deletedEntityId = insertEntity(database, deletedDocumentId, deletedChunkId, "ACCOUNT_NO", "00987654321")
            database.execSQL("UPDATE entities SET superseded_by = ? WHERE id = ?", arrayOf(deletedEntityId, oldEntityId))
            database.execSQL("UPDATE documents SET deleted_at = ? WHERE id = ?", arrayOf(System.currentTimeMillis(), deletedDocumentId))

            assertEquals(1, runBlocking { SqliteSearchRepository(helper).purgeDeletedDocuments() })

            database.rawQuery("SELECT superseded_by FROM entities WHERE id = ?", arrayOf(oldEntityId.toString())).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.isNull(0))
            }
            assertZeroDerivedRows(database, deletedDocumentId, deletedChunkId)
            database.rawQuery("SELECT id FROM entities WHERE id = ?", arrayOf(deletedEntityId.toString())).use { cursor ->
                assertTrue(!cursor.moveToFirst())
            }
        }
    }

    @Test
    fun localDataPurgerClearsUserRowsAndFtsButKeepsSystemAliases() {
        withFreshDatabase { database, helper ->
            val now = System.currentTimeMillis()
            val documentId = insertDocument(database, "reset")
            val chunkId = insertChunk(database, documentId, "resettable local text")
            val entityId = insertEntity(database, documentId, chunkId, "PAN", "AAAPA1234A")
            insertEntitySource(database, entityId, documentId, chunkId)
            database.insertOrThrow("entity_date_interpretations", null, ContentValues().apply {
                put("entity_id", entityId)
                put("value", "2026-01-02")
                put("epoch_ms", now)
                put("created_at", now)
            })
            database.insertOrThrow("vector_meta", null, ContentValues().apply {
                put("chunk_id", chunkId)
                put("model_id", "test-model")
                put("vector_bytes", byteArrayOf(1, 2, 3))
            })
            database.insertOrThrow("qr_codes", null, ContentValues().apply {
                put("document_id", documentId)
                put("format", "QR_CODE")
                put("raw_value", "upi://pay")
            })
            val chatId = database.insertOrThrow("chats", null, ContentValues().apply {
                put("title", "reset")
                put("created_at", now)
                put("updated_at", now)
            })
            val messageId = database.insertOrThrow("messages", null, ContentValues().apply {
                put("chat_id", chatId)
                put("role", "user")
                put("text", "reset")
                put("created_at", now)
            })
            database.insertOrThrow("memories", null, ContentValues().apply {
                put("text", "reset")
                put("kind", "note")
                put("source_kind", "manual")
                put("message_id", messageId)
                put("document_id", documentId)
                put("created_at", now)
            })
            database.insertOrThrow("folders", null, ContentValues().apply {
                put("id", "reset-folder")
                put("uri", "content://test/reset-folder")
                put("display_name", "Reset folder")
                put("added_at", now)
            })
            database.insertOrThrow("import_failures", null, ContentValues().apply {
                put("uri", "content://test/reset-failure")
                put("display_name", "failed.txt")
                put("stage", "pass_a")
                put("reason", "test")
                put("failed_at", now)
            })
            database.insertOrThrow("recent_searches", null, ContentValues().apply {
                put("normalized_query", "reset")
                put("display_query", "reset")
                put("last_used_at", now)
            })
            database.insertOrThrow("settings", null, ContentValues().apply {
                put("key", "pass_b_state")
                put("value", "waiting")
                put("updated_at", now)
            })

            runBlocking { LocalDataPurger(helper).purge() }

            listOf(
                "documents", "chunks", "vector_meta", "entities", "entity_date_interpretations",
                "entity_sources", "qr_codes", "memories", "chats", "messages", "folders",
                "import_failures", "recent_searches", "settings", "chunks_fts"
            ).forEach { table ->
                database.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("$table should be empty", 0, cursor.getInt(0))
                }
            }
            database.rawQuery("SELECT COUNT(*) FROM entity_aliases", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue("schema-seeded aliases are not user data", cursor.getInt(0) > 0)
            }
        }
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

    private fun insertChunk(database: android.database.sqlite.SQLiteDatabase, documentId: Long, text: String): Long =
        database.insertOrThrow("chunks", null, ContentValues().apply {
            put("document_id", documentId)
            put("ordinal", 0)
            put("text", text)
            put("char_start", 0)
            put("char_end", text.length)
        })

    private fun insertEntity(
        database: android.database.sqlite.SQLiteDatabase,
        documentId: Long,
        chunkId: Long,
        type: String,
        value: String
    ): Long = database.insertOrThrow("entities", null, ContentValues().apply {
        put("type", type)
        put("value", value)
        put("document_id", documentId)
        put("chunk_id", chunkId)
        put("confidence", 1.0)
        put("checksum_ok", 1)
        put("is_current", 1)
        put("created_at", System.currentTimeMillis())
    })

    private fun insertEntitySource(
        database: android.database.sqlite.SQLiteDatabase,
        entityId: Long,
        documentId: Long,
        chunkId: Long
    ) {
        database.insertOrThrow("entity_sources", null, ContentValues().apply {
            put("entity_id", entityId)
            put("document_id", documentId)
            put("chunk_id", chunkId)
            put("created_at", System.currentTimeMillis())
        })
    }

    private fun assertZeroDerivedRows(database: android.database.sqlite.SQLiteDatabase, documentId: Long, chunkId: Long) {
        listOf("chunks", "entities", "qr_codes", "entity_sources").forEach { table ->
            database.rawQuery("SELECT COUNT(*) FROM $table WHERE document_id = ?", arrayOf(documentId.toString())).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
        database.rawQuery("SELECT COUNT(*) FROM vector_meta WHERE chunk_id = ?", arrayOf(chunkId.toString())).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        database.rawQuery("SELECT COUNT(*) FROM chunks_fts WHERE rowid = ?", arrayOf(chunkId.toString())).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
    }
}
