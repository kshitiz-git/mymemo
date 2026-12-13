package app.m0.eval

import app.m0.extract.model.EntityType

/** One entity row as persisted, for one document. [value] is null for Aadhaar, which keeps only [valueMasked]. */
data class ExtractedRow(val type: EntityType, val value: String?, val valueMasked: String?) {
    val shown: String get() = value ?: valueMasked.orEmpty()
}

/** A value reduced to type and hash; the report never carries the value itself. */
data class Finding(val type: EntityType, val hash: String)

data class DocExtraction(
    val docId: String,
    val expectedIdentifiers: Int,
    val matchedIdentifiers: Int,
    val extractedIdentifiers: Int,
    val correctIdentifiers: Int,
    val missing: List<Finding>,
    val unexpected: List<Finding>,
    /** DATE, PHONE and EMAIL: recall only, no precision. */
    val expectedSecondary: Int,
    val matchedSecondary: Int
)

/**
 * Extraction recall and precision (EVAL_GOLDEN_SET.md section 4). Precision is the hard one: an
 * extracted identifier that the manifest does not list for that document counts as wrong, so the
 * manifest must list every identifier a person can read on the page. A decoy lists none.
 */
object ExtractionScoring {

    val IDENTIFIER_TYPES: Set<EntityType> = setOf(
        EntityType.GSTIN, EntityType.PAN, EntityType.AADHAAR, EntityType.IFSC,
        EntityType.ACCOUNT_NO, EntityType.GENERIC_POLICY
    )
    val SECONDARY_TYPES: Set<EntityType> = setOf(EntityType.DATE, EntityType.PHONE, EntityType.EMAIL)

    fun scoreDocument(document: EvalDocument, rows: List<ExtractedRow>): DocExtraction {
        val expected = document.entities.filter { it.type in IDENTIFIER_TYPES }
            .associateBy { key(it.type, it.value) }
        val extracted = rows.filter { it.type in IDENTIFIER_TYPES }
            .associateBy { key(it.type, it.shown) }

        val matched = expected.keys.intersect(extracted.keys)
        val missing = (expected.keys - extracted.keys).map { Finding(expected.getValue(it).type, Identifiers.shortHash(it)) }
        val unexpected = (extracted.keys - expected.keys).map { Finding(extracted.getValue(it).type, Identifiers.shortHash(it)) }

        val expectedSecondary = document.entities.filter { it.type in SECONDARY_TYPES }
        val extractedSecondary = rows.filter { it.type in SECONDARY_TYPES }.map { key(it.type, it.shown) }.toSet()
        val matchedSecondary = expectedSecondary.count { key(it.type, it.value) in extractedSecondary }

        return DocExtraction(
            docId = document.id,
            expectedIdentifiers = expected.size,
            matchedIdentifiers = matched.size,
            extractedIdentifiers = extracted.size,
            correctIdentifiers = matched.size,
            missing = missing,
            unexpected = unexpected,
            expectedSecondary = expectedSecondary.size,
            matchedSecondary = matchedSecondary
        )
    }

    private fun key(type: EntityType, value: String): String {
        val trimmed = value.trim()
        val canonical = when {
            type != EntityType.AADHAAR -> trimmed
            trimmed.startsWith("X", ignoreCase = true) -> trimmed.uppercase()
            else -> Identifiers.maskAadhaar(trimmed)
        }
        return "${type.dbKey}:$canonical"
    }
}
