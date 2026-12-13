package app.m0.ingest.worker

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * The 6-hour trigger for folder sync. It does no scanning itself: it queues one quiet scan on the
 * unique scan chain, which is the only place an [IngestionWorker] ever runs. Two IngestionWorkers
 * at once would both pick the same pending Pass-A rows and OCR them twice, so the periodic request
 * deliberately stays out of that work.
 */
class PeriodicScanWorker(
    appContext: Context,
    workerParameters: WorkerParameters
) : Worker(appContext, workerParameters) {

    override fun doWork(): Result {
        val personalBuild = inputData.getString(IngestionScheduler.INPUT_PERSONAL_BUILD) == "true"
        IngestionScheduler(applicationContext, personalBuild).enqueueSyncScan()
        return Result.success()
    }
}
