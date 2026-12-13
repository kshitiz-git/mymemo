package app.m0.intelligence

import app.m0.intelligence.engine.ChunkSelection
import app.m0.intelligence.fusion.ReciprocalRankFusion
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChunkSelectionTest {

    private fun chunk(id: Long, documentId: Long, score: Double, text: String = "passage $id") =
        RankedChunk(chunkId = id, documentId = documentId, documentName = "file$documentId.txt", page = null, text = text, score = score)

    private val floor = 1.0 / 110.0

    @Test
    fun `keeps at most three chunks of one document and fills the rest from other documents`() {
        val fused = listOf(
            chunk(1, 10, 0.9), chunk(2, 10, 0.8), chunk(3, 10, 0.7), chunk(4, 10, 0.6),
            chunk(5, 20, 0.5), chunk(6, 30, 0.4)
        )

        val picked = ChunkSelection.select(fused, limit = 6, floor = floor, maxPerDocument = 3)

        assertEquals(listOf(1L, 2L, 3L, 5L, 6L), picked.map { it.chunkId })
    }

    @Test
    fun `stops at the limit and keeps best first order`() {
        val fused = (1L..10L).map { chunk(it, documentId = it, score = 1.0 / (60 + it)) }

        val picked = ChunkSelection.select(fused, limit = 4, floor = floor, maxPerDocument = 3)

        assertEquals(listOf(1L, 2L, 3L, 4L), picked.map { it.chunkId })
    }

    @Test
    fun `drops chunks under the score floor and blank chunks`() {
        val fused = listOf(
            chunk(1, 10, 0.5),
            chunk(2, 20, 0.4, text = "   "),
            chunk(3, 30, floor / 2)
        )

        val picked = ChunkSelection.select(fused, limit = 6, floor = floor, maxPerDocument = 3)

        assertEquals(listOf(1L), picked.map { it.chunkId })
    }

    @Test
    fun `zero limit or zero per document gives nothing`() {
        val fused = listOf(chunk(1, 10, 0.5))

        assertTrue(ChunkSelection.select(fused, limit = 0, floor = floor, maxPerDocument = 3).isEmpty())
        assertTrue(ChunkSelection.select(fused, limit = 6, floor = floor, maxPerDocument = 0).isEmpty())
    }

    @Test
    fun `an answer spread over two files keeps a chunk from each after fusion`() {
        // The acceptance case: file A is the strongest keyword hit, file B shows up in both legs.
        val a1 = chunk(1, 10, 0.0, "Rent is 20000 per month")
        val a2 = chunk(2, 10, 0.0, "Rent is due on the 5th")
        val b1 = chunk(3, 20, 0.0, "Deposit of 40000 was paid")
        val fused = ReciprocalRankFusion.fuse(listOf(a1, a2, b1), listOf(b1, a1))

        val picked = ChunkSelection.select(fused, limit = 6, floor = floor, maxPerDocument = 3)

        assertEquals(setOf(10L, 20L), picked.map { it.documentId }.toSet())
        assertEquals(3, picked.size)
    }

    // ---- relevance cutoff for chunks only the vector search found ----

    private fun rrf(vararg ranks: Int) = ranks.sumOf { 1.0 / (60 + it) }

    @Test
    fun `chunks only the vector search found are dropped when the best chunk is in both rankings`() {
        // a is first in both lists (2/61); b and c have the query words but rank low; d, e and f are
        // the nearest vectors with no query word in them.
        val a = chunk(1, 10, 0.0, "a")
        val b = chunk(2, 20, 0.0, "b")
        val c = chunk(3, 30, 0.0, "c")
        val d = chunk(4, 40, 0.0, "d")
        val e = chunk(5, 50, 0.0, "e")
        val f = chunk(6, 60, 0.0, "f")
        val keyword = listOf(a, b, c)
        val fused = ReciprocalRankFusion.fuse(keyword, listOf(a, d, e, f))

        val picked = ChunkSelection.select(
            fused, limit = 6, floor = floor, maxPerDocument = 3,
            keywordChunkIds = keyword.map { it.chunkId }.toSet()
        )

        assertEquals(listOf(1L, 2L, 3L), picked.map { it.chunkId })
    }

    @Test
    fun `a keyword chunk is kept however low it ranks`() {
        val fused = listOf(chunk(1, 10, rrf(1, 1)), chunk(2, 20, rrf(50)))

        val picked = ChunkSelection.select(fused, 6, floor, 3, keywordChunkIds = setOf(1L, 2L))

        assertEquals(listOf(1L, 2L), picked.map { it.chunkId })
    }

    @Test
    fun `a vector-only chunk that reaches half of the best score is kept, a hair under is dropped`() {
        val top = rrf(1, 1)
        val fused = listOf(
            chunk(1, 10, top),
            chunk(2, 20, top / 2),
            chunk(3, 30, top / 2 - 1e-9)
        )

        val picked = ChunkSelection.select(fused, 6, floor, 3, keywordChunkIds = setOf(1L))

        assertEquals(listOf(1L, 2L), picked.map { it.chunkId })
    }

    @Test
    fun `nothing is cut when the best chunk came from one ranking only`() {
        // Best = rank 1 of one list = 1/61, half of it is under the rank-50 floor, so nothing falls out.
        val fused = (1..50).map { chunk(it.toLong(), documentId = it.toLong(), score = rrf(it)) }

        val picked = ChunkSelection.select(fused, limit = 50, floor = floor, maxPerDocument = 3, keywordChunkIds = emptySet())

        assertEquals(50, picked.size)
    }

    @Test
    fun `at least one passage remains when no chunk has a query word`() {
        val fused = listOf(chunk(1, 10, rrf(1)), chunk(2, 20, rrf(2)))

        val picked = ChunkSelection.select(fused, 6, floor, 3, keywordChunkIds = emptySet())

        assertTrue(picked.isNotEmpty())
        assertEquals(1L, picked.first().chunkId)
    }

    @Test
    fun `without keyword ids nothing is cut by relevance`() {
        val fused = listOf(chunk(1, 10, rrf(1, 1)), chunk(2, 20, rrf(30)))

        val picked = ChunkSelection.select(fused, 6, floor, 3)

        assertEquals(listOf(1L, 2L), picked.map { it.chunkId })
    }

    @Test
    fun `a blank best chunk does not set the cutoff`() {
        val fused = listOf(chunk(1, 10, rrf(1, 1), text = "  "), chunk(2, 20, rrf(30)))

        val picked = ChunkSelection.select(fused, 6, floor, 3, keywordChunkIds = setOf(1L))

        assertEquals(listOf(2L), picked.map { it.chunkId })
    }
}
