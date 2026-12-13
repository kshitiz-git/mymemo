package app.m0.intelligence.engine

import android.database.sqlite.SQLiteDatabase
import app.m0.core.data.repository.ImportStatusNotifier
import app.m0.intelligence.engine.RetrievalPipeline.SemanticIndexResult
import app.m0.intelligence.inference.Embedder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The database side of one time-boxed slice of the semantic index (see
 * [RetrievalPipeline.indexSlice]). It never holds two slices at once; the caller owns that lock.
 * Only counts, ids and timings are logged, never document text.
 */
internal class SemanticIndexer(private val database: SQLiteDatabase) {

    private class PendingChunk(val id: Long, val documentId: Long, val text: String, val title: String?)

    suspend fun runSlice(
        embedder: Embedder,
        afterChunkId: Long,
        budgetMs: Long,
        shouldPause: () -> Boolean = { false },
        onProgress: suspend (done: Int, total: Int) -> Unit
    ): SemanticIndexResult {
        val indexKey = embedder.indexKey
        val startedAtMs = nowMs()
        val budget = SliceBudget(budgetMs, startedAtMs)
        val buffer = IndexCommitBuffer(IndexSliceRules.COMMIT_BATCH_CHUNKS)
        var tracker = DocumentCompletionTracker(emptyMap())
        var totalChunks = 0
        var alreadyDone = 0
        var settled = 0
        var embedded = 0
        var skipped = 0
        var committedUpTo = afterChunkId
        var finished = false

        /** Writes one batch in a single transaction, with the stamps of the documents it finishes. */
        suspend fun commit(batch: List<SettledChunk>) {
            if (batch.isEmpty()) return
            writeBatch(indexKey, batch, tracker)
            committedUpTo = batch.last().chunkId
            val written = batch.count { it.vector != null }
            embedded += written
            skipped += batch.size - written
            ImportStatusNotifier.notifyChanged()
            onProgress((alreadyDone + embedded + skipped).coerceAtMost(totalChunks), totalChunks)
        }

        try {
            // Vectors this model wrote under an older text format can never be compared with
            // today's query vectors; drop them so the loop below rewrites every chunk.
            if (indexKey != embedder.modelId) {
                database.delete("vector_meta", "model_id = ?", arrayOf(embedder.modelId))
            }
            // A document with no text, or whose vectors are all stored already (a run that was
            // killed before its stamp), has nothing to embed and is finished now.
            stampDocumentsWithNothingToEmbed(indexKey, afterChunkId)

            val pending = pendingChunksByDocument(indexKey, afterChunkId)
            val pendingTotal = pending.values.sum()
            totalChunks = embeddableChunkCount()
            alreadyDone = (totalChunks - pendingTotal).coerceAtLeast(0)
            tracker = DocumentCompletionTracker(pending)
            // Tells the caller there is work, so a slice with nothing to do never shows progress.
            if (pendingTotal > 0) onProgress(alreadyDone.coerceAtMost(totalChunks), totalChunks)

            // Chunks are read a batch at a time, so a first index of ~50,000 chunks never holds all
            // their text in memory, and the cursor is closed before embedding starts. The keyset
            // (c.id > fetchAfter) also keeps a chunk that fails to embed from being fetched again.
            var fetchAfter = afterChunkId
            var stoppedEarly = false
            while (!stoppedEarly) {
                val batch = loadPendingChunks(indexKey, fetchAfter)
                if (batch.isEmpty()) {
                    finished = true
                    break
                }
                fetchAfter = batch.last().id
                for (chunk in batch) {
                    // The time box, or a running answer: both end the slice with chunks left, so the
                    // caller queues the next one after the last committed chunk and nothing is lost.
                    if (budget.shouldStop(settled, nowMs(), paused = shouldPause())) {
                        stoppedEarly = true
                        break
                    }
                    val vector = embedChunk(embedder, chunk)
                    settled++
                    commit(buffer.add(SettledChunk(chunk.id, chunk.documentId, vector)))
                }
            }
            commit(buffer.drain())

            if (finished) {
                // Every chunk up to fetchAfter has been tried. A document whose only missing
                // vectors are chunks that cannot be embedded is finished; one with chunks past
                // fetchAfter (it finished its first pass during the slice) stays pending for the
                // next slice instead of being stamped without its vectors.
                stampDocumentsWithNothingToEmbed(indexKey, fetchAfter)
            }
            if (embedded > 0) {
                // The model evidently works, so an earlier "model unavailable" note is stale.
                database.delete("import_failures", "stage = ?", arrayOf(PASS_B_MODEL_UNAVAILABLE_STAGE))
            }
            ImportStatusNotifier.notifyChanged()
            return SemanticIndexResult.Indexed(
                embedded = embedded,
                skipped = skipped,
                elapsedMs = nowMs() - startedAtMs,
                lastChunkId = committedUpTo,
                finished = finished
            )
        } catch (cancelled: CancellationException) {
            // The worker was stopped (cancelled, the dataSync limit, the process being reclaimed):
            // keep the vectors already embedded in memory, then let the cancellation through.
            withContext(NonCancellable) { runCatching { commit(buffer.drain()) } }
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.e(TAG, "Semantic index slice failed: ${failure.javaClass.simpleName}", failure)
            ImportStatusNotifier.notifyChanged()
            return SemanticIndexResult.Failed(
                embedded = embedded,
                lastChunkId = committedUpTo,
                reason = failure.message ?: "The local embedding index could not be rebuilt."
            )
        } finally {
            android.util.Log.i(
                TAG,
                IndexSliceRules.timingLine(embedded, skipped, nowMs() - startedAtMs, finished)
            )
        }
    }

    /** Embeds one chunk; null when it is blank, fails to embed, or gives an unusable vector. */
    private suspend fun embedChunk(embedder: Embedder, chunk: PendingChunk): ByteArray? {
        if (chunk.text.isBlank()) return null
        val vector = try {
            embedder.embedDocument(chunk.title, chunk.text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to embed chunk ${chunk.id}: ${e.javaClass.simpleName}")
            return null
        }
        // Stored at unit length so search is a dot product (see VectorMath). This is the single
        // write path, so no stored vector depends on the embedder normalising.
        return VectorMath.unitLengthBytes(vector, embedder.dimension).also {
            if (it == null) android.util.Log.w(TAG, "Unusable vector for chunk ${chunk.id}")
        }
    }

    private fun writeBatch(indexKey: String, batch: List<SettledChunk>, tracker: DocumentCompletionTracker) {
        database.beginTransaction()
        try {
            // execute() throws on a failed write (a full disk, a chunk deleted mid-slice), so the
            // transaction rolls back and no document is stamped without its vectors.
            database.compileStatement(INSERT_VECTOR_SQL).use { insert ->
                for (chunk in batch) {
                    val vector = chunk.vector ?: continue
                    insert.bindLong(1, chunk.chunkId)
                    insert.bindString(2, indexKey)
                    insert.bindBlob(3, vector)
                    insert.execute()
                }
            }
            val stamp = stampValues(System.currentTimeMillis())
            for (documentId in tracker.settle(batch)) {
                database.update("documents", stamp, "id = ?", arrayOf(documentId.toString()))
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun stampValues(now: Long) = android.content.ContentValues().apply { put("pass_b_done_at", now) }

    /**
     * Stamps every first-pass-done document that has no chunk after [afterChunkId] still missing a
     * vector for [indexKey]. Chunks up to the cursor that have no vector were tried and skipped
     * this run, so they do not keep a document pending; that is what ends the "unindexed" state
     * and stops the app's own change notice from queueing the same slice again.
     */
    private fun stampDocumentsWithNothingToEmbed(indexKey: String, afterChunkId: Long) {
        database.execSQL(
            """
            UPDATE documents SET pass_b_done_at = ?
            WHERE pass_a_done_at IS NOT NULL AND deleted_at IS NULL AND pass_b_done_at IS NULL
              AND NOT EXISTS (
                  SELECT 1 FROM chunks c
                  WHERE c.document_id = documents.id
                    AND c.id > ?
                    AND NOT EXISTS (SELECT 1 FROM vector_meta v WHERE v.chunk_id = c.id AND v.model_id = ?)
              )
            """.trimIndent(),
            arrayOf<Any>(System.currentTimeMillis(), afterChunkId, indexKey)
        )
    }

    private fun embeddableChunkCount(): Int = database.rawQuery(
        """
        SELECT COUNT(*) FROM chunks c
        JOIN documents d ON d.id = c.document_id
        WHERE d.deleted_at IS NULL AND d.pass_a_done_at IS NOT NULL
        """.trimIndent(),
        null
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Per document, how many chunks after [afterChunkId] still have no vector for [indexKey]. */
    private fun pendingChunksByDocument(indexKey: String, afterChunkId: Long): Map<Long, Int> = database.rawQuery(
        """
        SELECT c.document_id, COUNT(*)
        FROM chunks c
        JOIN documents d ON d.id = c.document_id
        WHERE d.deleted_at IS NULL AND d.pass_a_done_at IS NOT NULL
          AND c.id > ?
          AND NOT EXISTS (SELECT 1 FROM vector_meta v WHERE v.chunk_id = c.id AND v.model_id = ?)
        GROUP BY c.document_id
        """.trimIndent(),
        arrayOf(afterChunkId.toString(), indexKey)
    ).use { cursor ->
        buildMap { while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getInt(1)) }
    }

    private fun loadPendingChunks(indexKey: String, afterChunkId: Long): List<PendingChunk> = database.rawQuery(
        """
        SELECT c.id, c.document_id, c.text, d.display_name
        FROM chunks c
        JOIN documents d ON d.id = c.document_id
        WHERE d.deleted_at IS NULL AND d.pass_a_done_at IS NOT NULL
          AND c.id > ?
          AND NOT EXISTS (
              SELECT 1 FROM vector_meta v WHERE v.chunk_id = c.id AND v.model_id = ?
          )
        ORDER BY c.id ASC
        LIMIT $LOAD_BATCH_CHUNKS
        """.trimIndent(),
        arrayOf(afterChunkId.toString(), indexKey)
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(PendingChunk(cursor.getLong(0), cursor.getLong(1), cursor.getString(2).orEmpty().trim(), cursor.getString(3)))
            }
        }
    }

    /** Monotonic, so a wall-clock change cannot stretch or end a slice early. */
    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    private companion object {
        const val TAG = "SemanticIndexer"
        const val LOAD_BATCH_CHUNKS = 256
        const val PASS_B_MODEL_UNAVAILABLE_STAGE = "pass_b_model_unavailable"
        const val INSERT_VECTOR_SQL = "INSERT OR REPLACE INTO vector_meta (chunk_id, model_id, vector_bytes) VALUES (?, ?, ?)"
    }
}
