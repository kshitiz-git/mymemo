package app.m0.ingest.engine

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.m0.core.data.db.CategoryDeriver
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.entitlement.NoVerifiedEntitlement
import app.m0.core.data.entitlement.VerifiedEntitlementReader
import app.m0.extract.EntityExtractorPipeline
import app.m0.extract.model.ExtractedEntityResult
import app.m0.extract.reconcile.EntityReconciler
import app.m0.ingest.chunker.Chunker
import app.m0.ingest.model.ExtractedDocument
import app.m0.ingest.model.ExtractedPage
import app.m0.ingest.model.IngestionProgress
import app.m0.ingest.model.PassBAvailabilityState
import app.m0.ingest.model.ScannedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

class TwoPassIngestionEngine(
    private val dbHelper: M0DatabaseHelper,
    private val entitlementReader: VerifiedEntitlementReader = NoVerifiedEntitlement
) {

    private val _progress = MutableStateFlow(
        IngestionProgress(
            passACompleted = 0,
            passATotal = 0,
            isPassAComplete = true,
            passBCompleted = 0,
            passBTotal = 0,
            isPassBComplete = true
        )
    )
    val progress: StateFlow<IngestionProgress> = _progress.asStateFlow()

    /**
     * Records a discovered SAF document before any OCR starts. If the process is killed after
     * discovery, the durable row has no Pass-A marker and the next worker invocation resumes it.
     * Content is deduplicated by the existing SHA-256 uniqueness constraint without REPLACE.
     */
    suspend fun discover(file: ScannedFile): DiscoveryResult = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val existing = existingDocumentForSha(db, file.sha256)
            val result = when {
                existing != null -> {
                    // SHA identity means all existing chunks/entities/QR evidence remains valid.
                    // The currently readable SAF source becomes the primary preview/status source
                    // without replacing rows. A rescan never consumes another free-tier slot.
                    applyReadableSource(db, existing, file)
                    clearFreeTierCapFailure(db, file.uri)
                    DiscoveryResult.Queued(existing.documentId)
                }

                !FreeTierAdmissionPolicy.permitsDiscovery(
                    hasExistingSha = false,
                    // A changed file's previous version is hidden once the new one is indexed, so
                    // it must not count against the cap that the new version is checked against.
                    activeImportedDocumentCount = (
                        activeImportedDocumentCount(db) - previousVersionCount(db, file)
                        ).coerceAtLeast(0),
                    hasVerifiedProEntitlement = entitlementReader.hasVerifiedProEntitlement()
                ) -> {
                    // Do not create a placeholder document. Pass A must not appear to have work
                    // that cannot start until the entitlement is verified by Play Billing.
                    recordFreeTierCapFailure(db, file)
                    DiscoveryResult.FreeTierCapReached
                }

                else -> {
                    val insertedId = db.insertWithOnConflict(
                        "documents",
                        null,
                        ContentValues().apply {
                            put("uri", file.uri)
                            put("display_name", file.displayName)
                            put("mime_type", file.mimeType)
                            put("sha256", file.sha256)
                            put("size_bytes", file.sizeBytes)
                            put("source_kind", "file")
                            put("folder_uri", file.folderUri)
                            put("added_at", System.currentTimeMillis())
                            put("file_modified_at", file.modifiedAt)
                        },
                        SQLiteDatabase.CONFLICT_IGNORE
                    )
                    val documentId = if (insertedId != -1L) {
                        insertedId
                    } else {
                        // The write transaction prevents ordinary races. This branch is still
                        // safe if another process already inserted the same SHA.
                        val concurrent = existingDocumentForSha(db, file.sha256)
                            ?: error("Document SHA collision could not be resolved")
                        applyReadableSource(db, concurrent, file)
                        concurrent.documentId
                    }
                    clearFreeTierCapFailure(db, file.uri)
                    DiscoveryResult.Queued(documentId)
                }
            }
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Pass A is idempotent by SHA-256. An existing document is never REPLACEd because REPLACE
     * deletes the old row first and would cascade away user data. The entire new-document write is
     * one transaction so a crash leaves either a complete document or no document at all.
     */
    suspend fun executePassA(
        file: ScannedFile,
        extractedDocument: ExtractedDocument
    ): Long = withContext(Dispatchers.IO) {
        try {
            val now = System.currentTimeMillis()
            val extractedPages = extractedDocument.pages
            val ocrConfidence = extractedPages.mapNotNull(ExtractedPage::ocrConfidence).averageOrNull()
            val fullText = extractedPages.joinToString("\n\n") { it.text }
            val hasQr = extractedPages.any { it.qrCodes.isNotEmpty() }
            // The pure extractor owns same-document reconciliation. Persistence below extends the
            // same rules across earlier documents while retaining a source row for every evidence.
            val allEntities = extractPassAEntities(extractedPages)
            val category = CategoryDeriver.deriveCategory(
                entities = allEntities,
                sourceKind = "file",
                hasQrCode = hasQr,
                rawText = fullText
            )

            val db = dbHelper.writableDatabase
            var documentId = -1L
            db.beginTransaction()
            try {
                val insertedId = db.insertWithOnConflict(
                    "documents",
                    null,
                    ContentValues().apply {
                        put("uri", file.uri)
                        put("display_name", file.displayName)
                        put("mime_type", file.mimeType)
                        put("sha256", file.sha256)
                        put("size_bytes", file.sizeBytes)
                        put("page_count", extractedDocument.totalPageCount)
                        put("page_extraction_truncated", if (extractedDocument.isTruncated) 1 else 0)
                        put("source_kind", "file")
                        put("folder_uri", file.folderUri)
                        put("availability_state", AVAILABILITY_AVAILABLE)
                        putNull("availability_reason")
                        put("category", category.name)
                        put("added_at", now)
                        put("file_modified_at", file.modifiedAt)
                        put("pass_a_done_at", now)
                        if (ocrConfidence == null) putNull("ocr_confidence") else put("ocr_confidence", ocrConfidence)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE
                )

                val shouldPopulate = if (insertedId == -1L) {
                    val existing = passAStateForSha(db, file.sha256)
                        ?: error("Document SHA collision could not be resolved")
                    documentId = existing.documentId
                    // An explicit re-import restores a previously soft-deleted source without
                    // reprocessing or replacing any derived rows.
                    db.execSQL("UPDATE documents SET deleted_at = NULL WHERE id = ?", arrayOf(documentId))
                    !existing.isCompleted
                } else {
                    documentId = insertedId
                    true
                }

                if (shouldPopulate) {
                    // Documents discovered before their text was read are resumable Pass-A work.
                    // A complete transaction leaves no derived rows behind; seeing any here means
                    // a legacy writer left an unsafe partial state, which must be surfaced rather
                    // than duplicated or silently overwritten.
                    check(!hasDerivedRows(db, documentId)) {
                        "Pass A document $documentId has derived rows but no completion marker"
                    }
                    if (insertedId == -1L) {
                        db.update(
                            "documents",
                            docCvFor(file, extractedDocument, category.name, ocrConfidence, now),
                            "id = ?",
                            arrayOf(documentId.toString())
                        )
                    }
                    val storedChunks = insertChunks(db, documentId, extractedPages)
                    allEntities.forEach { entity ->
                        persistEntity(db, entity, documentId, storedChunks, now)
                    }
                    extractedPages.forEach { page ->
                        page.qrCodes.forEach { qr ->
                            db.insertOrThrow(
                                "qr_codes",
                                null,
                                ContentValues().apply {
                                    put("document_id", documentId)
                                    put("page", page.pageNumber)
                                    put("format", qr.format)
                                    put("raw_value", qr.rawValue)
                                    put("parsed_kind", qr.parsedKind)
                                    put("parsed_label", qr.parsedLabel)
                                    put("bounds", qr.boundsJson)
                                }
                            )
                        }
                    }
                }
                db.delete(
                    "import_failures",
                    "uri = ? AND stage IN (?, ?, ?, ?, ?, ?, ?)",
                    arrayOf(
                        file.uri,
                        DISCOVERY_STAGE,
                        PASS_A_STAGE,
                        PASS_A_DEFERRED_STAGE,
                        PASS_A_UNSUPPORTED_STAGE,
                        PASS_A_LOCKED_STAGE,
                        PASS_A_UNAVAILABLE_STAGE,
                        PASS_A_UNREADABLE_STAGE
                    )
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            documentId
        } catch (failure: Exception) {
            recordImportFailure(
                file.uri,
                file.displayName,
                PASS_A_STAGE,
                failure,
                System.currentTimeMillis() + TRANSIENT_RETRY_BACKOFF_MS,
                file.folderUri
            )
            throw failure
        }
    }

    private fun insertChunks(
        db: SQLiteDatabase,
        documentId: Long,
        extractedPages: List<ExtractedPage>
    ): List<StoredChunk> = buildList {
        extractedPages.forEach { page ->
            Chunker.chunkText(page.text, page.pageNumber).forEach { chunk ->
                val chunkId = db.insertOrThrow(
                    "chunks",
                    null,
                    ContentValues().apply {
                        put("document_id", documentId)
                        put("page", chunk.pageNumber)
                        put("ordinal", chunk.ordinal)
                        put("text", chunk.text)
                        put("char_start", chunk.charStart)
                        put("char_end", chunk.charEnd)
                    }
                )
                add(StoredChunk(chunkId, chunk.pageNumber, chunk.charStart, chunk.charEnd))
            }
        }
    }

    /**
     * Database form of EntityReconciler's rules. Unknown/equal dates deliberately retain every
     * differing value as current so retrieval returns ambiguity rather than inventing recency.
     */
    /**
     * Runs the deterministic extractor over one piece of text and persists whatever it validates,
     * against a document that already exists.
     *
     * This is how a note typed into the chat — "remember my GSTIN is …" — gets the same treatment as
     * a scanned document. Without it the value reaches `chunks` and is findable by keyword, but
     * never reaches `entities`, so the exact-identifier route that answers "mera GST kya hai"
     * returns nothing while the value sits in the database. The caller owns the transaction.
     */
    fun indexTextEntities(
        db: SQLiteDatabase,
        documentId: Long,
        chunkId: Long?,
        text: String,
        now: Long = System.currentTimeMillis()
    ): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        val extracted = reconcileWithinDocument(
            EntityExtractorPipeline.extract(rawText = trimmed, pageNumber = null, ocrConfidence = 1.0)
        )
        val chunks = chunkId?.let {
            listOf(StoredChunk(it, null, 0, trimmed.length))
        }.orEmpty()
        extracted.forEach { entity -> persistEntity(db, entity, documentId, chunks, now) }
        return extracted.size
    }

    private fun persistEntity(
        db: SQLiteDatabase,
        entity: ExtractedEntityResult,
        documentId: Long,
        chunks: List<StoredChunk>,
        now: Long
    ) {
        val chunkId = chunks.firstOrNull {
            it.page == entity.page && it.charStart <= entity.charStart && it.charEnd >= entity.charEnd
        }?.id ?: chunks.firstOrNull { it.page == entity.page }?.id

        val existingExactId = exactEntityId(db, entity)
        if (existingExactId != null) {
            db.execSQL(
                """
                UPDATE entities
                SET confidence = CASE WHEN ? > confidence THEN ? ELSE confidence END,
                    label = COALESCE(label, ?),
                    date_ambiguous = MAX(date_ambiguous, ?)
                WHERE id = ?
                """.trimIndent(),
                arrayOf<Any?>(entity.confidence, entity.confidence, entity.label, if (entity.isDateAmbiguous) 1 else 0, existingExactId)
            )
            insertEntitySource(db, existingExactId, documentId, chunkId, entity, now)
            persistDateInterpretations(db, existingExactId, entity, now)
            return
        }

        val conflicts = entityConflicts(db, entity.type.dbKey)
        val hasNewerKnownValue = entity.validFrom?.let { newDate ->
            conflicts.any { it.validFrom != null && it.validFrom > newDate }
        } ?: false
        val isCurrent = entity.isCurrent && !hasNewerKnownValue
        val entityId = db.insertOrThrow(
            "entities",
            null,
            ContentValues().apply {
                put("type", entity.type.dbKey)
                put("value", entity.value)
                put("value_masked", entity.valueMasked)
                put("label", entity.label)
                put("document_id", documentId)
                if (chunkId != null) put("chunk_id", chunkId)
                put("page", entity.page)
                put("char_start", entity.charStart)
                put("char_end", entity.charEnd)
                put("confidence", entity.confidence)
                put("checksum_ok", entity.checksumOk)
                put("valid_from", entity.validFrom)
                put("is_current", if (isCurrent) 1 else 0)
                put("date_ambiguous", if (entity.isDateAmbiguous) 1 else 0)
                put("created_at", now)
            }
        )
        insertEntitySource(db, entityId, documentId, chunkId, entity, now)
        persistDateInterpretations(db, entityId, entity, now)

        // A later known date supersedes only known older values. Any unknown-date conflict stays
        // current, making ambiguity explicit instead of silently assigning it a winner.
        val newValidFrom = entity.validFrom
        if (isCurrent && newValidFrom != null) {
            conflicts.filter { conflict ->
                conflict.isCurrent && conflict.validFrom != null && conflict.validFrom < newValidFrom
            }.forEach { older ->
                db.execSQL(
                    "UPDATE entities SET is_current = 0, superseded_by = ? WHERE id = ?",
                    arrayOf(entityId, older.id)
                )
            }
        }
    }

    private fun exactEntityId(db: SQLiteDatabase, entity: ExtractedEntityResult): Long? {
        val selection: String
        val args: Array<String>
        val entityValue = entity.value
        if (entityValue != null) {
            selection = "e.type = ? AND e.value = ?"
            args = arrayOf(entity.type.dbKey, entityValue)
        } else {
            selection = "e.type = ? AND e.value IS NULL AND e.value_masked = ?"
            args = arrayOf(entity.type.dbKey, entity.valueMasked.orEmpty())
        }
        return db.rawQuery(
            """
            SELECT e.id FROM entities e
            JOIN documents d ON d.id = e.document_id
            WHERE $selection AND d.deleted_at IS NULL
            ORDER BY e.confidence DESC, e.created_at DESC
            LIMIT 1
            """.trimIndent(),
            args
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
    }

    private fun entityConflicts(db: SQLiteDatabase, type: String): List<ExistingEntity> = db.rawQuery(
        """
        SELECT e.id, e.valid_from, e.is_current
        FROM entities e
        JOIN documents d ON d.id = e.document_id
        WHERE e.type = ? AND d.deleted_at IS NULL
        """.trimIndent(),
        arrayOf(type)
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    ExistingEntity(
                        id = cursor.getLong(0),
                        validFrom = if (cursor.isNull(1)) null else cursor.getLong(1),
                        isCurrent = cursor.getInt(2) == 1
                    )
                )
            }
        }
    }

    private fun insertEntitySource(
        db: SQLiteDatabase,
        entityId: Long,
        documentId: Long,
        chunkId: Long?,
        entity: ExtractedEntityResult,
        now: Long
    ) {
        db.insertWithOnConflict(
            "entity_sources",
            null,
            ContentValues().apply {
                put("entity_id", entityId)
                put("document_id", documentId)
                if (chunkId != null) put("chunk_id", chunkId)
                put("page", entity.page)
                put("char_start", entity.charStart)
                put("char_end", entity.charEnd)
                put("created_at", now)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    private fun persistDateInterpretations(
        db: SQLiteDatabase,
        entityId: Long,
        entity: ExtractedEntityResult,
        now: Long
    ) {
        entity.dateInterpretations.forEach { interpretation ->
            db.insertWithOnConflict(
                "entity_date_interpretations",
                null,
                ContentValues().apply {
                    put("entity_id", entityId)
                    put("value", interpretation.value)
                    put("epoch_ms", interpretation.epochMs)
                    put("created_at", now)
                },
                SQLiteDatabase.CONFLICT_IGNORE
            )
        }
    }

    private fun existingDocumentForSha(db: SQLiteDatabase, sha256: String): ExistingDocument? = db.rawQuery(
        "SELECT id, uri FROM documents WHERE sha256 = ?",
        arrayOf(sha256)
    ).use { cursor ->
        if (cursor.moveToFirst()) ExistingDocument(cursor.getLong(0), cursor.getString(1)) else null
    }

    private fun activeImportedDocumentCount(db: SQLiteDatabase): Int = db.rawQuery(
        "SELECT COUNT(*) FROM documents WHERE source_kind = 'file' AND deleted_at IS NULL",
        null
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    /** Live documents at this file's URI whose content differs: the versions this file replaces. */
    private fun previousVersionCount(db: SQLiteDatabase, file: ScannedFile): Int = db.rawQuery(
        """
        SELECT COUNT(*) FROM documents
        WHERE uri = ? AND source_kind = 'file' AND deleted_at IS NULL AND sha256 != ?
        """.trimIndent(),
        arrayOf(file.uri, file.sha256)
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    /**
     * The live file documents of one selected folder, for folder sync. Read fresh each time: a
     * discovery can move a document's URI to another file with identical content.
     */
    internal suspend fun liveDocumentsInFolder(folderUri: String): List<SyncDocument> =
        withContext(Dispatchers.IO) {
            dbHelper.readableDatabase.rawQuery(
                """
                SELECT id, uri, size_bytes, file_modified_at, availability_state, pass_a_done_at
                FROM documents
                WHERE folder_uri = ? AND source_kind = 'file' AND deleted_at IS NULL
                """.trimIndent(),
                arrayOf(folderUri)
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            SyncDocument(
                                id = cursor.getLong(0),
                                uri = cursor.getString(1),
                                sizeBytes = cursor.getLong(2),
                                modifiedAt = if (cursor.isNull(3)) null else cursor.getLong(3),
                                sourceUnavailable = cursor.getString(4) == AVAILABILITY_UNAVAILABLE,
                                passADone = !cursor.isNull(5)
                            )
                        )
                    }
                }
            }
        }

    /**
     * A SHA re-discovery must not leave preview/status tied to a revoked or deselected tree. It
     * only replaces mutable source metadata; document id and every derived record are retained.
     */
    private fun applyReadableSource(db: SQLiteDatabase, existing: ExistingDocument, file: ScannedFile) {
        db.update(
            "documents",
            ContentValues().apply {
                put("uri", file.uri)
                put("display_name", file.displayName)
                put("mime_type", file.mimeType)
                put("size_bytes", file.sizeBytes)
                put("folder_uri", file.folderUri)
                put("file_modified_at", file.modifiedAt)
                put("source_kind", "file")
                putNull("deleted_at")
            },
            "id = ?",
            arrayOf(existing.documentId.toString())
        )
        // A successful stream/hash proves a formerly revoked source is usable again. Locked and
        // unreadable content states remain intact because the same SHA still needs those guards.
        db.execSQL(
            """
            UPDATE documents
            SET availability_state = ?, availability_reason = NULL
            WHERE id = ? AND availability_state = ?
            """.trimIndent(),
            arrayOf<Any?>(AVAILABILITY_AVAILABLE, existing.documentId, AVAILABILITY_UNAVAILABLE)
        )
        if (existing.uri != file.uri) {
            // A source availability failure is resolved by this verified replacement source.
            db.delete(
                "import_failures",
                "uri = ? AND stage IN (?, ?)",
                arrayOf(existing.uri, DISCOVERY_STAGE, PASS_A_UNAVAILABLE_STAGE)
            )
        }
    }

    /** Allows workers to surface URI/MIME/read failures without pretending Pass A completed. */
    suspend fun recordPassAFailure(file: ScannedFile, reason: String) = withContext(Dispatchers.IO) {
        recordImportFailure(
            file.uri,
            file.displayName,
            PASS_A_STAGE,
            IllegalArgumentException(reason),
            System.currentTimeMillis() + TRANSIENT_RETRY_BACKOFF_MS,
            file.folderUri
        )
    }

    /** Discovery failures have no document row but remain visible in Import Status. */
    suspend fun recordDiscoveryFailure(
        uri: String,
        displayName: String,
        reason: String,
        retryAfter: Long? = System.currentTimeMillis() + TRANSIENT_RETRY_BACKOFF_MS,
        folderUri: String? = null
    ) = withContext(Dispatchers.IO) {
        recordImportFailure(uri, displayName, DISCOVERY_STAGE, IllegalArgumentException(reason), retryAfter, folderUri)
    }

    /** Records work that needs a future OCR-capable Pass A without claiming the file was indexed. */
    suspend fun deferPassAForOcr(file: ScannedFile, reason: String, retryAfter: Long) = withContext(Dispatchers.IO) {
        recordImportFailure(
            file.uri,
            file.displayName,
            PASS_A_DEFERRED_STAGE,
            IllegalStateException(reason),
            retryAfter,
            file.folderUri
        )
    }

    /** Unsupported content remains visible to Import Status but is never selected in a tight loop. */
    suspend fun recordUnsupportedPassA(file: ScannedFile, reason: String) = withContext(Dispatchers.IO) {
        recordImportFailure(
            file.uri,
            file.displayName,
            PASS_A_UNSUPPORTED_STAGE,
            IllegalArgumentException(reason),
            Long.MAX_VALUE,
            file.folderUri
        )
    }

    /** Password-protected PDFs are intentionally deferred until the user supplies a supported path. */
    suspend fun recordLockedPassA(file: ScannedFile, reason: String) = withContext(Dispatchers.IO) {
        markAvailability(file, AVAILABILITY_LOCKED, reason)
        recordImportFailure(
            file.uri,
            file.displayName,
            PASS_A_LOCKED_STAGE,
            IllegalStateException(reason),
            Long.MAX_VALUE,
            file.folderUri
        )
    }

    /** Persists revoked/missing SAF access separately from a malformed or unsupported document. */
    suspend fun recordUnavailablePassA(file: ScannedFile, reason: String) = withContext(Dispatchers.IO) {
        markAvailability(file, AVAILABILITY_UNAVAILABLE, reason)
        recordImportFailure(
            file.uri,
            file.displayName,
            PASS_A_UNAVAILABLE_STAGE,
            IllegalStateException(reason),
            System.currentTimeMillis() + TRANSIENT_RETRY_BACKOFF_MS,
            file.folderUri
        )
    }

    /** Terminal renderer/decode failures remain visible but are never selected for a tight retry loop. */
    suspend fun recordUnreadablePassA(file: ScannedFile, reason: String) = withContext(Dispatchers.IO) {
        markAvailability(file, AVAILABILITY_UNREADABLE, reason)
        recordImportFailure(
            file.uri,
            file.displayName,
            PASS_A_UNREADABLE_STAGE,
            IllegalStateException(reason),
            Long.MAX_VALUE,
            file.folderUri
        )
    }

    /** A failed stream open can happen before a ScannedFile exists; mark the existing URI directly. */
    suspend fun recordDiscoveryUnavailable(
        uri: String,
        displayName: String,
        reason: String,
        folderUri: String?
    ) = withContext(Dispatchers.IO) {
        markAvailabilityForUri(uri, AVAILABILITY_UNAVAILABLE, reason)
        recordImportFailure(
            uri,
            displayName,
            DISCOVERY_STAGE,
            IllegalStateException(reason),
            System.currentTimeMillis() + TRANSIENT_RETRY_BACKOFF_MS,
            folderUri
        )
    }

    /** A revoked tree listing makes all known rows from that exact selected folder unavailable. */
    suspend fun recordFolderUnavailable(folderUri: String, reason: String) = withContext(Dispatchers.IO) {
        markAvailabilityForFolder(folderUri, AVAILABILITY_UNAVAILABLE, reason)
        recordImportFailure(
            folderUri,
            "Selected folder",
            DISCOVERY_STAGE,
            IllegalStateException(reason),
            System.currentTimeMillis() + TRANSIENT_RETRY_BACKOFF_MS,
            folderUri
        )
    }

    /**
     * There is deliberately no vector write here: this records the absent native model asset in
     * durable local state so Pass B remains honest and cannot loop or delay Pass A.
     */
    suspend fun recordEmbeddingModelUnavailable(documentId: Long) = withContext(Dispatchers.IO) {
        val source = documentSource(documentId) ?: return@withContext
        recordImportFailure(
            source.uri,
            source.displayName,
            PASS_B_MODEL_UNAVAILABLE_STAGE,
            IllegalStateException("Local embedding model asset is not installed"),
            Long.MAX_VALUE,
            source.folderUri
        )
        writeSetting(PASS_B_STATE_KEY, PassBAvailabilityState.MODEL_UNAVAILABLE)
    }

    /** No selected completed document exists, so a pending charger/idle status would be false. */
    suspend fun recordNoEligiblePassBWork() = withContext(Dispatchers.IO) {
        writeSetting(PASS_B_STATE_KEY, PassBAvailabilityState.NO_ELIGIBLE_DOCUMENTS)
    }

    private fun passAStateForSha(db: SQLiteDatabase, sha256: String): PassAState? = db.rawQuery(
        "SELECT id, pass_a_done_at FROM documents WHERE sha256 = ?",
        arrayOf(sha256)
    ).use { cursor ->
        if (cursor.moveToFirst()) PassAState(cursor.getLong(0), !cursor.isNull(1)) else null
    }

    private fun hasDerivedRows(db: SQLiteDatabase, documentId: Long): Boolean = listOf(
        "chunks", "entities", "qr_codes"
    ).any { table ->
        db.rawQuery("SELECT 1 FROM $table WHERE document_id = ? LIMIT 1", arrayOf(documentId.toString()))
            .use { it.moveToFirst() }
    }

    private fun docCvFor(
        file: ScannedFile,
        extractedDocument: ExtractedDocument,
        category: String,
        ocrConfidence: Double?,
        now: Long
    ): ContentValues =
        ContentValues().apply {
            put("uri", file.uri)
            put("display_name", file.displayName)
            put("mime_type", file.mimeType)
            put("sha256", file.sha256)
            put("size_bytes", file.sizeBytes)
            put("page_count", extractedDocument.totalPageCount)
            put("page_extraction_truncated", if (extractedDocument.isTruncated) 1 else 0)
            put("source_kind", "file")
            put("folder_uri", file.folderUri)
            put("availability_state", AVAILABILITY_AVAILABLE)
            putNull("availability_reason")
            put("category", category)
            put("added_at", now)
            put("file_modified_at", file.modifiedAt)
            put("pass_a_done_at", now)
            if (ocrConfidence == null) putNull("ocr_confidence") else put("ocr_confidence", ocrConfidence)
        }

    private fun documentSource(documentId: Long): DocumentSource? = dbHelper.readableDatabase.rawQuery(
        "SELECT uri, display_name, folder_uri FROM documents WHERE id = ?",
        arrayOf(documentId.toString())
    ).use { cursor ->
        if (cursor.moveToFirst()) {
            DocumentSource(
                uri = cursor.getString(0),
                displayName = cursor.getString(1),
                folderUri = if (cursor.isNull(2)) null else cursor.getString(2)
            )
        } else null
    }

    private fun markAvailability(file: ScannedFile, state: String, reason: String) {
        markAvailabilityWhere("sha256 = ?", arrayOf(file.sha256), state, reason)
    }

    private fun markAvailabilityForUri(uri: String, state: String, reason: String) {
        markAvailabilityWhere("uri = ?", arrayOf(uri), state, reason)
    }

    private fun markAvailabilityForFolder(folderUri: String, state: String, reason: String) {
        markAvailabilityWhere("folder_uri = ?", arrayOf(folderUri), state, reason)
    }

    private fun markAvailabilityWhere(selection: String, selectionArgs: Array<String>, state: String, reason: String) {
        dbHelper.writableDatabase.update(
            "documents",
            ContentValues().apply {
                put("availability_state", state)
                put("availability_reason", reason.take(MAX_FAILURE_REASON_LENGTH))
            },
            selection,
            selectionArgs
        )
    }

    private fun writeSetting(key: String, value: String) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
                put("updated_at", now)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
        db.update(
            "settings",
            ContentValues().apply {
                put("value", value)
                put("updated_at", now)
            },
            "key = ?",
            arrayOf(key)
        )
    }

    private fun recordImportFailure(
        uri: String,
        displayName: String,
        stage: String,
        failure: Exception,
        retryAfter: Long? = null,
        folderUri: String? = null
    ) {
        recordImportFailure(
            db = dbHelper.writableDatabase,
            uri = uri,
            displayName = displayName,
            stage = stage,
            failure = failure,
            retryAfter = retryAfter,
            folderUri = folderUri
        )
    }

    private fun recordImportFailure(
        db: SQLiteDatabase,
        uri: String,
        displayName: String,
        stage: String,
        failure: Exception,
        retryAfter: Long? = null,
        folderUri: String? = null
    ) {
        val now = System.currentTimeMillis()
        val reason = (failure.message ?: failure.javaClass.simpleName).take(500)
        db.insertWithOnConflict(
            "import_failures",
            null,
            ContentValues().apply {
                put("uri", uri)
                put("display_name", displayName)
                put("stage", stage)
                put("reason", reason)
                put("failed_at", now)
                if (retryAfter == null) putNull("retry_after") else put("retry_after", retryAfter)
                if (folderUri != null) put("folder_uri", folderUri)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
        db.update(
            "import_failures",
            ContentValues().apply {
                put("display_name", displayName)
                put("reason", reason)
                put("failed_at", now)
                if (retryAfter == null) putNull("retry_after") else put("retry_after", retryAfter)
                if (folderUri != null) put("folder_uri", folderUri)
            },
            "uri = ? AND stage = ?",
            arrayOf(uri, stage)
        )
    }

    private fun recordFreeTierCapFailure(db: SQLiteDatabase, file: ScannedFile) {
        recordImportFailure(
            db = db,
            uri = file.uri,
            displayName = file.displayName,
            stage = FREE_TIER_CAP_STAGE,
            failure = IllegalStateException(FREE_TIER_CAP_REASON),
            // This is not provider work that can retry on its own. A later rescan can admit it
            // after deletion or a verified Play entitlement, while avoiding worker retry loops.
            retryAfter = Long.MAX_VALUE,
            folderUri = file.folderUri
        )
    }

    private fun clearFreeTierCapFailure(db: SQLiteDatabase, uri: String) {
        db.delete(
            "import_failures",
            "uri = ? AND stage = ?",
            arrayOf(uri, FREE_TIER_CAP_STAGE)
        )
    }

    private data class StoredChunk(val id: Long, val page: Int?, val charStart: Int, val charEnd: Int)
    private data class ExistingEntity(val id: Long, val validFrom: Long?, val isCurrent: Boolean)
    private data class ExistingDocument(val documentId: Long, val uri: String)
    private data class DocumentSource(val uri: String, val displayName: String, val folderUri: String?)
    private data class PassAState(val documentId: Long, val isCompleted: Boolean)

    internal companion object {
        const val PASS_A_STAGE = "pass_a"
        const val DISCOVERY_STAGE = "discovery"
        const val PASS_A_DEFERRED_STAGE = "pass_a_deferred"
        const val PASS_A_UNSUPPORTED_STAGE = "pass_a_unsupported"
        const val PASS_A_LOCKED_STAGE = "pass_a_locked"
        const val PASS_A_UNAVAILABLE_STAGE = "pass_a_unavailable"
        const val PASS_A_UNREADABLE_STAGE = "pass_a_unreadable"
        const val PASS_B_MODEL_UNAVAILABLE_STAGE = "pass_b_model_unavailable"
        const val FREE_TIER_CAP_STAGE = "free_tier_cap"
        const val FREE_TIER_CAP_REASON =
            "Free tier allows up to ${FreeTierAdmissionPolicy.MAX_FREE_IMPORTED_DOCUMENTS} imported documents. " +
                "Verify a Pro purchase to import more."
        const val AVAILABILITY_AVAILABLE = "available"
        const val AVAILABILITY_LOCKED = "locked"
        const val AVAILABILITY_UNAVAILABLE = "unavailable"
        const val AVAILABILITY_UNREADABLE = "unreadable"
        const val PASS_B_STATE_KEY = "pass_b_state"
        const val TRANSIENT_RETRY_BACKOFF_MS = 15 * 60 * 1000L
        const val MAX_FAILURE_REASON_LENGTH = 500
    }
}

/** Outcome of discovery before Pass A starts. A cap result writes Import Status instead of a row. */
sealed interface DiscoveryResult {
    data class Queued(val documentId: Long) : DiscoveryResult
    data object FreeTierCapReached : DiscoveryResult
}

/** A text layer is exact, so its characters carry full OCR confidence. */
internal const val DIRECT_TEXT_CONFIDENCE = 1.0

/**
 * Page score for OCR output whose engine reported no confidence at all (ML Kit returns it for
 * every Latin element, so this is a safety net, not the normal path). It is deliberately below the
 * account-number gate: an unscored OCR page must never promote an unchecksummed identifier.
 */
internal const val UNKNOWN_OCR_CONFIDENCE = 0.5

/**
 * The pure core of Pass A: extract identifiers from every page and reconcile them within the
 * document, exactly as they are persisted. An OCR page is scored per recognised word
 * ([ExtractedPage.ocrSpans]) with the page mean as fallback; a text layer is scored 1.0.
 */
internal fun extractPassAEntities(pages: List<ExtractedPage>): List<ExtractedEntityResult> =
    reconcileWithinDocument(
        pages.flatMap { page ->
            EntityExtractorPipeline.extract(
                rawText = page.text,
                pageNumber = page.pageNumber,
                ocrConfidence = page.ocrConfidence
                    ?: if (page.hasTextLayer) DIRECT_TEXT_CONFIDENCE else UNKNOWN_OCR_CONFIDENCE,
                ocrSpans = page.ocrSpans
            )
        }
    )

internal fun reconcileWithinDocument(entities: List<ExtractedEntityResult>): List<ExtractedEntityResult> =
    entities.fold(emptyList()) { reconciled, next ->
        EntityReconciler.reconcileEntities(reconciled, next)
    }

private fun Iterable<Double>.averageOrNull(): Double? {
    val iterator = iterator()
    if (!iterator.hasNext()) return null
    var total = iterator.next()
    var count = 1
    while (iterator.hasNext()) {
        total += iterator.next()
        count++
    }
    return total / count
}
