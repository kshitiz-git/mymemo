package app.m0.intelligence.engine

import app.m0.intelligence.model.RankedChunk
import kotlin.math.exp

/** Folds a reranker's scores into the retrieval ranking. Pure, so it is unit-tested with made-up numbers. */
internal object PassageReranking {

    /**
     * How many of the best candidates go to the reranker. Each is one model pass on the phone, and
     * the fused ranking is good enough that a passage below the tenth is not worth the time.
     */
    const val CANDIDATES = 10

    /**
     * Returns [candidates] re-ordered, best first, each with a new score on a 0 to 2 scale:
     * its retrieval score as a share of the best retrieval score (0 to 1) plus the reranker's
     * relevance (the sigmoid of its logit, 0 to 1). Both halves are scale-free, so the margin and
     * cliff rules in [AdaptivePassages] work on the result the same way they do on fusion scores.
     *
     * The two are added, not replaced by the reranker alone, because a reranker can be wrong in
     * the way the retrievers are not: jina-reranker-v1-tiny-en is trained on English, and a Hindi
     * or Hinglish passage can get a low score for the wrong reason. A passage both sides like wins,
     * and one side alone cannot sink a passage the other rates best. Ties keep the retrieval order.
     * Scores that are not finite (a failed pass) leave the order unchanged.
     */
    fun blend(candidates: List<RankedChunk>, logits: FloatArray): List<RankedChunk> {
        require(logits.size == candidates.size) { "One score is needed per candidate." }
        if (candidates.isEmpty() || logits.any { !it.isFinite() }) return candidates
        val bestRetrieval = candidates.maxOf { it.score }
        return candidates
            .mapIndexed { index, chunk ->
                val retrieval = if (bestRetrieval > 0.0) chunk.score / bestRetrieval else 1.0
                chunk.copy(score = retrieval + sigmoid(logits[index]))
            }
            .sortedByDescending { it.score }
    }

    fun sigmoid(logit: Float): Double = 1.0 / (1.0 + exp(-logit.toDouble()))

    /**
     * True when retrieval already has a clear winner: the runner-up scores below [AdaptivePassages.CLIFF]
     * of the best. The winner then reaches the model whatever the reranker says, and the reranker
     * costs 1.6-3.5 s on the phone (measured 2026-11-22), so it is skipped. Close calls, where the order decides which passage the model sees, still go
     * to the reranker. Not-positive scores are not a clear winner (nothing to compare).
     */
    fun topClearlyLeads(candidates: List<RankedChunk>): Boolean {
        if (candidates.size < 2) return true
        val best = candidates[0].score
        return best > 0.0 && candidates[1].score < best * AdaptivePassages.CLIFF
    }

    /** The one log line for a retrieval: counts and time only, never the question or a passage. */
    /**
     * [scored] is false when the reranker gave no usable scores (failed, out of time): the time alone
     * once hid that a reranker had never worked (2026-11-11 to 2026-11-22).
     */
    fun logLine(candidates: Int, kept: Int, elapsedMs: Long, scored: Boolean = true): String =
        "rerank: candidates=$candidates kept=$kept ms=$elapsedMs scored=$scored"

    /** The line for a skipped rerank, so the phone log shows how often the shortcut fires. */
    fun skippedLine(candidates: Int): String = "rerank: skipped, clear leader candidates=$candidates"
}
