package app.m0.intelligence.model

enum class QueryRoute(val key: String) {
    EXACT("exact"),
    LOOKUP("lookup"),
    VAGUE("vague")
}

data class RouterDecision(
    val route: QueryRoute,
    val matchedAlias: String? = null,
    val entityType: String? = null,
    val qualifiers: List<String> = emptyList(),
    val cleanQuery: String = ""
)

sealed interface AnswerOutcome {
    data class Found(
        val value: String,
        val valueMasked: String? = null,
        val label: String? = null,
        val documentId: Long = 0,
        val documentName: String = "",
        val page: Int? = null,
        val confidence: Double = 1.0,
        val latencyMs: Long = 0,
        /** Raw bounds persisted by the QR scanner, passed through only for source navigation. */
        val qrBoundsJson: String? = null
    ) : AnswerOutcome

    data class Ambiguous(
        val candidates: List<Found>,
        val latencyMs: Long = 0
    ) : AnswerOutcome

    data class NotFound(
        val reason: String = "I've never been given this.",
        val latencyMs: Long = 0
    ) : AnswerOutcome
}

data class RankedChunk(
    val chunkId: Long,
    val documentId: Long,
    val documentName: String,
    val page: Int?,
    val text: String,
    val score: Double
)
