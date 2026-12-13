package app.m0.ingest.extractor

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import app.m0.extract.model.OcrSpanConfidence
import app.m0.ingest.model.ExtractedQrCode
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Result from one locally decoded bitmap. [ocrConfidence] is the length-weighted mean of ML Kit's
 * per-element confidence and [ocrSpans] carries each element's value against [text] offsets.
 */
data class ImageExtraction(
    val text: String,
    val ocrConfidence: Double? = null,
    val qrCodes: List<ExtractedQrCode> = emptyList(),
    val ocrSpans: List<OcrSpanConfidence> = emptyList()
)

/**
 * Owns short-lived ML Kit clients. Each recognizer is closed in a finally block so a background
 * import does not retain native resources after a page or image is processed.
 */
class MlKitImageExtractor {

    suspend fun extract(bitmap: Bitmap): ImageExtraction {
        val image = InputImage.fromBitmap(bitmap, 0)
        val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val recognised = try {
            textRecognizer.process(image).awaitCancellable()
        } finally {
            textRecognizer.close()
        }
        val recognisedLines = recognised.textBlocks.flatMap { it.lines }
        val boxes = recognisedLines.mapNotNull { it.boundingBox }
        // Row order needs every line's box; without them ML Kit's own block order is kept.
        val ordered = if (boxes.size == recognisedLines.size && recognisedLines.isNotEmpty()) {
            orderByRows(recognisedLines.mapIndexed { index, line ->
                val box = boxes[index]
                // Corner points run clockwise from the text's top-left: 0 -> 1 is the top edge, 0 -> 3 the left edge.
                val corners = line.cornerPoints
                val tilted = corners != null && corners.size == 4
                OcrLine(
                    text = line.text,
                    left = box.left, top = box.top, right = box.right, bottom = box.bottom,
                    elements = line.elements.map { element -> OcrElement(element.text, element.confidence) },
                    angle = if (tilted) Math.toDegrees(
                        Math.atan2((corners!![1].y - corners[0].y).toDouble(), (corners[1].x - corners[0].x).toDouble())
                    ) else 0.0,
                    lineHeight = if (tilted) Math.hypot(
                        (corners!![3].x - corners[0].x).toDouble(), (corners[3].y - corners[0].y).toDouble()
                    ).toInt().coerceAtLeast(1) else box.bottom - box.top
                )
            })
        } else {
            OrderedOcrText(
                text = recognised.text,
                elements = recognisedLines.flatMap { line ->
                    line.elements.map { element -> OcrElement(element.text, element.confidence) }
                }
            )
        }
        val text = ordered.text
        val confidence = OcrConfidenceMapper.map(pageText = text, elements = ordered.elements)

        val barcodeScanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().build()
        )
        val qrCodes = try {
            barcodeScanner.process(image).awaitCancellable()
                .mapNotNull { barcode ->
                    barcode.rawValue?.takeIf(String::isNotBlank)?.let { rawValue ->
                        BarcodeScanHelper.parseBarcode(
                            rawValue = rawValue,
                            format = barcode.formatName(),
                            boundsJson = barcode.boundsJson(bitmap.width, bitmap.height)
                        )
                    }
                }
        } finally {
            barcodeScanner.close()
        }

        return ImageExtraction(
            text = text,
            ocrConfidence = confidence.pageConfidence,
            qrCodes = qrCodes,
            ocrSpans = confidence.spans
        )
    }
}

private suspend fun <T> Task<T>.awaitCancellable(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { result ->
        if (continuation.isActive) continuation.resume(result)
    }
    addOnFailureListener { failure ->
        if (continuation.isActive) continuation.resumeWithException(failure)
    }
    addOnCanceledListener {
        if (continuation.isActive) continuation.cancel()
    }
    // ML Kit's Task API has no reliable per-operation cancellation. Guarding callbacks above
    // makes coroutine cancellation safe; the recognizer is still closed by the caller's finally.
}

private fun Barcode.boundsJson(bitmapWidth: Int, bitmapHeight: Int): String? = boundingBox?.let { bounds ->
    normalizedBoundsJson(
        left = bounds.left,
        top = bounds.top,
        right = bounds.right,
        bottom = bounds.bottom,
        bitmapWidth = bitmapWidth,
        bitmapHeight = bitmapHeight
    )
}

/**
 * The marker makes new bounds safely portable across preview render resolutions. Legacy pixel
 * bounds intentionally remain unmarked and are never interpreted as normalized coordinates.
 */
internal fun normalizedBoundsJson(
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    bitmapWidth: Int,
    bitmapHeight: Int
): String? {
    if (bitmapWidth <= 0 || bitmapHeight <= 0) return null
    val safeLeft = left.coerceIn(0, bitmapWidth)
    val safeTop = top.coerceIn(0, bitmapHeight)
    val safeRight = right.coerceIn(0, bitmapWidth)
    val safeBottom = bottom.coerceIn(0, bitmapHeight)
    if (safeLeft >= safeRight || safeTop >= safeBottom) return null

    return "{\"coordinateSpace\":\"normalized_v1\",\"left\":${safeLeft.normalizedBy(bitmapWidth)}," +
        "\"top\":${safeTop.normalizedBy(bitmapHeight)},\"right\":${safeRight.normalizedBy(bitmapWidth)}," +
        "\"bottom\":${safeBottom.normalizedBy(bitmapHeight)}}"
}

private fun Int.normalizedBy(dimension: Int): String =
    String.format(Locale.US, "%.6f", toFloat() / dimension.toFloat())

private fun Barcode.formatName(): String = when (format) {
    Barcode.FORMAT_QR_CODE -> "QR_CODE"
    Barcode.FORMAT_AZTEC -> "AZTEC"
    Barcode.FORMAT_CODABAR -> "CODABAR"
    Barcode.FORMAT_CODE_39 -> "CODE_39"
    Barcode.FORMAT_CODE_93 -> "CODE_93"
    Barcode.FORMAT_CODE_128 -> "CODE_128"
    Barcode.FORMAT_DATA_MATRIX -> "DATA_MATRIX"
    Barcode.FORMAT_EAN_8 -> "EAN_8"
    Barcode.FORMAT_EAN_13 -> "EAN_13"
    Barcode.FORMAT_ITF -> "ITF"
    Barcode.FORMAT_PDF417 -> "PDF417"
    Barcode.FORMAT_UPC_A -> "UPC_A"
    Barcode.FORMAT_UPC_E -> "UPC_E"
    else -> "UNKNOWN"
}
