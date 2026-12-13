package app.m0.eval

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import app.m0.core.data.repository.SqliteMemoryRepository
import app.m0.core.domain.model.Category
import app.m0.ingest.engine.DiscoveryResult
import app.m0.ingest.engine.TwoPassIngestionEngine
import app.m0.ingest.extractor.ImageOcrHelper
import app.m0.ingest.extractor.MlKitImageExtractor
import app.m0.ingest.extractor.OfficeExtractionHelper
import app.m0.ingest.extractor.PdfExtractionHelper
import app.m0.ingest.model.ExtractedDocument
import app.m0.ingest.model.ExtractedPage
import app.m0.ingest.model.ScannedFile
import app.m0.ingest.scanner.DocumentScanner
import java.io.File

/**
 * Puts one manifest document through the same Pass A the app runs: discover, extract, then
 * `TwoPassIngestionEngine.executePassA`. Typed memories go through `SqliteMemoryRepository`, wired
 * to the same identifier indexer `M0Application` uses.
 *
 * The extraction step mirrors the private `IngestionWorker.extractPages` because the worker needs a
 * persisted SAF tree and WorkManager, neither of which a pushed test corpus has. If the worker's
 * extraction changes, this must change with it; promoting `extractPages` to a public type in
 * `:ingest` would remove the copy (see EVAL_GOLDEN_SET.md, "Hooks").
 *
 * Failures are thrown with a short code message (`file_missing`, `unsupported_type`, ...) so the
 * report can name the cause without printing content.
 */
class CorpusIngestor(
    private val context: Context,
    private val engine: TwoPassIngestionEngine,
    private val memories: SqliteMemoryRepository
) {
    private val imageExtractor = MlKitImageExtractor()

    /** Returns the database document id. */
    suspend fun ingest(document: EvalDocument, corpusDir: File): Long = when (document.kind) {
        DocKind.MEMORY -> ingestMemory(document)
        DocKind.FILE -> ingestFile(document, corpusDir)
    }

    private suspend fun ingestMemory(document: EvalDocument): Long {
        val category = Category.entries.firstOrNull { it.name.equals(document.category, ignoreCase = true) }
            ?: Category.Notes
        val item = memories.addTypedMemory(document.text.orEmpty(), category)
        return item.source?.documentId?.removePrefix("doc_")?.toLongOrNull()
            ?: throw IllegalStateException("memory_without_document")
    }

    private suspend fun ingestFile(document: EvalDocument, corpusDir: File): Long {
        val file = File(corpusDir, document.file.orEmpty())
        // The manifest parser rejects absolute and `..` paths; this keeps a symlink from escaping too.
        check(file.canonicalPath.startsWith(corpusDir.canonicalPath + File.separator)) { "path_outside_corpus" }
        check(file.isFile) { "file_missing" }
        val mime = DocumentScanner.supportedMimeType(null, file.name) ?: throw IllegalStateException("unsupported_type")
        val hash = file.inputStream().use(DocumentScanner::computeSha256AndSize)
        check(DocumentScanner.isSizeAllowed(hash.sizeBytes)) { "file_size_rejected" }
        check(mime != "text/plain" || DocumentScanner.isPlainTextSizeAllowed(hash.sizeBytes)) { "text_too_large" }

        val scanned = ScannedFile(
            uri = Uri.fromFile(file).toString(),
            displayName = file.name,
            mimeType = mime,
            sha256 = hash.sha256,
            sizeBytes = hash.sizeBytes,
            modifiedAt = file.lastModified().takeIf { it > 0L }
        )
        when (engine.discover(scanned)) {
            is DiscoveryResult.Queued -> Unit
            DiscoveryResult.FreeTierCapReached -> throw IllegalStateException("free_tier_cap")
        }
        return engine.executePassA(scanned, extract(scanned, file))
    }

    private suspend fun extract(scanned: ScannedFile, file: File): ExtractedDocument = when {
        scanned.mimeType == "text/plain" -> ExtractedDocument(
            pages = listOf(ExtractedPage(pageNumber = null, text = file.readText(Charsets.UTF_8), hasTextLayer = true)),
            totalPageCount = 1
        )

        scanned.mimeType == "application/pdf" ->
            PdfExtractionHelper.extractPdf(context, file) { bitmap -> imageExtractor.extract(bitmap) }

        OfficeExtractionHelper.isOfficeMimeType(scanned.mimeType) ->
            OfficeExtractionHelper.extractOfficeDocument(context, Uri.fromFile(file), scanned.mimeType)

        else -> ExtractedDocument(pages = listOf(extractImage(file)), totalPageCount = 1)
    }

    private suspend fun extractImage(file: File): ExtractedPage {
        val decoded = decodeBounded(file)
        val scaled = ImageOcrHelper.scaleForOcr(decoded)
        try {
            val extracted = imageExtractor.extract(scaled)
            return ExtractedPage(
                pageNumber = 1,
                text = extracted.text,
                hasTextLayer = false,
                ocrConfidence = extracted.ocrConfidence,
                qrCodes = extracted.qrCodes
            )
        } finally {
            if (scaled !== decoded && !scaled.isRecycled) scaled.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    private fun decodeBounded(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "image_undecodable" }
        var sample = 1
        while (bounds.outWidth / sample > ImageOcrHelper.MAX_DIMENSION_PX * 2 ||
            bounds.outHeight / sample > ImageOcrHelper.MAX_DIMENSION_PX * 2
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.path, options) ?: throw IllegalStateException("image_undecodable")
    }
}
