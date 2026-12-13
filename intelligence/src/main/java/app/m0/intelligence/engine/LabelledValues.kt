package app.m0.intelligence.engine

import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.model.RankedChunk
import java.text.Normalizer

/**
 * Answers "what is my roll number?" by copying the value printed after that label in the user's own
 * file, without the language model. The passages come from the normal hybrid search, so this works
 * on everything already indexed. Copying beats generating here: a 1B model can drop or swap a digit,
 * a copy cannot, and it takes milliseconds instead of tens of seconds.
 *
 * Two kinds are handled: labelled identifiers (a label from [FAMILIES] followed by a value with a
 * digit) and personal fields (name, father's and mother's name, date of birth: see [PersonalFields]).
 * SGPA and CGPA are a third kind, read per semester block (see [GradePoints]).
 * Checksum-validated types (PAN, GSTIN, Aadhaar, IFSC, account number) keep their own exact route.
 */
object LabelledValues {

    /** One kind of identifier: words that name it in a question, and the labels printed on documents. */
    private data class Family(val name: String, val questionWords: Set<String>, val labels: List<String>)

    private val FAMILIES = listOf(
        Family("ROLL NO", setOf("roll", "rollno"), listOf("roll number", "roll no", "rollno", "roll code")),
        Family(
            "ENROLLMENT NO",
            setOf("enrollment", "enrolment", "enrolement"),
            listOf("enrollment number", "enrolment number", "enrollment no", "enrolment no")
        ),
        Family(
            "REGISTRATION NO",
            setOf("registration", "reg", "regn"),
            listOf("registration number", "registration no", "regn no", "reg no")
        ),
        Family("APPLICATION NO", setOf("application"), listOf("application number", "application no", "application id")),
        Family("ADMISSION NO", setOf("admission"), listOf("admission number", "admission no")),
        Family("POLICY NO", setOf("policy"), listOf("policy number", "policy no")),
        Family("INVOICE NO", setOf("invoice", "bill"), listOf("invoice number", "invoice no", "bill number", "bill no")),
        Family(
            "CONSUMER NO",
            setOf("consumer", "customer"),
            listOf("consumer number", "consumer no", "consumer id", "customer id", "customer no", "ca number", "ca no")
        ),
        Family("MEMBERSHIP NO", setOf("membership", "member"), listOf("membership number", "membership no", "member id")),
        Family("EMPLOYEE ID", setOf("employee", "emp"), listOf("employee id", "employee no", "emp id", "emp code")),
        Family("STUDENT ID", setOf("student"), listOf("student id")),
        Family("PATIENT ID", setOf("patient", "uhid", "mrn"), listOf("uhid", "patient id", "mrn")),
        Family("PNR", setOf("pnr"), listOf("pnr number", "pnr no", "pnr")),
        Family("CERTIFICATE NO", setOf("certificate"), listOf("certificate number", "certificate no")),
        Family("LICENCE NO", setOf("licence", "license", "dl"), listOf("licence number", "license number", "licence no", "license no", "dl no")),
        // "When does my car insurance expire?" was answered by the model with another policy's date,
        // and "When does my PUC certificate expire?" with a degree certificate's (emulator,
        // 2026-11-27), although each file prints its own "Expiry Date" / "Valid Till". Last in the
        // list, so "certificate number" still reaches CERTIFICATE NO first.
        Family(
            "EXPIRY DATE",
            setOf("expire", "expires", "expired", "expiring", "expiry", "validity"),
            listOf("expiry date", "date of expiry", "valid till", "valid until", "valid upto", "valid up to", "expires on", "expiry")
        )
    )

    /** A family is asked for when its word appears with a word that asks for an identifier. */
    private val ID_WORDS = setOf(
        "number", "no", "num", "id", "code", "nr", "nmbr",
        "नंबर", // नंबर
        "संख्या" // संख्या
    )

    /** Families that are an identifier on their own, with no "number" in the question. */
    private val SELF_NAMED = setOf("PNR", "PATIENT ID", "EXPIRY DATE")

    // Label, then separators (spaces, dot, colon, dash, hash, equals), then the value. The value must
    // hold a digit, so a label followed by a heading ("Roll No Name") is not mistaken for one.
    private const val SEPARATORS = "[\\s.:\\-–#=]*"
    private val VALUE = Regex("^$SEPARATORS([A-Za-z0-9][A-Za-z0-9/\\-]{3,29})")

    /**
     * The value(s) for the identifier [question] asks for, found in [passages] best first, or null when
     * the question names no known label or no passage prints one. Distinct values become an
     * [AnswerOutcome.Ambiguous] so the reader sees every candidate with its file.
     */
    fun find(question: String, passages: List<RankedChunk>, ownNameStated: Boolean = false): AnswerOutcome? {
        val family = familyAsked(question)
        // "SGPA in semester 1": the value of that semester's block, see [GradePoints].
        val grade = if (family == null) GradePoints.ask(question) else null
        if (grade != null) return findGrade(grade, passages)
        val personal = if (family == null) PersonalFields.ask(question) else null
        // A name the user told M0 (or a profile name) beats a "Name" printed in some file, which may be
        // someone else's. The caller says so; the document is then not consulted for the user's name.
        if (personal?.kind == PersonalKind.NAME && ownNameStated) return null
        val label = family?.name ?: personal?.kind?.label ?: return null
        // "policy number of my life insurance" copied the health and car policy numbers: a kind the
        // question names must be named by the file too, or its values are not this answer.
        val kinds = QuestionQualifiers.of(question).copy(months = emptySet())
        val named = passages.filter { QuestionQualifiers.namesAll(it, kinds) }
        val found = named.flatMap { chunk ->
            val values = family?.let { f -> valuesIn(chunk.text, f).map { PersonalValue(it, it) } }
                ?: PersonalFields.valuesIn(chunk.text, personal!!.kind)
            values.map { value ->
                value to AnswerOutcome.Found(
                    value = value.value,
                    label = label,
                    documentId = chunk.documentId,
                    documentName = chunk.documentName,
                    page = chunk.page,
                    // Copied from the page, but nothing validates it (no checksum, OCR may misread),
                    // so the card says to check the source.
                    confidence = COPIED_VALUE_CONFIDENCE
                )
            }
        }.distinctBy { it.first.key }.map { it.second }
        return when (found.size) {
            0 -> null
            1 -> found.single()
            else -> AnswerOutcome.Ambiguous(found)
        }
    }

    /**
     * The SGPA / CGPA [ask] names, copied from the semester block it is printed in. With no semester
     * named, every printed value is a candidate (each with its semester), so the reader sees them all.
     * With semesters named, only values printed under those semesters count. When other semesters are
     * printed but not the one asked, the answer is [AnswerOutcome.NotFound]: a model would fill the gap
     * with another semester's number. A value with no semester in front of it (its passage starts
     * below the "Semester N" line) might be the one asked, so that case is left to the normal answer.
     */
    private fun findGrade(ask: GradeAsk, passages: List<RankedChunk>): AnswerOutcome? {
        val printed = passages.flatMap { chunk -> GradePoints.valuesIn(chunk.text, ask.kind).map { chunk to it } }
        val picked = if (ask.semesters.isEmpty()) {
            // One value printed twice, once with its semester and once in an overlapping passage without it, is one answer.
            val withSemester = printed.filter { it.second.semester != null }.map { it.second.value }.toSet()
            printed.filter { it.second.semester != null || it.second.value !in withSemester }
        } else {
            printed.filter { it.second.semester in ask.semesters }
        }
        if (picked.isEmpty()) {
            val onlyOtherSemesters = ask.semesters.isNotEmpty() && printed.isNotEmpty() && printed.all { it.second.semester != null }
            return if (onlyOtherSemesters) AnswerOutcome.NotFound() else null
        }
        val oneSemester = ask.semesters.size == 1
        val found = picked.distinctBy { it.second }.map { (chunk, grade) ->
            AnswerOutcome.Found(
                value = if (oneSemester || grade.semester == null) grade.value else "${grade.value} (Semester ${grade.semester})",
                label = if (oneSemester) "SEMESTER ${ask.semesters.single()} ${ask.kind.label}" else ask.kind.label,
                documentId = chunk.documentId,
                documentName = chunk.documentName,
                page = chunk.page,
                confidence = COPIED_VALUE_CONFIDENCE
            )
        }
        return if (found.size == 1) found.single() else AnswerOutcome.Ambiguous(found)
    }

    /**
     * Counts only, for one log line when a personal question finds no value: how many of [passages]
     * print the label at all, and how many yield a value. Never any text. Null for other questions.
     */
    fun personalDiagnostics(question: String, passages: List<RankedChunk>): String? {
        if (familyAsked(question) != null) return null
        val kind = PersonalFields.ask(question)?.kind ?: return null
        val label = kind.label.lowercase()
        val withLabel = passages.count { it.text.lowercase().replace('’', '\'').contains(label) }
        val withValue = passages.count { PersonalFields.valuesIn(it.text, kind).isNotEmpty() }
        return "kind=$kind passages=${passages.size} withLabel=$withLabel withValue=$withValue"
    }

    /** True when [question] asks for the user's own name ("what is my name", "mera naam kya hai"). */
    fun asksForOwnName(question: String): Boolean = familyAsked(question) == null &&
        PersonalFields.ask(question)?.kind == PersonalKind.NAME

    /**
     * An English search text for a name / parents' name / date-of-birth / SGPA / CGPA question, or null for any other.
     * Documents print "Father's Name", never "papa ka naam", so a Hinglish question finds nothing by
     * its own words; this is what to search with instead.
     */
    fun passageQuery(question: String): String? {
        if (familyAsked(question) != null) return null
        GradePoints.ask(question)?.let { return GradePoints.passageQuery(it) }
        val ask = PersonalFields.ask(question) ?: return null
        return (listOf(ask.kind.passageQuery) + ask.context).joinToString(" ")
    }

    /** The personal field [question] asks for, or null. Exposed for tests. */
    internal fun personalKindAsked(question: String): PersonalKind? =
        if (familyAsked(question) != null) null else PersonalFields.ask(question)?.kind

    /** Values printed after a label of [kind] in [text]; for tests and callers with raw text. */
    internal fun personalValuesIn(text: String, kind: PersonalKind): List<String> =
        PersonalFields.valuesIn(text, kind).map { it.value }

    /** Values printed after any label of [familyName]'s family in [text]; for tests and callers with raw text. */
    internal fun valuesIn(text: String, familyName: String): List<String> =
        FAMILIES.firstOrNull { it.name == familyName }?.let { valuesIn(text, it) }.orEmpty()

    /** The family [question] asks for, or null. Exposed for tests. */
    internal fun familyNameAsked(question: String): String? = familyAsked(question)?.name

    private fun familyAsked(question: String): Family? {
        val words = Normalizer.normalize(question, Normalizer.Form.NFKC).lowercase()
            .split(Regex("[^\\p{L}\\p{N}\\p{M}]+"))
            .filter(String::isNotBlank)
            .toSet()
        val asksForId = words.any { it in ID_WORDS }
        return FAMILIES.firstOrNull { family ->
            family.questionWords.any { it in words } && (asksForId || family.name in SELF_NAMED)
        }
    }

    private fun valuesIn(text: String, family: Family): List<String> {
        val lower = text.lowercase()
        val values = LinkedHashSet<String>()
        // Longest label first, so "roll number" is not also read as "roll" + "number ...".
        for (label in family.labels.sortedByDescending { it.length }) {
            var from = 0
            while (true) {
                val at = lower.indexOf(label, from)
                if (at < 0) break
                from = at + label.length
                // A label must start a word: "payroll no" is not "roll no".
                if (at > 0 && lower[at - 1].isLetterOrDigit()) continue
                if (from < lower.length && lower[from].isLetter()) continue
                val value = VALUE.find(text.substring(from))?.groupValues?.get(1) ?: continue
                if (value.any(Char::isDigit)) values.add(value.trimEnd('-', '/').uppercase())
            }
        }
        return values.toList()
    }

    private const val COPIED_VALUE_CONFIDENCE = 0.85
}
