package app.m0.core.data.repository

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.OpenableColumns
import app.m0.core.data.db.FtsEngine
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.memory.AlwaysOnBlock
import app.m0.core.data.memory.AlwaysOnCandidate
import app.m0.core.data.memory.AlwaysOnMemory
import app.m0.core.data.memory.ExistingMemory
import app.m0.core.data.memory.ForgetTopicMatcher
import app.m0.core.data.memory.MemoryOrigin
import app.m0.core.data.memory.MemorySupersession
import app.m0.core.data.memory.MemoryWrite
import app.m0.core.data.memory.MemoryWriteOutcome
import app.m0.core.data.memory.SupersessionPlan
import app.m0.core.data.memory.chatProvenanceOf
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ConfirmationStatus
import app.m0.core.domain.model.ExtractedField
import app.m0.core.domain.model.FailedFileItem
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.FolderItem
import app.m0.core.domain.model.ImportStatusState
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.MemoryKind
import app.m0.core.domain.model.MemoryType
import app.m0.core.domain.model.PreviewDocument
import app.m0.core.domain.model.SearchResultItem
import app.m0.core.domain.model.SourceProvenance
import app.m0.core.domain.repository.DocumentDeletionImpact
import app.m0.core.domain.repository.FolderRepository
import app.m0.core.domain.repository.DocumentPreviewRepository
import app.m0.core.domain.repository.MemoryRepository
import app.m0.core.domain.repository.SearchRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID

class SqliteMemoryRepository(
    private val dbHelper: M0DatabaseHelper
) : MemoryRepository {

    private val refreshSignal = MutableStateFlow(0L)

    /**
     * Supplied by the application so a saved note runs through the same deterministic identifier
     * extraction as an imported document. It is a lambda rather than a dependency because the
     * extractor lives above this module, and inverting that would invert the whole build graph.
     *
     * `(database, documentId, chunkId, text, timestamp)`, called inside the caller's transaction.
     */
    var entityIndexer: ((SQLiteDatabase, Long, Long, String, Long) -> Unit)? = null

    /**
     * Supplied by the application to schedule the background purge (STORAGE_AND_DB.md §3) after a
     * soft delete. Soft delete hides content at once; only the purge removes chunks, FTS rows,
     * vectors and entities from disk. A lambda keeps WorkManager out of this module.
     */
    var onContentSoftDeleted: (() -> Unit)? = null

    override fun getMemories(): Flow<List<MemoryItem>> = refreshSignal.map {
        queryMemories()
    }.flowOn(Dispatchers.IO)

    override fun getMemoryById(id: String): Flow<MemoryItem?> = refreshSignal.map {
        queryMemories().find { it.id == id }
    }.flowOn(Dispatchers.IO)

    override fun getMemoriesByCategory(category: Category): Flow<List<MemoryItem>> = refreshSignal.map {
        queryMemories().filter { it.category == category }
    }.flowOn(Dispatchers.IO)

    override suspend fun togglePin(id: String) {
        val numericId = id.numericIdOrNull() ?: return
        val table = if (id.startsWith("doc_")) "documents" else "memories"
        dbHelper.writableDatabase.execSQL(
            "UPDATE $table SET pinned = (1 - pinned) WHERE id = ?",
            arrayOf(numericId)
        )
        refreshSignal.value = System.currentTimeMillis()
    }

    override suspend fun updateMemory(id: String, title: String, category: Category, isPinned: Boolean) {
        val numericId = id.numericIdOrNull() ?: return
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return
        val db = dbHelper.writableDatabase

        db.beginTransaction()
        try {
            if (id.startsWith("doc_")) {
                db.update(
                    "documents",
                    ContentValues().apply {
                        put("display_name", cleanTitle)
                        put("category", category.name)
                        put("pinned", if (isPinned) 1 else 0)
                    },
                    "id = ?",
                    arrayOf(numericId.toString())
                )
            } else {
                val documentId = linkedDocumentId(db, numericId)
                db.update(
                    "memories",
                    ContentValues().apply {
                        put("text", cleanTitle)
                        put("category", category.name)
                        put("pinned", if (isPinned) 1 else 0)
                    },
                    "id = ?",
                    arrayOf(numericId.toString())
                )
                if (documentId != null) {
                    db.update(
                        "documents",
                        ContentValues().apply {
                            put("display_name", internalDocumentName(cleanTitle))
                            put("category", category.name)
                        },
                        "id = ?",
                        arrayOf(documentId.toString())
                    )
                    // Typed memories have one source chunk. Updating it fires the FTS update trigger.
                    db.update(
                        "chunks",
                        ContentValues().apply {
                            put("text", cleanTitle)
                            put("char_end", cleanTitle.length)
                        },
                        "document_id = ?",
                        arrayOf(documentId.toString())
                    )
                    invalidateEmbeddingsAfterTextEdit(db, documentId)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        ImportStatusNotifier.notifyChanged() // after commit, so the re-embed sees the cleared stamp
        refreshSignal.value = System.currentTimeMillis()
    }

    override suspend fun deleteMemory(id: String) {
        val numericId = id.numericIdOrNull() ?: return
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()

        db.beginTransaction()
        try {
            if (id.startsWith("doc_")) {
                softDeleteDocuments(db, listOf(numericId), now)
            } else {
                softDeleteMemories(db, listOf(numericId), now)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshSignal.value = now
        onContentSoftDeleted?.invoke()
    }

    override suspend fun undoSavedMemory(id: String) {
        if (!id.startsWith("mem_")) return deleteMemory(id)
        val numericId = id.numericIdOrNull() ?: return
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        var restored = 0
        db.beginTransaction()
        try {
            restored = restoreSupersededBy(db, numericId, now)
            softDeleteMemories(db, listOf(numericId), now)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshSignal.value = now
        onContentSoftDeleted?.invoke()
        // A restored value has a new document with no vector yet; this queues the embedding.
        if (restored > 0) ImportStatusNotifier.notifyChanged()
    }

    /**
     * Makes the rows that [memoryId] superseded current again. Each gets a fresh document: the one it
     * had was soft-deleted at supersession and may already be purged, and reviving a half-purged
     * document would leave it unsearchable. The old document stays deleted for the purge to finish.
     */
    private fun restoreSupersededBy(db: SQLiteDatabase, memoryId: Long, now: Long): Int {
        class Replaced(val id: Long, val text: String, val category: Category, val sourceKind: String)
        val rows = db.rawQuery(
            "SELECT id, text, category, source_kind FROM memories WHERE superseded_by = ? AND deleted_at IS NULL",
            arrayOf(memoryId.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        Replaced(
                            id = cursor.getLong(0),
                            text = cursor.getString(1),
                            category = cursor.getString(2).toCategory(),
                            sourceKind = if (cursor.isNull(3)) "manual" else cursor.getString(3)
                        )
                    )
                }
            }
        }
        rows.forEach { row ->
            val documentId = insertMemoryDocument(db, row.text.trim(), row.category, row.sourceKind, now)
            db.execSQL(
                "UPDATE memories SET is_current = 1, superseded_by = NULL, document_id = ? WHERE id = ?",
                arrayOf<Any>(documentId, row.id)
            )
        }
        return rows.size
    }

    /**
     * The one delete path for typed memories: the row is soft-deleted and so is its `m0://memory/`
     * document, which is what lets `DeletedContentPurgeWorker` remove the chunk, FTS row and vector.
     * [deleteMemory] and [forgetTopic] both end here. Runs inside the caller's transaction.
     */
    private fun softDeleteMemories(db: SQLiteDatabase, memoryIds: List<Long>, now: Long) {
        val documentIds = mutableListOf<Long>()
        memoryIds.forEach { memoryId ->
            linkedDocumentId(db, memoryId)?.let(documentIds::add)
            db.execSQL("UPDATE memories SET deleted_at = ? WHERE id = ? AND deleted_at IS NULL", arrayOf(now, memoryId))
        }
        if (documentIds.isNotEmpty()) softDeleteDocuments(db, documentIds, now)
    }

    override suspend fun countMemoriesAbout(topic: String): Int = withContext(Dispatchers.IO) {
        topicMatches(dbHelper.readableDatabase, topic).count { it.isCurrent }
    }

    override suspend fun forgetTopic(topic: String): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        var removedCurrent = 0
        var removedAny = false
        db.beginTransaction()
        try {
            // Read inside the transaction so a memory saved a moment ago cannot slip past the match.
            val matches = topicMatches(db, topic)
            if (matches.isNotEmpty()) {
                // Rows a newer value replaced stay on disk as history. They are the user's words about
                // the topic too, so they go with it.
                softDeleteMemories(db, matches.map { it.id }, now)
                removedCurrent = matches.count { it.isCurrent }
                removedAny = true
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (removedAny) {
            refreshSignal.value = now
            onContentSoftDeleted?.invoke()
        }
        removedCurrent
    }

    private data class TopicMatch(val id: Long, val isCurrent: Boolean)

    private fun topicMatches(db: SQLiteDatabase, topic: String): List<TopicMatch> {
        if (ForgetTopicMatcher.topicWords(topic).isEmpty()) return emptyList()
        return db.rawQuery(
            "SELECT id, text, subject, object, is_current FROM memories WHERE deleted_at IS NULL",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val text = cursor.getString(1).orEmpty()
                    val subject = if (cursor.isNull(2)) null else cursor.getString(2)
                    val objectText = if (cursor.isNull(3)) null else cursor.getString(3)
                    if (ForgetTopicMatcher.matches(topic, text, subject, objectText)) {
                        add(TopicMatch(cursor.getLong(0), cursor.getInt(4) == 1))
                    }
                }
            }
        }
    }

    /**
     * The always-on memory layer for one prompt (architecture doc §5 steps 1 and 5): pinned memories
     * and every current explicit, note, identity and preference memory, packed under
     * `contextTokens x 0.25`. A read, so it is safe on any thread.
     */
    fun loadAlwaysOn(contextTokens: Int): AlwaysOnBlock {
        val budget = AlwaysOnMemory.budgetTokens(contextTokens)
        if (budget <= 0) return AlwaysOnBlock.EMPTY
        val kinds = AlwaysOnMemory.ALWAYS_ON_KINDS
        val candidates = dbHelper.readableDatabase.rawQuery(
            """
            SELECT m.id, m.text, m.kind, m.pinned, m.created_at
            FROM memories m
            LEFT JOIN documents d ON d.id = m.document_id
            WHERE m.is_current = 1
              AND m.deleted_at IS NULL
              AND (m.document_id IS NULL OR d.deleted_at IS NULL)
              AND (m.pinned = 1 OR m.kind IN (${kinds.joinToString(",") { "?" }}))
            ORDER BY CASE
                         WHEN m.pinned = 1 THEN 0
                         WHEN m.kind IN ('explicit', 'note') THEN 1
                         WHEN m.kind = 'identity' THEN 2
                         ELSE 3
                     END,
                     m.created_at DESC, m.id DESC
            LIMIT $ALWAYS_ON_ROW_LIMIT
            """.trimIndent(),
            kinds.toTypedArray()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        AlwaysOnCandidate(
                            id = cursor.getLong(0),
                            text = cursor.getString(1).orEmpty(),
                            kind = cursor.getString(2).orEmpty(),
                            pinned = cursor.getInt(3) == 1,
                            createdAt = cursor.getLong(4)
                        )
                    )
                }
            }
        }
        return AlwaysOnMemory.pack(candidates, budget)
    }

    /**
     * Counts one use for every memory that went into a prompt: `use_count + 1, last_used_at = now`.
     * Best effort by design: a failure here must never fail the answer, so it is swallowed.
     */
    fun recordMemoryUse(memoryIds: List<Long>, now: Long = System.currentTimeMillis()) {
        if (memoryIds.isEmpty()) return
        runCatching {
            dbHelper.writableDatabase.execSQL(
                "UPDATE memories SET use_count = use_count + 1, last_used_at = ? WHERE id IN (${memoryIds.placeholders()})",
                arrayOf<Any>(now, *memoryIds.toTypedArray())
            )
        }.onFailure { android.util.Log.w("SqliteMemoryRepository", "Could not record memory use", it) }
    }

    override suspend fun documentDeletionImpact(id: String): DocumentDeletionImpact? {
        if (!id.startsWith("doc_")) return null
        val numericId = id.numericIdOrNull() ?: return null
        return withContext(Dispatchers.IO) { documentDeletionImpact(dbHelper.readableDatabase, listOf(numericId)) }
    }

    override suspend fun addTypedMemory(text: String, category: Category): MemoryItem =
        addTypedMemory(text, category, sourceMessageId = null)

    override suspend fun addTypedMemory(text: String, category: Category, sourceMessageId: Long?): MemoryItem {
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        val memory: MemoryItem

        db.beginTransaction()
        try {
            memory = addTypedMemoryInTransaction(db, text, category, sourceMessageId, now)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(now)
        // The new memory's chunk has no vector yet; this wakes the semantic rebuild (after commit).
        ImportStatusNotifier.notifyChanged()
        return memory
    }

    /**
     * Lets a caller that already owns the database transaction (chat send/delete flows) create a
     * fully indexed saved memory without a nested SQLite transaction.
     */
    fun addTypedMemoryInTransaction(
        db: SQLiteDatabase,
        text: String,
        category: Category,
        sourceMessageId: Long?,
        now: Long = System.currentTimeMillis()
    ): MemoryItem = writeMemoryInTransaction(db, text, category, sourceMessageId, now, MemoryWrite.NOTE).item

    /**
     * Writes one typed memory (kind, subject/predicate/object, confidence, origin) inside the
     * caller's transaction, with supersession (architecture doc §3): the same fact already current
     * writes nothing; a newer value for a single-valued slot such as the user's name marks the old row
     * `is_current = 0, superseded_by = new` in this same transaction. A replaced row keeps its text as
     * history but its document is soft-deleted, so the old value cannot be retrieved or embedded again.
     * The caller schedules the purge after commit when [MemoryWriteOutcome.supersededCount] is above zero.
     */
    fun writeMemoryInTransaction(
        db: SQLiteDatabase,
        text: String,
        category: Category,
        sourceMessageId: Long?,
        now: Long = System.currentTimeMillis(),
        write: MemoryWrite = MemoryWrite.NOTE
    ): MemoryWriteOutcome {
        val cleanText = text.trim()
        require(cleanText.isNotBlank()) { "A saved memory cannot be blank" }
        val plan = MemorySupersession.plan(write, currentMemoriesOfSubject(db, write.subject))
        if (plan is SupersessionPlan.Skip) {
            val existing = loadTypedMemoryItem(db, plan.existingId)
            if (existing != null) return MemoryWriteOutcome(existing, created = false)
        }
        val supersedeIds = (plan as? SupersessionPlan.Insert)?.supersedeIds.orEmpty()
        val documentName = internalDocumentName(cleanText)
        val sourceKind = if (sourceMessageId == null) "manual" else "chat"
        val documentId = insertMemoryDocument(db, cleanText, category, sourceKind, now)
        // chunks_ai maintains the external-content FTS5 row in this same transaction.
        val memoryId = db.insertOrThrow(
                "memories",
                null,
                ContentValues().apply {
                    put("text", cleanText)
                    put("kind", write.kind)
                    put("category", category.name)
                    put("pinned", 0)
                    put("source_kind", sourceKind)
                    if (sourceMessageId != null) put("message_id", sourceMessageId)
                    put("document_id", documentId)
                    put("created_at", now)
                    write.subject?.let { put("subject", it) }
                    write.predicate?.let { put("predicate", it) }
                    write.objectText?.let { put("object", it) }
                    put("confidence", write.confidence)
                    put("origin", write.origin)
                }
            )
        if (supersedeIds.isNotEmpty()) markSuperseded(db, supersedeIds, memoryId, now)
        val item = MemoryItem(
            id = "mem_$memoryId",
            title = formatMemoryTitle(cleanText),
            subtitle = cleanText,
            category = category,
            fileType = FileType.Text,
            kind = MemoryKind.TypedMemory,
            isPinned = false,
            addedDateFormatted = "Just now",
            source = SourceProvenance(
                documentId = "doc_$documentId",
                filename = documentName,
                fileType = FileType.Text,
                fileSizeBytes = cleanText.toByteArray(Charsets.UTF_8).size.toLong(),
                addedDateFormatted = "Just now",
                contentSnippet = cleanText
            ),
            rawText = cleanText,
            memoryType = write.type,
            isLearned = write.origin == MemoryOrigin.RULE,
            // Read back through the same join the Memory tab uses, so the card and the list cannot disagree.
            sourceChat = if (sourceMessageId == null) null else loadTypedMemoryItem(db, memoryId)?.sourceChat
        )
        return MemoryWriteOutcome(item, created = true, supersededCount = supersedeIds.size)
    }

    /** The current, undeleted rows that share [subject], for the supersession planner. */
    private fun currentMemoriesOfSubject(db: SQLiteDatabase, subject: String?): List<ExistingMemory> {
        val clean = subject?.trim()?.takeIf(String::isNotEmpty) ?: return emptyList()
        return db.rawQuery(
            """
            SELECT id, text, subject, predicate, object, confidence
            FROM memories
            WHERE is_current = 1 AND deleted_at IS NULL AND subject = ? COLLATE NOCASE
            """.trimIndent(),
            arrayOf(clean)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ExistingMemory(
                            id = cursor.getLong(0),
                            text = cursor.getString(1).orEmpty(),
                            subject = if (cursor.isNull(2)) null else cursor.getString(2),
                            predicate = if (cursor.isNull(3)) null else cursor.getString(3),
                            objectText = if (cursor.isNull(4)) null else cursor.getString(4),
                            confidence = cursor.getDouble(5)
                        )
                    )
                }
            }
        }
    }

    /**
     * Marks [oldIds] replaced by [newId]. Their documents are soft-deleted (not the memory rows, which
     * stay as history) so the purge removes the stale chunk, FTS row and vector.
     */
    private fun markSuperseded(db: SQLiteDatabase, oldIds: List<Long>, newId: Long, now: Long) {
        val placeholders = oldIds.placeholders()
        db.execSQL(
            "UPDATE memories SET is_current = 0, superseded_by = ? WHERE id IN ($placeholders)",
            arrayOf<Any>(newId, *oldIds.toTypedArray())
        )
        val documentIds = db.rawQuery(
            "SELECT document_id FROM memories WHERE id IN ($placeholders) AND document_id IS NOT NULL",
            oldIds.asSelectionArgs()
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }
        if (documentIds.isNotEmpty()) {
            db.execSQL(
                "UPDATE documents SET deleted_at = ? WHERE id IN (${documentIds.placeholders()}) AND deleted_at IS NULL",
                arrayOf<Any>(now, *documentIds.toTypedArray())
            )
        }
    }

    /**
     * The searchable copy of one memory: an `m0://memory/` document with one chunk (the FTS row is
     * kept by a trigger) and its identifiers indexed. Runs inside the caller's transaction.
     */
    private fun insertMemoryDocument(
        db: SQLiteDatabase,
        cleanText: String,
        category: Category,
        sourceKind: String,
        now: Long
    ): Long {
        val documentUri = "m0://memory/${UUID.randomUUID()}"
        val documentName = internalDocumentName(cleanText)
        val documentId = db.insertOrThrow(
                "documents",
                null,
                ContentValues().apply {
                    put("uri", documentUri)
                    put("display_name", documentName)
                    put("mime_type", "text/plain")
                    put("sha256", sha256("$documentUri\u0000$cleanText"))
                    put("size_bytes", cleanText.toByteArray(Charsets.UTF_8).size)
                    put("source_kind", sourceKind)
                    put("category", category.name)
                    put("added_at", now)
                    put("pass_a_done_at", now)
                    put("pinned", 0)
                }
            )
        val chunkId = db.insertOrThrow(
                "chunks",
                null,
                ContentValues().apply {
                    put("document_id", documentId)
                    put("ordinal", 0)
                    put("text", cleanText)
                    put("char_start", 0)
                    put("char_end", cleanText.length)
                }
            )
        // A note typed into the chat gets the same identifier extraction as a scanned document.
        // Without this the value is findable by keyword but invisible to the exact-value route,
        // so "mera GST kya hai" answered "not found" while the GSTIN sat in the next table.
        runCatching { entityIndexer?.invoke(db, documentId, chunkId, cleanText, now) }
            .onFailure { failure ->
                android.util.Log.w(
                    "SqliteMemoryRepository",
                    "Identifier extraction failed for a saved note",
                    failure
                )
            }
        return documentId
    }

    private fun loadTypedMemoryItem(db: SQLiteDatabase, memoryId: Long): MemoryItem? = db.rawQuery(
        "$TYPED_MEMORY_SELECT WHERE m.id = ? AND m.deleted_at IS NULL",
        arrayOf(memoryId.toString())
    ).use { cursor -> if (cursor.moveToFirst()) typedMemoryEntry(cursor).second else null }

    private fun typedMemoryEntry(cursor: android.database.Cursor): Pair<Long, MemoryItem> {
        val memoryId = cursor.getLong(0)
        val text = cursor.getString(1)
        val category = cursor.getString(2).toCategory()
        val documentId = if (cursor.isNull(5)) null else cursor.getLong(5)
        val source = documentId?.let {
            SourceProvenance(
                documentId = "doc_$it",
                filename = cursor.getString(6).orEmpty().ifBlank { internalDocumentName(text) },
                fileType = cursor.getString(7).toFileType(),
                fileSizeBytes = if (cursor.isNull(8)) 0L else cursor.getLong(8),
                addedDateFormatted = "Added recently",
                contentSnippet = text
            )
        }
        return cursor.getLong(4) to MemoryItem(
            id = "mem_$memoryId",
            title = formatMemoryTitle(text),
            subtitle = text,
            category = category,
            fileType = source?.fileType,
            kind = MemoryKind.TypedMemory,
            isPinned = cursor.getInt(3) == 1,
            addedDateFormatted = "Added recently",
            source = source,
            rawText = text,
            memoryType = MemoryType.fromStoredKind(cursor.getString(9)),
            isLearned = cursor.getString(10) == MemoryOrigin.RULE,
            sourceChat = chatProvenanceOf(
                sourceKind = cursor.getString(11),
                messageId = if (cursor.isNull(12)) null else cursor.getLong(12),
                chatId = if (cursor.isNull(13)) null else cursor.getLong(13),
                chatDeletedAt = if (cursor.isNull(16)) null else cursor.getLong(16),
                messageText = if (cursor.isNull(14)) null else cursor.getString(14),
                messageCreatedAt = if (cursor.isNull(15)) null else cursor.getLong(15),
                memoryCreatedAt = cursor.getLong(4)
            )
        )
    }

    /** Call only after the owning transaction has committed. */
    fun notifyChanged(now: Long = System.currentTimeMillis()) {
        refreshSignal.value = now
    }

    private fun queryMemories(): List<MemoryItem> {
        val db = dbHelper.readableDatabase
        val entries = mutableListOf<Pair<Long, MemoryItem>>()
        // is_current = 1: a row a newer value replaced is history, not something the user knows now.
        db.rawQuery(
            """
            $TYPED_MEMORY_SELECT
            WHERE m.deleted_at IS NULL
              AND m.is_current = 1
              AND (m.document_id IS NULL OR d.deleted_at IS NULL)
            ORDER BY m.pinned DESC, m.created_at DESC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) entries += typedMemoryEntry(cursor)
        }

        // Internally-created note documents are represented by their memory row above, not twice.
        db.rawQuery(
            """
            SELECT d.id, d.uri, d.display_name, d.mime_type, d.category, d.size_bytes, d.added_at, d.pinned
            FROM documents d
            WHERE d.deleted_at IS NULL
              AND NOT EXISTS (
                  SELECT 1 FROM memories m
                  WHERE m.document_id = d.id AND m.deleted_at IS NULL
              )
            ORDER BY d.pinned DESC, d.added_at DESC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getLong(0)
                val fields = queryExtractedFields(db, documentId)
                val snippet = firstChunkText(db, documentId)
                val fileType = cursor.getString(3).toFileType()
                entries += cursor.getLong(6) to MemoryItem(
                    id = "doc_$documentId",
                    title = cursor.getString(2),
                    subtitle = snippet.ifBlank { "No text could be read from this file." }.take(120),
                    category = cursor.getString(4).toCategory(),
                    fileType = fileType,
                    kind = if (fields.isEmpty()) MemoryKind.DocumentWithoutEntities else MemoryKind.DocumentWithEntities,
                    isPinned = cursor.getInt(7) == 1,
                    addedDateFormatted = "Added recently",
                    extractedFields = fields,
                    source = SourceProvenance(
                        documentId = "doc_$documentId",
                        filename = cursor.getString(2),
                        fileType = fileType,
                        fileSizeBytes = cursor.getLong(5),
                        addedDateFormatted = "Added recently",
                        contentSnippet = snippet
                    )
                )
            }
        }

        return entries.sortedWith(
            compareByDescending<Pair<Long, MemoryItem>> { it.second.isPinned }.thenByDescending { it.first }
        ).map { it.second }
    }

    private fun queryExtractedFields(db: SQLiteDatabase, documentId: Long): List<ExtractedField> = db.rawQuery(
        """
        SELECT id, type, value, value_masked, checksum_ok, is_current
        FROM entities
        WHERE document_id = ?
        ORDER BY is_current DESC, confidence DESC
        """.trimIndent(),
        arrayOf(documentId.toString())
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    ExtractedField(
                        id = "entity_${cursor.getLong(0)}",
                        label = cursor.getString(1).replace('_', ' '),
                        value = cursor.getString(2) ?: cursor.getString(3) ?: "Unavailable",
                        status = if (cursor.getInt(4) == 1) ConfirmationStatus.Confirmed else ConfirmationStatus.Uncertain,
                        isSuperseded = cursor.getInt(5) == 0
                    )
                )
            }
        }
    }

    private fun linkedDocumentId(db: SQLiteDatabase, memoryId: Long): Long? = db.rawQuery(
        "SELECT document_id FROM memories WHERE id = ?",
        arrayOf(memoryId.toString())
    ).use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null }
}

class SqliteSearchRepository(
    private val dbHelper: M0DatabaseHelper
) : SearchRepository {

    private val searchRefreshSignal = MutableStateFlow(0L)
    private val recentSearchesRefreshSignal = MutableStateFlow(0L)

    /**
     * Supplied by the application to schedule the background purge (STORAGE_AND_DB.md §3) after a
     * soft delete. Soft delete hides content at once; only the purge removes chunks, FTS rows,
     * vectors and entities from disk. A lambda keeps WorkManager out of this module.
     */
    var onContentSoftDeleted: (() -> Unit)? = null

    override fun search(query: String, category: Category?, fileType: FileType?): Flow<List<SearchResultItem>> {
        // A blank query is the library browse behind the idle item count and recent grid, so it also
        // follows imports. A typed query keeps re-running only on a delete or purge, as before.
        val refresh: Flow<Any> =
            if (query.isBlank()) combine(searchRefreshSignal, ImportStatusNotifier.changes) { _, _ -> Unit }
            else searchRefreshSignal
        return refresh.map {
            val prepared = query.toFtsPrefixQuery()
            when {
                query.isBlank() -> browseDocuments(category, fileType)
                prepared == null -> emptyList()
                // Not saved as a recent search here: this runs on every keystroke and every refresh.
                else -> queryFts(prepared, category, fileType)
            }
        }.flowOn(Dispatchers.IO)
    }

    override suspend fun documentItems(
        documentIds: List<String>,
        category: Category?,
        fileType: FileType?
    ): List<SearchResultItem> {
        val numericIds = documentIds.mapNotNull(String::numericIdOrNull).distinct()
        if (numericIds.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) { browseDocuments(category, fileType, numericIds) }
    }

    override fun getRecentSearches(): Flow<List<String>> = recentSearchesRefreshSignal.map {
        dbHelper.readableDatabase.rawQuery(
            "SELECT display_query FROM recent_searches ORDER BY last_used_at DESC LIMIT 10",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun clearRecentSearches() {
        dbHelper.writableDatabase.delete("recent_searches", null, null)
        recentSearchesRefreshSignal.value = System.currentTimeMillis()
    }

    override suspend fun deleteDocument(documentId: String) {
        val numericId = documentId.numericIdOrNull() ?: return
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            softDeleteDocuments(db, listOf(numericId), now)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        searchRefreshSignal.value = now
        onContentSoftDeleted?.invoke()
    }

    override suspend fun bulkDelete(documentIds: List<String>) {
        val numericIds = documentIds.mapNotNull(String::numericIdOrNull).distinct()
        if (numericIds.isEmpty()) return
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            softDeleteDocuments(db, numericIds, now)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        searchRefreshSignal.value = now
        onContentSoftDeleted?.invoke()
    }

    override suspend fun deletionImpact(documentIds: List<String>): DocumentDeletionImpact {
        val numericIds = documentIds.mapNotNull(String::numericIdOrNull).distinct()
        return withContext(Dispatchers.IO) { documentDeletionImpact(dbHelper.readableDatabase, numericIds) }
    }

    override suspend fun purgeDeletedDocuments(): Int {
        val db = dbHelper.writableDatabase
        val deletedDocumentIds: List<Long>
        db.beginTransaction()
        try {
            // Soft-deleted notes with no source document (their FK was already SET NULL) have no
            // derived rows; they are simply removed.
            db.delete("memories", "document_id IS NULL AND deleted_at IS NOT NULL", null)
            // Selected inside the transaction: a concurrent re-import can clear deleted_at, and a
            // revived document must never lose its derived rows to a stale id list.
            deletedDocumentIds = db.rawQuery(
                "SELECT id FROM documents WHERE deleted_at IS NOT NULL ORDER BY id",
                null
            ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }
            if (deletedDocumentIds.isEmpty()) {
                db.setTransactionSuccessful()
                return 0
            }
            val chunkIds = chunkIdsForDocuments(db, deletedDocumentIds)
            // A document deletion first soft-deletes any linked note. Purge those soft-deleted
            // notes before the document FK can SET NULL, so deleted content cannot resurface as an
            // orphaned memory. Non-deleted chat memories remain untouched.
            db.delete(
                "memories",
                "document_id IN (${deletedDocumentIds.placeholders()}) AND deleted_at IS NOT NULL",
                deletedDocumentIds.asSelectionArgs()
            )
            val disappearingEntityIds = entitiesWithoutLiveSource(db, deletedDocumentIds)
            promoteEntitiesToLiveSources(db, deletedDocumentIds)
            clearSupersededReferencesTo(db, disappearingEntityIds)
            val placeholders = deletedDocumentIds.placeholders()
            db.delete("documents", "id IN ($placeholders) AND deleted_at IS NOT NULL", deletedDocumentIds.asSelectionArgs())
            verifyDerivedRowsPurged(db, deletedDocumentIds, chunkIds)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        // VACUUM cannot run in a transaction. It only happens after a successful deterministic purge.
        // The rows are already gone; a VACUUM refused because another statement is active only
        // delays returning freed pages to the filesystem until the next purge.
        runCatching { db.execSQL("VACUUM") }
            .onFailure { android.util.Log.w("M0Purge", "VACUUM deferred: ${it.message}") }
        val now = System.currentTimeMillis()
        searchRefreshSignal.value = now
        return deletedDocumentIds.size
    }

    private fun queryFts(
        preparedQuery: PreparedFtsQuery,
        category: Category?,
        fileType: FileType?
    ): List<SearchResultItem> {
        val where = StringBuilder("chunks_fts MATCH ? AND d.deleted_at IS NULL")
        val args = mutableListOf(preparedQuery.matchExpression)
        category?.let {
            where.append(" AND d.category = ?")
            args += it.name
        }
        where.append(fileTypeSqlPredicate(fileType))

        val db = dbHelper.readableDatabase
        val ftsSnippet = when (dbHelper.ftsEngine()) {
            FtsEngine.FTS5 -> "highlight(chunks_fts, 0, char(30), char(31))"
            FtsEngine.FTS4 -> "snippet(chunks_fts, char(30), char(31), '…', 0, 32)"
        }
        val ftsOrderBy = when (dbHelper.ftsEngine()) {
            FtsEngine.FTS5 -> "bm25(chunks_fts)"
            FtsEngine.FTS4 -> "length(offsets(chunks_fts)) DESC, c.id DESC"
        }
        val results = mutableListOf<SearchResultItem>()
        val emittedDocuments = mutableSetOf<Long>()
        db.rawQuery(
            """
            SELECT c.id, d.id, d.display_name, d.mime_type, d.category, d.added_at, c.page,
                   $ftsSnippet,
                   (SELECT COUNT(*) FROM entities e WHERE e.document_id = d.id)
            FROM chunks_fts
            JOIN chunks c ON c.id = chunks_fts.rowid
            JOIN documents d ON d.id = c.document_id
            WHERE $where
            ORDER BY $ftsOrderBy
            LIMIT 100
            """.trimIndent(),
            args.toTypedArray()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getLong(1)
                if (!emittedDocuments.add(documentId)) continue
                val match = snippetFromFtsHighlight(cursor.getString(7))
                results += SearchResultItem(
                    id = "sr_$documentId",
                    documentId = "doc_$documentId",
                    filename = cursor.getString(2),
                    category = cursor.getString(4).toCategory(),
                    fileType = cursor.getString(3).toFileType(),
                    matchedSnippet = match.text,
                    matchStartIndex = match.start,
                    matchEndIndex = match.end,
                    dateFormatted = "Recently",
                    extractedEntitiesCount = cursor.getInt(8),
                    pageNumber = if (cursor.isNull(6)) null else cursor.getInt(6)
                )
            }
        }
        return results
    }

    /** Every live document newest first, or only [documentIds] when given. */
    private fun browseDocuments(
        category: Category?,
        fileType: FileType?,
        documentIds: List<Long>? = null
    ): List<SearchResultItem> {
        val where = StringBuilder("d.deleted_at IS NULL")
        val args = mutableListOf<String>()
        category?.let {
            where.append(" AND d.category = ?")
            args += it.name
        }
        where.append(fileTypeSqlPredicate(fileType))
        documentIds?.let {
            where.append(" AND d.id IN (${it.placeholders()})")
            args += it.asSelectionArgs()
        }

        return dbHelper.readableDatabase.rawQuery(
            """
            SELECT d.id, d.display_name, d.mime_type, d.category, d.added_at,
                   (SELECT text FROM chunks c WHERE c.document_id = d.id ORDER BY c.ordinal LIMIT 1),
                   (SELECT page FROM chunks c WHERE c.document_id = d.id ORDER BY c.ordinal LIMIT 1),
                   (SELECT COUNT(*) FROM entities e WHERE e.document_id = d.id)
            FROM documents d
            WHERE $where
            ORDER BY d.added_at DESC
            """.trimIndent(),
            args.toTypedArray()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val snippet = cursor.getString(5).orEmpty().take(200)
                    add(
                        SearchResultItem(
                            id = "sr_${cursor.getLong(0)}",
                            documentId = "doc_${cursor.getLong(0)}",
                            filename = cursor.getString(1),
                            category = cursor.getString(3).toCategory(),
                            fileType = cursor.getString(2).toFileType(),
                            matchedSnippet = snippet,
                            matchStartIndex = 0,
                            matchEndIndex = 0,
                            dateFormatted = "Recently",
                            extractedEntitiesCount = cursor.getInt(7),
                            pageNumber = if (cursor.isNull(6)) null else cursor.getInt(6)
                        )
                    )
                }
            }
        }
    }

    override suspend fun recordRecentSearch(query: String) = withContext(Dispatchers.IO) {
        val normalized = query.toFtsPrefixQuery()?.normalized ?: return@withContext
        recordRecentSearch(query, normalized)
    }

    private fun recordRecentSearch(rawQuery: String, normalized: String) {
        val displayQuery = rawQuery.trim().take(200)
        if (displayQuery.isBlank()) return
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        val inserted = db.insertWithOnConflict(
            "recent_searches",
            null,
            ContentValues().apply {
                put("normalized_query", normalized)
                put("display_query", displayQuery)
                put("last_used_at", now)
                put("use_count", 1)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
        db.update(
            "recent_searches",
            ContentValues().apply {
                put("display_query", displayQuery)
                put("last_used_at", now)
            },
            "normalized_query = ?",
            arrayOf(normalized)
        )
        if (inserted == -1L) {
            db.execSQL("UPDATE recent_searches SET use_count = use_count + 1 WHERE normalized_query = ?", arrayOf(normalized))
        }
        recentSearchesRefreshSignal.value = now
    }

    /**
     * An entity has a canonical source for fast exact retrieval, but reconciliation can attach
     * additional evidence in entity_sources. Before the canonical document is cascaded away,
     * promote one live source so the reconciled value remains available.
     */
    private fun promoteEntitiesToLiveSources(db: SQLiteDatabase, deletedDocumentIds: List<Long>) {
        val candidates = db.rawQuery(
            """
            SELECT e.id, es.document_id, es.chunk_id, es.page, es.char_start, es.char_end
            FROM entities e
            JOIN entity_sources es ON es.entity_id = e.id
            JOIN documents source_document ON source_document.id = es.document_id
            WHERE e.document_id IN (${deletedDocumentIds.placeholders()})
              AND source_document.deleted_at IS NULL
            ORDER BY e.id, es.created_at DESC, es.id DESC
            """.trimIndent(),
            deletedDocumentIds.asSelectionArgs()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        EntitySourcePromotion(
                            entityId = cursor.getLong(0),
                            documentId = cursor.getLong(1),
                            chunkId = if (cursor.isNull(2)) null else cursor.getLong(2),
                            page = if (cursor.isNull(3)) null else cursor.getInt(3),
                            charStart = if (cursor.isNull(4)) null else cursor.getInt(4),
                            charEnd = if (cursor.isNull(5)) null else cursor.getInt(5)
                        )
                    )
                }
            }
        }
        val promoted = mutableSetOf<Long>()
        candidates.forEach { source ->
            if (!promoted.add(source.entityId)) return@forEach
            db.update(
                "entities",
                ContentValues().apply {
                    put("document_id", source.documentId)
                    if (source.chunkId == null) putNull("chunk_id") else put("chunk_id", source.chunkId)
                    if (source.page == null) putNull("page") else put("page", source.page)
                    if (source.charStart == null) putNull("char_start") else put("char_start", source.charStart)
                    if (source.charEnd == null) putNull("char_end") else put("char_end", source.charEnd)
                },
                "id = ?",
                arrayOf(source.entityId.toString())
            )
        }
    }

    private fun entitiesWithoutLiveSource(db: SQLiteDatabase, deletedDocumentIds: List<Long>): List<Long> = db.rawQuery(
        """
        SELECT e.id
        FROM entities e
        WHERE e.document_id IN (${deletedDocumentIds.placeholders()})
          AND NOT EXISTS (
              SELECT 1
              FROM entity_sources es
              JOIN documents source_document ON source_document.id = es.document_id
              WHERE es.entity_id = e.id AND source_document.deleted_at IS NULL
          )
        """.trimIndent(),
        deletedDocumentIds.asSelectionArgs()
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }

    private fun clearSupersededReferencesTo(db: SQLiteDatabase, disappearingEntityIds: List<Long>) {
        if (disappearingEntityIds.isEmpty()) return
        db.execSQL(
            "UPDATE entities SET superseded_by = NULL WHERE superseded_by IN (${disappearingEntityIds.placeholders()})",
            disappearingEntityIds.asSelectionArgs()
        )
    }

    private fun verifyDerivedRowsPurged(db: SQLiteDatabase, documentIds: List<Long>, chunkIds: List<Long>) {
        val placeholders = documentIds.placeholders()
        check(countRows(db, "chunks", "document_id IN ($placeholders)", documentIds.asSelectionArgs()) == 0) {
            "Purge left chunk rows behind"
        }
        check(countRows(db, "entities", "document_id IN ($placeholders)", documentIds.asSelectionArgs()) == 0) {
            "Purge left entity rows behind"
        }
        check(countRows(db, "qr_codes", "document_id IN ($placeholders)", documentIds.asSelectionArgs()) == 0) {
            "Purge left QR rows behind"
        }
        check(countRows(db, "entity_sources", "document_id IN ($placeholders)", documentIds.asSelectionArgs()) == 0) {
            "Purge left entity-source rows behind"
        }
        chunkIds.forEach { chunkId ->
            check(countRows(db, "vector_meta", "chunk_id = ?", arrayOf(chunkId.toString())) == 0) {
                "Purge left vector metadata behind"
            }
            check(countRows(db, "chunks_fts", "rowid = ?", arrayOf(chunkId.toString())) == 0) {
                "Purge left FTS rows behind"
            }
        }
    }

    private data class EntitySourcePromotion(
        val entityId: Long,
        val documentId: Long,
        val chunkId: Long?,
        val page: Int?,
        val charStart: Int?,
        val charEnd: Int?
    )
}

/**
 * Read-only bridge from a stable `doc_<id>` navigation value to a locally stored document.
 * It deliberately accepts no arbitrary URI so preview can only open a document that M0 indexed.
 */
class SqliteDocumentPreviewRepository(
    private val dbHelper: M0DatabaseHelper
) : DocumentPreviewRepository {

    override suspend fun getDocument(documentId: String): PreviewDocument? = withContext(Dispatchers.IO) {
        val id = documentId.previewDocumentNumericIdOrNull() ?: return@withContext null
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT id, uri, display_name, mime_type, page_count,
                   availability_state, availability_reason
            FROM documents
            WHERE id = ? AND deleted_at IS NULL
            LIMIT 1
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null

            val uri = cursor.getString(1)
            val isInternalText = uri.startsWith("m0://memory/")
            PreviewDocument(
                id = "doc_${cursor.getLong(0)}",
                uri = uri,
                displayName = cursor.getString(2),
                mimeType = cursor.getString(3),
                pageCount = if (cursor.isNull(4)) null else cursor.getInt(4),
                availabilityState = cursor.getString(5).orEmpty().ifBlank { "available" },
                availabilityReason = if (cursor.isNull(6)) null else cursor.getString(6),
                // Retain the extracted local text for every document. It is used only as an
                // on-device fallback when a later SAF stream has been revoked or disappeared.
                indexedText = indexedText(db, id),
                isInternalText = isInternalText
            )
        }
    }

    private fun indexedText(db: SQLiteDatabase, documentId: Long): String = db.rawQuery(
        "SELECT text FROM chunks WHERE document_id = ? ORDER BY ordinal",
        arrayOf(documentId.toString())
    ).use { cursor ->
        buildString {
            while (cursor.moveToNext() && length < MAX_PREVIEW_INDEXED_TEXT_CHARS) {
                if (isNotEmpty()) append('\n')
                val remaining = MAX_PREVIEW_INDEXED_TEXT_CHARS - length
                append(cursor.getString(0).orEmpty().take(remaining.coerceAtLeast(0)))
            }
        }
    }
}

class SqliteFolderRepository(
    private val dbHelper: M0DatabaseHelper,
    private val context: Context? = null,
    private val requestScan: suspend (expedited: Boolean) -> Unit = {}
) : FolderRepository {

    private val refreshSignal = MutableStateFlow(0L)
    private val databaseChanges = combine(refreshSignal, ImportStatusNotifier.changes) { _, _ -> Unit }

    override fun getFolders(): Flow<List<FolderItem>> = databaseChanges.map {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT id, uri, display_name, selected FROM folders ORDER BY added_at ASC", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val uri = cursor.getString(1)
                    val documentCount = db.rawQuery(
                        "SELECT COUNT(*) FROM documents WHERE folder_uri = ? AND deleted_at IS NULL",
                        arrayOf(uri)
                    ).use { countCursor -> if (countCursor.moveToFirst()) countCursor.getInt(0) else 0 }
                    add(
                        FolderItem(
                            id = cursor.getString(0),
                            displayName = cursor.getString(2),
                            path = uri,
                            documentCount = documentCount,
                            isSelected = cursor.getInt(3) == 1
                        )
                    )
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    override fun getImportStatus(): Flow<ImportStatusState> = databaseChanges.map {
        val db = dbHelper.readableDatabase
        importStatusOf(queryImportCounts(db), queryImportFailures(db))
    }.flowOn(Dispatchers.IO)

    private fun queryImportCounts(db: SQLiteDatabase): ImportCounts {
        val permanentStages = ImportStatusRules.PERMANENT_PASS_A_FAILURE_STAGES
        val args = (permanentStages + ImportStatusRules.PASS_B_STATE_KEY).toTypedArray()
        return db.rawQuery(
            """
            SELECT COUNT(*),
                   COALESCE(SUM(d.pass_a_done_at IS NOT NULL), 0),
                   COALESCE(SUM(d.pass_a_done_at IS NOT NULL AND d.pass_b_done_at IS NOT NULL), 0),
                   COALESCE(SUM(d.pass_a_done_at IS NULL AND EXISTS (
                       SELECT 1 FROM import_failures f
                       WHERE f.uri = d.uri AND f.stage IN (${permanentStages.joinToString(",") { "?" }})
                   )), 0),
                   (SELECT value FROM settings WHERE key = ?)
            FROM documents d
            WHERE d.deleted_at IS NULL
            """.trimIndent(),
            args
        ).use { cursor ->
            cursor.moveToFirst()
            ImportCounts(
                liveDocuments = cursor.getInt(0),
                passADone = cursor.getInt(1),
                passBDone = cursor.getInt(2),
                permanentlyFailed = cursor.getInt(3),
                passBState = if (cursor.isNull(4)) null else cursor.getString(4)
            )
        }
    }

    private fun queryImportFailures(db: SQLiteDatabase): List<FailedFileItem> = db.rawQuery(
        "SELECT display_name, uri, reason FROM import_failures ORDER BY failed_at DESC",
        null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    FailedFileItem(
                        filename = cursor.getString(0),
                        path = cursor.getString(1),
                        reason = cursor.getString(2)
                    )
                )
            }
        }
    }

    override suspend fun toggleFolderSelection(id: String) {
        val db = dbHelper.writableDatabase
        db.execSQL("UPDATE folders SET selected = 1 - selected WHERE id = ?", arrayOf(id))
        val isNowSelected = db.rawQuery(
            "SELECT selected FROM folders WHERE id = ?",
            arrayOf(id)
        ).use { cursor -> cursor.moveToFirst() && cursor.getInt(0) == 1 }
        refreshSignal.value = System.currentTimeMillis()
        ImportStatusNotifier.notifyChanged()
        requestScan(shouldExpediteFolderSelectionScan(isNowSelected))
    }

    override suspend fun addFolder(name: String, path: String) {
        dbHelper.writableDatabase.insertWithOnConflict(
            "folders",
            null,
            ContentValues().apply {
                put("id", UUID.randomUUID().toString())
                put("uri", path)
                put("display_name", name)
                put("selected", 1)
                put("added_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
        refreshSignal.value = System.currentTimeMillis()
        ImportStatusNotifier.notifyChanged()
        requestScan(true)
    }

    override suspend fun removeFolder(id: String) {
        dbHelper.writableDatabase.delete("folders", "id = ?", arrayOf(id))
        refreshSignal.value = System.currentTimeMillis()
        ImportStatusNotifier.notifyChanged()
    }

    override suspend fun triggerRescan() {
        refreshSignal.value = System.currentTimeMillis()
        ImportStatusNotifier.notifyChanged()
        requestScan(false)
    }

    override suspend fun importFiles(uris: List<String>): Int = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext 0
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        var importedCount = 0

        val primaryFolderUri = db.rawQuery(
            "SELECT uri FROM folders WHERE selected = 1 ORDER BY added_at ASC LIMIT 1",
            null
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

        db.beginTransaction()
        try {
            for (uriString in uris) {
                val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: continue
                var displayName = "Imported Document"
                var mimeType = "text/plain"
                var sizeBytes = 0L

                context?.contentResolver?.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex >= 0) displayName = cursor.getString(nameIndex) ?: displayName
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIndex >= 0) sizeBytes = cursor.getLong(sizeIndex)
                    }
                }
                val resolvedMime = context?.contentResolver?.getType(uri)
                if (!resolvedMime.isNullOrBlank()) {
                    mimeType = resolvedMime
                } else if (displayName.endsWith(".pdf", ignoreCase = true)) {
                    mimeType = "application/pdf"
                } else if (displayName.endsWith(".png", ignoreCase = true)) {
                    mimeType = "image/png"
                } else if (displayName.endsWith(".jpg", ignoreCase = true) || displayName.endsWith(".jpeg", ignoreCase = true)) {
                    mimeType = "image/jpeg"
                }

                val sha = runCatching {
                    context?.contentResolver?.openInputStream(uri)?.use { input ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(8192)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            digest.update(buffer, 0, read)
                        }
                        digest.digest().joinToString("") { "%02x".format(it) }
                    }
                }.getOrNull() ?: UUID.randomUUID().toString()

                val inserted = db.insertWithOnConflict(
                    "documents",
                    null,
                    ContentValues().apply {
                        put("uri", uriString)
                        put("display_name", displayName)
                        put("mime_type", mimeType)
                        put("sha256", sha)
                        put("size_bytes", sizeBytes)
                        put("source_kind", "file")
                        put("folder_uri", primaryFolderUri)
                        put("added_at", now)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE
                )
                if (inserted != -1L) {
                    importedCount++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        if (importedCount > 0) {
            refreshSignal.value = System.currentTimeMillis()
            ImportStatusNotifier.notifyChanged()
            requestScan(true)
        }
        importedCount
    }
}

internal fun shouldExpediteFolderSelectionScan(isNowSelected: Boolean): Boolean = isNowSelected

private data class PreparedFtsQuery(val matchExpression: String, val normalized: String)

private data class SearchSnippet(val text: String, val start: Int, val end: Int)

private fun String.toFtsPrefixQuery(): PreparedFtsQuery? {
    // \p{M}: a Devanagari vowel sign is a combining mark; without it every Hindi word was cut apart.
    val terms = trim().split(Regex("[^\\p{L}\\p{M}\\p{N}_]+"))
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .take(8)
    if (terms.isEmpty()) return null
    // Terms are reduced to Unicode letters/numbers/underscore before they enter MATCH syntax.
    return PreparedFtsQuery(
        matchExpression = terms.joinToString(" ") { "$it*" },
        normalized = terms.joinToString(" ")
    )
}

private fun snippetFromFtsHighlight(highlighted: String): SearchSnippet {
    val startMarker = '\u001e'
    val endMarker = '\u001f'
    val plain = StringBuilder(highlighted.length)
    var matchStart = -1
    var matchEnd = -1
    highlighted.forEach { character ->
        when (character) {
            startMarker -> if (matchStart == -1) matchStart = plain.length
            endMarker -> if (matchEnd == -1) matchEnd = plain.length
            else -> plain.append(character)
        }
    }
    val plainText = plain.toString()
    val safeStart = matchStart.coerceAtLeast(0).coerceAtMost(plainText.length)
    val safeEnd = matchEnd.coerceAtLeast(safeStart).coerceAtMost(plainText.length)
    val contextStart = (safeStart - 60).coerceAtLeast(0)
    val contextEnd = (safeEnd + 140).coerceAtMost(plainText.length)
    return SearchSnippet(
        text = plainText.substring(contextStart, contextEnd),
        start = safeStart - contextStart,
        end = safeEnd - contextStart
    )
}

/**
 * The SQL for the file-type chip, as an `AND ...` clause over the `documents` table aliased `d`.
 * Public so the semantic leg in :intelligence applies the same chip inside its vector scan.
 */
fun fileTypeSqlPredicate(fileType: FileType?): String = when (fileType) {
    FileType.PDF -> " AND d.mime_type LIKE 'application/pdf%'"
    FileType.Image -> " AND d.mime_type LIKE 'image/%'"
    FileType.Text -> " AND (d.mime_type = 'text/plain' OR d.mime_type LIKE 'text/%')"
    FileType.Office -> " AND (d.mime_type LIKE '%wordprocessingml%' OR d.mime_type LIKE '%spreadsheetml%' OR d.mime_type LIKE '%presentationml%' OR d.mime_type LIKE '%msword%' OR d.mime_type LIKE '%ms-excel%' OR d.mime_type LIKE '%ms-powerpoint%')"
    null -> ""
}

private fun firstChunkText(db: SQLiteDatabase, documentId: Long): String = db.rawQuery(
    "SELECT text FROM chunks WHERE document_id = ? ORDER BY ordinal LIMIT 1",
    arrayOf(documentId.toString())
).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else "" }

private fun String?.toCategory(): Category = Category.entries.find { it.name == this } ?: Category.Notes

private fun String?.toFileType(): FileType = when {
    this?.contains("pdf", ignoreCase = true) == true -> FileType.PDF
    this?.startsWith("image/", ignoreCase = true) == true -> FileType.Image
    this?.contains("word", ignoreCase = true) == true ||
            this?.contains("excel", ignoreCase = true) == true ||
            this?.contains("powerpoint", ignoreCase = true) == true ||
            this?.contains("openxmlformats", ignoreCase = true) == true -> FileType.Office
    else -> FileType.Text
}

private fun String.numericIdOrNull(): Long? = replace(Regex("[^0-9]"), "").toLongOrNull()

internal fun String.previewDocumentNumericIdOrNull(): Long? {
    if (!startsWith("doc_")) return null
    val numericPart = removePrefix("doc_")
    return numericPart.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
}

internal fun formatMemoryTitle(text: String): String {
    val clean = text.trim()
    val firstLine = clean.lines().firstOrNull()?.trim().orEmpty()
    if (firstLine.length <= 60) return firstLine.ifEmpty { "Saved note" }
    val boundary = firstLine.take(60).lastIndexOf(' ')
    return if (boundary > 20) {
        firstLine.substring(0, boundary).trimEnd(',', '.', ':', ';', ' ') + "…"
    } else {
        firstLine.take(57).trimEnd() + "…"
    }
}

private fun internalDocumentName(text: String): String = "Saved note — ${formatMemoryTitle(text)}"

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8))
    .joinToString("") { byte -> "%02x".format(byte) }

private fun softDeleteDocuments(db: SQLiteDatabase, documentIds: List<Long>, deletedAt: Long) {
    if (documentIds.isEmpty()) return
    val placeholders = documentIds.placeholders()
    val args = arrayOf(deletedAt.toString(), *documentIds.asSelectionArgs())
    db.execSQL(
        "UPDATE documents SET deleted_at = ? WHERE id IN ($placeholders) AND deleted_at IS NULL",
        args
    )
    softDeleteMemoriesForDocuments(db, documentIds, deletedAt)
}

private fun softDeleteMemoriesForDocuments(db: SQLiteDatabase, documentIds: List<Long>, deletedAt: Long) {
    if (documentIds.isEmpty()) return
    val placeholders = documentIds.placeholders()
    val args = arrayOf(deletedAt.toString(), *documentIds.asSelectionArgs())
    db.execSQL(
        "UPDATE memories SET deleted_at = ? WHERE document_id IN ($placeholders) AND deleted_at IS NULL",
        args
    )
}

/**
 * Counts, before a delete, what the purge will remove with [documentIds]. An extracted value that a
 * surviving document also evidences is not counted: the purge promotes that source instead of
 * deleting the value ([SqliteSearchRepository.purgeDeletedDocuments]).
 */
private fun documentDeletionImpact(db: SQLiteDatabase, documentIds: List<Long>): DocumentDeletionImpact {
    if (documentIds.isEmpty()) return DocumentDeletionImpact(documents = 0, extractedValues = 0, memories = 0, originalFiles = 0)
    val ids = documentIds.placeholders()
    val args = documentIds.asSelectionArgs()
    val documents = countRows(db, "documents", "id IN ($ids) AND deleted_at IS NULL", args)
    val originalFiles = countRows(
        db,
        "documents",
        "id IN ($ids) AND deleted_at IS NULL AND uri NOT LIKE 'm0://memory/%'",
        args
    )
    val memories = countRows(db, "memories", "document_id IN ($ids) AND deleted_at IS NULL", args)
    val extractedValues = countRows(
        db,
        "entities e",
        """
        e.document_id IN ($ids)
          AND NOT EXISTS (
              SELECT 1 FROM entity_sources es
              JOIN documents surviving ON surviving.id = es.document_id
              WHERE es.entity_id = e.id AND surviving.deleted_at IS NULL AND es.document_id NOT IN ($ids)
          )
        """.trimIndent(),
        args + args
    )
    return DocumentDeletionImpact(documents, extractedValues, memories, originalFiles)
}

private fun chunkIdsForDocuments(db: SQLiteDatabase, documentIds: List<Long>): List<Long> {
    if (documentIds.isEmpty()) return emptyList()
    return db.rawQuery(
        "SELECT id FROM chunks WHERE document_id IN (${documentIds.placeholders()})",
        documentIds.asSelectionArgs()
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }
}

private fun countRows(db: SQLiteDatabase, table: String, where: String, args: Array<String>): Int = db.rawQuery(
    "SELECT COUNT(*) FROM $table WHERE $where",
    args
).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

private fun List<Long>.placeholders(): String = joinToString(",") { "?" }

private fun List<Long>.asSelectionArgs(): Array<String> = map(Long::toString).toTypedArray()

private const val MAX_PREVIEW_INDEXED_TEXT_CHARS = 1_048_576

/** The columns [SqliteMemoryRepository.typedMemoryEntry] reads, in its order. */
private const val TYPED_MEMORY_SELECT = """
    SELECT m.id, m.text, m.category, m.pinned, m.created_at, m.document_id,
           d.display_name, d.mime_type, d.size_bytes, m.kind, m.origin,
           m.source_kind, m.message_id, msg.chat_id, msg.text, msg.created_at, c.deleted_at
    FROM memories m
    LEFT JOIN documents d ON d.id = m.document_id
    LEFT JOIN messages msg ON msg.id = m.message_id
    LEFT JOIN chats c ON c.id = msg.chat_id
"""

/** Rows the always-on query reads before packing. Far more than any token budget holds, so the cut is the budget's. */
private const val ALWAYS_ON_ROW_LIMIT = 200

/**
 * A saved note whose text was edited keeps its chunk row, so its stored vector still describes the
 * old words and semantic search would keep matching them. This drops the vector and clears the
 * document's Pass B stamp; the semantic rebuild embeds every live chunk that has no `vector_meta`
 * row, and `M0Application` runs it when the stamp-less document is announced through
 * [ImportStatusNotifier]. The FTS row needs nothing here: the `chunks` update triggers keep it in step.
 * Runs inside the caller's transaction.
 */
private fun invalidateEmbeddingsAfterTextEdit(db: SQLiteDatabase, documentId: Long) {
    db.execSQL(
        "DELETE FROM vector_meta WHERE chunk_id IN (SELECT id FROM chunks WHERE document_id = ?)",
        arrayOf<Any>(documentId)
    )
    db.execSQL("UPDATE documents SET pass_b_done_at = NULL WHERE id = ?", arrayOf<Any>(documentId))
}
