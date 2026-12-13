package app.m0.ingest.model

import app.m0.extract.model.OcrSpanConfidence

data class ScannedFile(
    val uri: String,
    val displayName: String,
    val mimeType: String,
    val sha256: String,
    val sizeBytes: Long,
    val modifiedAt: Long? = null,
    /** Persisted tree URI that granted access to this document, if it came from SAF. */
    val folderUri: String? = null
)

data class ExtractedQrCode(
    val format: String,
    val rawValue: String,
    val parsedKind: String? = null,
    val parsedLabel: String? = null,
    val boundsJson: String? = null
)

data class ExtractedPage(
    val pageNumber: Int?,
    val text: String,
    val hasTextLayer: Boolean,
    /** Null means the local extractor did not provide a meaningful confidence value. */
    val ocrConfidence: Double? = null,
    val qrCodes: List<ExtractedQrCode> = emptyList(),
    /** Per-word OCR confidence against [text] offsets; empty for a text layer or no OCR detail. */
    val ocrSpans: List<OcrSpanConfidence> = emptyList()
)

/** Pass-A output with the source document's real page metadata, not only processed pages. */
data class ExtractedDocument(
    val pages: List<ExtractedPage>,
    val totalPageCount: Int = pages.size,
    val isTruncated: Boolean = false
)

data class TextChunk(
    val pageNumber: Int?,
    val ordinal: Int,
    val text: String,
    val charStart: Int,
    val charEnd: Int
)

data class IngestionProgress(
    val passACompleted: Int,
    val passATotal: Int,
    val isPassAComplete: Boolean,
    val passBCompleted: Int,
    val passBTotal: Int,
    val isPassBComplete: Boolean
)
