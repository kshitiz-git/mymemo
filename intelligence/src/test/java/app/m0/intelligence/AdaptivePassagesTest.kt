package app.m0.intelligence

import app.m0.intelligence.engine.AdaptivePassages
import app.m0.intelligence.engine.ChunkSelection
import app.m0.intelligence.engine.ExactTerms
import app.m0.intelligence.fusion.ReciprocalRankFusion
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdaptivePassagesTest {

    private fun chunk(id: Long, score: Double, text: String = "passage $id", documentId: Long = id) =
        RankedChunk(chunkId = id, documentId = documentId, documentName = "file$documentId.txt", page = null, text = text, score = score)

    private fun scored(vararg scores: Double) = scores.mapIndexed { index, score -> chunk(index + 1L, score) }

    private fun ids(chunks: List<RankedChunk>) = chunks.map { it.chunkId }

    private fun rrf(vararg ranks: Int) = ranks.sumOf { 1.0 / (60 + it) }

    // ---- the count follows the scores ----

    @Test
    fun `a dominant top passage still brings the next two along, then the margin ends the list`() {
        val picked = AdaptivePassages.select(scored(1.0, 0.5, 0.48, 0.45, 0.4, 0.3), cap = 6)

        assertEquals(listOf(1L, 2L, 3L), ids(picked))
    }

    @Test
    fun `the best three go, then a cliff ends the list`() {
        val picked = AdaptivePassages.select(scored(1.0, 0.8, 0.4, 0.38, 0.35, 0.3), cap = 6)

        assertEquals(listOf(1L, 2L, 3L), ids(picked))
    }

    @Test
    fun `flat scores keep every passage up to the cap`() {
        val flat = scored(1.0, 0.98, 0.97, 0.95, 0.93, 0.92, 0.9, 0.89)

        assertEquals(6, AdaptivePassages.select(flat, cap = 6).size)
        assertEquals(3, AdaptivePassages.select(flat, cap = 3).size)
        assertEquals(8, AdaptivePassages.select(flat, cap = 10).size)
    }

    @Test
    fun `a slow slope stops once a passage is under the margin of the best`() {
        // Each step is 0.9 of the one before (no cliff); the sixth is 0.59 of the best.
        val slope = scored(1.0, 0.9, 0.81, 0.729, 0.656, 0.59)

        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), ids(AdaptivePassages.select(slope, cap = 6)))
    }

    @Test
    fun `there is always one passage when there is any candidate, and up to three when there are three`() {
        assertEquals(listOf(1L), ids(AdaptivePassages.select(scored(0.0001), cap = 6)))
        assertEquals(listOf(1L), ids(AdaptivePassages.select(scored(0.01, 0.0001), cap = 1)))
        assertEquals(listOf(1L, 2L, 3L), ids(AdaptivePassages.select(scored(0.02, 0.001, 0.0001), cap = 6)))
        assertEquals(listOf(1L, 2L), ids(AdaptivePassages.select(scored(0.02, 0.001, 0.0001), cap = 2)))
    }

    @Test
    fun `no candidate or no room gives nothing`() {
        assertTrue(AdaptivePassages.select(emptyList(), cap = 6).isEmpty())
        assertTrue(AdaptivePassages.select(scored(1.0), cap = 0).isEmpty())
    }

    @Test
    fun `scores that are not positive are treated as flat`() {
        assertEquals(3, AdaptivePassages.select(scored(0.0, 0.0, 0.0, 0.0), cap = 3).size)
    }

    // ---- keyword hits that contain the question's words ----

    @Test
    fun `an exact-term keyword hit is kept after the list has ended`() {
        val picked = AdaptivePassages.select(
            scored(1.0, 0.3, 0.25, 0.2, 0.1),
            cap = 6,
            exactTermIds = setOf(2L, 4L)
        )

        // The best three always go; the fourth, a keyword hit with every question word, follows.
        assertEquals(listOf(1L, 2L, 3L, 4L), ids(picked))
    }

    @Test
    fun `exact-term hits never push past the cap`() {
        val picked = AdaptivePassages.select(
            scored(1.0, 0.3, 0.25, 0.2, 0.1),
            cap = 2,
            exactTermIds = setOf(2L, 3L, 4L, 5L)
        )

        assertEquals(listOf(1L, 2L), ids(picked))
    }

    // ---- exact-term detection ----

    @Test
    fun `a chunk with every question word at the start of a word is an exact-term hit`() {
        val chunks = listOf(
            chunk(1, 1.0, "Monthly rent is 20000, paid on the 5th"),
            chunk(2, 1.0, "The current balance is 500"),
            chunk(3, 1.0, "Rental agreement signed in June"),
            chunk(4, 1.0, "Paid by cheque")
        )

        // "rent*" matches rent and rental, not the "rent" inside "current"; "paid*" must be there too.
        assertEquals(setOf(1L), ExactTerms.containingAll(chunks, listOf("rent*", "paid*")))
        assertEquals(setOf(1L, 3L), ExactTerms.containingAll(chunks, listOf("rent*")))
    }

    @Test
    fun `question words are matched in Devanagari and ignoring case`() {
        val chunks = listOf(
            chunk(1, 1.0, "मेरा किराया बीस हज़ार है"),
            chunk(2, 1.0, "RENT receipt for March")
        )

        assertEquals(setOf(1L), ExactTerms.containingAll(chunks, listOf("किराया*")))
        assertEquals(setOf(2L), ExactTerms.containingAll(chunks, listOf("rent*")))
    }

    @Test
    fun `no usable word means no exact-term hit`() {
        val chunks = listOf(chunk(1, 1.0, "anything at all"))

        assertTrue(ExactTerms.containingAll(chunks, emptyList()).isEmpty())
        assertTrue(ExactTerms.containingAll(chunks, listOf("s*")).isEmpty())
    }

    // ---- how many passages the fixtures keep before and after ----

    private fun passagesFor(
        keyword: List<RankedChunk>,
        vector: List<RankedChunk>,
        exactTerm: Set<Long> = emptySet(),
        cap: Int = 6
    ): Pair<Int, Int> {
        val fused = ReciprocalRankFusion.fuse(keyword, vector)
        val selected = ChunkSelection.select(
            fused, limit = cap, floor = 1.0 / 110.0, maxPerDocument = 3,
            keywordChunkIds = keyword.mapTo(HashSet()) { it.chunkId }
        )
        return selected.size to AdaptivePassages.select(selected, cap, exactTerm).size
    }

    @Test
    fun `fixture - best chunk found by both rankers and six weaker keyword hits keeps three`() {
        val keyword = (1L..6L).map { chunk(it, 0.0) }
        val vector = listOf(keyword[0]) + (7L..12L).map { chunk(it, 0.0) }

        assertEquals(6 to 3, passagesFor(keyword, vector))
    }

    @Test
    fun `fixture - two chunks found by both rankers keep three`() {
        val keyword = (1L..6L).map { chunk(it, 0.0) }
        val vector = listOf(keyword[0], keyword[1]) + (7L..12L).map { chunk(it, 0.0) }

        assertEquals(6 to 3, passagesFor(keyword, vector))
    }

    @Test
    fun `fixture - keyword hits only, no vectors, stay at six`() {
        val keyword = (1L..6L).map { chunk(it, 0.0) }

        assertEquals(6 to 6, passagesFor(keyword, emptyList()))
    }

    @Test
    fun `fixture - the same six keyword hits all containing the question words stay at six`() {
        val keyword = (1L..6L).map { chunk(it, 0.0) }
        val vector = listOf(keyword[0]) + (7L..12L).map { chunk(it, 0.0) }

        assertEquals(6 to 6, passagesFor(keyword, vector, exactTerm = keyword.map { it.chunkId }.toSet()))
    }

    @Test
    fun `fixture - rank fusion scores of the dominant case are what the margin is built for`() {
        // 2/61 for a chunk at rank 1 in both lists; 1/61 is the best a chunk in one list can get.
        assertTrue(rrf(1) < AdaptivePassages.RELATIVE_MARGIN * rrf(1, 1))
    }
}
