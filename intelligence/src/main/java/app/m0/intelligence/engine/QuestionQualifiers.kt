package app.m0.intelligence.engine

import app.m0.intelligence.model.RankedChunk
import java.text.Normalizer

/**
 * The words in a question that pick one file among several of the same kind: a month ("september
 * ki salary slip", "August electricity bill") or a kind ("life insurance", "PPF account").
 *
 * Retrieval scores every word alike, so the August and September salary slips tied and either
 * could answer "september ki salary slip mein net pay kitni hai"; and an identifier question copied
 * the health and car policy numbers for "policy number of my life insurance" (phone, 2026-11-22).
 * A file "names" a qualifier when its file name or its text holds one of the qualifier's forms. The
 * file name counts for more: a July bill prints its August due date, but only the August bill is
 * called "..._Aug2026".
 *
 * Kinds are a short closed list on purpose. Requiring every other question word to appear in the
 * file would drop real files whose OCR text says "CLASS XII" for "class 12 marksheet".
 */
internal object QuestionQualifiers {

    data class Qualifiers(val months: Set<Int>, val kinds: Set<String>) {
        val isEmpty: Boolean get() = months.isEmpty() && kinds.isEmpty()
    }

    fun of(question: String): Qualifiers {
        val words = tokens(question)
        return Qualifiers(
            months = words.mapNotNullTo(HashSet()) { MONTHS[it] },
            kinds = words.mapNotNullTo(HashSet()) { KIND_OF[it] }
        )
    }

    /**
     * How strongly [chunk] names the question's qualifiers: per qualifier, 2 when its file name holds
     * it, 1 when only its text does. 0 for every chunk when the question has none.
     */
    fun score(chunk: RankedChunk, qualifiers: Qualifiers): Int {
        if (qualifiers.isEmpty) return 0
        val nameWords = tokens(chunk.documentName)
        val textWords by lazy { tokens(chunk.text) }
        fun strength(forms: Set<String>): Int = when {
            nameWords.any { it in forms } -> 2
            textWords.any { it in forms } -> 1
            else -> 0
        }
        return qualifiers.months.sumOf { strength(MONTH_FORMS.getValue(it)) } +
            qualifiers.kinds.sumOf { strength(KINDS.getValue(it)) }
    }

    /** True when [chunk] names every qualifier of the question, in its file name or text. */
    fun namesAll(chunk: RankedChunk, qualifiers: Qualifiers): Boolean =
        namesAll(chunk.documentName, chunk.text, qualifiers)

    /** True when a file called [documentName] holding [text] names every qualifier of the question. */
    fun namesAll(documentName: String, text: String, qualifiers: Qualifiers): Boolean {
        if (qualifiers.isEmpty) return true
        val words = tokens(documentName) + tokens(text)
        return qualifiers.months.all { month -> words.any { it in MONTH_FORMS.getValue(month) } } &&
            qualifiers.kinds.all { kind -> words.any { it in KINDS.getValue(kind) } }
    }

    /**
     * [chunks] with those that name the question's qualifiers best moved to the front, order kept
     * otherwise. Nothing moves when the question names no month or kind, or no chunk names it.
     */
    fun preferNamed(chunks: List<RankedChunk>, question: String): List<RankedChunk> {
        val qualifiers = of(question)
        if (qualifiers.isEmpty) return chunks
        val scores = chunks.associate { it.chunkId to score(it, qualifiers) }
        if (scores.values.all { it == 0 }) return chunks
        return chunks.sortedByDescending { scores.getValue(it.chunkId) }
    }

    /** Words and numbers, split where letters meet digits so "Sep2026" reads as "sep", "2026". */
    private fun tokens(text: String): Set<String> =
        TOKEN.findAll(Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase())
            .mapTo(HashSet()) { it.value }

    private val TOKEN = Regex("[\\p{L}\\p{M}]+|\\p{N}+")

    private val MONTH_FORMS: Map<Int, Set<String>> = mapOf(
        1 to setOf("january", "jan", "janvari", "जनवरी"),
        2 to setOf("february", "feb", "farvari", "फरवरी"),
        3 to setOf("march", "mar", "मार्च"),
        4 to setOf("april", "apr", "अप्रैल"),
        5 to setOf("may", "मई"),
        6 to setOf("june", "jun", "जून"),
        7 to setOf("july", "jul", "जुलाई"),
        8 to setOf("august", "aug", "agast", "अगस्त"),
        9 to setOf("september", "sep", "sept", "sitambar", "सितंबर", "सितम्बर"),
        10 to setOf("october", "oct", "aktubar", "अक्टूबर"),
        11 to setOf("november", "nov", "navambar", "नवंबर", "नवम्बर"),
        12 to setOf("december", "dec", "disambar", "दिसंबर", "दिसम्बर")
    )
    private val MONTHS: Map<String, Int> =
        MONTH_FORMS.flatMap { (month, forms) -> forms.map { it to month } }.toMap()

    /** A kind and the words a file uses for it; a Hinglish question word maps to the English ones. */
    private val KINDS: Map<String, Set<String>> = mapOf(
        "life" to setOf("life"),
        "health" to setOf("health", "medical", "mediclaim"),
        "car" to setOf("car", "motor", "vehicle", "gaadi"),
        "puc" to setOf("puc", "pollution"),
        "travel" to setOf("travel"),
        "ppf" to setOf("ppf"),
        "epf" to setOf("epf", "provident"),
        "nps" to setOf("nps"),
        "savings" to setOf("savings", "saving"),
        "demat" to setOf("demat"),
        "electricity" to setOf("electricity", "electric", "bijli", "बिजली"),
        "gas" to setOf("gas", "lpg"),
        "water" to setOf("water", "paani"),
        "broadband" to setOf("broadband", "internet", "fibre", "fiber"),
        "flight" to setOf("flight", "airline", "boarding"),
        "train" to setOf("train", "railway", "irctc")
    )
    private val KIND_OF: Map<String, String> =
        KINDS.flatMap { (kind, forms) -> forms.map { it to kind } }.toMap()
}
