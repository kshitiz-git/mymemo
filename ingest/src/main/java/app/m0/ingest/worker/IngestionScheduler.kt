package app.m0.ingest.worker

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.repository.ImportStatusNotifier
import app.m0.ingest.model.PassBAvailabilityState
import java.util.concurrent.TimeUnit

/** The only enqueue boundary used by folder selection and explicit re-scan actions. */
/**
 * The policy for a scan the user asked for: wait behind a scan that is running (it may have captured
 * the folders before a change), otherwise replace whatever is queued so the new work starts now.
 */
internal fun userScanPolicy(existing: List<WorkInfo.State>): ExistingWorkPolicy =
    if (existing.any { it == WorkInfo.State.RUNNING }) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE

class IngestionScheduler(
    context: Context,
    private val isPersonalBuild: Boolean = false
) {
    private val appContext = context.applicationContext

    /**
     * The initial folder add may start promptly; re-scans retain normal background scheduling.
     * WorkManager falls back safely when the expedited quota is exhausted.
     */
    fun enqueueScan(expedited: Boolean = false, quiet: Boolean = false) {
        val requestBuilder = OneTimeWorkRequestBuilder<IngestionWorker>()
            .setInputData(scanInputData(isPersonalBuild, quiet))
            // No STORAGE_NOT_LOW: OEMs set that flag far above Android's 500 MB default (a OnePlus
            // Nord CE4 raises it below 9.77 GB free, i.e. 10 %), so user-imported files sat unread
            // forever on a phone with 4 GB free. IngestionWorker checks the real floor instead.
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .addTag(SCAN_TAG)
        if (expedited) {
            requestBuilder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        val request = requestBuilder.build()
        val policy = if (expedited) {
            // A user's import must not wait behind a scan that is only sitting out a retry backoff
            // (15, 30, 60 ... minutes): on 2026-11-27 two new files waited 11 minutes for one
            // unreadable file's retry. Same rule as refreshQueuedScan: replace a queued scan, never
            // a running one. Callers are off the main thread (the query blocks briefly).
            val states = runCatching {
                WorkManager.getInstance(appContext).getWorkInfosForUniqueWork(UNIQUE_SCAN_WORK).get().map { it.state }
            }.getOrDefault(emptyList())
            userScanPolicy(states)
        } else {
            // Keep one rescan behind an active scan; KEEP would discard a folder-selection change
            // made after the active worker captured its selected-tree snapshot.
            ExistingWorkPolicy.APPEND_OR_REPLACE
        }

        WorkManager.getInstance(appContext).enqueueUniqueWork(UNIQUE_SCAN_WORK, policy, request)
    }

    /**
     * Folder sync: queues a quiet scan so new, changed and deleted files in a selected folder reach
     * the index without the user pressing re-scan. Does nothing when no folder is selected, or when
     * a scan is already waiting or running (that scan reads the folders when it starts, and a
     * second one appended behind it would only repeat it; opening the app five times during a long
     * import must not queue five scans). Call off the main thread.
     */
    fun enqueueSyncScan() {
        if (!hasSelectedFolder()) return
        val infos = WorkManager.getInstance(appContext).getWorkInfosForUniqueWork(UNIQUE_SCAN_WORK).get()
        if (infos.any { !it.state.isFinished }) return
        enqueueScan(expedited = false, quiet = true)
    }

    /**
     * Keeps folders in sync while the app stays closed. The periodic request is only a trigger: it
     * runs [PeriodicScanWorker], which hands over to the single unique scan chain, so two
     * IngestionWorkers never read the same index at once. Idempotent; KEEP leaves a request that is
     * already scheduled (and its place in the 6-hour cycle) alone.
     */
    fun schedulePeriodicScan() {
        val request = PeriodicWorkRequestBuilder<PeriodicScanWorker>(PERIODIC_SCAN_HOURS, TimeUnit.HOURS)
            .setInputData(scanInputData(isPersonalBuild))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .addTag(PERIODIC_SCAN_TAG)
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_SCAN_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun hasSelectedFolder(): Boolean = M0DatabaseHelper.getInstance(appContext).readableDatabase.rawQuery(
        "SELECT 1 FROM folders WHERE selected = 1 LIMIT 1",
        null
    ).use { it.moveToFirst() }

    /**
     * WorkManager stores each request's constraints when it is enqueued, so a scan queued by an
     * older build keeps that build's constraints after an update (the storage-not-low gate kept
     * firing on a phone that had already installed the fix). Call off the main thread at startup:
     * a scan that is queued but not running is replaced with one built by this code. A running
     * scan is left alone.
     */
    fun refreshQueuedScan() {
        val infos = WorkManager.getInstance(appContext).getWorkInfosForUniqueWork(UNIQUE_SCAN_WORK).get()
        if (infos.any { it.state == WorkInfo.State.RUNNING }) return
        if (infos.none { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return
        WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_SCAN_WORK).result.get()
        enqueueScan(expedited = true)
    }

    /**
     * Kept independent from Pass A. It merely records that an embedding model asset is absent;
     * it does not attempt model download, vector creation, or retry scheduling.
     */
    fun enqueuePassBModelAvailabilityCheck() {
        if (!hasEligiblePassBWork()) {
            writePassBState(PassBAvailabilityState.NO_ELIGIBLE_DOCUMENTS)
            return
        }
        writePassBState(PassBAvailabilityState.WAITING_FOR_CONSTRAINTS)
        val request = OneTimeWorkRequestBuilder<PassBModelAvailabilityWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .setRequiresCharging(true)
                    .setRequiresDeviceIdle(true)
                    .build()
            )
            .addTag(PASS_B_TAG)
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            UNIQUE_PASS_B_WORK,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    /**
     * Schedules stage two of deletion. APPEND_OR_REPLACE keeps one purge queued behind a running
     * one, so a delete made while a purge is in flight is still removed from disk.
     */
    fun enqueueDeletionPurge() {
        val request = OneTimeWorkRequestBuilder<DeletedContentPurgeWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .addTag(PURGE_TAG)
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            UNIQUE_PURGE_WORK,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    /**
     * Stops only M0-owned ingestion work before a local-data reset. It deliberately does not
     * revoke any SAF grant or cancel unrelated application work.
     *
     * WorkManager records cancellation before this returns. An in-flight CoroutineWorker also
     * receives its cancellation signal, so it cannot enqueue a follow-up Pass B request after
     * reset coordination has started.
     */
    fun cancelAllScheduledWork() {
        val workManager = WorkManager.getInstance(appContext)
        workManager.cancelUniqueWork(UNIQUE_SCAN_WORK).result.get()
        workManager.cancelUniqueWork(UNIQUE_PERIODIC_SCAN_WORK).result.get()
        workManager.cancelUniqueWork(UNIQUE_PASS_B_WORK).result.get()
        workManager.cancelAllWorkByTag(SCAN_TAG).result.get()
        workManager.cancelAllWorkByTag(PASS_B_TAG).result.get()
        workManager.cancelUniqueWork(UNIQUE_PURGE_WORK).result.get()
    }

    private fun writePassBState(state: String) {
        val now = System.currentTimeMillis()
        val db = M0DatabaseHelper.getInstance(appContext).writableDatabase
        db.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("key", PASS_B_STATE_KEY)
                put("value", state)
                put("updated_at", now)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
        db.update(
            "settings",
            ContentValues().apply {
                put("value", state)
                put("updated_at", now)
            },
            "key = ?",
            arrayOf(PASS_B_STATE_KEY)
        )
        ImportStatusNotifier.notifyChanged()
    }

    private fun hasEligiblePassBWork(): Boolean = M0DatabaseHelper.getInstance(appContext).readableDatabase.rawQuery(
        """
        SELECT 1 FROM documents d
        WHERE d.pass_a_done_at IS NOT NULL
          AND d.pass_b_done_at IS NULL
          AND d.deleted_at IS NULL
          AND EXISTS (
              SELECT 1 FROM folders selected_folder
              WHERE selected_folder.uri = d.folder_uri AND selected_folder.selected = 1
          )
        LIMIT 1
        """.trimIndent(),
        null
    ).use { it.moveToFirst() }

    internal companion object {
        const val INPUT_PERSONAL_BUILD = "m0.personal_build"

        /** A folder-sync scan: no foreground notification until there is something to index. */
        const val INPUT_QUIET_SYNC = "m0.quiet_sync"
        const val UNIQUE_SCAN_WORK = "m0.local.ingestion.scan"
        const val UNIQUE_PERIODIC_SCAN_WORK = "m0.local.ingestion.scan.periodic"
        const val PERIODIC_SCAN_TAG = "m0.local.ingestion.periodic"
        const val PERIODIC_SCAN_HOURS = 6L
        const val SCAN_TAG = "m0.local.ingestion"
        const val PASS_B_TAG = "m0.local.ingestion.pass_b"
        const val UNIQUE_PASS_B_WORK = "m0.local.ingestion.pass_b.model_check"
        const val PASS_B_STATE_KEY = "pass_b_state"
        const val UNIQUE_PURGE_WORK = "m0.local.deletion.purge"
        const val PURGE_TAG = "m0.local.deletion"
        const val INITIAL_BACKOFF_MINUTES = 15L

        fun scanInputData(isPersonalBuild: Boolean, quiet: Boolean = false) = workDataOf(
            INPUT_PERSONAL_BUILD to isPersonalBuild.toString(),
            INPUT_QUIET_SYNC to quiet
        )
    }
}
