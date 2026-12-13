package app.m0.eval

import app.m0.extract.model.EntityType

/** The seven query groups of EVAL_GOLDEN_SET.md section 3. */
enum class Section(val key: String, val title: String) {
    EXACT("exact", "Exact value"),
    OBJECT("object", "Object retrieval"),
    PROVENANCE("provenance", "Provenance"),
    HISTORY("history", "History"),
    CROSS_SOURCE("cross_source", "Cross-source"),
    TYPED_MEMORY("typed_memory", "Typed memory"),
    MUST_NOT("must_not", "Must-not-answer");

    companion object {
        fun fromKey(key: String): Section? = entries.firstOrNull { it.key == key.trim().lowercase() }
    }
}

/** RETRIEVAL_SPEC.md section 2: found, ambiguous (amber) or not found. */
enum class AnswerState(val key: String) {
    FOUND("found"),
    AMBIGUOUS("ambiguous"),
    NOT_FOUND("not_found");

    companion object {
        fun fromKey(key: String): AnswerState? = entries.firstOrNull { it.key == key.trim().lowercase() }
    }
}

enum class DocKind { FILE, MEMORY }

/** One identifier a person can read off the document. [value] is the full value, even for Aadhaar. */
data class ExpectedEntity(val type: EntityType, val value: String)

data class EvalDocument(
    val id: String,
    val kind: DocKind,
    /** Path relative to the corpus root. FILE documents only. */
    val file: String?,
    /** The sentence the user typed. MEMORY documents only. */
    val text: String?,
    /** `core.domain` Category name for a MEMORY document. */
    val category: String?,
    /** Free label from EVAL_GOLDEN_SET.md section 2 (text_pdf, scanned_pdf, photo, decoy, ...). */
    val bucket: String?,
    val entities: List<ExpectedEntity>
) {
    /** pdf, image, text, office, memory or other. Cross-source queries count distinct file types. */
    val fileType: String
        get() = if (kind == DocKind.MEMORY) {
            "memory"
        } else {
            when (file.orEmpty().substringAfterLast('.', "").lowercase()) {
                "pdf" -> "pdf"
                "jpg", "jpeg", "png", "webp", "heic", "heif" -> "image"
                "txt" -> "text"
                "docx", "doc", "xlsx", "xls", "pptx", "ppt" -> "office"
                else -> "other"
            }
        }
}

data class Manifest(val version: Int, val documents: List<EvalDocument>) {
    val byId: Map<String, EvalDocument> = documents.associateBy { it.id }
}

/** What a query is asserted to return. Unused fields stay null/empty. */
data class Expect(
    /** Byte-identical value. For Aadhaar this is the masked form the product stores. */
    val value: String? = null,
    /** Case-insensitive fragment the returned text must contain (typed memory). */
    val valueContains: String? = null,
    val document: String? = null,
    val documents: List<String> = emptyList(),
    val page: Int? = null,
    /** The answer must carry usable QR bounds. */
    val qr: Boolean = false,
    val forbidDocuments: List<String> = emptyList(),
    /** Values that must not be returned, e.g. the current account number for a history query. */
    val forbidValues: List<String> = emptyList(),
    val minDocuments: Int? = null,
    val minFileTypes: Int? = null
) {
    val expectedDocuments: List<String>
        get() = (listOfNotNull(document) + documents).distinct()
}

data class EvalQuery(
    val id: String,
    val section: Section,
    val text: String,
    /** EXACT, LOOKUP or VAGUE. */
    val route: String,
    val state: AnswerState,
    val expect: Expect
)

data class QuerySet(val version: Int, val queries: List<EvalQuery>)

/** Raised for a malformed manifest or query file. The message names the offending id, never a value. */
class EvalFormatException(message: String) : IllegalArgumentException(message)
