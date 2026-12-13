package app.m0.ingest.extractor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import app.m0.ingest.model.ExtractedDocument
import app.m0.ingest.model.ExtractedPage
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.math.min

object PdfExtractionHelper {

    const val MAX_PAGES_V1 = 50
    const val DEFAULT_DPI_SCALE = 200 / 72f // ~200 DPI scale from 72 pt base
    const val MAX_RENDER_DIMENSION_PX = 4096

    /**
     * Reads native PDF text first. Only blank/unavailable page text is rendered and OCR'd; PDF
     * text-layer extraction is never represented as OCR. Password-protected PDFs are surfaced as
     * a typed durable state by the worker rather than being retried continuously.
     */
    suspend fun extractPdf(
        context: Context,
        pdfFile: File,
        imageProcessor: suspend (Bitmap) -> ImageExtraction
    ): ExtractedDocument {
        val textLayer = extractTextLayers(context, pdfFile)
        val processedPageCount = min(textLayer.totalPageCount, MAX_PAGES_V1)
        val pageResults = ArrayList<ExtractedPage>(processedPageCount)
        if (processedPageCount == 0) {
            return ExtractedDocument(
                pages = emptyList(),
                totalPageCount = textLayer.totalPageCount,
                isTruncated = false
            )
        }

        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(pfd)
        try {
            for (pageIndex in 0 until processedPageCount) {
                currentCoroutineContext().ensureActive()
                val pageText = textLayer.textForPage(pageIndex)
                if (pageText.isNotBlank()) {
                    pageResults += ExtractedPage(
                        pageNumber = pageIndex + 1,
                        text = pageText,
                        hasTextLayer = true
                    )
                } else {
                    val extracted = renderAndExtractWithOomRecovery(renderer, pageIndex, imageProcessor)
                    pageResults += ExtractedPage(
                        pageNumber = pageIndex + 1,
                        text = extracted.text,
                        hasTextLayer = false,
                        ocrConfidence = extracted.ocrConfidence,
                        qrCodes = extracted.qrCodes,
                        ocrSpans = extracted.ocrSpans
                    )
                }
            }
        } finally {
            renderer.close()
            pfd.close()
        }

        return ExtractedDocument(
            pages = pageResults,
            totalPageCount = textLayer.totalPageCount,
            isTruncated = textLayer.totalPageCount > MAX_PAGES_V1
        )
    }

    private fun extractTextLayers(context: Context, pdfFile: File): PdfTextLayer {
        PDFBoxResourceLoader.init(context.applicationContext)
        val document = try {
            PDDocument.load(pdfFile)
        } catch (locked: InvalidPasswordException) {
            throw LockedPdfException(locked.message ?: "PDF is password protected")
        }
        try {
            val totalPageCount = document.numberOfPages
            val strippedText = PDFTextStripper()
            val pages = buildList {
                for (pageNumber in 1..min(totalPageCount, MAX_PAGES_V1)) {
                    strippedText.startPage = pageNumber
                    strippedText.endPage = pageNumber
                    add(strippedText.getText(document).trim())
                }
            }
            return PdfTextLayer(totalPageCount, pages)
        } finally {
            document.close()
        }
    }

    private suspend fun renderAndExtractWithOomRecovery(
        renderer: PdfRenderer,
        pageIndex: Int,
        imageProcessor: suspend (Bitmap) -> ImageExtraction
    ): ImageExtraction = try {
        renderAndExtract(renderer, pageIndex, DEFAULT_DPI_SCALE, imageProcessor)
    } catch (firstOom: OutOfMemoryError) {
        try {
            renderAndExtract(renderer, pageIndex, DEFAULT_DPI_SCALE / 2f, imageProcessor)
        } catch (secondOom: OutOfMemoryError) {
            throw PdfRenderOutOfMemoryException(pageIndex + 1, secondOom)
        }
    }

    private suspend fun renderAndExtract(
        renderer: PdfRenderer,
        pageIndex: Int,
        requestedScale: Float,
        imageProcessor: suspend (Bitmap) -> ImageExtraction
    ): ImageExtraction {
        val page = renderer.openPage(pageIndex)
        try {
            val scale = min(
                requestedScale,
                MAX_RENDER_DIMENSION_PX.toFloat() / maxOf(page.width, page.height).coerceAtLeast(1)
            )
            val width = (page.width * scale).toInt().coerceAtLeast(1)
            val height = (page.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return imageProcessor(bitmap)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } finally {
            page.close()
        }
    }

    class LockedPdfException(message: String) : IllegalStateException(message)

    class PdfRenderOutOfMemoryException(pageNumber: Int, cause: OutOfMemoryError) :
        IllegalStateException("PDF page $pageNumber could not be rendered within local memory limits", cause)

    private data class PdfTextLayer(
        val totalPageCount: Int,
        val pages: List<String>
    ) {
        fun textForPage(pageIndex: Int): String = pages.getOrElse(pageIndex) { "" }
    }
}
