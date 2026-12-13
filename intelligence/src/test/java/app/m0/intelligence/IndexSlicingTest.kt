package app.m0.intelligence

import app.m0.intelligence.engine.DocumentCompletionTracker
import app.m0.intelligence.engine.IndexCommitBuffer
import app.m0.intelligence.engine.IndexSliceRules
import app.m0.intelligence.engine.SettledChunk
import app.m0.intelligence.engine.SliceBudget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class IndexSlicingTest {

    private fun chunk(id: Long, documentId: Long, embedded: Boolean = true) =
        SettledChunk(id, documentId, if (embedded) byteArrayOf(1, 2, 3) else null)

    // --- batch grouping -------------------------------------------------------------------

    @Test
    fun `the buffer hands out a batch only when it is full`() {
        val buffer = IndexCommitBuffer(batchSize = 3)

        assertTrue(buffer.add(chunk(1, 10)).isEmpty())
        assertTrue(buffer.add(chunk(2, 10)).isEmpty())
        val batch = buffer.add(chunk(3, 10))

        assertEquals(listOf(1L, 2L, 3L), batch.map { it.chunkId })
        assertTrue(buffer.drain().isEmpty(), "a full batch leaves the buffer empty")
    }

    @Test
    fun `chunks are grouped into full batches in order and the rest is drained`() {
        val buffer = IndexCommitBuffer(IndexSliceRules.COMMIT_BATCH_CHUNKS)
        val committed = mutableListOf<List<Long>>()

        for (id in 1L..70L) {
            val batch = buffer.add(chunk(id, documentId = 1))
            if (batch.isNotEmpty()) committed += batch.map { it.chunkId }
        }
        val rest = buffer.drain().map { it.chunkId }

        assertEquals(listOf(32, 32), committed.map { it.size })
        assertEquals((1L..32L).toList(), committed[0])
        assertEquals((33L..64L).toList(), committed[1])
        assertEquals((65L..70L).toList(), rest)
        assertTrue(buffer.drain().isEmpty(), "draining twice does not repeat chunks")
    }

    @Test
    fun `the commit batch stays inside the 32 to 64 chunk range`() {
        assertTrue(IndexSliceRules.COMMIT_BATCH_CHUNKS in 32..64)
    }

    @Test
    fun `a batch size below one is refused`() {
        assertThrows<IllegalArgumentException> { IndexCommitBuffer(0) }
    }

    // --- per-document completion ----------------------------------------------------------

    @Test
    fun `a document is finished by the batch that settles its last chunk`() {
        val tracker = DocumentCompletionTracker(mapOf(10L to 3, 20L to 2))

        val first = tracker.settle(listOf(chunk(1, 10), chunk(2, 10), chunk(3, 20)))
        val second = tracker.settle(listOf(chunk(4, 10), chunk(5, 20)))

        assertTrue(first.isEmpty(), "no document has all its chunks yet")
        assertEquals(listOf(10L, 20L), second)
    }

    @Test
    fun `a document finished in the middle of a batch is reported once`() {
        val tracker = DocumentCompletionTracker(mapOf(10L to 1, 20L to 2))

        val done = tracker.settle(listOf(chunk(1, 10), chunk(2, 20), chunk(3, 20)))
        val again = tracker.settle(listOf(chunk(4, 10)))

        assertEquals(listOf(10L, 20L), done)
        assertTrue(again.isEmpty(), "a finished document is not reported twice")
    }

    @Test
    fun `a skipped chunk still counts so one bad chunk does not keep a document pending`() {
        val tracker = DocumentCompletionTracker(mapOf(10L to 2))

        val done = tracker.settle(listOf(chunk(1, 10, embedded = true), chunk(2, 10, embedded = false)))

        assertEquals(listOf(10L), done)
    }

    @Test
    fun `a document the slice was not told about is never reported`() {
        val tracker = DocumentCompletionTracker(mapOf(10L to 1))

        assertTrue(tracker.settle(listOf(chunk(1, 99))).isEmpty())
        assertEquals(listOf(10L), tracker.settle(listOf(chunk(2, 10))))
    }

    @Test
    fun `a slice cut short leaves the half-embedded document unfinished`() {
        val tracker = DocumentCompletionTracker(mapOf(10L to 3))

        assertTrue(tracker.settle(listOf(chunk(1, 10), chunk(2, 10))).isEmpty())
    }

    // --- slice stop condition -------------------------------------------------------------

    @Test
    fun `the budget is spent only once the time is up`() {
        val budget = SliceBudget(budgetMs = 540_000, startedAtMs = 1_000)

        assertFalse(budget.shouldStop(settledSoFar = 5, nowMs = 1_000))
        assertFalse(budget.shouldStop(settledSoFar = 5, nowMs = 540_999))
        assertTrue(budget.shouldStop(settledSoFar = 5, nowMs = 541_000))
        assertTrue(budget.shouldStop(settledSoFar = 5, nowMs = 900_000))
    }

    @Test
    fun `a slice always settles one chunk before the budget can stop it`() {
        val budget = SliceBudget(budgetMs = 0, startedAtMs = 0)

        assertFalse(budget.shouldStop(settledSoFar = 0, nowMs = 10_000))
        assertTrue(budget.shouldStop(settledSoFar = 1, nowMs = 10_000))
    }

    @Test
    fun `a running answer stops the slice before the time is up, after one settled chunk`() {
        val budget = SliceBudget(budgetMs = 540_000, startedAtMs = 0)

        assertTrue(budget.shouldStop(settledSoFar = 5, nowMs = 1_000, paused = true))
        assertFalse(budget.shouldStop(settledSoFar = 5, nowMs = 1_000, paused = false))
        assertFalse(budget.shouldStop(settledSoFar = 0, nowMs = 1_000, paused = true), "one chunk always settles")
    }

    @Test
    fun `a slice stopped by a running answer is queued again like one stopped by the clock`() {
        // The slice ends with chunks left and at least one settled, so the worker continues it later.
        assertTrue(IndexSliceRules.needsAnotherSlice(finished = false, settled = 1))
    }

    @Test
    fun `an unbounded budget never stops the slice`() {
        val budget = SliceBudget(budgetMs = Long.MAX_VALUE, startedAtMs = 0)

        assertFalse(budget.shouldStop(settledSoFar = 1_000_000, nowMs = Long.MAX_VALUE / 2))
    }

    @Test
    fun `another slice is queued only when the budget stopped one that made progress`() {
        assertTrue(IndexSliceRules.needsAnotherSlice(finished = false, settled = 120))
        assertFalse(IndexSliceRules.needsAnotherSlice(finished = true, settled = 120), "nothing left")
        assertFalse(IndexSliceRules.needsAnotherSlice(finished = false, settled = 0), "no progress would loop forever")
    }

    @Test
    fun `the slice budget is under the ten minute job limit`() {
        assertTrue(IndexSliceRules.DEFAULT_SLICE_BUDGET_MS in 1L until 10L * 60_000L)
    }

    // --- timing line ----------------------------------------------------------------------

    @Test
    fun `the timing line has counts, milliseconds and chunks per second`() {
        val line = IndexSliceRules.timingLine(embedded = 450, skipped = 2, elapsedMs = 90_000, finished = false)

        assertEquals("Index slice: embedded=450 skipped=2 ms=90000 chunks_per_s=5.00 finished=false", line)
    }

    @Test
    fun `chunks per second is zero for an empty interval instead of dividing by zero`() {
        assertEquals(0.0, IndexSliceRules.chunksPerSecond(chunks = 10, elapsedMs = 0))
        assertEquals(2.5, IndexSliceRules.chunksPerSecond(chunks = 5, elapsedMs = 2_000))
    }
}
