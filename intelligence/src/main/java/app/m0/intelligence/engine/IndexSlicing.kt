package app.m0.intelligence.engine

/**
 * The pure parts of the background semantic index: how settled chunks are grouped into commits,
 * when a document counts as finished, and when a time-boxed slice stops. The database work lives
 * in [RetrievalPipeline.indexSlice]; keeping these rules free of Android makes them unit-testable.
 */

/**
 * A chunk the indexer is finished with: embedded ([vector] set, already unit length) or skipped
 * ([vector] null: blank text, an unusable vector, or an embedding error). A skipped chunk still
 * counts toward its document being finished, so one bad chunk cannot keep a document pending.
 */
internal class SettledChunk(val chunkId: Long, val documentId: Long, val vector: ByteArray?)

/** Groups settled chunks into commit batches. One batch is one SQLite transaction. */
internal class IndexCommitBuffer(private val batchSize: Int) {
    init {
        require(batchSize > 0) { "A commit batch needs at least one chunk." }
    }

    private val items = ArrayList<SettledChunk>(batchSize)

    /** Adds [chunk]. Returns the batch to commit once the buffer is full, otherwise an empty list. */
    fun add(chunk: SettledChunk): List<SettledChunk> {
        items += chunk
        return if (items.size >= batchSize) drain() else emptyList()
    }

    /** Everything still buffered: the last, short batch when a slice ends or is cancelled. */
    fun drain(): List<SettledChunk> {
        if (items.isEmpty()) return emptyList()
        return items.toList().also { items.clear() }
    }
}

/**
 * Says when a document is finished. It starts from how many chunks each document still lacked a
 * vector for when the slice began, and [settle] counts a committed batch against those. A
 * document is returned by the one batch that settles its last chunk, so its `pass_b_done_at` is
 * written in the same transaction as its last vector. A document it was not told about (one that
 * finished its first pass after the slice began) is never returned; the slice's closing sweep and
 * the next slice cover it.
 */
internal class DocumentCompletionTracker(pendingChunksByDocument: Map<Long, Int>) {
    private val remaining = HashMap(pendingChunksByDocument)

    /** Document ids that [batch] finishes, in the order they finished, each at most once. */
    fun settle(batch: List<SettledChunk>): List<Long> {
        val finished = LinkedHashSet<Long>()
        for (chunk in batch) {
            val left = remaining[chunk.documentId] ?: continue
            if (left <= 1) {
                remaining.remove(chunk.documentId)
                finished += chunk.documentId
            } else {
                remaining[chunk.documentId] = left - 1
            }
        }
        return finished.toList()
    }
}

/** The time box of one slice. */
internal class SliceBudget(private val budgetMs: Long, private val startedAtMs: Long) {
    /**
     * True once the budget is spent, or when [paused] (an answer started and the reader is waiting
     * on the same CPU and memory). A paused slice ends the way a spent budget does: not finished,
     * the next one resumes after the last committed chunk. Never before one chunk is settled, so
     * every slice makes progress even with a budget of zero.
     */
    fun shouldStop(settledSoFar: Int, nowMs: Long, paused: Boolean = false): Boolean =
        settledSoFar > 0 && (paused || nowMs - startedAtMs >= budgetMs)
}

/**
 * [IndexSliceRules.DEFAULT_SLICE_BUDGET_MS] for callers outside this module. The embedding worker
 * waits for a running answer before its slice, so it passes what is left of this as `budgetMs` to
 * [RetrievalPipeline.indexSlice] and the wait plus the slice still fit in the job limit.
 */
const val SEMANTIC_INDEX_SLICE_BUDGET_MS: Long = IndexSliceRules.DEFAULT_SLICE_BUDGET_MS

internal object IndexSliceRules {
    /**
     * Vectors committed per transaction. At the estimated (not measured) 3 to 7 chunks a second
     * this is a commit every 5 to 10 seconds, which is all the work a killed process can lose.
     */
    const val COMMIT_BATCH_CHUNKS = 32

    /** A slice stays under the ~10 minute limit of an expedited job (and of a plain job). */
    const val DEFAULT_SLICE_BUDGET_MS = 9L * 60L * 1000L

    /**
     * Another slice is queued only when the budget stopped this one with chunks left, and it
     * settled at least one: a slice that settled nothing would repeat itself forever.
     */
    fun needsAnotherSlice(finished: Boolean, settled: Int): Boolean = !finished && settled > 0

    fun chunksPerSecond(chunks: Int, elapsedMs: Long): Double =
        if (elapsedMs <= 0L) 0.0 else chunks * 1000.0 / elapsedMs

    /** The one log line per slice. Counts and times only, never any document text. */
    fun timingLine(embedded: Int, skipped: Int, elapsedMs: Long, finished: Boolean): String =
        "Index slice: embedded=$embedded skipped=$skipped ms=$elapsedMs " +
            "chunks_per_s=${"%.2f".format(java.util.Locale.ROOT, chunksPerSecond(embedded, elapsedMs))} " +
            "finished=$finished"
}
