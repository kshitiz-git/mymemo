package app.m0.indexing

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * The one place the semantic-index worker is queued. All requests share one unique-work name and
 * APPEND_OR_REPLACE, so they run one after another: two rebuilds never overlap, and a slice that
 * ends by the clock queues the next one behind itself.
 */
class EmbeddingIndexScheduler(context: Context) {
    private val appContext = context.applicationContext

    /**
     * Starts an embedding run, or does nothing when one is already waiting. Safe to call often (every
     * import change does). A request added while a slice is running waits behind it and ends up
     * as one short slice that finds nothing, or picks up documents finished meanwhile. Blocks on
     * WorkManager's database, so call it off the main thread.
     */
    @Synchronized
    fun enqueue(afterChunkId: Long = Long.MIN_VALUE) {
        val workManager = WorkManager.getInstance(appContext)
        val states = workManager.getWorkInfosForUniqueWork(UNIQUE_WORK).get().map { it.state }
        if (!EmbeddingIndexPolicy.needsNewRequest(states)) return
        val request = OneTimeWorkRequestBuilder<EmbeddingIndexWorker>()
            .setInputData(workDataOf(INPUT_AFTER_CHUNK_ID to afterChunkId))
            // Expedited, so the first slice starts at once and may run as a dataSync foreground
            // service. With no expedited quota left WorkManager runs it as ordinary background work.
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Stops the embedding run and drops what is queued, before a local-data reset. */
    fun cancel() {
        WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_WORK).result.get()
    }

    internal companion object {
        const val UNIQUE_WORK = "m0.local.embedding.index"
        const val TAG = "m0.local.embedding"

        /** The id of the last chunk the previous slice committed; the next slice starts after it. */
        const val INPUT_AFTER_CHUNK_ID = "m0.embedding.after_chunk_id"
        const val BACKOFF_MINUTES = 5L
    }
}
