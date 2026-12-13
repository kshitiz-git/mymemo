package app.m0.ingest.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.repository.SqliteSearchRepository
import app.m0.core.domain.storage.AppStorage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Stage two of deletion (STORAGE_AND_DB.md §3). A soft delete only hides a document or memory;
 * this worker removes the rows and everything derived from them (chunks, FTS rows, vectors,
 * entities, QR codes), proves it in SQL inside the purge transaction, then VACUUMs.
 */
class DeletedContentPurgeWorker(
    appContext: Context,
    workerParameters: WorkerParameters
) : CoroutineWorker(appContext, workerParameters) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val purged = SqliteSearchRepository(M0DatabaseHelper.getInstance(applicationContext))
                .purgeDeletedDocuments()
            Log.i(TAG, "Purged $purged soft-deleted document(s)")
            val photos = deleteUnreferencedPhotos(System.currentTimeMillis())
            if (photos > 0) Log.i(TAG, "Removed $photos photo(s) no document refers to")
            Result.success()
        } catch (failure: IllegalStateException) {
            // verifyDerivedRowsPurged failed and the transaction rolled back: a schema bug, not a
            // transient condition. Retrying would fail identically.
            Log.e(TAG, "Purge verification failed; nothing was removed", failure)
            Result.failure()
        } catch (failure: android.database.sqlite.SQLiteException) {
            Log.w(TAG, "Purge deferred by a database error", failure)
            Result.retry()
        }
    }

    /**
     * A chat photo lives in app storage only as the source of its document. Once no document row
     * refers to it (deleted and purged, or the import never happened) the photo itself goes. Files
     * younger than [PHOTO_GRACE_MS] are kept so a photo still being imported is never touched.
     */
    private fun deleteUnreferencedPhotos(now: Long): Int {
        val directory = File(applicationContext.filesDir, AppStorage.CAMERA_PHOTOS_DIRECTORY)
        val photos = directory.listFiles()?.filter { it.isFile } ?: return 0
        val db = M0DatabaseHelper.getInstance(applicationContext).readableDatabase
        return photos.count { photo ->
            val referenced = db.rawQuery(
                "SELECT 1 FROM documents WHERE uri LIKE ? ESCAPE '!' LIMIT 1",
                arrayOf("%/${AppStorage.CAMERA_PHOTOS_DIRECTORY}/${photo.name.likeEscaped()}")
            ).use { it.moveToFirst() }
            !referenced && now - photo.lastModified() > PHOTO_GRACE_MS && photo.delete()
        }
    }

    private fun String.likeEscaped(): String =
        replace("!", "!!").replace("%", "!%").replace("_", "!_")

    private companion object {
        const val TAG = "M0Purge"
        const val PHOTO_GRACE_MS = 60 * 60 * 1000L
    }
}
