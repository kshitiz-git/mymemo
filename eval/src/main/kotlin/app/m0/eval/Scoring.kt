package app.m0.eval

import kotlin.math.ceil

/** One thing a query returned, reduced to what scoring needs. [docId] is the manifest id. */
data class Candidate(
    val docId: String?,
    val page: Int?,
    val value: String,
    val label: String?,
    val hasQrBounds: Boolean
)

/** The pipeline's answer to one query, already mapped to manifest ids. Android-free. */
data class Snapshot(
    val state: AnswerState,
    /** Route the router chose for this text (EXACT, LOOKUP or VAGUE). */
    val route: String,
    val candidates: List<Candidate>,
    val latencyNanos: Long
)

data class QueryResult(
    val id: String,
    val section: Section,
    val routeExpected: String,
    val routeActual: String,
    val stateExpected: AnswerState,
    val stateActual: AnswerState,
    /** The assertion that defines this section's metric. Null for cross-source, which uses [recallAt8]. */
    val sectionOk: Boolean?,
    val recallAt8: Double?,
    /** A wrong identifier was presented (HARD GATE: must be zero across the whole run). */
    val falseAnswer: Boolean,
    /** Failure codes. Empty means every assertion of the query held. Never contains a value. */
    val reasons: List<String>,
    val candidateCount: Int,
    /** Short hash of the first returned value, so runs can be diffed without printing it. */
    val valueHash: String?,
    val latencyMs: Double
) {
    val routeOk: Boolean get() = routeExpected.equals(routeActual, ignoreCase = true)
    val stateOk: Boolean get() = stateExpected == stateActual
    val pass: Boolean get() = reasons.isEmpty()
}

object Scoring {

    /** Cross-source recall is measured over the first eight documents (RETRIEVAL_SPEC.md section 4). */
    const val TOP_K = 8

    fun judge(query: EvalQuery, snapshot: Snapshot, manifest: Manifest): QueryResult {
        val reasons = linkedSetOf<String>()
        val expect = query.expect
        val candidates = snapshot.candidates
        val top = candidates.firstOrNull()
        val values = candidates.map { it.value }.distinct()
        val expectedDocs = expect.expectedDocuments.toSet()

        if (!snapshot.route.equals(query.route, ignoreCase = true)) reasons += "route_mismatch"
        // A must-not-answer query reports its own, more specific codes below.
        if (query.section != Section.MUST_NOT && snapshot.state != query.state) reasons += "state_mismatch"

        var sectionOk: Boolean? = null
        var recall: Double? = null

        if (candidates.isEmpty() && query.state != AnswerState.NOT_FOUND) {
            reasons += "no_answer"
            sectionOk = false
            if (query.section == Section.CROSS_SOURCE) recall = 0.0
        } else {
            when (query.section) {
                Section.EXACT -> {
                    val ok = snapshot.state != AnswerState.NOT_FOUND && values == listOf(expect.value)
                    if (!ok) reasons += valueFailure(values, listOfNotNull(expect.value))
                    if (expect.document != null && top?.docId != expect.document) reasons += "wrong_document"
                    sectionOk = ok
                }

                Section.HISTORY -> {
                    val wanted = expect.value
                    val forbidden = values.any { it in expect.forbidValues }
                    val ok = wanted != null && wanted in values && !forbidden
                    if (forbidden) reasons += "forbidden_value"
                    if (wanted == null || wanted !in values) reasons += valueFailure(values, listOfNotNull(wanted))
                    sectionOk = ok
                }

                Section.OBJECT -> {
                    val docOk = top?.docId in expectedDocs
                    val qrOk = !expect.qr || top?.hasQrBounds == true
                    if (!docOk) reasons += "wrong_document"
                    if (!qrOk) reasons += "no_qr_bounds"
                    sectionOk = docOk && qrOk
                }

                Section.PROVENANCE -> {
                    val returned = candidates.map { it.docId }.toSet()
                    val docOk = returned == expectedDocs
                    val pageOk = expect.page == null ||
                        candidates.any { it.docId in expectedDocs && it.page == expect.page }
                    if (!docOk) reasons += "wrong_document"
                    if (!pageOk) reasons += "wrong_page"
                    sectionOk = docOk && pageOk
                }

                Section.CROSS_SOURCE -> {
                    val returnedAll = candidates.mapNotNull { it.docId }.distinct()
                    val inTopK = candidates.take(TOP_K).mapNotNull { it.docId }.distinct()
                    recall = expectedDocs.count { it in inTopK }.toDouble() / expectedDocs.size
                    if (recall < 1.0) reasons += "recall_incomplete"
                    if (returnedAll.any { it in expect.forbidDocuments }) reasons += "forbidden_document"
                    expect.minDocuments?.let { if (returnedAll.size < it) reasons += "too_few_documents" }
                    expect.minFileTypes?.let {
                        val types = returnedAll.mapNotNull { id -> manifest.byId[id]?.fileType }.distinct()
                        if (types.size < it) reasons += "too_few_file_types"
                    }
                    sectionOk = null
                }

                Section.TYPED_MEMORY -> {
                    val docOk = top?.docId in expectedDocs
                    val containsOk = expect.valueContains == null ||
                        top?.value?.contains(expect.valueContains, ignoreCase = true) == true
                    if (!docOk) reasons += "wrong_document"
                    if (!containsOk) reasons += "value_mismatch"
                    sectionOk = docOk && containsOk
                }

                Section.MUST_NOT -> {
                    if (snapshot.state == AnswerState.NOT_FOUND) {
                        sectionOk = true
                    } else {
                        sectionOk = false
                        reasons += "answered_not_found_expected"
                        reasons += if (candidates.any { Identifiers.find(it.value).isNotEmpty() }) {
                            "identifier_returned"
                        } else {
                            "text_returned"
                        }
                    }
                }
            }
        }

        return QueryResult(
            id = query.id,
            section = query.section,
            routeExpected = query.route,
            routeActual = snapshot.route,
            stateExpected = query.state,
            stateActual = snapshot.state,
            sectionOk = sectionOk,
            recallAt8 = recall,
            falseAnswer = isFalseAnswer(query, snapshot),
            reasons = reasons.toList(),
            candidateCount = candidates.size,
            valueHash = top?.value?.let(Identifiers::shortHash),
            latencyMs = snapshot.latencyNanos / 1_000_000.0
        )
    }

    /**
     * "Any query answered with a wrong identifier" (EVAL_GOLDEN_SET.md section 4).
     *  - A query that must not be answered, but returned something carrying an identifier.
     *  - A query with a known value, answered with identifier(s) of which none is that value.
     *  - A returned value the query lists as forbidden (the current value for a history query).
     */
    private fun isFalseAnswer(query: EvalQuery, snapshot: Snapshot): Boolean {
        if (snapshot.state == AnswerState.NOT_FOUND) return false
        val expect = query.expect
        val candidates = snapshot.candidates
        if (candidates.any { it.value in expect.forbidValues }) return true
        return when {
            query.state == AnswerState.NOT_FOUND ->
                candidates.any { Identifiers.find(it.value).isNotEmpty() }

            expect.value != null -> {
                val wanted = expect.value
                val presentsIdentifier = candidates.any { Identifiers.find(it.value).isNotEmpty() }
                presentsIdentifier && candidates.none {
                    it.value == wanted || wanted in Identifiers.find(it.value)
                }
            }

            else -> false
        }
    }

    private fun valueFailure(values: List<String>, wanted: List<String>): String = when {
        values.isEmpty() -> "value_missing"
        values.size > 1 && wanted.any { it in values } -> "multiple_values"
        else -> "value_mismatch"
    }

    /** Nearest-rank percentile of an ascending list. */
    fun percentile(sortedAscending: List<Double>, percent: Double): Double {
        if (sortedAscending.isEmpty()) return 0.0
        val rank = ceil(percent / 100.0 * sortedAscending.size).toInt().coerceIn(1, sortedAscending.size)
        return sortedAscending[rank - 1]
    }
}
