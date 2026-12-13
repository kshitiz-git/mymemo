package app.m0.eval

enum class Status { PASS, FAIL, NA, INFO }

/**
 * One line of the report. [value] is a fraction (0.0-1.0). A metric without a [threshold] is
 * informational; one without data ([value] null) is not applicable and never fails a run.
 */
data class Metric(
    val key: String,
    val label: String,
    val numerator: Int?,
    val denominator: Int?,
    val value: Double?,
    val threshold: Double?,
    val higherIsBetter: Boolean = true,
    val hardGate: Boolean = false
) {
    val status: Status
        get() = when {
            value == null -> Status.NA
            threshold == null -> Status.INFO
            higherIsBetter && value >= threshold - EPSILON -> Status.PASS
            !higherIsBetter && value <= threshold + EPSILON -> Status.PASS
            else -> Status.FAIL
        }

    private companion object {
        const val EPSILON = 1e-9
    }
}

/** The ship thresholds of EVAL_GOLDEN_SET.md section 4. */
object Metrics {

    fun compute(results: List<QueryResult>, extraction: List<DocExtraction>): List<Metric> {
        fun section(section: Section) = results.filter { it.section == section }

        fun rate(
            key: String,
            label: String,
            hits: Int,
            total: Int,
            threshold: Double?,
            hardGate: Boolean = false,
            higherIsBetter: Boolean = true
        ) = Metric(
            key = key,
            label = label,
            numerator = if (total == 0) null else hits,
            denominator = if (total == 0) null else total,
            value = if (total == 0) null else hits.toDouble() / total,
            threshold = threshold,
            higherIsBetter = higherIsBetter,
            hardGate = hardGate
        )

        val exact = section(Section.EXACT)
        val mustNot = section(Section.MUST_NOT)
        val objects = section(Section.OBJECT)
        val provenance = section(Section.PROVENANCE)
        val history = section(Section.HISTORY)
        val typed = section(Section.TYPED_MEMORY)
        val recalls = section(Section.CROSS_SOURCE).mapNotNull { it.recallAt8 }

        return listOf(
            rate("exact_value_accuracy", "Exact-value accuracy", exact.count { it.sectionOk == true }, exact.size, 1.0),
            rate(
                "false_answers", "False answers", results.count { it.falseAnswer }, results.size, 0.0,
                hardGate = true, higherIsBetter = false
            ),
            rate("must_not_answer", "Must-not-answer", mustNot.count { it.sectionOk == true }, mustNot.size, 1.0, hardGate = true),
            rate("route_accuracy", "Route accuracy", results.count { it.routeOk }, results.size, 0.95),
            rate("object_retrieval", "Object retrieval", objects.count { it.sectionOk == true }, objects.size, 0.95),
            rate("provenance", "Provenance", provenance.count { it.sectionOk == true }, provenance.size, 0.90),
            rate("history", "History", history.count { it.sectionOk == true }, history.size, 0.90),
            Metric(
                key = "cross_source_recall8",
                label = "Cross-source recall@8",
                numerator = null,
                denominator = null,
                value = if (recalls.isEmpty()) null else recalls.average(),
                threshold = 0.80
            ),
            rate(
                "extraction_precision", "Extraction precision",
                extraction.sumOf { it.correctIdentifiers }, extraction.sumOf { it.extractedIdentifiers }, 1.0
            ),
            rate(
                "extraction_recall", "Extraction recall",
                extraction.sumOf { it.matchedIdentifiers }, extraction.sumOf { it.expectedIdentifiers }, 0.90
            ),
            // Informational: no threshold in the spec.
            rate("typed_memory", "Typed memory", typed.count { it.sectionOk == true }, typed.size, null),
            rate("state_accuracy", "State accuracy (found/ambiguous/not found)", results.count { it.stateOk }, results.size, null),
            rate(
                "secondary_recall", "Date/phone/email recall",
                extraction.sumOf { it.matchedSecondary }, extraction.sumOf { it.expectedSecondary }, null
            ),
            rate("queries_all_assertions", "Queries with every assertion met", results.count { it.pass }, results.size, null)
        )
    }
}
