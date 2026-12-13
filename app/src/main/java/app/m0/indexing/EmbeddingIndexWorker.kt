package app.m0.indexing

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import app.m0.M0Application
import app.m0.intelligence.engine.RetrievalPipeline.SemanticIndexResult
import app.m0.intelligence.engine.SEMANTIC_INDEX_SLICE_BUDGET_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Embeds one time-boxed slice (about 9 minutes) of the semantic index, then queues the next slice
 * from the chunk it reached until nothing is left. Slices stay under the 10 minute job limit and
 * every slice is committed to the database as it goes, so Android stopping the worker, the dataSync
 * foreground-service time limit (Android 15: 6 hours in 24) or the process dying only loses the
 * batch in flight; the next run resumes from the vectors already stored.
 *
 * The embedder is shared with chat. It is used one chunk at a time, so a question's embedding runs
 * between two chunks, and the runtime is released after every slice so the answer model can load.
 *
 * A running answer comes first. A slice does not start while one is in progress (it waits, then
 * queues itself again if the answer outlasts the wait), and a slice already running stops at the
 * next chunk when an answer starts; both resume from the vectors already stored.
 */
class EmbeddingIndexWorker(
    appContext: Context,
    workerParameters: WorkerParameters
) : CoroutineWorker(appContext, workerParameters) {

    /** False once Android refuses the foreground service; the slice then runs as plain background work. */
    private var foregroundAllowed = true

    /** Needed by WorkManager for expedited work on Android 11 and older. */
    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(0, 0)

    override suspend fun doWork(): Result {
        val app = applicationContext as? M0Application ?: return Result.success()
        val afterChunkId = inputData.getLong(EmbeddingIndexScheduler.INPUT_AFTER_CHUNK_ID, Long.MIN_VALUE)

        // A running answer has the CPU and memory first. Wait for it before the embedder is loaded;
        // if it runs for the whole wait, queue this same slice again. The cursor is unchanged, so
        // nothing is lost and the next run is as resumable as this one.
        val waitStarted = SystemClock.elapsedRealtime()
        val answersRunning = app.answerKeepAlive.running
        if (!EmbeddingIndexPolicy.awaitNoAnswer(answersRunning)) {
            Log.i(TAG, "Index slice deferred, an answer ran for the whole wait")
            return queueNextSlice(app, IndexStep.Continue(afterChunkId))
        }
        // The wait counts against the job's time limit, so the slice gets what is left of its budget.
        val budgetMs = (SEMANTIC_INDEX_SLICE_BUDGET_MS - (SystemClock.elapsedRealtime() - waitStarted))
            .coerceAtLeast(0L)

        val result = try {
            app.retrievalPipeline.indexSlice(
                afterChunkId = afterChunkId,
                budgetMs = budgetMs,
                // An answer that starts mid-slice ends it early, like a spent budget (resumes later).
                shouldPause = { answersRunning.value > 0 },
                onProgress = ::showProgress
            )
        } catch (cancelled: CancellationException) {
            // Stopped by WorkManager: cancelled, a lost constraint, or the foreground-service limit.
            // The slice has already committed what it embedded.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Log.i(TAG, "Index slice stopped, reason=$stopReason")
            throw cancelled
        } catch (failure: Exception) {
            Log.e(TAG, "Index slice failed: ${failure.javaClass.simpleName}")
            SemanticIndexResult.Failed(embedded = 0, lastChunkId = afterChunkId, reason = failure.javaClass.simpleName)
        } finally {
            // The answer model is the one the reader waits on; free the embedder between slices.
            withContext(NonCancellable) { app.localModelManager.releaseEmbedderRuntime() }
        }

        return queueNextSlice(app, EmbeddingIndexPolicy.nextStep(result, runAttemptCount))
    }

    /** Turns what the policy decided into the work result, queueing the next slice for a Continue. */
    private suspend fun queueNextSlice(app: M0Application, step: IndexStep): Result = when (step) {
        IndexStep.Stop -> Result.success()
        IndexStep.Retry -> Result.retry()
        is IndexStep.Continue -> try {
            withContext(Dispatchers.IO) { app.embeddingIndexScheduler.enqueue(step.afterChunkId) }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Without the follow-up the run would stop here; running this slice again is safe.
            Log.e(TAG, "Could not queue the next index slice: ${failure.javaClass.simpleName}")
            Result.retry()
        }
    }

    /** Starts the foreground service on the first call (the slice found work) and updates its notification. */
    private suspend fun showProgress(done: Int, total: Int) {
        if (!foregroundAllowed || isStopped) return
        try {
            setForeground(foregroundInfo(done, total))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A background start Android does not allow, or the dataSync time limit already used up.
            // Embedding goes on without the notification; the slice is still bounded by its budget.
            foregroundAllowed = false
            Log.w(TAG, "Index worker runs without a foreground service: ${failure.javaClass.simpleName}")
        }
    }

    private fun foregroundInfo(done: Int, total: Int): ForegroundInfo {
        val notificationManager = applicationContext.getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(NOTIFICATION_CHANNEL_ID, "MyMemo search index", NotificationManager.IMPORTANCE_LOW)
        )
        val message = "Indexing for search"
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("MyMemo is indexing on this device")
            .setContentText(if (total > 0) "$message ($done of $total)" else message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total, done.coerceAtMost(total), total <= 0)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private companion object {
        const val TAG = "EmbeddingIndexWorker"
        const val NOTIFICATION_ID = 1002
        const val NOTIFICATION_CHANNEL_ID = "m0_local_embedding"
    }
}
