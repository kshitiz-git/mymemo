package app.m0.intelligence.engine

import java.text.Normalizer
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern

/** What a personal question asks for. [label] is shown on the answer card. */
internal enum class PersonalKind(val label: String, val passageQuery: String) {
    NAME("NAME", "Name Full Name Candidate Name Student Name"),
    FATHER_NAME("FATHER'S NAME", "Father's Name Name of Father"),
    MOTHER_NAME("MOTHER'S NAME", "Mother's Name Name of Mother"),
    DATE_OF_BIRTH("DATE OF BIRTH", "Date of Birth DOB")
}

/** A value copied from a page. [key] is what makes two spellings of the same value one answer. */
internal data class PersonalValue(val value: String, val key: String)

/** A recognised personal question. [context] holds document words the user added ("aadhaar"). */
internal data class PersonalAsk(val kind: PersonalKind, val context: List<String>)

/**
 * Name, parents' names and date of birth, copied from the label printed on the user's own file.
 *
 * Two halves, both strict, because a wrong name is worse than no answer:
 *  - [ask] reads the question. Every word must be explained (the thing asked, "my", filler, a
 *    document word); one unexplained word, such as "college" or "ravi", and the question is not ours.
 *  - [valuesIn] reads a passage. Plain "Name" is accepted only when nothing qualifies it: "Father's
 *    Name", "File Name", "Name of the College" and "Husband's Name" never count as the user's name.
 */
internal object PersonalFields {

    // ---- the question ------------------------------------------------------------------------

    private const val DOB = "<dob>"

    private val FILLER = setOf(
        "what", "whats", "is", "are", "was", "the", "of", "a", "an", "tell", "me", "please", "plz", "pls",
        "show", "give", "can", "could", "you", "full", "complete", "exact", "correct", "again", "once",
        "in", "on", "from", "as", "per", "mentioned", "written", "printed", "given", "listed", "according", "to",
        // Hinglish
        "kya", "hai", "hain", "h", "ka", "ki", "ke", "ko", "batao", "bata", "btao", "bataiye", "bataiyega",
        "bataye", "dikhao", "dikha", "do", "dena", "mujhe", "mujhko", "mein", "me", "se", "par", "pe",
        // Hindi script
        "क्या", "है", "हैं", "का", "की", "के", "को", "बताओ", "बताइए", "बताइये", "में", "से", "पर"
    )
    private val ASKING_COPULA = setOf("hai", "hain", "है", "हैं")
    private val WH_HINGLISH = setOf("kya", "क्या")
    private val FIRST_PERSON = setOf("my", "mine", "mera", "meri", "mere", "apna", "apni", "apne", "मेरा", "मेरी", "मेरे", "अपना", "अपनी")
    private val NAME_WORDS = setOf("name", "naam", "nam", "नाम")
    private val FATHER_WORDS = setOf(
        "father", "fathers", "papa", "papas", "pita", "pitaji", "dad", "dads", "daddy", "daddys",
        "पिता", "पापा", "पिताजी"
    )
    private val MOTHER_WORDS = setOf(
        "mother", "mothers", "mom", "moms", "mummy", "mummys", "mum", "mums", "maa", "mata", "mataji",
        "माँ", "मां", "माता", "मम्मी"
    )
    /** Words for the file the answer is read from. They add nothing to the question. */
    private val DOCUMENT_WORDS = setOf(
        "aadhaar", "aadhar", "adhar", "pan", "passport", "licence", "license", "voter", "marksheet",
        "result", "certificate", "resume", "cv", "card", "id", "document", "documents", "doc", "docs",
        "file", "files", "form"
    )

    // Phrases for "date of birth", merged into one token before reading the question. The second
    // flag marks Hinglish, which needs no "my": "janam tithi batao" can only mean the speaker's.
    private val DOB_PHRASES = listOf(
        listOf("date", "of", "birth") to false,
        listOf("birth", "date") to false,
        listOf("birthdate") to false,
        listOf("dob") to false,
        listOf("janam", "tithi") to true,
        listOf("janm", "tithi") to true,
        listOf("janamtithi") to true,
        listOf("janmtithi") to true,
        listOf("जन्म", "तिथि") to true,
        listOf("जन्मतिथि") to true
    )

    private val INITIALS_DOB = Regex("\\bd\\s?\\.\\s?o\\s?\\.\\s?b\\b\\.?")
    private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{N}\\p{M}]+")

    /** The personal question [question] asks, or null when it is anything else. */
    fun ask(question: String): PersonalAsk? {
        val text = Normalizer.normalize(question, Normalizer.Form.NFKC).lowercase()
            .replace('’', '\'').replace('‘', '\'')
            .replace(INITIALS_DOB, "dob")
            .replace("'", "")
        val raw = text.split(TOKEN_SPLIT).filter(String::isNotBlank)
        if (raw.isEmpty()) return null

        var hinglishDob = false
        val tokens = mutableListOf<String>()
        var i = 0
        while (i < raw.size) {
            val phrase = DOB_PHRASES.firstOrNull { (words, _) -> matchesAt(raw, i, words) }
            if (phrase != null) {
                tokens += DOB
                hinglishDob = hinglishDob || phrase.second
                i += phrase.first.size
            } else {
                tokens += raw[i]
                i++
            }
        }

        // "my name is" and "mera naam hai" are the start of a statement, not a question.
        val last = tokens.last()
        val before = tokens.getOrNull(tokens.size - 2)
        if (last == "is" || (last in ASKING_COPULA && before !in WH_HINGLISH)) return null

        var names = 0
        var fathers = 0
        var mothers = 0
        var dobs = 0
        var firstPerson = false
        var the = false
        val context = mutableListOf<String>()
        for ((index, token) in tokens.withIndex()) {
            when {
                token == DOB -> dobs++
                token in NAME_WORDS -> names++
                token in FATHER_WORDS -> fathers++
                token in MOTHER_WORDS -> mothers++
                token in FIRST_PERSON -> firstPerson = true
                token in DOCUMENT_WORDS -> {
                    // "file name", "card name", "id name" are names of things, not of the person.
                    if (tokens.getOrNull(index + 1) in NAME_WORDS) return null
                    context += token
                }
                token in FILLER -> if (token == "the") the = true
                else -> return null
            }
        }

        val kind = when {
            dobs == 1 && names + fathers + mothers == 0 -> PersonalKind.DATE_OF_BIRTH.takeIf { firstPerson || hinglishDob }
            dobs > 0 -> null
            names != 1 -> null
            fathers + mothers == 0 -> PersonalKind.NAME.takeIf { firstPerson }
            // "papa ka naam", "father's name": the user's own parent. "the father's name" is someone in a text.
            fathers == 1 && mothers == 0 -> PersonalKind.FATHER_NAME.takeIf { firstPerson || !the }
            mothers == 1 && fathers == 0 -> PersonalKind.MOTHER_NAME.takeIf { firstPerson || !the }
            else -> null
        } ?: return null
        return PersonalAsk(kind, context.distinct())
    }

    private fun matchesAt(tokens: List<String>, at: Int, words: List<String>): Boolean =
        at + words.size <= tokens.size && words.indices.all { tokens[at + it] == words[it] }

    // ---- the passage -------------------------------------------------------------------------

    private val NAME_LABELS = listOf(
        "full name", "candidate name", "candidate's name", "name of candidate", "name of the candidate",
        "student name", "student's name", "name of student", "name of the student",
        "applicant name", "applicant's name", "name of applicant", "name of the applicant",
        "employee name", "name of employee", "name of the employee",
        "patient name", "name of patient", "name of the patient",
        "name"
    )
    private val FATHER_LABELS = listOf("father's name", "father name", "fathers name", "name of father", "name of the father")
    private val MOTHER_LABELS = listOf("mother's name", "mother name", "mothers name", "name of mother", "name of the mother")
    private val DOB_LABELS = listOf("date of birth", "birth date", "birthdate", "d.o.b", "dob")

    /** A word before a label that makes it someone else's: "Husband's Name", "Spouse DOB". */
    private val OTHER_PERSON = setOf(
        "husband", "husbands", "wife", "wifes", "spouse", "spouses", "guardian", "guardians", "son", "sons",
        "daughter", "daughters", "child", "childs", "nominee", "nominees", "brother", "brothers", "sister",
        "sisters", "grand", "step", "in-law"
    )

    /** Who a possessive may name and still mean the user: "Candidate's Father's Name". */
    private val SELF_OWNERS = setOf("candidate", "student", "applicant", "employee", "patient", "holder", "member", "my")

    /** Words that start the next field when a page prints its fields side by side. */
    private val NEXT_FIELD = setOf(
        "name", "names", "father", "fathers", "mother", "mothers", "husband", "wife", "guardian", "dob", "date",
        "birth", "roll", "class", "section", "sex", "gender", "age", "address", "city", "state", "pin", "pincode",
        "phone", "mobile", "email", "id", "no", "number", "reg", "regn", "registration", "enrolment",
        "enrollment", "course", "branch", "college", "school", "university", "institute", "board", "exam",
        "examination", "year", "session", "subject", "marks", "total", "grade", "result", "status", "category",
        "caste", "religion", "nationality", "blood", "group", "signature", "sign", "photo", "serial", "sl", "sr",
        "uhid", "mrn", "pnr", "policy", "invoice", "bill", "customer", "consumer", "membership", "student",
        "candidate", "applicant", "patient", "employee", "designation", "department", "ward", "bed", "doctor"
    )
    private val NAME_PARTICLES = setOf("bin", "bint", "ibn", "al", "el", "van", "von", "de", "da", "di", "du", "la", "le")
    private val TITLES = setOf("mr", "mrs", "ms", "miss", "shri", "smt", "sri", "kumari", "dr", "prof", "late")
    private val NOT_A_NAME = setOf("na", "nil", "none", "null", "not", "available", "applicable", "unknown", "blank")
    private const val MAX_NAME_WORDS = 5

    private val NAME_LEAD = Pattern.compile("[ \\t]*[:\\-–=.]*[ \\t]*(?:\\r?\\n[ \\t]*)?")
    private val NAME_WORD = Pattern.compile("[\\p{L}][\\p{L}\\p{M}.'\\-]*")
    private val SPACES = Pattern.compile("[ \\t]+")

    private val DOB_LEAD = Pattern.compile("[\\s.:\\-–=]*(?:\\([^)\\n]{0,25}\\))?[\\s.:\\-–=]*")
    private val NUMERIC_DATE = Pattern.compile("(\\d{1,2})[/\\-.](\\d{1,2})[/\\-.](\\d{4})(?!\\d)")
    private val ISO_DATE = Pattern.compile("(\\d{4})[/\\-.](\\d{1,2})[/\\-.](\\d{1,2})(?!\\d)")
    private val DAY_MONTH_YEAR = Pattern.compile("(\\d{1,2})(?:st|nd|rd|th)?[ \\-./,]*([A-Za-z]{3,9})\\.?[ \\-./,]*(\\d{4})(?!\\d)")
    private val MONTH_DAY_YEAR = Pattern.compile("([A-Za-z]{3,9})\\.? *(\\d{1,2})(?:st|nd|rd|th)?,? *(\\d{4})(?!\\d)")
    private val MONTHS = listOf(
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october",
        "november", "december"
    )

    /** Every value printed after a label of [kind] in [text], one per distinct [PersonalValue.key]. */
    fun valuesIn(text: String, kind: PersonalKind): List<PersonalValue> {
        // Same length as [text] (one char to one char), so an index in one is an index in the other.
        val lower = String(CharArray(text.length) { index ->
            when (val c = text[index]) {
                '’', '‘', '`' -> '\''
                else -> Character.toLowerCase(c)
            }
        })
        val labels = when (kind) {
            PersonalKind.NAME -> NAME_LABELS
            PersonalKind.FATHER_NAME -> FATHER_LABELS
            PersonalKind.MOTHER_NAME -> MOTHER_LABELS
            PersonalKind.DATE_OF_BIRTH -> DOB_LABELS
        }
        val found = LinkedHashMap<String, PersonalValue>()
        for (label in labels.sortedByDescending { it.length }) {
            var from = 0
            while (true) {
                val at = lower.indexOf(label, from)
                if (at < 0) break
                from = at + label.length
                if (at > 0 && lower[at - 1].isLetterOrDigit()) continue
                if (from < lower.length && lower[from].isLetter()) continue
                if (!labelStandsAlone(lower, at, from, label, kind)) continue
                val value = if (kind == PersonalKind.DATE_OF_BIRTH) dateAfter(text.substring(from)) else nameAfter(text.substring(from))
                if (value != null) found.putIfAbsent(value.key, value)
            }
        }
        return found.values.toList()
    }

    /**
     * False when the words around a label make it something other than the user's own field. This is
     * the guard for plain "Name", which is also the end of "Father's Name" and the start of
     * "Name of the College".
     */
    private fun labelStandsAlone(lower: String, at: Int, end: Int, label: String, kind: PersonalKind): Boolean {
        val before = wordBefore(lower, at)
        if (label == "name") {
            // Anything in front on the same line ("Father's", "File", "Bank", "Full") qualifies it.
            if (before != null) return false
            // "Name of the College / Institute / Hospital / Bank ..." names a thing. The labels that
            // do mean the person ("name of candidate") are matched as longer labels.
            var next = end
            while (next < lower.length && (lower[next] == ' ' || lower[next] == '\t')) next++
            if (lower.startsWith("of", next) && (next + 2 >= lower.length || !lower[next + 2].isLetter())) return false
            return true
        }
        if (before == null) return true
        val owner = before.removeSuffix("'s")
        // "Husband's Father's Name", "Spouse DOB": someone else's. "Candidate's Father's Name" is the user's.
        return owner !in OTHER_PERSON && (owner == before || owner in SELF_OWNERS)
    }

    /** The word right before [at] on the same line, or null when the line starts there or a digit/symbol is in front. */
    private fun wordBefore(lower: String, at: Int): String? {
        var end = at
        while (end > 0 && (lower[end - 1] == ' ' || lower[end - 1] == '\t')) end--
        var start = end
        while (start > 0 && (lower[start - 1].isLetter() || lower[start - 1] == '\'' || lower[start - 1] == '-')) start--
        return if (start < end && lower[end - 1].let { it.isLetter() || it == '\'' }) lower.substring(start, end) else null
    }

    /** The name that starts [rest] (the text right after a label), or null when it is not a clean name. */
    private fun nameAfter(rest: String): PersonalValue? {
        val matcher = NAME_LEAD.matcher(rest)
        var pos = if (matcher.lookingAt()) matcher.end() else 0
        val words = mutableListOf<String>()
        while (true) {
            val word = NAME_WORD.matcher(rest).region(pos, rest.length)
            if (!word.lookingAt()) break
            val printed = word.group()
            val bare = printed.lowercase().replace("'", "").trim('.', '-')
            // The next field of a row printed side by side: the name is complete.
            if (bare in NEXT_FIELD) break
            // A lowercase word that is no name particle means this is a sentence, not a label and value.
            if (printed.first().isLowerCase() && bare !in NAME_PARTICLES) return null
            words += printed
            if (words.size > MAX_NAME_WORDS) return null
            pos = word.end()
            if (pos < rest.length && rest[pos] == ',') return null
            val gap = SPACES.matcher(rest).region(pos, rest.length)
            if (!gap.lookingAt()) break
            pos = gap.end()
        }
        if (words.isEmpty()) return null
        // A full stop after the last word ends the sentence; one after an initial ("K.") or a title ("Dr.") belongs to it.
        // Three-letter surnames (Rao, Das, Roy) are words, not initials.
        val closing = words.last()
        val closingBare = closing.lowercase().replace("'", "").trim('.', '-')
        if (closing.endsWith(".") && closingBare !in TITLES && closingBare.length > 2) words[words.lastIndex] = closing.trimEnd('.')
        val value = words.joinToString(" ")
        val bareWords = words.map { it.lowercase().replace("'", "").trim('.', '-') }
        if (bareWords.all { it in TITLES } || bareWords.all { it in NOT_A_NAME }) return null
        val letters = value.filter(Char::isLetter)
        if (letters.length < 2 || value.length > 60) return null
        return PersonalValue(value, letters.lowercase())
    }

    /** The date that starts [rest], printed as on the page, or null. Two-digit years are refused as ambiguous. */
    private fun dateAfter(rest: String): PersonalValue? {
        val lead = DOB_LEAD.matcher(rest)
        val start = if (lead.lookingAt()) lead.end() else 0

        fun match(pattern: Pattern): Matcher? =
            pattern.matcher(rest).region(start, rest.length).takeIf { it.lookingAt() }

        val numeric = match(NUMERIC_DATE)
        val iso = if (numeric == null) match(ISO_DATE) else null
        val dayMonth = if (numeric == null && iso == null) match(DAY_MONTH_YEAR) else null
        val monthDay = if (numeric == null && iso == null && dayMonth == null) match(MONTH_DAY_YEAR) else null

        val (matcher, parts) = when {
            numeric != null -> numeric to Triple(numeric.group(3).toInt(), numeric.group(2).toIntOrNull(), numeric.group(1).toInt())
            iso != null -> iso to Triple(iso.group(1).toInt(), iso.group(2).toIntOrNull(), iso.group(3).toInt())
            dayMonth != null -> dayMonth to Triple(dayMonth.group(3).toInt(), monthNumber(dayMonth.group(2)), dayMonth.group(1).toInt())
            monthDay != null -> monthDay to Triple(monthDay.group(3).toInt(), monthNumber(monthDay.group(1)), monthDay.group(2).toInt())
            else -> return null
        }
        val (year, month, day) = parts
        if (month == null || month !in 1..12 || day !in 1..31 || year !in 1900..2100) return null
        val printed = matcher.group().trim()
        return PersonalValue(printed, String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day))
    }

    private fun monthNumber(word: String): Int? {
        val w = word.lowercase()
        if (w.length < 3) return null
        val index = MONTHS.indexOfFirst { it.startsWith(w) }
        return if (index >= 0) index + 1 else null
    }
}
