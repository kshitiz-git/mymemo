package app.m0.intelligence.engine

import android.util.Log
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.db.FtsEngine
import app.m0.core.data.repository.fileTypeSqlPredicate
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.extract.model.EntityType
import app.m0.extract.scorer.ConfidenceEngine
import app.m0.intelligence.fusion.ReciprocalRankFusion
import app.m0.intelligence.inference.Embedder
import app.m0.intelligence.inference.Reranker
import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.model.QueryRoute
import app.m0.intelligence.model.RankedChunk
import app.m0.intelligence.model.RouterDecision
import app.m0.intelligence.router.QueryRouter
import java.text.Normalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Local-only retrieval. Exact identifiers are read exclusively from checksum-validated rows;
 * vague queries use the device-supported local FTS engine. Vector retrieval is intentionally
 * omitted until the verified native EmbeddingGemma runtime and model asset are part of the
 * application.
 */
class RetrievalPipeline(
    private val dbHelper: M0DatabaseHelper,
    private val activeEmbedder: () -> Embedder? = { null },
    /** Null (the default) when no reranker model is installed: retrieval then runs exactly as before. */
    private val activeReranker: () -> Reranker? = { null }
) {

    private val indexMutex = Mutex()

    /**
     * One chat question is searched twice: [processQuery] for the excerpt card, then
     * [retrievePassages] for the answer. Both clean it the same way, so the second search reuses the
     * first one's query vector instead of embedding the question again (and reloading the embedder
     * when it was freed in between).
     */
    private val queryVectors = QueryVectorCache()

    /** Explicit outcome of one slice of the background local semantic-index rebuild. */
    sealed interface SemanticIndexResult {
        data object NoEmbeddingModelSelected : SemanticIndexResult

        /**
         * [finished] is true when nothing is left to embed. When false the time budget stopped the
         * slice with chunks left: run another from [lastChunkId], the last chunk committed.
         */
        data class Indexed(
            val embedded: Int,
            val skipped: Int,
            val elapsedMs: Long,
            val lastChunkId: Long,
            val finished: Boolean
        ) : SemanticIndexResult {
            val needsAnotherSlice: Boolean get() = IndexSliceRules.needsAnotherSlice(finished, embedded + skipped)
        }

        /** The slice stopped on an error; [embedded] vectors before it are committed. Resume from [lastChunkId]. */
        data class Failed(val embedded: Int, val lastChunkId: Long, val reason: String) : SemanticIndexResult
    }

    suspend fun processQuery(rawQuery: String): AnswerOutcome = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val decision = QueryRouter.routeQuery(rawQuery, loadPersistedAliases())

        when (decision.route) {
            QueryRoute.EXACT -> handleExactRoute(decision, startTime)
            QueryRoute.LOOKUP -> handleLookupRoute(decision, startTime)
            QueryRoute.VAGUE -> handleVagueRoute(decision, startTime)
        }
    }

    /**
     * The passages a chat answer is written from: the best chunks across every file, best first,
     * with their whole text (the 240-character cut belongs to the excerpt card, not to the model).
     * It ranks the way the vague route does (same query cleaning, FTS plus vectors when the active
     * embedder has any, reciprocal rank fusion) and excludes soft-deleted documents because every
     * ranking query it calls joins `documents.deleted_at IS NULL`. One file contributes at most
     * [MAX_CHUNKS_PER_DOCUMENT] chunks, so a long file cannot crowd the others out of the prompt.
     */
    suspend fun retrieveTopChunks(rawQuery: String, limit: Int): List<RankedChunk> =
        // Only the pool is returned and the reranker changes only forPrompt, so reranking is skipped.
        retrievePassages(rawQuery, limit, rerank = false).pool

    /**
     * What retrieval found for one question, in two sizes. [pool] is every chunk [retrieveTopChunks]
     * returns (up to the limit), enough to look a labelled value up in. [forPrompt] is the part of it
     * worth the phone's time to read: [AdaptivePassages] keeps the passages whose score is close to the
     * best one, a single one when the top clearly dominates, and never drops a keyword hit that holds
     * every word of the question. It is empty only when [pool] is.
     *
     * When [retrievePassages] was called with `rerank = false` and a reranker is installed, [forPrompt]
     * is the cut of the un-reranked [pool], and [rerankCandidates] holds what [rerankForPrompt] needs
     * to redo that cut with the reranker's scores. It is empty when there is nothing to rerank.
     */
    class Passages(
        val pool: List<RankedChunk>,
        val forPrompt: List<RankedChunk>,
        internal val rerankCandidates: List<RankedChunk> = emptyList(),
        internal val exactTermIds: Set<Long> = emptySet(),
        internal val promptCap: Int = 0
    ) {
        companion object {
            val EMPTY = Passages(emptyList(), emptyList())
        }
    }

    /**
     * Finds the passages for [rawQuery]. With [rerank] true (the default) the optional reranker has
     * already put [Passages.forPrompt] in its final order, as it always did. With false the reranker
     * is not run at all (it costs 1.2 to 2.0 s per question on the phone) and [Passages.forPrompt] is
     * the un-reranked cut; a caller that ends up reading it to the model calls [rerankForPrompt]
     * first. [Passages.pool] is the same either way, so a caller that only copies a value out of the
     * pool (a labelled field such as a name or a date of birth) never needs the reranker.
     */
    suspend fun retrievePassages(rawQuery: String, limit: Int, rerank: Boolean = true): Passages {
        val found = findPassages(rawQuery, limit)
        return if (rerank) rerankForPrompt(rawQuery, found) else found
    }

    /**
     * Redoes the [Passages.forPrompt] cut of [passages] (from [retrievePassages] with `rerank = false`)
     * with the reranker's scores. [Passages.pool] is returned unchanged. When no reranker is installed,
     * fewer than two candidates were found, or the reranker gives no usable answer, the passages come
     * back with their un-reranked [Passages.forPrompt], exactly as retrieval ranked them. One log line
     * (counts and milliseconds only) is written when the reranker is asked.
     */
    suspend fun rerankForPrompt(rawQuery: String, passages: Passages): Passages {
        if (passages.rerankCandidates.size < 2) return passages
        return withContext(Dispatchers.IO) {
            val reranker = activeReranker() ?: return@withContext passages
            if (PassageReranking.topClearlyLeads(passages.rerankCandidates)) {
                Log.i("RetrievalPipeline", PassageReranking.skippedLine(passages.rerankCandidates.size))
                return@withContext passages
            }
            val rerankStarted = System.nanoTime()
            val ranked = rerankedOrNull(reranker, rawQuery, passages.rerankCandidates)
            // Time spent is reported even when the reranker gave no answer: a slow miss is a cost too.
            val rerankMs = (System.nanoTime() - rerankStarted) / NANOS_PER_MILLI
            val ordered = ranked ?: passages.pool
            val forPrompt = AdaptivePassages.select(ordered, cap = passages.promptCap, exactTermIds = passages.exactTermIds)
            // One line per rerank: counts and milliseconds only, never the question or a passage.
            Log.i(
                "RetrievalPipeline",
                PassageReranking.logLine(
                    candidates = ordered.size,
                    kept = forPrompt.size,
                    elapsedMs = rerankMs,
                    scored = ranked != null
                )
            )
            Passages(passages.pool, forPrompt)
        }
    }

    private suspend fun findPassages(rawQuery: String, limit: Int): Passages = withContext(Dispatchers.IO) {
        if (limit <= 0 || rawQuery.isBlank()) return@withContext Passages.EMPTY
        val cleanQuery = QueryRouter.routeQuery(rawQuery, loadPersistedAliases()).cleanQuery
        // With a reranker installed, more candidates are picked so it has a real choice; without one
        // everything below is exactly what it was.
        val reranker = activeReranker()
        val candidateLimit = if (reranker != null) maxOf(limit, PassageReranking.CANDIDATES) else limit
        val ftsRanked = relaxedKeywordRankedChunks(cleanQuery, wanted = candidateLimit)
        val semanticRanked = activeEmbedder()?.takeIf { hasVectorsFor(it.indexKey) }?.let { embedder ->
            runCatching {
                semanticRankedChunks(cleanQuery, embedder)
            }.getOrNull()
        }.orEmpty()
        // runCatching above also swallows a cancellation; this puts it back before more work is done.
        currentCoroutineContext().ensureActive()
        val keywordChunkIds = ftsRanked.mapTo(HashSet()) { it.chunkId }
        // The selection walks the fused list from the top, so its first [limit] chunks are the same
        // as a selection of [limit]: that prefix is what the labelled-value copy step has always read.
        val candidates = ChunkSelection.select(
            // A file the question names by month or kind ("september ki salary slip") goes first;
            // every word scored alike, so same-kind files tied and either could answer.
            fused = QuestionQualifiers.preferNamed(ReciprocalRankFusion.fuse(ftsRanked, semanticRanked), rawQuery),
            limit = candidateLimit,
            floor = KEYWORD_ONLY_RRF_FLOOR,
            maxPerDocument = MAX_CHUNKS_PER_DOCUMENT,
            keywordChunkIds = keywordChunkIds
        )
        val pool = candidates.take(limit)
        val exactTermIds = ExactTerms.containingAll(
            candidates.filter { it.chunkId in keywordChunkIds },
            LocalKeywordFtsQuery.terms(cleanQuery)
        )
        // The cut of the un-reranked pool. [rerankForPrompt] redoes it with the reranker's scores,
        // and only when the model is really going to read it; the candidates are kept for that.
        val forPrompt = AdaptivePassages.select(pool, cap = limit, exactTermIds = exactTermIds)
        if (reranker == null || candidates.size < 2) return@withContext Passages(pool, forPrompt)
        Passages(pool, forPrompt, rerankCandidates = candidates, exactTermIds = exactTermIds, promptCap = limit)
    }

    /**
     * [candidates] in the order the reranker puts them (see [PassageReranking.blend]), or null when
     * there is no usable answer from it, in which case retrieval keeps its own order. Never lets a
     * reranker problem fail the question; a cancellation still propagates.
     */
    private suspend fun rerankedOrNull(
        reranker: Reranker,
        question: String,
        candidates: List<RankedChunk>
    ): List<RankedChunk>? {
        val scores = try {
            reranker.score(question.trim(), candidates.map { it.text })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The message of a native failure is fixed text; neither the question nor a passage is logged.
            Log.w("RetrievalPipeline", "Reranking failed; keeping retrieval order", failure)
            null
        }
        return scores?.let { PassageReranking.blend(candidates, it) }
    }

    /**
     * Embeds the next time-boxed slice of the active embedding model's vectors. The background
     * worker calls it again, from [SemanticIndexResult.Indexed.lastChunkId], until `finished`.
     * Existing vectors from another model are retained for a future re-selection but are never
     * mixed into a query. All writes are local.
     *
     * Vectors are committed [IndexSliceRules.COMMIT_BATCH_CHUNKS] per transaction, and a document
     * gets its `pass_b_done_at` in the transaction that holds its last vector, so a killed process
     * loses at most one batch. Resume is by `NOT EXISTS vector_meta` for the current `indexKey`;
     * [afterChunkId] only keeps a chunk that fails to embed from being tried again by the next
     * slice of the same run. The budget is checked between chunks, so a slice can overrun by one
     * embedding. On cancellation the embedded chunks are committed first. [onProgress] is called
     * once when the slice finds work to do, then after every commit; it must not throw.
     *
     * [shouldPause] is asked before every chunk. When it says true (an answer is running and should
     * have the CPU and memory) the slice stops there like an exhausted budget: not finished, with the
     * chunks embedded so far committed, so the next slice resumes from [SemanticIndexResult.Indexed.lastChunkId].
     * At least one chunk is still embedded per slice, so repeated pauses cannot stall the index.
     */
    suspend fun indexSlice(
        afterChunkId: Long = Long.MIN_VALUE,
        budgetMs: Long = IndexSliceRules.DEFAULT_SLICE_BUDGET_MS,
        shouldPause: () -> Boolean = { false },
        onProgress: suspend (done: Int, total: Int) -> Unit = { _, _ -> }
    ): SemanticIndexResult = withContext(Dispatchers.IO) {
        val embedder = activeEmbedder() ?: return@withContext SemanticIndexResult.NoEmbeddingModelSelected
        // One slice at a time in this process: a slice that was cancelled and is still finishing
        // its last native call makes the next one wait here instead of overlapping it.
        indexMutex.withLock {
            SemanticIndexer(dbHelper.writableDatabase).runSlice(embedder, afterChunkId, budgetMs, shouldPause, onProgress)
        }
    }

    private suspend fun handleExactRoute(decision: RouterDecision, startTime: Long): AnswerOutcome {
        val entityType = decision.entityType.toEntityTypeOrNull()
            ?: return notFound(startTime)
        if (entityType == EntityType.QR) return handleExactQr(startTime)

        // "mere PPF account ..." answered the one savings account number: a kind the question names
        // (PPF, demat, car ...) must be named by the row's file or label, else the text is searched.
        val kinds = QuestionQualifiers.of(decision.cleanQuery).copy(months = emptySet())
        val currentRows = entityRows(entityType.dbKey, current = true)
            .filter { QuestionQualifiers.namesAll(it.documentName, it.label.orEmpty(), kinds) }
            // A repeated value with more than one source is not an ambiguous answer. Keep the
            // strongest/current source while preserving all sources for provenance lookups.
            .distinctBy { it.value to it.valueMasked }

        return when {
            // No validated identifier of this type does not mean the user never wrote one down.
            // Extraction can miss, and older notes predate it, so the text is searched before the
            // answer becomes "not found" — the value is usually sitting in a chunk.
            currentRows.isEmpty() -> handleTopicLookup(decision.cleanQuery, startTime)
            currentRows.size > 1 -> ambiguous(currentRows, startTime)
            else -> currentRows.single().toFound(startTime).let { found ->
                if (ConfidenceEngine.isConfident(entityType, found.confidence)) found
                else AnswerOutcome.Ambiguous(listOf(found), elapsed(startTime))
            }
        }
    }

    private suspend fun handleLookupRoute(decision: RouterDecision, startTime: Long): AnswerOutcome {
        val entityType = decision.entityType.toEntityTypeOrNull()
        if (entityType == null) return handleTopicLookup(decision.cleanQuery, startTime)
        if (entityType == EntityType.QR) return handleQrLookup(startTime)

        val wantsHistory = "history" in decision.qualifiers
        val wantsLocation = "location" in decision.qualifiers
        val rows = entityRows(
            entityTypeKey = entityType.dbKey,
            current = !wantsHistory,
            includeAdditionalSources = wantsLocation
        )

        // Same reasoning as the exact route: search the text before answering "not found".
        if (rows.isEmpty()) return handleTopicLookup(decision.cleanQuery, startTime)

        if (wantsLocation) {
            val documents = rows
                .distinctBy { it.documentId to it.page }
                .map { it.toDocumentFound(startTime) }
            return if (documents.size == 1) documents.single()
            else AnswerOutcome.Ambiguous(documents, elapsed(startTime))
        }

        val distinctValues = rows.distinctBy { it.value to it.valueMasked }
        return if (distinctValues.size == 1) distinctValues.single().toFound(startTime)
        else ambiguous(distinctValues, startTime)
    }

    private fun handleExactQr(startTime: Long): AnswerOutcome {
        val qrRows = qrRows().distinctBy(QrRow::logicalKey)
        return when {
            qrRows.isEmpty() -> notFound(startTime)
            qrRows.size == 1 -> qrRows.single().toDocumentFound(startTime, label = "QR CODE")
            else -> AnswerOutcome.Ambiguous(
                qrRows.map { it.toDocumentFound(startTime, label = "QR CODE") },
                elapsed(startTime)
            )
        }
    }

    private fun handleQrLookup(startTime: Long): AnswerOutcome {
        val documents = qrRows()
            .distinctBy(QrRow::logicalKey)
            .map { it.toDocumentFound(startTime, label = "QR CODE") }
        return when {
            documents.isEmpty() -> notFound(startTime)
            documents.size == 1 -> documents.single()
            else -> AnswerOutcome.Ambiguous(documents, elapsed(startTime))
        }
    }

    /** A qualifier-only lookup is document retrieval, not a failed exact identifier lookup. */
    private suspend fun handleTopicLookup(cleanQuery: String, startTime: Long): AnswerOutcome {
        val ftsRanked = keywordRankedChunks(cleanQuery)
        val semanticRanked = activeEmbedder()?.takeIf { hasVectorsFor(it.indexKey) }?.let { embedder ->
            runCatching {
                semanticRankedChunks(cleanQuery, embedder)
            }.getOrNull()
        }.orEmpty()
        val fused = ReciprocalRankFusion.fuse(ftsRanked, semanticRanked)
        val candidateChunks = if (fused.isNotEmpty()) fused else ftsRanked
        val documents = candidateChunks
            .distinctBy { it.documentId }
            .take(8)
            .map { chunk ->
                AnswerOutcome.Found(
                    value = chunk.text.take(MAX_EXCERPT_LENGTH),
                    label = "DOCUMENT: ${chunk.documentName}",
                    documentId = chunk.documentId,
                    documentName = chunk.documentName,
                    page = chunk.page,
                    confidence = KEYWORD_RESULT_CONFIDENCE,
                    latencyMs = elapsed(startTime)
                )
            }
        return when {
            documents.isEmpty() -> notFound(startTime)
            documents.size == 1 -> documents.single()
            else -> AnswerOutcome.Ambiguous(documents, elapsed(startTime))
        }
    }

    private suspend fun handleVagueRoute(decision: RouterDecision, startTime: Long): AnswerOutcome {
        val ftsRanked = keywordRankedChunks(decision.cleanQuery)
        val semanticRanked = activeEmbedder()?.takeIf { hasVectorsFor(it.indexKey) }?.let { embedder ->
            runCatching {
                semanticRankedChunks(decision.cleanQuery, embedder)
            }.getOrNull()
        }.orEmpty()
        val fused = ReciprocalRankFusion.fuse(ftsRanked, semanticRanked)
        val topChunk = fused.firstOrNull()
            ?.takeIf { it.score >= KEYWORD_ONLY_RRF_FLOOR }
            ?: return notFound(startTime)

        // Retrieval returns a verbatim local excerpt. The app may optionally ask a separately
        // selected local generator to summarize it; exact identifiers never follow that route.
        return AnswerOutcome.Found(
            value = topChunk.text.take(MAX_EXCERPT_LENGTH),
            label = "MATCHING MEMORY",
            documentId = topChunk.documentId,
            documentName = topChunk.documentName,
            page = topChunk.page,
            confidence = KEYWORD_RESULT_CONFIDENCE,
            latencyMs = elapsed(startTime)
        )
    }

    /**
     * Embedding the query costs a full forward pass of the embedding model, which on a small device
     * also evicts the answer model from the page cache. Skip it entirely when nothing has been
     * indexed for this model — the whole of a fresh install, and every keyword-only setup.
     */
    private fun hasVectorsFor(modelId: String): Boolean = dbHelper.readableDatabase.rawQuery(
        "SELECT 1 FROM vector_meta WHERE model_id = ? LIMIT 1",
        arrayOf(modelId)
    ).use { it.moveToFirst() }

    private fun loadPersistedAliases(): Map<String, String> = dbHelper.readableDatabase.rawQuery(
        "SELECT alias, type FROM entity_aliases",
        null
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) {
                val alias = cursor.getString(0)?.trim().orEmpty()
                val entityType = cursor.getString(1)?.trim().orEmpty()
                if (alias.isNotEmpty() && entityType.toEntityTypeOrNull() != null) {
                    put(alias, entityType)
                }
            }
        }
    }

    private fun entityRows(
        entityTypeKey: String,
        current: Boolean,
        includeAdditionalSources: Boolean = false
    ): List<EntityRow> {
        val provenanceSql = if (includeAdditionalSources) {
            """
            SELECT e.value, e.value_masked, e.label, e.confidence, e.is_current,
                   d.id, d.display_name, e.page, e.created_at
            FROM entities e
            JOIN documents d ON d.id = e.document_id
            WHERE e.type = ? AND e.is_current = ? AND e.checksum_ok != 0 AND d.deleted_at IS NULL
            UNION
            SELECT e.value, e.value_masked, e.label, e.confidence, e.is_current,
                   source_document.id, source_document.display_name, entity_source.page, e.created_at
            FROM entities e
            JOIN entity_sources entity_source ON entity_source.entity_id = e.id
            JOIN documents source_document ON source_document.id = entity_source.document_id
            WHERE e.type = ? AND e.is_current = ? AND e.checksum_ok != 0 AND source_document.deleted_at IS NULL
            ORDER BY is_current DESC, confidence DESC, created_at DESC
            """.trimIndent()
        } else {
            """
            SELECT e.value, e.value_masked, e.label, e.confidence, e.is_current,
                   d.id, d.display_name, e.page, e.created_at
            FROM entities e
            JOIN documents d ON d.id = e.document_id
            WHERE e.type = ? AND e.is_current = ? AND e.checksum_ok != 0 AND d.deleted_at IS NULL
            ORDER BY e.is_current DESC, e.confidence DESC, e.created_at DESC
            """.trimIndent()
        }
        val currentArg = if (current) "1" else "0"
        val args = if (includeAdditionalSources) {
            arrayOf(entityTypeKey, currentArg, entityTypeKey, currentArg)
        } else {
            arrayOf(entityTypeKey, currentArg)
        }
        return dbHelper.readableDatabase.rawQuery(provenanceSql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        EntityRow(
                            value = cursor.getString(0).orEmpty(),
                            valueMasked = cursor.getString(1),
                            label = cursor.getString(2),
                            confidence = cursor.getDouble(3),
                            documentId = cursor.getLong(5),
                            documentName = cursor.getString(6).orEmpty(),
                            page = if (cursor.isNull(7)) null else cursor.getInt(7)
                        )
                    )
                }
            }
        }
    }

    private fun qrRows(): List<QrRow> = dbHelper.readableDatabase.rawQuery(
        """
        SELECT q.raw_value, q.parsed_label, q.bounds, d.id, d.display_name, q.page
        FROM qr_codes q
        JOIN documents d ON d.id = q.document_id
        WHERE d.deleted_at IS NULL
        ORDER BY d.added_at DESC, q.id DESC
        """.trimIndent(),
        null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    QrRow(
                        rawValue = cursor.getString(0).orEmpty(),
                        parsedLabel = cursor.getString(1),
                        boundsJson = cursor.getString(2),
                        documentId = cursor.getLong(3),
                        documentName = cursor.getString(4).orEmpty(),
                        page = if (cursor.isNull(5)) null else cursor.getInt(5)
                    )
                )
            }
        }
    }

    private fun keywordRankedChunks(cleanQuery: String): List<RankedChunk> {
        val matchExpression = LocalKeywordFtsQuery.prepare(cleanQuery) ?: return emptyList()
        return ftsRankedChunks(matchExpression)
    }

    /**
     * The strict search needs every term in one chunk, which a long question rarely gets. When it
     * finds fewer than [wanted] chunks, each term is searched alone (never with OR, see
     * LocalKeywordFtsQuery) and chunks matching more terms rank higher, after the strict hits.
     */
    private fun relaxedKeywordRankedChunks(cleanQuery: String, wanted: Int): List<RankedChunk> {
        val strict = keywordRankedChunks(cleanQuery)
        if (strict.size >= wanted) return strict
        // A Hinglish or Hindi word ("kiraya") is searched as the English word the document uses
        // ("rent") too: first all terms together, then each term with its English alternatives.
        val translated = LocalKeywordFtsQuery.translated(cleanQuery)?.let(::ftsRankedChunks).orEmpty()
        val groups = LocalKeywordFtsQuery.termGroups(cleanQuery)
        if (groups.size < 2 && groups.all { it.size < 2 }) return (strict + translated).distinctBy { it.chunkId }
        val byCoverage = LocalKeywordFtsQuery.rankByTermCoverage(
            groups.map { alternatives -> alternatives.flatMap(::ftsRankedChunks).distinctBy { it.chunkId } }
        )
        return (strict + translated + byCoverage).distinctBy { it.chunkId }.take(KEYWORD_RESULT_LIMIT)
    }

    private fun ftsRankedChunks(matchExpression: String): List<RankedChunk> {
        val orderBy = when (dbHelper.ftsEngine()) {
            FtsEngine.FTS5 -> "bm25(chunks_fts)"
            // Android's FTS4 has no bm25() function. offsets() is an indexed auxiliary function;
            // its length is a deterministic, local approximation of match density.
            FtsEngine.FTS4 -> "length(offsets(chunks_fts)) DESC, c.id DESC"
        }
        return dbHelper.readableDatabase.rawQuery(
            """
            SELECT c.id, c.document_id, d.display_name, c.page, c.text
            FROM chunks_fts
            JOIN chunks c ON c.id = chunks_fts.rowid
            JOIN documents d ON d.id = c.document_id
            WHERE chunks_fts MATCH ? AND d.deleted_at IS NULL
            ORDER BY $orderBy
            LIMIT $KEYWORD_RESULT_LIMIT
            """.trimIndent(),
            arrayOf(matchExpression)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        RankedChunk(
                            chunkId = cursor.getLong(0),
                            documentId = cursor.getLong(1),
                            documentName = cursor.getString(2).orEmpty(),
                            page = if (cursor.isNull(3)) null else cursor.getInt(3),
                            text = cursor.getString(4).orEmpty(),
                            score = 0.0
                        )
                    )
                }
            }
        }
    }

    /**
     * The vector leg of the Search tab: documents whose chunks are closest to [query], best first,
     * one entry per document carrying its best chunk. The Search chips apply inside the scan, so a
     * narrow chip still gets a full top-k. Empty when the query is blank, no embedder is active or
     * nothing is indexed for it. It embeds the way chat does, so the embedder is released as soon as
     * the query has a vector and idles out through its own lifecycle; the answer model is not touched.
     */
    suspend fun semanticDocumentRanking(
        query: String,
        category: Category?,
        fileType: FileType?
    ): List<RankedChunk> = withContext(Dispatchers.IO) {
        val embedder = activeEmbedder()?.takeIf { hasVectorsFor(it.indexKey) }
            ?: return@withContext emptyList()
        semanticRankedChunks(query.trim(), embedder, category, fileType).distinctBy { it.documentId }
    }

    private suspend fun semanticRankedChunks(
        query: String,
        embedder: Embedder,
        category: Category? = null,
        fileType: FileType? = null
    ): List<RankedChunk> {
        if (query.isBlank()) return emptyList()
        val queryVector = queryVectors.get(embedder.indexKey, query) ?: run {
            // The embedder is freed as soon as the query has a vector, before the scan below and long
            // before the answer model needs the memory (DECISIONS 4.6), unless the budget holds both.
            val queryBytes = try {
                embedder.embedQuery(query)
            } finally {
                // Not cancellable: a query abandoned mid-embed must still free the model.
                withContext(NonCancellable) { embedder.onQueryEmbedded() }
            }
            VectorMath.unitLength(queryBytes, embedder.dimension)
                ?.also { queryVectors.put(embedder.indexKey, query, it) }
        } ?: return emptyList()
        val hits = scanVectors(queryVector, embedder.indexKey, category, fileType)
        if (hits.isEmpty()) return emptyList()
        val details = chunkDetails(hits.map(ScoredChunk::chunkId))
        return hits.mapNotNull { hit ->
            details[hit.chunkId]?.copy(score = hit.score.toDouble())
        }
    }

    /**
     * Scores every stored vector of [modelId] against [query] and keeps the best
     * [SEMANTIC_RESULT_LIMIT]. Memory is bounded: rows come in keyset batches small enough for one
     * cursor window, nothing but the id and the vector is read per row, the score is computed
     * from the blob's bytes without allocating, and the winners sit in a fixed-size heap. Chunk
     * text, document names and page numbers are fetched afterwards for the winners only.
     */
    private suspend fun scanVectors(
        query: FloatArray,
        modelId: String,
        category: Category? = null,
        fileType: FileType? = null
    ): List<ScoredChunk> {
        val bytesPerVector = query.size * Float.SIZE_BYTES
        // The Search chips, as SQL on the joined documents row. No chip adds nothing.
        val chipSql = (if (category != null) " AND d.category = ?" else "") + fileTypeSqlPredicate(fileType)
        val chipArgs = listOfNotNull(category?.name)
        val best = TopK(SEMANTIC_RESULT_LIMIT)
        var lastChunkId = Long.MIN_VALUE
        while (true) {
            currentCoroutineContext().ensureActive()
            var rows = 0
            dbHelper.readableDatabase.rawQuery(
                """
                SELECT v.chunk_id, v.vector_bytes
                FROM vector_meta v
                JOIN chunks c ON c.id = v.chunk_id
                JOIN documents d ON d.id = c.document_id
                WHERE v.model_id = ? AND v.chunk_id > ? AND d.deleted_at IS NULL$chipSql
                ORDER BY v.chunk_id
                LIMIT $SCAN_BATCH_VECTORS
                """.trimIndent(),
                (listOf(modelId, lastChunkId.toString()) + chipArgs).toTypedArray()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    rows++
                    lastChunkId = cursor.getLong(0)
                    val stored = cursor.getBlob(1)
                    if (stored == null || stored.size != bytesPerVector) continue
                    val score = VectorMath.dot(query, stored)
                    if (score >= MIN_SEMANTIC_SIMILARITY && score > best.threshold()) {
                        best.offer(lastChunkId, score)
                    }
                }
            }
            if (rows < SCAN_BATCH_VECTORS) break
        }
        return best.sortedDescending()
    }

    private fun chunkDetails(chunkIds: List<Long>): Map<Long, RankedChunk> {
        val placeholders = chunkIds.joinToString(",") { "?" }
        return dbHelper.readableDatabase.rawQuery(
            """
            SELECT c.id, c.document_id, d.display_name, c.page, c.text
            FROM chunks c
            JOIN documents d ON d.id = c.document_id
            WHERE c.id IN ($placeholders) AND d.deleted_at IS NULL
            """.trimIndent(),
            chunkIds.map(Long::toString).toTypedArray()
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    put(
                        cursor.getLong(0),
                        RankedChunk(
                            chunkId = cursor.getLong(0),
                            documentId = cursor.getLong(1),
                            documentName = cursor.getString(2).orEmpty(),
                            page = if (cursor.isNull(3)) null else cursor.getInt(3),
                            text = cursor.getString(4).orEmpty(),
                            score = 0.0
                        )
                    )
                }
            }
        }
    }

    private fun EntityRow.toFound(startTime: Long): AnswerOutcome.Found = AnswerOutcome.Found(
        value = value.ifEmpty { valueMasked.orEmpty() },
        valueMasked = valueMasked,
        label = label,
        documentId = documentId,
        documentName = documentName,
        page = page,
        confidence = confidence,
        latencyMs = elapsed(startTime)
    )

    private fun EntityRow.toDocumentFound(startTime: Long): AnswerOutcome.Found = AnswerOutcome.Found(
        value = documentName,
        label = "DOCUMENT",
        documentId = documentId,
        documentName = documentName,
        page = page,
        confidence = confidence,
        latencyMs = elapsed(startTime)
    )

    private fun QrRow.toDocumentFound(startTime: Long, label: String): AnswerOutcome.Found =
        AnswerOutcome.Found(
            value = documentName,
            label = parsedLabel?.takeIf(String::isNotBlank) ?: label,
            documentId = documentId,
            documentName = documentName,
            page = page,
            qrBoundsJson = boundsJson,
            confidence = 1.0,
            latencyMs = elapsed(startTime)
        )

    private fun ambiguous(rows: List<EntityRow>, startTime: Long): AnswerOutcome.Ambiguous =
        AnswerOutcome.Ambiguous(rows.map { it.toFound(startTime) }, elapsed(startTime))

    private fun notFound(startTime: Long): AnswerOutcome.NotFound =
        AnswerOutcome.NotFound(latencyMs = elapsed(startTime))

    private fun elapsed(startTime: Long): Long = System.currentTimeMillis() - startTime

    private data class EntityRow(
        val value: String,
        val valueMasked: String?,
        val label: String?,
        val confidence: Double,
        val documentId: Long,
        val documentName: String,
        val page: Int?
    )

    private data class QrRow(
        val rawValue: String,
        val parsedLabel: String?,
        val boundsJson: String?,
        val documentId: Long,
        val documentName: String,
        val page: Int?
    ) {
        /** Identical scanner rows point to the same physical code, not competing answers. */
        val logicalKey: List<Any?>
            get() = listOf(documentId, page, rawValue.trim(), boundsJson.orEmpty())
    }

    private companion object {
        const val KEYWORD_RESULT_LIMIT = 50
        const val SEMANTIC_RESULT_LIMIT = 50
        const val NANOS_PER_MILLI = 1_000_000L
        // 512 vectors of 768 float32 is 1.5 MiB, inside one 2 MiB cursor window.
        const val SCAN_BATCH_VECTORS = 512
        const val MAX_EXCERPT_LENGTH = 240
        const val MAX_CHUNKS_PER_DOCUMENT = 3
        const val KEYWORD_RESULT_CONFIDENCE = 0.0
        const val MIN_SEMANTIC_SIMILARITY = 0.50
        // A rank-50 result from either local retriever has RRF 1 / (60 + 50). The floor only
        // rejects an empty ranked list; source confidence remains independent from rank.
        const val KEYWORD_ONLY_RRF_FLOOR = 1.0 / 110.0
    }
}

/** Picks the chunks a chat answer may use from an already fused ranking. Pure, so it is unit-tested. */
internal object ChunkSelection {

    /**
     * Two rankers (keyword and vector) are fused. The best chunk's score is the sum of what each
     * ranker gives it, so one half of it is what the best chunk gets from one ranker on average.
     * A chunk found by only one ranker (the vector one) must reach that much: its single ranker
     * then rates it at least as high as the best chunk is rated by each of its two on average.
     * The share is derived from the number of rankers, not tuned. If the best chunk itself came
     * from one ranker, half of its score is under the rank floor and nothing is cut, which is
     * right: with a single ranker, rank is all there is to compare. For a best chunk at rank 1 in
     * both lists (2/61), a vector-only chunk survives only at rank 1 (1/61).
     */
    const val SEMANTIC_ONLY_SHARE_OF_TOP = 1.0 / 2.0

    /**
     * Walks [fused] best first and keeps a chunk when its score reaches [floor], its text is not
     * blank and its document has fewer than [maxPerDocument] chunks already kept; stops at [limit].
     * A blank chunk is dropped here because the prompt builder skips blank facts, which would shift
     * every citation number after it.
     *
     * When [keywordChunkIds] is given (the chunks the keyword search found), a chunk that only the
     * vector search found is also dropped unless its score is at least [SEMANTIC_ONLY_SHARE_OF_TOP] of
     * the best score. Every extra passage costs the phone about 0.2 s of reading per 10 tokens
     * (~47 tokens/s measured on a OnePlus Nord CE4, 2026-11-11), and the vector search always returns
     * its nearest chunks even when none of them is about the question. A chunk with a query word in
     * it is never dropped here, and the best chunk is always kept, so at least one passage remains.
     */
    fun select(
        fused: List<RankedChunk>,
        limit: Int,
        floor: Double,
        maxPerDocument: Int,
        keywordChunkIds: Set<Long>? = null
    ): List<RankedChunk> {
        if (limit <= 0 || maxPerDocument <= 0) return emptyList()
        val perDocument = HashMap<Long, Int>()
        val picked = ArrayList<RankedChunk>(minOf(limit, fused.size))
        val semanticOnlyMinimum = fused.firstOrNull { it.score >= floor && it.text.isNotBlank() }
            ?.let { it.score * SEMANTIC_ONLY_SHARE_OF_TOP }
        for (chunk in fused) {
            if (picked.size >= limit) break
            if (chunk.score < floor || chunk.text.isBlank()) continue
            if (keywordChunkIds != null && semanticOnlyMinimum != null &&
                chunk.chunkId !in keywordChunkIds && chunk.score < semanticOnlyMinimum
            ) continue
            val kept = perDocument[chunk.documentId] ?: 0
            if (kept >= maxPerDocument) continue
            perDocument[chunk.documentId] = kept + 1
            picked.add(chunk)
        }
        return picked
    }
}

/**
 * Converts natural-language input to an FTS3/4/5 prefix expression. Tokens are constrained to
 * lower-case letters/numbers/underscore before they enter MATCH syntax, so punctuation and the
 * upper-case FTS operators cannot be introduced by a user query. Question filler is removed when
 * there is at least one content word.
 */
internal object LocalKeywordFtsQuery {
    private val questionFiller = setOf(
        "a", "an", "and", "are", "did", "do", "for", "from", "how", "i", "in", "is", "it",
        "me", "my", "of", "on", "please", "the", "to", "was", "what", "when", "where", "which",
        "with", "you", "your", "kya", "hai", "mera", "meri", "mujhe", "ka", "ki", "ke",
        // Hinglish question words: as required search terms ("mein*", "kitni*") they made the strict
        // search find nothing, and each counted as much as "salary" or "september" (2026-11-22).
        "mere", "mein", "hain", "tha", "thi", "ko", "kitna", "kitni", "kitne", "kab", "kaun", "kaise",
        "kahan", "kaha", "batao", "btao", "dikhao", "hoga", "hogi",
        "\u092e\u0947\u0930\u093e", "\u092e\u0947\u0930\u0940", "\u092e\u0947\u0930\u0947", "\u092e\u0941\u091d\u0947",
        "\u0915\u094d\u092f\u093e", "\u0939\u0948", "\u0939\u0948\u0902", "\u0915\u093e", "\u0915\u0940", "\u0915\u0947",
        "\u092e\u0947\u0902", "\u0915\u094b", "\u0914\u0930", "\u092f\u0939", "\u0935\u0939", "\u0915\u0939\u093e\u0901",
        "\u0915\u094c\u0928", "\u0915\u094c\u0928\u0938\u093e", "\u092c\u0924\u093e\u0913", "\u0926\u093f\u0916\u093e\u0913",
        // The Devanagari forms of the Hinglish question words above (2026-11-24).
        "\u0915\u093f\u0924\u0928\u093e", "\u0915\u093f\u0924\u0928\u0940", "\u0915\u093f\u0924\u0928\u0947", "\u0915\u092c", "\u0915\u0948\u0938\u0947", "\u0915\u0939\u093e\u0902", "\u0925\u093e", "\u0925\u0940"
    ).mapTo(HashSet(), ::normalise)

    /**
     * Hinglish and Hindi words for things personal documents name in English. A question says
     * "kiraya" or "\u0915\u093f\u0930\u093e\u092f\u093e", the rent agreement says "rent"; keyword search alone never meets the
     * two (q30 of the made-up benchmark, 2026-11-24). Only document vocabulary belongs here.
     */
    private val englishFor: Map<String, List<String>> = mapOf(
        "kiraya" to listOf("rent"), "kiraaya" to listOf("rent"), "\u0915\u093f\u0930\u093e\u092f\u093e" to listOf("rent"),
        "bijli" to listOf("electricity"), "\u092c\u093f\u091c\u0932\u0940" to listOf("electricity"),
        "paani" to listOf("water"), "pani" to listOf("water"), "\u092a\u093e\u0928\u0940" to listOf("water"),
        "bima" to listOf("insurance"), "beema" to listOf("insurance"), "\u092c\u0940\u092e\u093e" to listOf("insurance"),
        "tankhwah" to listOf("salary"), "tankha" to listOf("salary"), "vetan" to listOf("salary"),
        "\u0924\u0928\u0916\u094d\u0935\u093e\u0939" to listOf("salary"), "\u0935\u0947\u0924\u0928" to listOf("salary"),
        "naam" to listOf("name"), "\u0928\u093e\u092e" to listOf("name"),
        "pita" to listOf("father"), "papa" to listOf("father"), "\u092a\u093f\u0924\u093e" to listOf("father"),
        "mata" to listOf("mother"), "mummy" to listOf("mother"), "\u092e\u093e\u0924\u093e" to listOf("mother"),
        "janam" to listOf("birth"), "janm" to listOf("birth"), "\u091c\u0928\u094d\u092e" to listOf("birth"),
        "khata" to listOf("account"), "\u0916\u093e\u0924\u093e" to listOf("account"),
        "byaj" to listOf("interest"), "\u092c\u094d\u092f\u093e\u091c" to listOf("interest"),
        "karz" to listOf("loan"), "karza" to listOf("loan"), "\u0915\u0930\u094d\u091c" to listOf("loan"), "\u090b\u0923" to listOf("loan"),
        "kisht" to listOf("emi", "instalment"), "kist" to listOf("emi", "instalment"),
        "\u0915\u093f\u0938\u094d\u0924" to listOf("emi", "instalment"),
        "gaadi" to listOf("vehicle", "car"), "gadi" to listOf("vehicle", "car"), "\u0917\u093e\u0921\u093c\u0940" to listOf("vehicle", "car"),
        "patni" to listOf("wife", "spouse"), "biwi" to listOf("wife", "spouse"), "\u092a\u0924\u094d\u0928\u0940" to listOf("wife", "spouse"),
        "pati" to listOf("husband", "spouse"), "\u092a\u0924\u093f" to listOf("husband", "spouse"),
        "dawai" to listOf("medicine"), "dawa" to listOf("medicine"), "\u0926\u0935\u093e" to listOf("medicine"),
        "aspatal" to listOf("hospital"), "\u0905\u0938\u094d\u092a\u0924\u093e\u0932" to listOf("hospital"),
        "pariksha" to listOf("examination", "exam"), "\u092a\u0930\u0940\u0915\u094d\u0937\u093e" to listOf("examination", "exam"),
        "ank" to listOf("marks"), "\u0905\u0902\u0915" to listOf("marks"),
        "naukri" to listOf("employment", "job"), "\u0928\u094c\u0915\u0930\u0940" to listOf("employment", "job"),
        "ghar" to listOf("house", "home"), "makaan" to listOf("house"), "\u092e\u0915\u093e\u0928" to listOf("house"),
        "jama" to listOf("deposit"), "\u091c\u092e\u093e" to listOf("deposit"),
        "bachat" to listOf("savings"), "\u092c\u091a\u0924" to listOf("savings"),
        "tarikh" to listOf("date"), "tareekh" to listOf("date"), "\u0924\u093e\u0930\u0940\u0916" to listOf("date")
    ).mapKeys { (word, _) -> normalise(word) }

    fun prepare(query: String): String? = terms(query).takeIf { it.isNotEmpty() }?.joinToString(" ")

    /** The prefix terms [prepare] joins, one FTS expression per content word. */
    // Android's FTS4 standard parser accepts adjacent terms as implicit AND. On its platform
    // build, OR combined with prefix terms fails to return Devanagari rows even when each
    // term matches independently; implicit AND preserves deterministic multilingual search.
    fun terms(query: String): List<String> = contentWords(query).map { "$it*" }

    /**
     * One list per content word: the word's own prefix term first, then the English words in
     * [englishFor]. Each list is searched term by term, never with OR (see [terms]).
     */
    fun termGroups(query: String): List<List<String>> =
        contentWords(query).map { word -> (listOf(word) + englishFor[word].orEmpty()).distinct().map { "$it*" } }

    /** [prepare] with every Hinglish or Hindi word swapped for its first English word; null when none is known. */
    fun translated(query: String): String? {
        val words = contentWords(query)
        if (words.none { it in englishFor }) return null
        return words.map { englishFor[it]?.first() ?: it }.distinct().joinToString(" ") { "$it*" }
    }

    private fun contentWords(query: String): List<String> {
        val tokens = normalise(query)
            .replace('\u0964', ' ')
            .trim()
            .split(Regex("[^\\p{L}\\p{M}\\p{N}_]+"))
            .map(String::trim)
            .filter(String::isNotEmpty)
            .take(MAX_TERMS)
        val contentTerms = tokens.filterNot { it in questionFiller }
        return (if (contentTerms.isNotEmpty()) contentTerms else tokens).distinct()
    }

    private fun normalise(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()

    /**
     * Ranks the per-term hit lists by how many terms each chunk matched, ties broken by the best
     * rank it reached in any list. Used when the strict all-terms search finds too little.
     */
    fun rankByTermCoverage(perTermHits: List<List<RankedChunk>>): List<RankedChunk> {
        data class Tally(val chunk: RankedChunk, var terms: Int, var bestRank: Int)
        val tallies = LinkedHashMap<Long, Tally>()
        perTermHits.forEach { hits ->
            hits.distinctBy { it.chunkId }.forEachIndexed { rank, chunk ->
                val tally = tallies.getOrPut(chunk.chunkId) { Tally(chunk, 0, rank) }
                tally.terms++
                if (rank < tally.bestRank) tally.bestRank = rank
            }
        }
        return tallies.values
            .sortedWith(compareByDescending<Tally> { it.terms }.thenBy { it.bestRank })
            .map { it.chunk }
    }

    private const val MAX_TERMS = 12
}

private fun String?.toEntityTypeOrNull(): EntityType? =
    EntityType.entries.firstOrNull { it.dbKey == this }
