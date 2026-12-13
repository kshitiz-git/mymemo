package app.m0.indexing

import androidx.work.WorkInfo
import app.m0.intelligence.engine.RetrievalPipeline.SemanticIndexResult
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** What the embedding worker does after one slice. */
internal sealed interface IndexStep {
    /** Nothing more to do now; the work request succeeds. */
    data object Stop : IndexStep

    /** Queue the next slice, starting after [afterChunkId], then succeed. */
    data class Continue(val afterChunkId: Long) : IndexStep

    /** Ask WorkManager to run this same request again after its backoff. */
    data object Retry : IndexStep
}

/** The decisions of the embedding worker and its scheduler, free of WorkManager so they can be unit tested. */
internal object EmbeddingIndexPolicy {
    /**
     * A slice that keeps failing (a full disk, a broken database) is tried this many times, then
     * left until the next trigger (app start, a new model, new documents). Without a cap, a
     * permanent fault would wake the device on WorkManager's backoff forever.
     */
    const val MAX_FAILED_ATTEMPTS = 5

    /**
     * How long a slice waits for a running answer before it queues itself again. Short enough that
     * the wait plus the slice stays inside the job limit, long enough to cover most answers.
     */
    const val MAX_ANSWER_WAIT_MS = 60_000L

    /**
     * Embedding competes with a running answer for CPU and memory (search spiked to 12 s right after
     * app start, with a slice running). Waits until [answersRunning] (see AnswerKeepAlive.running)
     * is zero, at most [maxWaitMs]. True when no answer is running now, false when one ran for the
     * whole wait; the caller then queues the same slice again instead of loading the embedder next
     * to the answer model. A worker cancelled during the wait gets the cancellation.
     */
    suspend fun awaitNoAnswer(answersRunning: StateFlow<Int>, maxWaitMs: Long = MAX_ANSWER_WAIT_MS): Boolean =
        withTimeoutOrNull(maxWaitMs) { answersRunning.first { it == 0 } } != null

    /** [runAttemptCount] is WorkManager's count of earlier runs of this request: 0 on the first. */
    fun nextStep(result: SemanticIndexResult, runAttemptCount: Int): IndexStep = when (result) {
        SemanticIndexResult.NoEmbeddingModelSelected -> IndexStep.Stop
        is SemanticIndexResult.Indexed ->
            if (result.needsAnotherSlice) IndexStep.Continue(result.lastChunkId) else IndexStep.Stop
        is SemanticIndexResult.Failed ->
            if (runAttemptCount + 1 >= MAX_FAILED_ATTEMPTS) IndexStep.Stop else IndexStep.Retry
    }

    /**
     * A request is added only when none is waiting. The running slice, or one already queued behind
     * it, reads the database when it starts, so a second queued request would only repeat it.
     */
    fun needsNewRequest(states: Collection<WorkInfo.State>): Boolean =
        states.none { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
}
