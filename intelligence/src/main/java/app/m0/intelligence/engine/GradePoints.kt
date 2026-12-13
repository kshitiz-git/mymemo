package app.m0.intelligence.engine

import java.text.Normalizer

/** Which grade-point average a question asks for. [label] is shown on the answer card. */
internal enum class GradeKind(val label: String) { SGPA("SGPA"), CGPA("CGPA") }

/** A recognised grade question. [semesters] holds the semesters the question names; empty when it names none. */
internal data class GradeAsk(val kind: GradeKind, val semesters: Set<Int>)

/** A grade point average copied from a page, with the semester the page prints it under (null when none is in front of it). */
internal data class GradeValue(val semester: Int?, val value: String)

/**
 * SGPA and CGPA, copied from the label printed on the user's own result.
 *
 * A university result prints one block per semester ("Semester : 1  Even/Odd : ODD  Total Marks Obt. :
 * 712  Result Status : PASS  SGPA : 8.50", then a subject table). "What was my SGPA in semester 1?" was
 * left to the 1B model, which reads every block at once and picked another semester's row (phone,
 * 2026-11-27). The value is the one printed after the label in the block of the semester the question
 * names; a semester the file does not print is never answered with another semester's value.
 *
 * The semester a value belongs to is the closest "Semester N" before its label in the same passage. A
 * passage that starts below its "Semester N" line gives a value with no semester, which never answers
 * a question that names one.
 */
internal object GradePoints {

    // ---- the question ------------------------------------------------------------------------

    /** Words that make "SGPA" the subject of a definition or a calculation, not of a lookup. */
    private val NOT_A_LOOKUP = setOf(
        "mean", "means", "meaning", "matlab", "full", "stands", "define", "definition", "formula", "kaise",
        "calculate", "calculated", "calculation", "convert", "conversion", "percentage", "percent"
    )
    private val WORD = Regex("[\\p{L}\\p{M}]+")

    /** The grade question [question] asks, or null when it is anything else (or asks for both kinds). */
    fun ask(question: String): GradeAsk? {
        val text = Normalizer.normalize(question, Normalizer.Form.NFKC).lowercase()
        val words = WORD.findAll(text).mapTo(HashSet()) { it.value }
        if (words.any { it in NOT_A_LOOKUP }) return null
        val kind = GradeKind.values().filter { it.name.lowercase() in words }.singleOrNull() ?: return null
        val named = LinkedHashSet<Int>()
        markers(text).forEach { marker -> marker.semester?.let(named::add) }
        BARE_BEFORE.findAll(text).forEach { match -> number(match.groupValues[1])?.let(named::add) }
        return GradeAsk(kind, named)
    }

    /** The search text for the wider second look: the label and the semesters, as a result prints them. */
    fun passageQuery(ask: GradeAsk): String =
        (listOf(ask.kind.label) + ask.semesters.map { "Semester $it" }).joinToString(" ")

    // ---- the passage -------------------------------------------------------------------------

    private const val WORD_CHAR = "[\\p{L}\\p{M}\\p{N}]"
    // After the word "sem" a digit may follow directly ("Sem1"); a letter means another word ("semi").
    private const val LETTER = "[\\p{L}\\p{M}]"
    private const val SEMESTER = "(?:semester|sem|सेमेस्टर)"
    private const val ORDINAL_WORDS = "first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|" +
        "pehla|pehle|pehli|pahla|pahle|pahli|doosra|doosre|dusra|dusre|teesra|teesre|tisra|tisre|chautha|chauthe"
    private const val MAX_GRADE_POINT = 10.0

    // "Semester : 1", "Sem 2", "semester-III", "Sem1".
    private val AFTER = Regex(
        "(?<!$WORD_CHAR)$SEMESTER(?!$LETTER)[ \\t.:\\-–#=]*(\\d{1,2}|[ivx]{1,4})(?!$WORD_CHAR)",
        RegexOption.IGNORE_CASE
    )
    // "1st semester", "second sem", "pehle semester".
    private val ORDINAL_BEFORE = Regex(
        "(?<!$WORD_CHAR)(?:(\\d{1,2})(?:st|nd|rd|th)|($ORDINAL_WORDS))[ \\t]*$SEMESTER(?!$LETTER)",
        RegexOption.IGNORE_CASE
    )
    // "Semesters : 3,4": a block for several semesters, so what follows belongs to none of them.
    private val PLURAL = Regex("(?<!$WORD_CHAR)semesters(?!$LETTER)", RegexOption.IGNORE_CASE)
    // A question only: "2 sem ka sgpa", "II semester sgpa".
    private val BARE_BEFORE = Regex(
        "(?<!$WORD_CHAR)(\\d{1,2}|[ivx]{1,4})[ \\t]+$SEMESTER(?!$LETTER)",
        RegexOption.IGNORE_CASE
    )

    // Label, then separators on the same line, then a number of at most two digits and three decimals.
    // Same line only: in a header row "SGPA  CGPA" followed by "8.50  8.62" the next line is not the value.
    private val LABEL = Regex(
        "(?<!$WORD_CHAR)(sgpa|cgpa)(?!$WORD_CHAR)[ \\t.:\\-–#=]*(\\d{1,2}(?:\\.\\d{1,3})?)(?!\\d|\\.\\d)",
        RegexOption.IGNORE_CASE
    )

    private val NUMBER_OF = mapOf(
        "i" to 1, "ii" to 2, "iii" to 3, "iv" to 4, "v" to 5, "vi" to 6, "vii" to 7, "viii" to 8,
        "ix" to 9, "x" to 10, "xi" to 11, "xii" to 12,
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5, "sixth" to 6,
        "seventh" to 7, "eighth" to 8, "ninth" to 9, "tenth" to 10,
        "pehla" to 1, "pehle" to 1, "pehli" to 1, "pahla" to 1, "pahle" to 1, "pahli" to 1,
        "doosra" to 2, "doosre" to 2, "dusra" to 2, "dusre" to 2,
        "teesra" to 3, "teesre" to 3, "tisra" to 3, "tisre" to 3, "chautha" to 4, "chauthe" to 4
    )

    /** [kind] values printed in [text], each with the closest semester printed before it. */
    fun valuesIn(text: String, kind: GradeKind): List<GradeValue> {
        val page = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val markers = markers(page)
        return LABEL.findAll(page).mapNotNull { match ->
            if (!match.groupValues[1].equals(kind.name, ignoreCase = true)) return@mapNotNull null
            val value = match.groupValues[2]
            // A passage can end inside "8.50", right after the point; "8" is not the value then.
            val rest = page.substring(match.range.last + 1)
            if (rest.startsWith('.') && rest.drop(1).isBlank()) return@mapNotNull null
            if ((value.toDoubleOrNull() ?: return@mapNotNull null) > MAX_GRADE_POINT) return@mapNotNull null
            val marker = markers.lastOrNull { it.at < match.range.first }
            // A CGPA is cumulative: one on a line of its own after the last block is the overall one,
            // not that semester's. Only a CGPA on the semester's own line belongs to it.
            val sameLine = marker != null && !page.substring(marker.at, match.range.first).contains('\n')
            val semester = if (kind == GradeKind.CGPA && !sameLine) null else marker?.semester
            GradeValue(semester, value)
        }.toList()
    }

    private class Marker(val at: Int, val semester: Int?)

    /** Every "Semester N" in [text] in the order printed; a plural "Semesters" is a marker with no semester. */
    private fun markers(text: String): List<Marker> {
        val found = ArrayList<Marker>()
        AFTER.findAll(text).forEach { found += Marker(it.range.first, number(it.groupValues[1])) }
        ORDINAL_BEFORE.findAll(text).forEach {
            found += Marker(it.range.first, number(it.groupValues[1].ifEmpty { it.groupValues[2] }))
        }
        PLURAL.findAll(text).forEach { found += Marker(it.range.first, null) }
        return found.sortedBy { it.at }
    }

    /** A semester number from digits, a roman numeral or an ordinal word; null outside 1 to 12. */
    private fun number(token: String): Int? {
        val word = token.lowercase()
        return (word.toIntOrNull() ?: NUMBER_OF[word])?.takeIf { it in 1..12 }
    }
}
