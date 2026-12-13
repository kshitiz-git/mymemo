package app.m0.ingest.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.repository.ImportStatusNotifier
import app.m0.ingest.engine.TwoPassIngestionEngine
import app.m0.ingest.model.PassBAvailabilityState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A constrained, one-shot honesty check. No embedding runtime or model asset exists in this
 * project, so this worker persistently records that fact and exits successfully.
 */
class PassBModelAvailabilityWorker(
    appContext: Context,
    workerParameters: WorkerParameters
) : CoroutineWorker(appContext, workerParameters) {

    private val dbHelper = M0DatabaseHelper.getInstance(appContext)
    private val engine = TwoPassIngestionEngine(dbHelper)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val documentIds = dbHelper.readableDatabase.rawQuery(
            """
            SELECT d.id FROM documents d
            WHERE d.pass_a_done_at IS NOT NULL
              AND d.pass_b_done_at IS NULL
              AND d.deleted_at IS NULL
              AND EXISTS (
                  SELECT 1 FROM folders selected_folder
                  WHERE selected_folder.uri = d.folder_uri AND selected_folder.selected = 1
              )
            """.trimIndent(),
            null
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }

        val prefs = applicationContext.getSharedPreferences("m0_local_models_v1", Context.MODE_PRIVATE)
        val stateRaw = prefs.getString("state", null)
        val hasEmbedder = try {
            val root = stateRaw?.let { org.json.JSONObject(it) }
            root?.optString("embedder")?.isNotBlank() == true
        } catch (_: Exception) {
            false
        }

        if (documentIds.isEmpty()) {
            engine.recordNoEligiblePassBWork()
        } else if (!hasEmbedder) {
            for (documentId in documentIds) {
                engine.recordEmbeddingModelUnavailable(documentId)
            }
        }
        ImportStatusNotifier.notifyChanged()
        Result.success()
    }
}
