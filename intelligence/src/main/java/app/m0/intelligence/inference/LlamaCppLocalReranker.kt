package app.m0.intelligence.inference

import android.content.Context
import android.os.SystemClock
import app.m0.intelligence.device.RuntimeConfig
import app.m0.llama.runtime.LlamaCppEngine
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A cross-encoder reranker GGUF (llama.cpp pooling type RANK, one output score) run through the
 * app's own JNI boundary, in its own engine so it never touches the answer model's state or KV
 * cache. The file is found by [app.m0.models.LocalModelManager] in the models directory; this class
 * never fetches anything.
 *
 * The weights are loaded for one question and freed right after it: the answer model loads next and
 * the phone does not hold three models at once. A reranker is small (jina-reranker-v1-tiny-en is
 * 33 M parameters), so the reload comes from the page cache.
 */
/** The marker written next to a reranker GGUF this runtime cannot score with; see [LlamaCppLocalReranker]. */
fun incompatibleMarker(modelFile: File): File = File(modelFile.path + ".incompatible")

class LlamaCppLocalReranker(
    context: Context,
    private val modelFile: File,
    override val modelId: String,
    /** Read fresh on every load, like the other models: the thread count comes from it. */
    private val runtimeConfig: () -> RuntimeConfig,
    /**
     * Scoring stops once this much time has passed and the caller keeps its own order, so a model that
     * is too slow for this phone costs at most this long (plus one pair of passages) and never more.
     */
    private val budgetMs: Long = DEFAULT_BUDGET_MS
) : Reranker, Closeable {

    private val engine = LlamaCppEngine(context.applicationContext)
    private val mutex = Mutex()
    // Consecutive failed or out-of-time questions. A file that is not a usable reranker would
    // otherwise cost a failed load on every question; after MAX_FAILURES the reranker rests for
    // COOL_DOWN_MS, then gets another chance (a slow cold load no longer switches it off for good).
    private val gate = FailureGate(MAX_FAILURES, COOL_DOWN_MS, SystemClock::elapsedRealtime)

    override suspend fun score(query: String, passages: List<String>): FloatArray? {
        if (query.isBlank() || passages.isEmpty() || !gate.isOpen() || incompatibleMarker(modelFile).exists()) return null
        return withContext(Dispatchers.Default) {
            mutex.withLock {
                try {
                    // Out of time counts as a failure too: a model too slow for this phone would
                    // otherwise spend its whole budget on every question.
                    scoreLocked(query, passages).also { gate.record(success = it != null) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    gate.record(success = false)
                    // A file this runtime cannot score with will never work: remember that next to the
                    // file, so later app starts skip it instead of paying a load each time (a
                    // bge-reranker-v2-m3 GGUF failed this way on the phone, 2026-11-22).
                    if (failure.message?.contains(NOT_A_RERANKER) == true) {
                        runCatching { incompatibleMarker(modelFile).createNewFile() }
                    }
                    throw failure
                } finally {
                    engine.unload()
                }
            }
        }
    }

    private suspend fun scoreLocked(query: String, passages: List<String>): FloatArray? {
        val started = SystemClock.elapsedRealtime()
        val config = runtimeConfig()
        check(
            engine.load(
                modelFile,
                contextSize = INPUT_TOKENS,
                // A non-causal model needs the whole question and passage in one micro-batch; the
                // native layer cuts a longer pair to this.
                microBatchTokens = INPUT_TOKENS,
                threads = config.threads,
                embeddingMode = true,
                rankPooling = true
            )
        ) { "MyMemo could not load the selected local GGUF reranker model." }

        val scores = FloatArray(passages.size)
        var done = 0
        while (done < passages.size) {
            currentCoroutineContext().ensureActive()
            if (SystemClock.elapsedRealtime() - started > budgetMs) return null
            val end = minOf(done + PASSAGES_PER_CALL, passages.size)
            engine.rerank(query, passages.subList(done, end).map { it.take(MAX_PASSAGE_CHARACTERS) })
                .copyInto(scores, destinationOffset = done)
            done = end
        }
        return scores
    }

    override fun close() {
        engine.close()
    }

    private companion object {
        /** Not measured on a phone yet; the budget is what makes a wrong guess here cheap. */
        const val DEFAULT_BUDGET_MS = 2_000L

        /** One native call scores this many passages; the budget is checked between calls. */
        const val PASSAGES_PER_CALL = 2

        /** Longest question plus passage read in one pass; the native layer cuts anything longer. */
        const val INPUT_TOKENS = 512

        /** A chunk is at most ~400 characters; this only stops an unusually long one crossing JNI. */
        const val MAX_PASSAGE_CHARACTERS = 2_000

        const val MAX_FAILURES = 2

        /** Part of the native error for a GGUF that is not a single-score (RANK pooling) reranker. */
        const val NOT_A_RERANKER = "not a single-score reranker"

        /** Long enough that a slow phone does not pay the budget on every question. */
        const val COOL_DOWN_MS = 10 * 60 * 1000L
    }
}
