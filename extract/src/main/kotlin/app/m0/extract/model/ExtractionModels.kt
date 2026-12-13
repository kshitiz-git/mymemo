package app.m0.extract.model

enum class EntityType(val dbKey: String) {
    GSTIN("GSTIN"),
    PAN("PAN"),
    AADHAAR("AADHAAR"),
    IFSC("IFSC"),
    ACCOUNT_NO("ACCOUNT_NO"),
    DATE("DATE"),
    PHONE("PHONE"),
    EMAIL("EMAIL"),
    GENERIC_POLICY("GENERIC_POLICY"),
    QR("QR")
}

enum class ChecksumStatus(val code: Int) {
    PASSED(1),
    FAILED(0),
    NOT_APPLICABLE(-1)
}

data class RawCandidate(
    val type: EntityType,
    val rawValue: String,
    val normalisedValue: String,
    val charStart: Int,
    val charEnd: Int,
    val pageNumber: Int? = null,
    val wasRepaired: Boolean = false,
    val ocrConfidence: Double = 1.0
)

data class ValidatedCandidate(
    val candidate: RawCandidate,
    val checksumStatus: ChecksumStatus,
    val label: String? = null,
    val contextScore: Double = 0.0,
    val confidence: Double = 0.0,
    val isConfident: Boolean = false,
    val validFromEpochMs: Long? = null
)

data class DateInterpretation(
    val value: String,
    val epochMs: Long
)

data class ExtractedEntityResult(
    val type: EntityType,
    val value: String?,
    val valueMasked: String?,
    val label: String?,
    val page: Int?,
    val charStart: Int,
    val charEnd: Int,
    val confidence: Double,
    val checksumOk: Int,
    val validFrom: Long? = null,
    val isCurrent: Boolean = true,
    val supersededById: Long? = null,
    // DATE entities retain every parsed interpretation; their source provenance
    // is carried by this result's page/charStart/charEnd fields.
    val isDateAmbiguous: Boolean = false,
    val dateInterpretations: List<DateInterpretation> = emptyList()
)

/**
 * OCR engine confidence (0.0-1.0) for one recognised word-sized unit, positioned in the raw page
 * text that is handed to the extractor. [charEnd] is exclusive. The extractor scores an
 * identifier with the confidence of the units its characters sit in, not with the page average.
 */
data class OcrSpanConfidence(
    val charStart: Int,
    val charEnd: Int,
    val confidence: Double
)
