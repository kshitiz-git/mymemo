package app.m0.core.data.db

object Schema {

    const val DB_NAME = "m0.db"
    const val DB_VERSION = 9

    val CREATE_DOCUMENTS_TABLE = """
        CREATE TABLE IF NOT EXISTS documents (
            id              INTEGER PRIMARY KEY AUTOINCREMENT,
            uri             TEXT    NOT NULL,
            display_name    TEXT    NOT NULL,
            mime_type       TEXT    NOT NULL,
            sha256          TEXT    NOT NULL UNIQUE,
            size_bytes      INTEGER NOT NULL,
            page_count      INTEGER,
            page_extraction_truncated INTEGER NOT NULL DEFAULT 0,
            source_kind     TEXT    NOT NULL,
            folder_uri      TEXT,
            availability_state TEXT NOT NULL DEFAULT 'available',
            availability_reason TEXT,
            category        TEXT,
            thumb_path      TEXT,
            added_at        INTEGER NOT NULL,
            file_modified_at INTEGER,
            pass_a_done_at  INTEGER,
            pass_b_done_at  INTEGER,
            ocr_confidence  REAL,
            pinned          INTEGER NOT NULL DEFAULT 0,
            deleted_at      INTEGER
        );
    """.trimIndent()

    val CREATE_DOCUMENTS_INDEXES = listOf(
        "CREATE INDEX IF NOT EXISTS idx_documents_category ON documents(category) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_documents_added ON documents(added_at DESC) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_documents_passb ON documents(pass_b_done_at) WHERE pass_b_done_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_documents_mime ON documents(mime_type) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_documents_source ON documents(source_kind) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_documents_folder ON documents(folder_uri) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_documents_availability ON documents(availability_state) WHERE deleted_at IS NULL;"
    )

    val CREATE_CHUNKS_TABLE = """
        CREATE TABLE IF NOT EXISTS chunks (
            id           INTEGER PRIMARY KEY AUTOINCREMENT,
            document_id  INTEGER NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
            page         INTEGER,
            ordinal      INTEGER NOT NULL,
            text         TEXT    NOT NULL,
            char_start   INTEGER NOT NULL,
            char_end     INTEGER NOT NULL
        );
    """.trimIndent()

    val CREATE_CHUNKS_INDEX = "CREATE INDEX IF NOT EXISTS idx_chunks_doc ON chunks(document_id, ordinal);"

    val CREATE_VECTOR_META_TABLE = """
        CREATE TABLE IF NOT EXISTS vector_meta (
            chunk_id  INTEGER PRIMARY KEY REFERENCES chunks(id) ON DELETE CASCADE,
            model_id  TEXT NOT NULL,
            vector_bytes BLOB
        );
    """.trimIndent()

    val CREATE_VECTOR_META_INDEX = "CREATE INDEX IF NOT EXISTS idx_vector_meta_model ON vector_meta(model_id);"

    const val CREATE_FOLDERS_TABLE = """
        CREATE TABLE IF NOT EXISTS folders (
            id           TEXT PRIMARY KEY,
            uri          TEXT NOT NULL UNIQUE,
            display_name TEXT NOT NULL,
            selected     INTEGER NOT NULL DEFAULT 1,
            added_at     INTEGER NOT NULL
        );
    """

    /** Preferred engine where the device SQLite build ships FTS5. */
    val CREATE_CHUNKS_FTS5 = """
        CREATE VIRTUAL TABLE IF NOT EXISTS chunks_fts USING fts5(
            text,
            content='chunks',
            content_rowid='id',
            tokenize='unicode61 remove_diacritics 2'
        );
    """.trimIndent()

    /**
     * Android's platform SQLite does not guarantee FTS5. FTS4 has the same external-content
     * contract for this one-column index and remains fully local/offline.
     */
    val CREATE_CHUNKS_FTS4 = """
        CREATE VIRTUAL TABLE IF NOT EXISTS chunks_fts USING fts4(
            text,
            content='chunks',
            tokenize=unicode61 "remove_diacritics=2"
        );
    """.trimIndent()

    val CREATE_FTS5_TRIGGERS = listOf(
        """
        CREATE TRIGGER IF NOT EXISTS chunks_ai AFTER INSERT ON chunks BEGIN
            INSERT INTO chunks_fts(rowid, text) VALUES (new.id, new.text);
        END;
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS chunks_ad AFTER DELETE ON chunks BEGIN
            INSERT INTO chunks_fts(chunks_fts, rowid, text) VALUES('delete', old.id, old.text);
        END;
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS chunks_au AFTER UPDATE ON chunks BEGIN
            INSERT INTO chunks_fts(chunks_fts, rowid, text) VALUES('delete', old.id, old.text);
            INSERT INTO chunks_fts(rowid, text) VALUES (new.id, new.text);
        END;
        """.trimIndent()
    )

    val FTS5_TRIGGER_NAMES = listOf("chunks_ai", "chunks_ad", "chunks_au")

    /**
     * FTS4 external-content tables must remove the indexed row while the old content row is
     * still available, hence the BEFORE update/delete triggers.
     */
    val CREATE_FTS4_TRIGGERS = listOf(
        """
        CREATE TRIGGER IF NOT EXISTS chunks_fts4_ai AFTER INSERT ON chunks BEGIN
            INSERT INTO chunks_fts(rowid, text) VALUES (new.id, new.text);
        END;
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS chunks_fts4_bd BEFORE DELETE ON chunks BEGIN
            DELETE FROM chunks_fts WHERE rowid = old.id;
        END;
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS chunks_fts4_bu BEFORE UPDATE ON chunks BEGIN
            DELETE FROM chunks_fts WHERE rowid = old.id;
        END;
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS chunks_fts4_au AFTER UPDATE ON chunks BEGIN
            INSERT INTO chunks_fts(rowid, text) VALUES (new.id, new.text);
        END;
        """.trimIndent()
    )

    val FTS4_TRIGGER_NAMES = listOf("chunks_fts4_ai", "chunks_fts4_bd", "chunks_fts4_bu", "chunks_fts4_au")

    val CREATE_ENTITIES_TABLE = """
        CREATE TABLE IF NOT EXISTS entities (
            id            INTEGER PRIMARY KEY AUTOINCREMENT,
            type          TEXT    NOT NULL,
            value         TEXT,
            value_masked  TEXT,
            label         TEXT,
            document_id   INTEGER REFERENCES documents(id) ON DELETE CASCADE,
            chunk_id      INTEGER REFERENCES chunks(id)    ON DELETE CASCADE,
            page          INTEGER,
            char_start    INTEGER,
            char_end      INTEGER,
            confidence    REAL    NOT NULL,
            checksum_ok   INTEGER NOT NULL,
            valid_from    INTEGER,
            superseded_by INTEGER REFERENCES entities(id),
            is_current    INTEGER NOT NULL DEFAULT 1,
            date_ambiguous INTEGER NOT NULL DEFAULT 0,
            created_at    INTEGER NOT NULL
        );
    """.trimIndent()

    val CREATE_ENTITIES_INDEXES = listOf(
        "CREATE INDEX IF NOT EXISTS idx_entities_type_current ON entities(type, is_current, confidence DESC);",
        "CREATE INDEX IF NOT EXISTS idx_entities_value ON entities(type, value);",
        "CREATE INDEX IF NOT EXISTS idx_entities_doc ON entities(document_id);",
        "CREATE INDEX IF NOT EXISTS idx_entities_type_valid_from ON entities(type, valid_from DESC);"
    )

    val CREATE_ENTITY_DATE_INTERPRETATIONS_TABLE = """
        CREATE TABLE IF NOT EXISTS entity_date_interpretations (
            id          INTEGER PRIMARY KEY AUTOINCREMENT,
            entity_id   INTEGER NOT NULL REFERENCES entities(id) ON DELETE CASCADE,
            value       TEXT    NOT NULL,
            epoch_ms    INTEGER NOT NULL,
            created_at  INTEGER NOT NULL,
            UNIQUE(entity_id, value, epoch_ms)
        );
    """.trimIndent()

    val CREATE_ENTITY_DATE_INTERPRETATIONS_INDEX =
        "CREATE INDEX IF NOT EXISTS idx_entity_date_interpretations_entity ON entity_date_interpretations(entity_id);"

    /**
     * A reconciled entity has one canonical row but can be evidenced by more than one document.
     * This preserves the additional source without duplicating an exact value in exact retrieval.
     */
    val CREATE_ENTITY_SOURCES_TABLE = """
        CREATE TABLE IF NOT EXISTS entity_sources (
            id          INTEGER PRIMARY KEY AUTOINCREMENT,
            entity_id   INTEGER NOT NULL REFERENCES entities(id) ON DELETE CASCADE,
            document_id INTEGER NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
            chunk_id    INTEGER REFERENCES chunks(id) ON DELETE SET NULL,
            page        INTEGER,
            char_start  INTEGER,
            char_end    INTEGER,
            created_at  INTEGER NOT NULL,
            UNIQUE(entity_id, document_id, page, char_start, char_end)
        );
    """.trimIndent()

    val CREATE_ENTITY_SOURCES_INDEX =
        "CREATE INDEX IF NOT EXISTS idx_entity_sources_document ON entity_sources(document_id, entity_id);"

    val CREATE_QR_CODES_TABLE = """
        CREATE TABLE IF NOT EXISTS qr_codes (
            id          INTEGER PRIMARY KEY AUTOINCREMENT,
            document_id INTEGER NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
            page        INTEGER,
            format      TEXT NOT NULL,
            raw_value   TEXT NOT NULL,
            parsed_kind TEXT,
            parsed_label TEXT,
            bounds      TEXT
        );
    """.trimIndent()

    val CREATE_QR_CODES_INDEX = "CREATE INDEX IF NOT EXISTS idx_qr_codes_document ON qr_codes(document_id);"

    val CREATE_MEMORIES_TABLE = """
        CREATE TABLE IF NOT EXISTS memories (
            id          INTEGER PRIMARY KEY AUTOINCREMENT,
            text        TEXT    NOT NULL,
            kind        TEXT    NOT NULL,
            category    TEXT,
            pinned      INTEGER NOT NULL DEFAULT 0,
            source_kind TEXT    NOT NULL,
            message_id  INTEGER REFERENCES messages(id) ON DELETE SET NULL,
            document_id INTEGER REFERENCES documents(id) ON DELETE SET NULL,
            occurs_at   INTEGER,
            created_at  INTEGER NOT NULL,
            deleted_at  INTEGER,
            subject       TEXT,
            predicate     TEXT,
            object        TEXT,
            confidence    REAL    NOT NULL DEFAULT 1.0,
            origin        TEXT    NOT NULL DEFAULT 'user_command',
            is_current    INTEGER NOT NULL DEFAULT 1,
            superseded_by INTEGER REFERENCES memories(id) ON DELETE SET NULL,
            last_used_at  INTEGER,
            use_count     INTEGER NOT NULL DEFAULT 0
        );
    """.trimIndent()

    /**
     * Version 9 (PERSONAL_MEMORY_ARCHITECTURE.md §3). `origin` is the spec's `source`
     * (user_command | rule | model | document), renamed so it is not confused with the older
     * `source_kind` (manual | chat), which says where the text was typed, not how it was learned.
     * Order matters: these run before [CREATE_MEMORIES_INDEXES] on upgraded databases.
     */
    val MEMORIES_V9_COLUMNS = listOf(
        "subject TEXT" to "subject",
        "predicate TEXT" to "predicate",
        "object TEXT" to "object",
        "confidence REAL NOT NULL DEFAULT 1.0" to "confidence",
        "origin TEXT NOT NULL DEFAULT 'user_command'" to "origin",
        "is_current INTEGER NOT NULL DEFAULT 1" to "is_current",
        "superseded_by INTEGER REFERENCES memories(id) ON DELETE SET NULL" to "superseded_by",
        "last_used_at INTEGER" to "last_used_at",
        "use_count INTEGER NOT NULL DEFAULT 0" to "use_count"
    )

    val CREATE_MEMORIES_INDEXES = listOf(
        "CREATE INDEX IF NOT EXISTS idx_memories_created ON memories(created_at DESC) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_memories_document ON memories(document_id) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_memories_message ON memories(message_id) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_memories_current ON memories(is_current, kind) WHERE deleted_at IS NULL;",
        "CREATE INDEX IF NOT EXISTS idx_memories_subject ON memories(subject, predicate) WHERE deleted_at IS NULL;"
    )

    val CREATE_CHATS_TABLE = """
        CREATE TABLE IF NOT EXISTS chats (
            id         INTEGER PRIMARY KEY AUTOINCREMENT,
            title      TEXT,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            pinned     INTEGER NOT NULL DEFAULT 0,
            deleted_at INTEGER
        );
    """.trimIndent()

    val CREATE_MESSAGES_TABLE = """
        CREATE TABLE IF NOT EXISTS messages (
            id         INTEGER PRIMARY KEY AUTOINCREMENT,
            chat_id    INTEGER NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
            role       TEXT    NOT NULL,
            text       TEXT,
            answer_json TEXT,
            route      TEXT,
            latency_ms INTEGER,
            created_at INTEGER NOT NULL
        );
    """.trimIndent()

    val CREATE_MESSAGES_INDEX = "CREATE INDEX IF NOT EXISTS idx_messages_chat ON messages(chat_id, created_at);"

    val CREATE_ENTITY_ALIASES_TABLE = """
        CREATE TABLE IF NOT EXISTS entity_aliases (
            alias TEXT PRIMARY KEY,
            type  TEXT NOT NULL
        );
    """.trimIndent()

    val CREATE_IMPORT_FAILURES_TABLE = """
        CREATE TABLE IF NOT EXISTS import_failures (
            id           INTEGER PRIMARY KEY AUTOINCREMENT,
            uri          TEXT    NOT NULL,
            display_name TEXT    NOT NULL,
            stage        TEXT    NOT NULL,
            reason       TEXT    NOT NULL,
            failed_at    INTEGER NOT NULL,
            retry_after  INTEGER,
            folder_uri   TEXT,
            UNIQUE(uri, stage)
        );
    """.trimIndent()

    val CREATE_IMPORT_FAILURES_INDEX =
        "CREATE INDEX IF NOT EXISTS idx_import_failures_failed_at ON import_failures(failed_at DESC);"

    val CREATE_RECENT_SEARCHES_TABLE = """
        CREATE TABLE IF NOT EXISTS recent_searches (
            normalized_query TEXT PRIMARY KEY,
            display_query    TEXT    NOT NULL,
            last_used_at     INTEGER NOT NULL,
            use_count        INTEGER NOT NULL DEFAULT 1
        );
    """.trimIndent()

    val CREATE_RECENT_SEARCHES_INDEX =
        "CREATE INDEX IF NOT EXISTS idx_recent_searches_last_used ON recent_searches(last_used_at DESC);"

    val CREATE_SETTINGS_TABLE = """
        CREATE TABLE IF NOT EXISTS settings (
            key        TEXT PRIMARY KEY,
            value      TEXT NOT NULL,
            updated_at INTEGER NOT NULL
        );
    """.trimIndent()
}
