package app.m0.indexing

import androidx.work.WorkInfo.State
import app.m0.intelligence.engine.RetrievalPipeline.SemanticIndexResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingIndexPolicyTest {

    private fun indexed(finished: Boolean, embedded: Int = 100, skipped: Int = 0, lastChunkId: Long = 4_200L) =
        SemanticIndexResult.Indexed(
            embedded = embedded,
            skipped = skipped,
            elapsedMs = 540_000,
            lastChunkId = lastChunkId,
            finished = finished
        )

    // --- what the worker does after a slice -----------------------------------------------

    @Test
    fun `a slice cut off by its time budget queues the next slice from the last chunk it committed`() {
        val step = EmbeddingIndexPolicy.nextStep(indexed(finished = false, lastChunkId = 4_200L), runAttemptCount = 0)

        assertEquals(IndexStep.Continue(afterChunkId = 4_200L), step)
    }

    @Test
    fun `a slice that ran out of chunks stops the run`() {
        assertEquals(IndexStep.Stop, EmbeddingIndexPolicy.nextStep(indexed(finished = true), runAttemptCount = 0))
    }

    @Test
    fun `a slice that settled nothing never queues itself again`() {
        val step = EmbeddingIndexPolicy.nextStep(
            indexed(finished = false, embedded = 0, skipped = 0),
            runAttemptCount = 0
        )

        assertEquals(IndexStep.Stop, step)
    }

    @Test
    fun `chunks skipped as unusable still count as progress`() {
        val step = EmbeddingIndexPolicy.nextStep(
            indexed(finished = false, embedded = 0, skipped = 12, lastChunkId = 77L),
            runAttemptCount = 0
        )

        assertEquals(IndexStep.Continue(77L), step)
    }

    @Test
    fun `no embedding model means nothing to retry`() {
        assertEquals(
            IndexStep.Stop,
            EmbeddingIndexPolicy.nextStep(SemanticIndexResult.NoEmbeddingModelSelected, runAttemptCount = 0)
        )
    }

    @Test
    fun `a failed slice is retried until the attempt cap, then left for the next trigger`() {
        val failed = SemanticIndexResult.Failed(embedded = 32, lastChunkId = 900L, reason = "disk full")

        assertEquals(IndexStep.Retry, EmbeddingIndexPolicy.nextStep(failed, runAttemptCount = 0))
        assertEquals(
            IndexStep.Retry,
            EmbeddingIndexPolicy.nextStep(failed, runAttemptCount = EmbeddingIndexPolicy.MAX_FAILED_ATTEMPTS - 2)
        )
        assertEquals(
            IndexStep.Stop,
            EmbeddingIndexPolicy.nextStep(failed, runAttemptCount = EmbeddingIndexPolicy.MAX_FAILED_ATTEMPTS - 1)
        )
    }

    // --- when a request is queued ---------------------------------------------------------

    @Test
    fun `a request is queued when nothing has been queued before`() {
        assertTrue(EmbeddingIndexPolicy.needsNewRequest(emptyList()))
    }

    @Test
    fun `a request is queued behind a slice that is running`() {
        assertTrue(EmbeddingIndexPolicy.needsNewRequest(listOf(State.RUNNING)))
    }

    @Test
    fun `finished work does not stop a new request`() {
        assertTrue(EmbeddingIndexPolicy.needsNewRequest(listOf(State.SUCCEEDED, State.CANCELLED, State.FAILED)))
    }

    @Test
    fun `a request already waiting is enough, so rebuilds never pile up`() {
        assertFalse(EmbeddingIndexPolicy.needsNewRequest(listOf(State.RUNNING, State.ENQUEUED)))
        assertFalse(EmbeddingIndexPolicy.needsNewRequest(listOf(State.RUNNING, State.BLOCKED)))
        assertFalse(EmbeddingIndexPolicy.needsNewRequest(listOf(State.ENQUEUED)))
    }

    // --- waiting for a running answer ----------------------------------------------------

    @Test
    fun `a slice starts at once when no answer is running`() = runBlocking {
        assertTrue(EmbeddingIndexPolicy.awaitNoAnswer(MutableStateFlow(0), maxWaitMs = 5_000))
    }

    @Test
    fun `a slice starts as soon as the running answer ends`() = runBlocking {
        val answers = MutableStateFlow(1)
        val ender = launch {
            delay(20)
            answers.value = 0
        }

        assertTrue(EmbeddingIndexPolicy.awaitNoAnswer(answers, maxWaitMs = 5_000))
        ender.join()
    }

    @Test
    fun `a slice gives up and is queued again when an answer outlasts the wait`() = runBlocking {
        assertFalse(EmbeddingIndexPolicy.awaitNoAnswer(MutableStateFlow(2), maxWaitMs = 50))
    }
}
