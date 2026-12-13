package app.m0.core.data.db

import android.content.Context
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

enum class FtsEngine {
    FTS5,
    FTS4
}

/**
 * Owns the single local database and its forward-only migrations. Keyword FTS is required
 * storage, not an optional enhancement: a database that cannot maintain local search is not
 * safe to open. FTS5 is used when supplied by the device; Android platform SQLite otherwise
 * uses an FTS4 external-content index with equivalent local-search semantics.
 */
class M0DatabaseHelper(context: Context) : SQLiteOpenHelper(context, Schema.DB_NAME, null, Schema.DB_VERSION) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)

        // These settings are intentionally modest so indexing can coexist with on-device models.
        // Android's SQLite API treats PRAGMAs that return their applied value as queries. In
        // particular, `mmap_size = ...` crashes when passed to execSQL on current Android.
        listOf(
            "PRAGMA synchronous = NORMAL",
            "PRAGMA temp_store = MEMORY",
            "PRAGMA cache_size = -8000", // ~8 MB
            "PRAGMA mmap_size = 67108864" // 64 MB
        ).forEach { pragma ->
            db.rawQuery(pragma, null).use { cursor ->
                while (cursor.moveToNext()) Unit
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createCurrentSchema(db)
        ensureFts(db, rebuild = true)
        seedEntityAliases(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        var version = oldVersion

        if (version < 2) {
            addColumnIfMissing(db, "documents", "pinned INTEGER NOT NULL DEFAULT 0", "pinned")
            db.execSQL(Schema.CREATE_VECTOR_META_TABLE)
            db.execSQL(Schema.CREATE_FOLDERS_TABLE)
            version = 2
        }

        if (version < 3) {
            addColumnIfMissing(db, "entities", "date_ambiguous INTEGER NOT NULL DEFAULT 0", "date_ambiguous")
            addColumnIfMissing(db, "vector_meta", "vector_bytes BLOB", "vector_bytes")
            createCurrentSchema(db)
            version = 3
        }

        if (version < 4) {
            // Version 4 makes the FTS external-content contract and query indexes explicit.
            createCurrentSchema(db)
            version = 4
        }

        if (version < 5) {
            // Kept as a distinct boundary for databases made during early MVP development.
            addColumnIfMissing(db, "vector_meta", "vector_bytes BLOB", "vector_bytes")
            createCurrentSchema(db)
            version = 5
        }

        if (version < 6) {
            addColumnIfMissing(db, "import_failures", "retry_after INTEGER", "retry_after")
            createCurrentSchema(db)
            version = 6
        }

        if (version < 7) {
            // Associates discovered SAF documents with the exact selected tree URI so folder
            // counts are derived from real rows rather than URI string-prefix guesses.
            addColumnIfMissing(db, "documents", "folder_uri TEXT", "folder_uri")
            createCurrentSchema(db)
            version = 7
        }

        if (version < 8) {
            addColumnIfMissing(db, "documents", "page_extraction_truncated INTEGER NOT NULL DEFAULT 0", "page_extraction_truncated")
            addColumnIfMissing(db, "documents", "availability_state TEXT NOT NULL DEFAULT 'available'", "availability_state")
            addColumnIfMissing(db, "documents", "availability_reason TEXT", "availability_reason")
            addColumnIfMissing(db, "qr_codes", "page INTEGER", "page")
            addColumnIfMissing(db, "import_failures", "folder_uri TEXT", "folder_uri")
            createCurrentSchema(db)
            version = 8
        }

        if (version < 9) {
            // Personal memory kinds, supersession and usage (PERSONAL_MEMORY_ARCHITECTURE.md §3).
            // Additive only: every existing row keeps its text and becomes current, origin
            // user_command, confidence 1.0, which is what a note the user saved already was.
            createCurrentSchema(db)
            version = 9
        }

        check(version == newVersion) { "Unsupported database migration $oldVersion -> $newVersion" }
        ensureFts(db, rebuild = true)
        seedEntityAliases(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // Normal opens only verify the structural contract. SQLite commits table+trigger writes
        // atomically, so rebuilding every launch adds I/O without improving correctness.
        ensureFts(db, rebuild = false)
    }

    private fun createCurrentSchema(db: SQLiteDatabase) {
        db.execSQL(Schema.CREATE_DOCUMENTS_TABLE)
        ensureDocumentColumns(db)
        Schema.CREATE_DOCUMENTS_INDEXES.forEach(db::execSQL)

        db.execSQL(Schema.CREATE_CHUNKS_TABLE)
        db.execSQL(Schema.CREATE_CHUNKS_INDEX)
        db.execSQL(Schema.CREATE_VECTOR_META_TABLE)
        db.execSQL(Schema.CREATE_VECTOR_META_INDEX)

        db.execSQL(Schema.CREATE_ENTITIES_TABLE)
        Schema.CREATE_ENTITIES_INDEXES.forEach(db::execSQL)
        db.execSQL(Schema.CREATE_ENTITY_DATE_INTERPRETATIONS_TABLE)
        db.execSQL(Schema.CREATE_ENTITY_DATE_INTERPRETATIONS_INDEX)
        db.execSQL(Schema.CREATE_ENTITY_SOURCES_TABLE)
        db.execSQL(Schema.CREATE_ENTITY_SOURCES_INDEX)

        db.execSQL(Schema.CREATE_QR_CODES_TABLE)
        addColumnIfMissing(db, "qr_codes", "page INTEGER", "page")
        db.execSQL(Schema.CREATE_QR_CODES_INDEX)

        db.execSQL(Schema.CREATE_CHATS_TABLE)
        db.execSQL(Schema.CREATE_MESSAGES_TABLE)
        db.execSQL(Schema.CREATE_MESSAGES_INDEX)
        db.execSQL(Schema.CREATE_MEMORIES_TABLE)
        Schema.MEMORIES_V9_COLUMNS.forEach { (definition, name) ->
            addColumnIfMissing(db, "memories", definition, name)
        }
        Schema.CREATE_MEMORIES_INDEXES.forEach(db::execSQL)

        db.execSQL(Schema.CREATE_ENTITY_ALIASES_TABLE)
        db.execSQL(Schema.CREATE_FOLDERS_TABLE)
        db.execSQL(Schema.CREATE_IMPORT_FAILURES_TABLE)
        addColumnIfMissing(db, "import_failures", "retry_after INTEGER", "retry_after")
        addColumnIfMissing(db, "import_failures", "folder_uri TEXT", "folder_uri")
        db.execSQL(Schema.CREATE_IMPORT_FAILURES_INDEX)
        db.execSQL(Schema.CREATE_RECENT_SEARCHES_TABLE)
        db.execSQL(Schema.CREATE_RECENT_SEARCHES_INDEX)
        db.execSQL(Schema.CREATE_SETTINGS_TABLE)
    }

    /**
     * `CREATE TABLE IF NOT EXISTS` never adds columns to a database created by an older app
     * version. These must exist before [Schema.CREATE_DOCUMENTS_INDEXES] runs: old v1/v2
     * databases otherwise fail while creating `idx_documents_folder` during a multi-step upgrade.
     */
    private fun ensureDocumentColumns(db: SQLiteDatabase) {
        addColumnIfMissing(db, "documents", "page_extraction_truncated INTEGER NOT NULL DEFAULT 0", "page_extraction_truncated")
        addColumnIfMissing(db, "documents", "folder_uri TEXT", "folder_uri")
        addColumnIfMissing(db, "documents", "availability_state TEXT NOT NULL DEFAULT 'available'", "availability_state")
        addColumnIfMissing(db, "documents", "availability_reason TEXT", "availability_reason")
        addColumnIfMissing(db, "documents", "pinned INTEGER NOT NULL DEFAULT 0", "pinned")
    }

    /** Returns the verified local FTS implementation used by this database. */
    fun ftsEngine(): FtsEngine = findFtsEngine(readableDatabase)
        ?: error("Local keyword-search table is unavailable")

    /**
     * Creates an external-content FTS table and matching sync triggers, then rebuilds it from
     * chunks. FTS4 is a compatibility fallback only when platform SQLite explicitly lacks FTS5;
     * it is not a silent failure path or a degraded no-search mode.
     */
    private fun ensureFts(db: SQLiteDatabase, rebuild: Boolean) {
        if (!tableExists(db, "chunks")) return

        var repairedStructure = false
        var engine = findFtsEngine(db)
        if (!db.isReadOnly) {
            if (engine == null) {
                engine = createFtsTable(db)
                repairedStructure = true
            }
            val triggers = engine.triggerDefinitions()
            engine.triggerNames().forEachIndexed { index, triggerName ->
                if (!triggerExists(db, triggerName)) {
                    db.execSQL(triggers[index])
                    repairedStructure = true
                }
            }
        }

        engine = engine ?: findFtsEngine(db)
        check(engine != null) { "SQLite FTS table chunks_fts is unavailable or unsupported" }

        engine.triggerNames().forEach { triggerName ->
            check(triggerExists(db, triggerName)) { "SQLite FTS trigger $triggerName is missing" }
        }

        if (!db.isReadOnly && (rebuild || repairedStructure)) {
            db.execSQL("INSERT INTO chunks_fts(chunks_fts) VALUES('rebuild')")
        }
    }

    private fun createFtsTable(db: SQLiteDatabase): FtsEngine = try {
        db.execSQL(Schema.CREATE_CHUNKS_FTS5)
        FtsEngine.FTS5
    } catch (exception: SQLiteException) {
        if (exception.message?.contains("no such module: fts5", ignoreCase = true) != true) {
            throw exception
        }
        db.execSQL(Schema.CREATE_CHUNKS_FTS4)
        FtsEngine.FTS4
    }

    private fun findFtsEngine(db: SQLiteDatabase): FtsEngine? {
        val ftsSql = db.rawQuery(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'chunks_fts'",
            null
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        return when {
            ftsSql?.contains("fts5", ignoreCase = true) == true -> FtsEngine.FTS5
            ftsSql?.contains("fts4", ignoreCase = true) == true -> FtsEngine.FTS4
            else -> null
        }
    }

    private fun FtsEngine.triggerDefinitions(): List<String> = when (this) {
        FtsEngine.FTS5 -> Schema.CREATE_FTS5_TRIGGERS
        FtsEngine.FTS4 -> Schema.CREATE_FTS4_TRIGGERS
    }

    fun checkpointWal() {
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
            while (cursor.moveToNext()) Unit
        }
    }

    private fun FtsEngine.triggerNames(): List<String> = when (this) {
        FtsEngine.FTS5 -> Schema.FTS5_TRIGGER_NAMES
        FtsEngine.FTS4 -> Schema.FTS4_TRIGGER_NAMES
    }

    private fun tableExists(db: SQLiteDatabase, tableName: String): Boolean = db.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
        arrayOf(tableName)
    ).use { it.moveToFirst() }

    private fun triggerExists(db: SQLiteDatabase, triggerName: String): Boolean = db.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND name = ?",
        arrayOf(triggerName)
    ).use { it.moveToFirst() }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, columnDefinition: String, columnName: String) {
        if (!tableExists(db, table)) return
        val exists = db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == columnName) {
                    found = true
                    break
                }
            }
            found
        }
        if (!exists) db.execSQL("ALTER TABLE $table ADD COLUMN $columnDefinition")
    }

    private fun seedEntityAliases(db: SQLiteDatabase) {
        val seeds = listOf(
            Pair("gst", "GSTIN"), Pair("gstin", "GSTIN"), Pair("gst number", "GSTIN"),
            Pair("\u091c\u0940\u090f\u0938\u091f\u0940", "GSTIN"), Pair("pan", "PAN"), Pair("pan card", "PAN"),
            Pair("\u092a\u0948\u0928", "PAN"), Pair("aadhaar", "AADHAAR"), Pair("aadhar", "AADHAAR"),
            Pair("\u0906\u0927\u093e\u0930", "AADHAAR"), Pair("ifsc", "IFSC"), Pair("ifsc code", "IFSC"),
            Pair("\u0906\u0908\u090f\u092b\u090f\u0938\u0938\u0940", "IFSC"), Pair("account", "ACCOUNT_NO"),
            Pair("account number", "ACCOUNT_NO"), Pair("khata", "ACCOUNT_NO"),
            Pair("\u0916\u093e\u0924\u093e", "ACCOUNT_NO"), Pair("upi", "QR"), Pair("qr", "QR")
        )

        // Before 2026-11-24 the Hindi seeds above were stored double-encoded (UTF-8 read as
        // Windows-1252), so no question ever matched them. Remove those dead rows.
        db.delete("entity_aliases", "alias IN (" + MISENCODED_HINDI_SEEDS.joinToString { "?" } + ")", MISENCODED_HINDI_SEEDS)

        val statement = db.compileStatement("INSERT OR IGNORE INTO entity_aliases(alias, type) VALUES (?, ?)")
        try {
            seeds.forEach { (alias, type) ->
                statement.bindString(1, alias)
                statement.bindString(2, type)
                statement.executeInsert()
            }
        } finally {
            statement.close()
        }
    }

    companion object {
        /** The five Hindi alias seeds as they were stored before 2026-11-24 (see [seedEntityAliases]). */
        private val MISENCODED_HINDI_SEEDS = arrayOf(
            "\u00e0\u00a4\u0153\u00e0\u00a5\u20ac\u00e0\u00a4\u008f\u00e0\u00a4\u00b8\u00e0\u00a4\u0178\u00e0\u00a5\u20ac",
            "\u00e0\u00a4\u00aa\u00e0\u00a5\u02c6\u00e0\u00a4\u00a8",
            "\u00e0\u00a4\u2020\u00e0\u00a4\u00a7\u00e0\u00a4\u00be\u00e0\u00a4\u00b0",
            "\u00e0\u00a4\u2020\u00e0\u00a4\u02c6\u00e0\u00a4\u008f\u00e0\u00a4\u00ab\u00e0\u00a4\u008f\u00e0\u00a4\u00b8\u00e0\u00a4\u00b8\u00e0\u00a5\u20ac",
            "\u00e0\u00a4\u2013\u00e0\u00a4\u00be\u00e0\u00a4\u00a4\u00e0\u00a4\u00be"
        )

        @Volatile
        private var instance: M0DatabaseHelper? = null

        fun getInstance(context: Context): M0DatabaseHelper =
            instance ?: synchronized(this) {
                instance ?: M0DatabaseHelper(context.applicationContext).also { helper ->
                    helper.writableDatabase
                    instance = helper
                }
            }

        fun resetInstanceForTesting() {
            synchronized(this) {
                instance?.close()
                instance = null
            }
        }
    }
}
