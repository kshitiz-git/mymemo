package app.m0.core.data.repository

import android.database.sqlite.SQLiteDatabase
import app.m0.core.data.db.M0DatabaseHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Permanently removes the user's local M0 records while retaining the database schema and the
 * immutable entity-alias catalogue that ships with the app. It never touches SAF originals or
 * persisted URI permissions: those are intentionally outside M0's local index.
 */
class LocalDataPurger(
    private val dbHelper: M0DatabaseHelper
) {

    suspend fun purge(): LocalDataPurgeResult = withContext(Dispatchers.IO) {
        val database = dbHelper.writableDatabase
        database.beginTransaction()
        try {
            // Clear dependent rows explicitly so this remains correct even if a future schema
            // changes a foreign-key action. Deleting chunks invokes the FTS synchronization
            // trigger, so the keyword index is cleared in the same SQLite transaction.
            // entities has a self-referential superseded_by FK. Clear links before deleting rows.
            database.execSQL("UPDATE entities SET superseded_by = NULL WHERE superseded_by IS NOT NULL")
            USER_TABLES_IN_DELETE_ORDER.forEach { table -> database.delete(table, null, null) }
            database.execSQL(
                "DELETE FROM sqlite_sequence WHERE name IN (${AUTOINCREMENT_TABLES.joinToString(",") { "'$it'" }})"
            )
            verifyEmpty(database)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }

        // Compact only after a committed purge. A failure here must be surfaced: otherwise UI
        // could claim a completed reset while old pages are still retained in the local DB file.
        database.execSQL("VACUUM")
        ImportStatusNotifier.notifyChanged()
        LocalDataPurgeResult
    }

    private fun verifyEmpty(database: SQLiteDatabase) {
        USER_TABLES_TO_VERIFY.forEach { table ->
            check(rowCount(database, table) == 0) { "Local reset left rows in $table" }
        }
        check(rowCount(database, "chunks_fts") == 0) { "Local reset left rows in chunks_fts" }
    }

    private fun rowCount(database: SQLiteDatabase, table: String): Int = database.rawQuery(
        "SELECT COUNT(*) FROM $table",
        null
    ).use { cursor ->
        check(cursor.moveToFirst()) { "Could not verify local reset for $table" }
        cursor.getInt(0)
    }

    private companion object {
        // entity_aliases is deliberately absent: it is fixed application metadata seeded when
        // the schema is created, not a user-created or imported record.
        val USER_TABLES_IN_DELETE_ORDER = listOf(
            "entity_date_interpretations",
            "entity_sources",
            "vector_meta",
            "qr_codes",
            "entities",
            "chunks",
            "memories",
            "messages",
            "chats",
            "documents",
            "folders",
            "import_failures",
            "recent_searches",
            "settings"
        )

        val USER_TABLES_TO_VERIFY = listOf(
            "documents",
            "chunks",
            "vector_meta",
            "entities",
            "entity_date_interpretations",
            "entity_sources",
            "qr_codes",
            "memories",
            "chats",
            "messages",
            "folders",
            "import_failures",
            "recent_searches",
            "settings"
        )

        val AUTOINCREMENT_TABLES = listOf(
            "documents",
            "chunks",
            "entities",
            "entity_date_interpretations",
            "entity_sources",
            "qr_codes",
            "memories",
            "chats",
            "messages",
            "import_failures"
        )
    }
}

/** A singleton result keeps the reset API explicit without exposing implementation details. */
data object LocalDataPurgeResult
