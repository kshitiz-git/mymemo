package app.m0.intelligence

import app.m0.intelligence.engine.AdaptivePassages
import app.m0.intelligence.engine.PassageReranking
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PassageRerankingTest {

    private fun chunk(id: Long, score: Double) =
        RankedChunk(chunkId = id, documentId = id, documentName = "file$id.txt", page = null, text = "passage $id", score = score)

    private fun ids(chunks: List<RankedChunk>) = chunks.map { it.chunkId }

    @Test
    fun `a passage the reranker likes moves ahead of one only retrieval liked`() {
        // Retrieval puts 1 first, but the reranker is sure about 3 and doubtful about 1.
        val candidates = listOf(chunk(1, 0.032), chunk(2, 0.030), chunk(3, 0.028))

        val blended = PassageReranking.blend(candidates, floatArrayOf(-3f, -1f, 4f))

        assertEquals(listOf(3L, 2L, 1L), ids(blended))
    }

    @Test
    fun `scores are on a zero to two scale whatever the retrieval scores were`() {
        val blended = PassageReranking.blend(listOf(chunk(1, 0.5), chunk(2, 0.25)), floatArrayOf(10f, -10f))

        assertEquals(2.0, blended[0].score, 1e-3)
        assertEquals(0.5, blended[1].score, 1e-3)
    }

    @Test
    fun `equal reranker scores keep the retrieval order`() {
        val blended = PassageReranking.blend(listOf(chunk(1, 0.03), chunk(2, 0.03), chunk(3, 0.02)), floatArrayOf(0f, 0f, 0f))

        assertEquals(listOf(1L, 2L, 3L), ids(blended))
    }

    @Test
    fun `scores that are not finite leave the order unchanged`() {
        val candidates = listOf(chunk(1, 0.03), chunk(2, 0.02))

        assertEquals(candidates, PassageReranking.blend(candidates, floatArrayOf(Float.NaN, 3f)))
        assertEquals(candidates, PassageReranking.blend(candidates, floatArrayOf(1f, Float.POSITIVE_INFINITY)))
    }

    @Test
    fun `zero retrieval scores fall back to the reranker alone`() {
        val blended = PassageReranking.blend(listOf(chunk(1, 0.0), chunk(2, 0.0)), floatArrayOf(-2f, 2f))

        assertEquals(listOf(2L, 1L), ids(blended))
    }

    @Test
    fun `no candidate gives nothing and a count mismatch is refused`() {
        assertTrue(PassageReranking.blend(emptyList(), floatArrayOf()).isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            PassageReranking.blend(listOf(chunk(1, 0.03)), floatArrayOf(1f, 2f))
        }
    }

    // ---- what the adaptive cut keeps after reranking ----

    private fun candidatesOfTen() = (1L..10L).map { chunk(it, 1.0 / (60 + it)) }

    @Test
    fun `one clear winner from the reranker goes first`() {
        // Ten candidates in retrieval order; the reranker is sure of only the fourth.
        val logits = FloatArray(10) { if (it == 3) 5f else -5f }

        val kept = AdaptivePassages.select(PassageReranking.blend(candidatesOfTen(), logits), cap = 6)

        // The reranker's pick leads; the next two by retrieval order follow (AdaptivePassages.MIN_KEPT).
        assertEquals(listOf(4L, 1L, 2L), ids(kept))
    }

    @Test
    fun `a reranker that likes everything equally keeps the cap`() {
        val kept = AdaptivePassages.select(PassageReranking.blend(candidatesOfTen(), FloatArray(10) { 2f }), cap = 6)

        assertEquals(6, kept.size)
    }

    @Test
    fun `a reranker that dislikes everything still leaves one passage`() {
        val kept = AdaptivePassages.select(PassageReranking.blend(candidatesOfTen(), FloatArray(10) { -9f }), cap = 6)

        assertTrue(kept.isNotEmpty())
    }

    @Test
    fun `the log line carries counts and time only`() {
        assertEquals("rerank: candidates=10 kept=2 ms=143 scored=true", PassageReranking.logLine(10, 2, 143))
        assertEquals("rerank: candidates=6 kept=6 ms=1713 scored=false", PassageReranking.logLine(6, 6, 1713, scored = false))
    }

    @Test
    fun `a clear leader skips the rerank, a close call does not`() {
        // Found by both rankers (2/61) against found by one (1/61): the runner-up is half the best.
        assertTrue(PassageReranking.topClearlyLeads(listOf(chunk(1, 2.0 / 61), chunk(2, 1.0 / 61), chunk(3, 1.0 / 62))))
        // The runner-up is 90% of the best: the order decides what the model reads, so rerank.
        assertEquals(false, PassageReranking.topClearlyLeads(listOf(chunk(1, 0.030), chunk(2, 0.027))))
        // Exactly at the cliff is not below it: rerank.
        assertEquals(false, PassageReranking.topClearlyLeads(listOf(chunk(1, 1.0), chunk(2, AdaptivePassages.CLIFF))))
        // Nothing to compare: flat zero scores are not a clear leader.
        assertEquals(false, PassageReranking.topClearlyLeads(listOf(chunk(1, 0.0), chunk(2, 0.0))))
        assertTrue(PassageReranking.topClearlyLeads(listOf(chunk(1, 1.0))))
    }

    @Test
    fun `the skipped line carries the count only`() {
        assertEquals("rerank: skipped, clear leader candidates=6", PassageReranking.skippedLine(6))
    }
}
