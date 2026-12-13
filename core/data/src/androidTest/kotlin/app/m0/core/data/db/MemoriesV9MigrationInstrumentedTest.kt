package app.m0.core.data.db

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A version-8 database keeps every memory and gains the version-9 columns with safe values. */
@RunWith(AndroidJUnit4::class)
class MemoriesV9MigrationInstrumentedTest {

    @Test
    fun upgradeFromVersion8KeepsMemoriesAndAddsColumns() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(Schema.DB_NAME)
        val path = context.getDatabasePath(Schema.DB_NAME).apply { parentFile?.mkdirs() }

        SQLiteDatabase.openOrCreateDatabase(path, null).use { v8 ->
            v8.execSQL(
                """
                CREATE TABLE memories (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, kind TEXT NOT NULL,
                    category TEXT, pinned INTEGER NOT NULL DEFAULT 0, source_kind TEXT NOT NULL,
                    message_id INTEGER, document_id INTEGER, occurs_at INTEGER,
                    created_at INTEGER NOT NULL, deleted_at INTEGER
                )
                """.trimIndent()
            )
            v8.execSQL(
                "INSERT INTO memories(text, kind, source_kind, created_at) VALUES ('my wifi is 32010', 'note', 'chat', 1)"
            )
            v8.version = 8
        }

        val helper = M0DatabaseHelper(context)
        try {
            val db = helper.writableDatabase
            assertEquals(Schema.DB_VERSION, db.version)
            val columns = db.rawQuery("PRAGMA table_info(memories)", null).use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }
            Schema.MEMORIES_V9_COLUMNS.forEach { (_, name) -> assertTrue("missing $name", name in columns) }
            db.rawQuery(
                "SELECT text, is_current, origin, confidence, use_count FROM memories",
                null
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("my wifi is 32010", cursor.getString(0))
                assertEquals(1, cursor.getInt(1))
                assertEquals("user_command", cursor.getString(2))
                assertEquals(1.0, cursor.getDouble(3), 0.0)
                assertEquals(0, cursor.getInt(4))
            }
        } finally {
            helper.close()
            context.deleteDatabase(Schema.DB_NAME)
        }
    }
}
