package app.m0.ingest.worker

import android.content.Context
import android.app.NotificationChannel
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.entitlement.PersonalBuildEntitlement
import app.m0.core.data.entitlement.VerifiedPlayEntitlementStore
import app.m0.core.data.repository.ImportStatusNotifier
import app.m0.core.data.repository.SqliteSearchRepository
import app.m0.ingest.engine.DiscoveryResult
import app.m0.ingest.engine.FolderSyncPlanner
import app.m0.ingest.engine.SyncDocument
import app.m0.ingest.engine.TwoPassIngestionEngine
import app.m0.ingest.extractor.ImageOcrHelper
import app.m0.ingest.extractor.MlKitImageExtractor
import app.m0.ingest.extractor.OfficeExtractionHelper
import app.m0.ingest.extractor.PdfExtractionHelper
import app.m0.ingest.model.ExtractedDocument
import app.m0.ingest.model.ExtractedPage
import app.m0.ingest.model.ScannedFile
import app.m0.ingest.scanner.DocumentScanner
import app.m0.ingest.scanner.SafFileEntry
import app.m0.ingest.scanner.SafTreeEnumerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.io.ByteArrayOutputStream

/**
 * WorkManager-instantiable local ingestion worker. It has no app-module dependency: the database,
 * SAF permissions, OCR, barcode recognition and PDF raster cache all live in the ingest/data
 * modules and execute entirely on device.
 */
class IngestionWorker(
    appContext: Context,
    workerParameters: WorkerParameters
) : CoroutineWorker(appContext, workerParameters) {

    private val dbHelper = M0DatabaseHelper.getInstance(appContext)
    private val entitlementReader = if (
        inputData.getString(IngestionScheduler.INPUT_PERSONAL_BUILD) == "true"
    ) {
        PersonalBuildEntitlement
    } else {
        // The commercial package reads the durable flag written only after a verified Play state.
        VerifiedPlayEntitlementStore(appContext)
    }
    private val engine = TwoPassIngestionEngine(
        dbHelper = dbHelper,
        entitlementReader = entitlementReader
    )
    private val treeEnumerator = SafTreeEnumerator(appContext)
    private val imageExtractor = MlKitImageExtractor()

    /** A folder-sync scan (app open, periodic): stays out of the notification shade until it has work. */
    private val quietSync = inputData.getBoolean(IngestionScheduler.INPUT_QUIET_SYNC, false)

    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo("Indexing local documents", 0, 0)

    override suspend fun doWork(): Result {
        // The index, thumbnails and PDF page cache need some room; below this the SQLite writes
        // themselves start failing. Retry later instead of half-indexing.
        if (applicationContext.filesDir.usableSpace < MIN_FREE_BYTES_FOR_INDEXING) {
            ImportStatusNotifier.notifyChanged()
            return Result.retry()
        }
        return try {
            if (!quietSync) runCatching { setForeground(createForegroundInfo("Preparing local import", 0, 0)) }
            // Hide documents whose file is gone as soon as the listing proves it, not after Pass A.
            val folderScans = discoverSelectedFolders()
            val passAProgress = selectedPassAProgress()
            val total = passAProgress.total
            var completed = passAProgress.completed
            setProgress(workDataOf(PROGRESS_CURRENT to completed, PROGRESS_TOTAL to total))
            // A quiet sync promotes itself to the foreground only when runPendingPassA finds a file to read.
            if (!quietSync) {
                runCatching { setForeground(createForegroundInfo("Indexing local documents", completed, total)) }
            }

            while (!isStopped) {
                val processed = runPendingPassA()
                completed += processed
                setProgress(workDataOf(PROGRESS_CURRENT to completed, PROGRESS_TOTAL to total))
                // A quiet sync that found nothing to read must not flash the import notification.
                if (!quietSync || processed > 0) {
                    runCatching { setForeground(createForegroundInfo("Indexing local documents", completed, total)) }
                }
                if (processed == 0) break
            }

            // A changed file's old version goes only now, once the new version has been read.
            if (!isStopped) removeReplacedVersions(folderScans)
            ImportStatusNotifier.notifyChanged()
            if (!isStopped) IngestionScheduler(applicationContext).enqueuePassBModelAvailabilityCheck()
            if (isStopped || hasRetryableLocalWork()) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The exact item-level errors are persisted below. A root/database/provider failure
            // needs WorkManager's exponential retry as well.
            ImportStatusNotifier.notifyChanged()
            Result.retry()
        }
    }

    /**
     * Reads selected SAF trees recursively and commits a Pass-A placeholder for every new or
     * changed file. A file whose size and modified time match its stored document is not read at
     * all. Documents whose file is gone are hidden here, after a finished listing; replaced
     * versions are hidden later by [removeReplacedVersions].
     */
    private suspend fun discoverSelectedFolders(): List<FolderScan> = withContext(Dispatchers.IO) {
        val folders = dbHelper.readableDatabase.rawQuery(
            "SELECT uri FROM folders WHERE selected = 1 ORDER BY added_at ASC",
            null
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

        var removedAny = false
        val scans = folders.map { folderUri ->
            ensureActive()
            val scan = FolderScan(folderUri)
            val knownByUri = engine.liveDocumentsInFolder(folderUri).groupBy { it.uri }
            scan.enumerationComplete = treeEnumerator.enumerate(
                treeUri = Uri.parse(folderUri),
                onFile = { entry ->
                    scan.seenUris += entry.uri.toString()
                    discoverDocument(entry, folderUri, knownByUri, scan.currentDocumentIdByUri) {
                        scan.hadTransientFailure = true
                    }
                },
                onFailure = { uri, displayName, reason ->
                    // An item that exists but cannot be read is not a deleted item.
                    scan.seenUris += uri
                    scan.hadTransientFailure = true
                    // A root-tree failure revokes the entire selected source. A child failure is
                    // scoped to that exact URI so healthy sibling documents remain available.
                    if (uri == folderUri) {
                        engine.recordFolderUnavailable(folderUri, reason)
                    } else {
                        engine.recordDiscoveryUnavailable(uri, displayName, reason, folderUri)
                    }
                    ImportStatusNotifier.notifyChanged()
                }
            )
            if (removeMissingDocuments(scan)) removedAny = true
            scan
        }
        if (removedAny) IngestionScheduler(applicationContext).enqueueDeletionPurge()
        scans
    }

    /**
     * Soft-deletes the folder's documents whose file the finished listing no longer shows. Returns
     * true when something was hidden, so the caller queues the purge once per scan.
     */
    private suspend fun removeMissingDocuments(scan: FolderScan): Boolean {
        // A file that could not be read this time may be the surviving copy of a document whose
        // stored uri points at a deleted twin (one row per SHA). Its content is unknown, so nothing
        // is removed until a scan reads every file cleanly.
        val plan = FolderSyncPlanner.missingDocuments(
            live = engine.liveDocumentsInFolder(scan.folderUri),
            seenUris = scan.seenUris,
            enumerationComplete = scan.enumerationComplete && !scan.hadTransientFailure
        )
        plan.skippedReason?.let { Log.w(TAG, "Folder sync left ${scan.folderUri} untouched: $it") }
        return softDeleteDocuments(plan.documentIds, "no longer in its folder")
    }

    /**
     * Soft-deletes the previous version of every file whose content changed and whose new version
     * has finished Pass A. Runs after the Pass-A loop, so a file never goes without searchable text.
     */
    private suspend fun removeReplacedVersions(scans: List<FolderScan>) {
        var removedAny = false
        scans.forEach { scan ->
            val replaced = FolderSyncPlanner.replacedDocumentIds(
                live = engine.liveDocumentsInFolder(scan.folderUri),
                currentDocumentIdByUri = scan.currentDocumentIdByUri
            )
            if (softDeleteDocuments(replaced, "replaced by a newer version")) removedAny = true
        }
        if (removedAny) IngestionScheduler(applicationContext).enqueueDeletionPurge()
    }

    /**
     * The same soft delete a user-initiated delete runs (SqliteSearchRepository.bulkDelete):
     * documents and their linked memories get deleted_at, search stops returning them at once, and
     * DeletedContentPurgeWorker later removes chunks, FTS rows, vectors, entities and QR codes.
     * No purge is queued here: the callers queue one per scan, not one per batch.
     */
    private suspend fun softDeleteDocuments(documentIds: List<Long>, reason: String): Boolean {
        if (documentIds.isEmpty()) return false
        val repository = SqliteSearchRepository(dbHelper)
        documentIds.chunked(SOFT_DELETE_BATCH_SIZE).forEach { batch ->
            repository.bulkDelete(batch.map { id -> "doc_$id" })
        }
        Log.i(TAG, "Folder sync hid ${documentIds.size} document(s) $reason")
        ImportStatusNotifier.notifyChanged()
        return true
    }

    private suspend fun discoverDocument(
        document: SafFileEntry,
        folderUri: String,
        knownByUri: Map<String, List<SyncDocument>>,
        currentDocumentIdByUri: MutableMap<String, Long>,
        /** Called when the file could not be read for a reason that may pass (permission, I/O). */
        onTransientFailure: () -> Unit
    ) {
        val documentUri = document.uri
        val displayName = document.displayName.ifBlank { "Unnamed document" }
        val mimeType = DocumentScanner.supportedMimeType(document.mimeType, displayName)
        if (mimeType == null) {
            engine.recordDiscoveryFailure(
                documentUri.toString(),
                displayName,
                "Unsupported file type${document.mimeType?.let { ": $it" }.orEmpty()}",
                Long.MAX_VALUE,
                folderUri
            )
            ImportStatusNotifier.notifyChanged()
            return
        }

        try {
            val providerSize = document.sizeBytes
            if (providerSize > DocumentScanner.MAX_FILE_SIZE_BYTES) {
                engine.recordDiscoveryFailure(
                    documentUri.toString(),
                    displayName,
                    "File exceeds the 50 MB import limit",
                    Long.MAX_VALUE,
                    folderUri
                )
                ImportStatusNotifier.notifyChanged()
                return
            }
            // Same size and modified time as the stored document: nothing to read.
            val modifiedAt = document.lastModified.takeIf { it > 0L }
            val unchangedDocumentId = FolderSyncPlanner.unchangedDocumentId(
                known = knownByUri[documentUri.toString()],
                providerSizeBytes = providerSize,
                providerModifiedAt = modifiedAt
            )
            if (unchangedDocumentId != null) {
                currentDocumentIdByUri[documentUri.toString()] = unchangedDocumentId
                return
            }
            val hash = applicationContext.contentResolver.openInputStream(documentUri)
                ?.use(DocumentScanner::computeSha256AndSize)
                ?: throw FileNotFoundException("Unable to open persisted document URI")
            if (!DocumentScanner.isSizeAllowed(hash.sizeBytes)) {
                engine.recordDiscoveryFailure(
                    documentUri.toString(),
                    displayName,
                    "File is empty or exceeds the 50 MB import limit",
                    Long.MAX_VALUE,
                    folderUri
                )
                ImportStatusNotifier.notifyChanged()
                return
            }
            if (mimeType == "text/plain" && !DocumentScanner.isPlainTextSizeAllowed(hash.sizeBytes)) {
                engine.recordDiscoveryFailure(
                    documentUri.toString(),
                    displayName,
                    "Plain-text files are limited to 1 MiB",
                    Long.MAX_VALUE,
                    folderUri
                )
                ImportStatusNotifier.notifyChanged()
                return
            }
            val discovery = engine.discover(
                ScannedFile(
                    uri = documentUri.toString(),
                    displayName = displayName,
                    mimeType = mimeType,
                    sha256 = hash.sha256,
                    sizeBytes = hash.sizeBytes,
                    modifiedAt = modifiedAt,
                    folderUri = folderUri
                )
            )
            if (discovery is DiscoveryResult.Queued) {
                currentDocumentIdByUri[documentUri.toString()] = discovery.documentId
            }
            ImportStatusNotifier.notifyChanged()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (tooLarge: DocumentScanner.FileTooLargeException) {
            engine.recordDiscoveryFailure(
                documentUri.toString(),
                displayName,
                tooLarge.message.orEmpty(),
                Long.MAX_VALUE,
                folderUri
            )
            ImportStatusNotifier.notifyChanged()
        } catch (unavailable: SecurityException) {
            onTransientFailure()
            engine.recordDiscoveryUnavailable(documentUri.toString(), displayName, unavailable.safeMessage(), folderUri)
            ImportStatusNotifier.notifyChanged()
        } catch (unavailable: FileNotFoundException) {
            onTransientFailure()
            engine.recordDiscoveryUnavailable(documentUri.toString(), displayName, unavailable.safeMessage(), folderUri)
            ImportStatusNotifier.notifyChanged()
        } catch (failure: Exception) {
            onTransientFailure()
            engine.recordDiscoveryFailure(documentUri.toString(), displayName, failure.safeMessage(), folderUri = folderUri)
            ImportStatusNotifier.notifyChanged()
        }
    }

    /** Processes persisted rows only, so a stopped worker can resume Pass A without re-discovery. */
    private suspend fun runPendingPassA(): Int = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val pendingFiles = dbHelper.readableDatabase.rawQuery(
            """
            SELECT uri, display_name, mime_type, sha256, size_bytes, file_modified_at, folder_uri
            FROM documents d
            WHERE d.pass_a_done_at IS NULL AND d.deleted_at IS NULL
              AND (
                  d.folder_uri IS NULL OR EXISTS (
                      SELECT 1 FROM folders selected_folder
                      WHERE selected_folder.uri = d.folder_uri AND selected_folder.selected = 1
                  )
              )
              AND NOT EXISTS (
                  SELECT 1 FROM import_failures f
                  WHERE f.uri = d.uri AND (
                      (f.stage = 'pass_a' AND f.retry_after > ?)
                      OR
                      (f.stage = 'pass_a_deferred' AND f.retry_after > ?)
                      OR f.stage IN ('pass_a_unsupported', 'pass_a_locked', 'pass_a_unreadable')
                  )
              )
            ORDER BY d.added_at ASC
            LIMIT $PASS_A_BATCH_SIZE
            """.trimIndent(),
            arrayOf(now.toString(), now.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ScannedFile(
                            uri = cursor.getString(0),
                            displayName = cursor.getString(1),
                            mimeType = DocumentScanner.passAMimeType(cursor.getString(2), cursor.getString(1)),
                            sha256 = cursor.getString(3),
                            sizeBytes = cursor.getLong(4),
                            modifiedAt = if (cursor.isNull(5)) null else cursor.getLong(5),
                            folderUri = if (cursor.isNull(6)) null else cursor.getString(6)
                        )
                    )
                }
            }
        }

        if (quietSync && pendingFiles.isNotEmpty()) {
            runCatching { setForeground(createForegroundInfo("Indexing local documents", 0, 0)) }
        }
        var processedCount = 0
        pendingFiles.forEach { file ->
            ensureActive()
            try {
                engine.executePassA(file, extractPages(file))
                processedCount++
                ImportStatusNotifier.notifyChanged()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (locked: PdfExtractionHelper.LockedPdfException) {
                engine.recordLockedPassA(file, locked.safeMessage())
                ImportStatusNotifier.notifyChanged()
            } catch (unreadable: PdfExtractionHelper.PdfRenderOutOfMemoryException) {
                engine.recordUnreadablePassA(file, unreadable.safeMessage())
                ImportStatusNotifier.notifyChanged()
            } catch (tooLarge: PlainTextTooLargeException) {
                engine.recordUnsupportedPassA(file, tooLarge.safeMessage())
                ImportStatusNotifier.notifyChanged()
            } catch (unavailable: SecurityException) {
                engine.recordUnavailablePassA(file, unavailable.safeMessage())
                ImportStatusNotifier.notifyChanged()
            } catch (unavailable: FileNotFoundException) {
                engine.recordUnavailablePassA(file, unavailable.safeMessage())
                ImportStatusNotifier.notifyChanged()
            } catch (failure: Exception) {
                // executePassA records transaction failures itself; extraction failures arrive
                // here first and are persisted against the same durable Pass-A row.
                engine.recordPassAFailure(file, failure.safeMessage())
                ImportStatusNotifier.notifyChanged()
            }
        }
        processedCount
    }

    private suspend fun extractPages(file: ScannedFile): ExtractedDocument = when {
        file.mimeType == "text/plain" -> ExtractedDocument(
            pages = listOf(ExtractedPage(
                pageNumber = null,
                text = readPlainText(Uri.parse(file.uri)),
                hasTextLayer = true
            )),
            totalPageCount = 1
        )
        file.mimeType == "application/pdf" -> extractPdf(Uri.parse(file.uri))
        OfficeExtractionHelper.isOfficeMimeType(file.mimeType) -> {
            OfficeExtractionHelper.extractOfficeDocument(applicationContext, Uri.parse(file.uri), file.mimeType)
        }
        else -> ExtractedDocument(pages = listOf(extractImage(Uri.parse(file.uri))), totalPageCount = 1)
    }

    private fun readPlainText(uri: Uri): String = applicationContext.contentResolver.openInputStream(uri)
        ?.use { input ->
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(TEXT_READ_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (result.size().toLong() + count.toLong() > DocumentScanner.MAX_PLAIN_TEXT_BYTES) {
                    throw PlainTextTooLargeException()
                }
                result.write(buffer, 0, count)
            }
            result.toString(Charsets.UTF_8.name())
        }
        ?: throw FileNotFoundException("Unable to open persisted document URI")

    private suspend fun extractImage(uri: Uri): ExtractedPage {
        val decoded = decodeBoundedBitmap(uri)
        val scaled = ImageOcrHelper.scaleForOcr(decoded)
        try {
            val extracted = imageExtractor.extract(scaled)
            return ExtractedPage(
                pageNumber = 1,
                text = extracted.text,
                hasTextLayer = false,
                ocrConfidence = extracted.ocrConfidence,
                qrCodes = extracted.qrCodes,
                ocrSpans = extracted.ocrSpans
            )
        } finally {
            if (scaled !== decoded && !scaled.isRecycled) scaled.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    private suspend fun extractPdf(uri: Uri): ExtractedDocument {
        val tempPdf = File.createTempFile("m0-ingest-", ".pdf", applicationContext.cacheDir)
        try {
            applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                tempPdf.outputStream().use { output -> copyWithSizeCap(input, output) }
            } ?: throw FileNotFoundException("Unable to open persisted PDF URI")

            return PdfExtractionHelper.extractPdf(applicationContext, tempPdf) { bitmap -> imageExtractor.extract(bitmap) }
        } finally {
            // This is only the renderer's private cache copy; the user's SAF original is never
            // modified or retained by M0 after a render pass.
            if (tempPdf.exists() && !tempPdf.delete()) tempPdf.deleteOnExit()
        }
    }

    private fun decodeBoundedBitmap(uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only decode always returns null, so the null check belongs to the stream, not
        // to the decode. Checking the decode result rejected every image as "unable to open".
        val boundsStream = applicationContext.contentResolver.openInputStream(uri)
            ?: throw FileNotFoundException("Unable to open persisted image URI")
        boundsStream.use { input -> BitmapFactory.decodeStream(input, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Android could not decode this image format")
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = samplingFor(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return applicationContext.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, options)
        } ?: throw IllegalArgumentException("Android could not decode this image format")
    }

    private fun samplingFor(width: Int, height: Int): Int {
        var sample = 1
        while (width / sample > ImageOcrHelper.MAX_DIMENSION_PX * 2 ||
            height / sample > ImageOcrHelper.MAX_DIMENSION_PX * 2
        ) {
            sample *= 2
        }
        return sample
    }

    private fun copyWithSizeCap(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var copied = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            copied += read
            if (copied > DocumentScanner.MAX_FILE_SIZE_BYTES) {
                throw DocumentScanner.FileTooLargeException(copied)
            }
            output.write(buffer, 0, read)
        }
    }

    private fun selectedPassAProgress(): PassAProgress = dbHelper.readableDatabase.rawQuery(
        """
        SELECT COUNT(*), COALESCE(SUM(CASE WHEN pass_a_done_at IS NOT NULL THEN 1 ELSE 0 END), 0)
        FROM documents d
        WHERE d.deleted_at IS NULL
          AND EXISTS (
              SELECT 1 FROM folders selected_folder
              WHERE selected_folder.uri = d.folder_uri AND selected_folder.selected = 1
          )
        """.trimIndent(),
        null
    ).use { cursor ->
        if (cursor.moveToFirst()) PassAProgress(cursor.getInt(1), cursor.getInt(0)) else PassAProgress(0, 0)
    }

    private fun createForegroundInfo(message: String, completed: Int, total: Int): ForegroundInfo {
        val notificationManager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "MyMemo local import",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("MyMemo is indexing on this device")
            .setContentText(if (total > 0) "$message ($completed of $total)" else message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total, completed.coerceAtMost(total), total <= 0)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun hasRetryableLocalWork(): Boolean {
        val db = dbHelper.readableDatabase
        val pendingPassA = db.rawQuery(
            """
            SELECT 1 FROM documents d
            WHERE d.pass_a_done_at IS NULL AND d.deleted_at IS NULL
              AND (
                  d.folder_uri IS NULL OR EXISTS (
                      SELECT 1 FROM folders selected_folder
                      WHERE selected_folder.uri = d.folder_uri AND selected_folder.selected = 1
                  )
              )
              AND NOT EXISTS (
                  SELECT 1 FROM import_failures f
                  WHERE f.uri = d.uri AND f.stage IN ('pass_a_unsupported', 'pass_a_locked', 'pass_a_unreadable')
              )
            LIMIT 1
            """.trimIndent(),
            null
        ).use { it.moveToFirst() }
        if (pendingPassA) return true

        return db.rawQuery(
            "SELECT 1 FROM import_failures WHERE stage = 'discovery' AND retry_after IS NOT NULL AND retry_after < ? LIMIT 1",
            arrayOf(Long.MAX_VALUE.toString())
        ).use { it.moveToFirst() }
    }

    private fun Exception.safeMessage(): String = (message ?: javaClass.simpleName).take(MAX_FAILURE_REASON_LENGTH)

    private class PlainTextTooLargeException : IllegalArgumentException("Plain-text files are limited to 1 MiB")

    /** What one selected folder's listing found, kept so replaced versions can be resolved after Pass A. */
    private class FolderScan(val folderUri: String) {
        val seenUris = HashSet<String>()
        val currentDocumentIdByUri = HashMap<String, Long>()
        var enumerationComplete = false
        /** Some item could not be read this scan; missing-file removal waits for a clean scan. */
        var hadTransientFailure = false
    }

    private data class PassAProgress(val completed: Int, val total: Int)

    private companion object {
        /** Android's own "storage full" level is 500 MB on stock builds; stop well before it. */
        const val MIN_FREE_BYTES_FOR_INDEXING = 256L * 1024L * 1024L
        const val PASS_A_BATCH_SIZE = 20
        const val COPY_BUFFER_SIZE = 8192
        const val TEXT_READ_BUFFER_SIZE = 8192
        const val MAX_FAILURE_REASON_LENGTH = 500
        const val TAG = "M0Sync"

        /** Stays under SQLite's 999 bound-variable limit on older Android builds. */
        const val SOFT_DELETE_BATCH_SIZE = 400
        const val NOTIFICATION_ID = 1001
        const val NOTIFICATION_CHANNEL_ID = "m0_local_ingestion"
        const val PROGRESS_CURRENT = "pass_a_current"
        const val PROGRESS_TOTAL = "pass_a_total"
    }
}
