package app.m0.intelligence.router

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import java.text.Normalizer

/** What a question about the files themselves asks for. */
enum class FileIntent {
    /** "how many PDFs do I have", "kitni files hai". */
    COUNT,

    /** "list my documents", "files added this week", "kaunsi files hai". Newest first. */
    LIST,

    /** "latest bill", "most recent file", "sabse nayi pdf". One file. */
    LATEST
}

/** The "added ..." window of a question. Calendar based, in the phone's time zone. */
enum class FilePeriod { TODAY, THIS_WEEK, THIS_MONTH }

/** A routed question: what to do, and the filters it names. */
data class FileQuestion(
    val intent: FileIntent,
    val type: FileType? = null,
    val category: Category? = null,
    val period: FilePeriod? = null
)

/**
 * Recognises questions about the user's files themselves ("how many PDFs", "list my documents",
 * "latest bill", "files added this week", in English and Hinglish) so that SQL over the `documents`
 * table answers them, not the language model. The SQL is in [FileQuestionQueries].
 *
 * A miss costs one slow answer from the model; a false positive answers a different question than the
 * one asked. So the grammar is closed: every word of the question must be one the grammar explains
 * (a thing asked, a first-person word, a filler, a file noun, a period). One unexplained word, for
 * example "pages", "amount", "need" or "contain", and the question is not a file question.
 */
object FileQuestionRouter {

    private const val MAX_TOKENS = 12

    private val SPLIT = Regex("[^\\p{L}\\p{N}\\p{M}]+")

    fun route(question: String): FileQuestion? {
        val tokens = Normalizer.normalize(question, Normalizer.Form.NFKC).lowercase()
            .replace('’', '\'')
            .replace("'", "")
            .split(SPLIT)
            .filter(String::isNotEmpty)
        if (tokens.isEmpty() || tokens.size > MAX_TOKENS) return null
        val words = classify(tokens) ?: return null
        return decide(words, many = tokens.any { it in MANY_CUES })
    }

    private enum class Role {
        FILLER, ME, COUNT, EXISTS, LIST_STRONG, LIST_WEAK, LATEST, SUPERLATIVE, ADDED, PERIOD, NOUN
    }

    private class Noun(val type: FileType?, val category: Category?, val generic: Boolean, val plural: Boolean)

    private class Word(val role: Role, val noun: Noun? = null, val period: FilePeriod? = null)

    private fun classify(tokens: List<String>): List<Word>? {
        val out = ArrayList<Word>()
        var i = 0
        while (i < tokens.size) {
            val phrase = if (i + 1 < tokens.size) PHRASES[tokens[i] + " " + tokens[i + 1]] else null
            if (phrase != null) {
                out += phrase
                i += 2
                continue
            }
            out += WORDS[tokens[i]] ?: return null
            i += 1
        }
        return out
    }

    private fun decide(words: List<Word>, many: Boolean): FileQuestion? {
        val roles = words.map { it.role }.toSet()
        val nouns = words.mapNotNull { it.noun }
        if (nouns.isEmpty()) return null
        val types = nouns.mapNotNull { it.type }.toSet()
        val categories = nouns.mapNotNull { it.category }.toSet()
        val periods = words.mapNotNull { it.period }.toSet()
        if (types.size > 1 || categories.size > 1 || periods.size > 1) return null

        val latest = Role.LATEST in roles
        if (Role.SUPERLATIVE in roles && !latest) return null
        val plural = nouns.last().plural
        // "files", "pdf files": a file noun of its own. "bills", "insurance": only a category.
        val named = types.isNotEmpty() || nouns.any { it.generic }

        val intent = when {
            latest -> when {
                Role.COUNT in roles -> return null
                Role.SUPERLATIVE in roles || !plural -> FileIntent.LATEST
                else -> FileIntent.LIST
            }
            Role.COUNT in roles -> FileIntent.COUNT
            Role.LIST_STRONG in roles || Role.LIST_WEAK in roles -> FileIntent.LIST
            Role.EXISTS in roles && Role.ME in roles -> FileIntent.COUNT
            Role.ADDED in roles && periods.isNotEmpty() && plural -> FileIntent.LIST
            else -> return null
        }
        // One file, or a list, is asked for with a plural noun or a word that means "all of them".
        if (intent == FileIntent.LIST && !plural && !many) return null
        if (!named) {
            when (intent) {
                FileIntent.COUNT -> Unit
                // "latest bill" is a file; "what is my latest bill" asks for the amount, not the file.
                FileIntent.LATEST -> if (Role.LIST_WEAK in roles) return null
                // "show my bills" and "what insurance do I have" ask about the contents.
                FileIntent.LIST -> return null
            }
        }
        return FileQuestion(intent, types.firstOrNull(), categories.firstOrNull(), periods.firstOrNull())
    }

    // Words that mean "all of them" in a list question.
    private val MANY_CUES = setOf(
        "all", "sab", "saari", "saare", "sare", "list", "lists", "kaunsi", "kaunse", "konsi", "konse", "kaun",
        "सब", "सारी", "सारे",
        "कौनसी", "कौनसे", "कौन"
    )

    private val PHRASES = HashMap<String, List<Word>>()
    private val WORDS = HashMap<String, Word>()

    // Questions are NFKC-normalised before lookup, so the keys are too (Devanagari nukta letters).
    private fun key(word: String) = Normalizer.normalize(word, Normalizer.Form.NFKC)

    private fun role(role: Role, vararg words: String) = words.forEach { WORDS[key(it)] = Word(role) }

    private fun noun(
        words: List<String>,
        plural: Boolean,
        type: FileType? = null,
        category: Category? = null,
        generic: Boolean = false
    ) = words.forEach { WORDS[key(it)] = Word(Role.NOUN, Noun(type, category, generic, plural)) }

    private fun period(period: FilePeriod, vararg phrases: String) =
        phrases.forEach { PHRASES[key(it)] = listOf(Word(Role.PERIOD, period = period)) }

    init {
        role(
            Role.FILLER,
            "the", "a", "an", "of", "do", "does", "did", "are", "is", "was", "were", "there", "to", "in", "on",
            "at", "for", "from", "with", "and", "please", "tell", "give", "have", "has", "had", "got", "it",
            "them", "been", "so", "far", "now", "currently", "stored", "app", "m0", "phone", "mobile", "device",
            "here", "all", "abhi", "ab", "tak", "yahan", "yaha", "isme", "ismein",
            "hai", "hain", "ho", "tha", "thi", "the", "ke", "ki", "ka", "ko", "mein", "par", "pe", "se", "si",
            "kya", "ye", "yeh", "wo", "vo", "bhi", "aur", "sab", "saari", "saare", "sare",
            "है", "हैं", "के", "की", "का",
            "में", "क्या", "सब", "सारी",
            "सारे", "सी", "से"
        )
        role(
            Role.ME,
            "i", "my", "mine", "me", "we", "our", "mera", "meri", "mere", "mujhe", "mujhko", "hamare", "hamari",
            "apne", "apni", "paas",
            "मेरे", "मेरी", "मेरा",
            "पास"
        )
        role(
            Role.COUNT,
            "count", "total", "kul", "kitni", "kitne", "kitna",
            "कितनी", "कितने"
        )
        role(Role.EXISTS, "any", "koi", "कोई")
        role(
            Role.LIST_STRONG,
            "list", "lists", "show", "display", "dikhao", "dikha", "dikhaiye", "dikhaye", "dikhana",
            "दिखाओ"
        )
        role(
            Role.LIST_WEAK,
            "what", "whats", "which", "kaunsi", "kaunse", "kaun", "konsi", "konse",
            "batao", "bata", "bataiye", "bataye", "batana",
            "कौनसी", "कौनसे", "कौन",
            "बताओ"
        )
        role(
            Role.LATEST,
            "latest", "newest", "recent", "recently", "last", "naya", "nayi", "naye", "nayee", "akhri", "aakhri",
            "नया", "नई", "नए", "आखिरी"
        )
        role(Role.SUPERLATIVE, "most", "sabse", "सबसे")
        role(
            Role.ADDED,
            "added", "add", "uploaded", "upload", "imported", "saved", "indexed", "aayi", "aayin", "aaye",
            "jodi", "jode", "joda", "daali", "daale", "daala"
        )
        WORDS["today"] = Word(Role.PERIOD, period = FilePeriod.TODAY)
        WORDS["aaj"] = Word(Role.PERIOD, period = FilePeriod.TODAY)
        WORDS["आज"] = Word(Role.PERIOD, period = FilePeriod.TODAY)

        period(
            FilePeriod.THIS_WEEK,
            "this week", "is week", "iss week", "is hafte", "iss hafte", "is haftey", "iss haftey",
            "is hafta", "iss hafta", "इस हफ्ते"
        )
        period(
            FilePeriod.THIS_MONTH,
            "this month", "is month", "iss month", "is mahine", "iss mahine", "is mahina", "iss mahina",
            "इस महीने"
        )
        PHRASES["how many"] = listOf(Word(Role.COUNT))
        PHRASES["number of"] = listOf(Word(Role.COUNT))
        PHRASES["most recent"] = listOf(Word(Role.SUPERLATIVE), Word(Role.LATEST))

        noun(
            listOf("file", "document", "doc", "फाइल", "फ़ाइल",
                "दस्तावेज", "दस्तावेज़"),
            plural = false, generic = true
        )
        noun(
            listOf("files", "documents", "docs", "फाइलें", "फ़ाइलें"),
            plural = true, generic = true
        )
        noun(listOf("pdf", "पीडीएफ"), plural = false, type = FileType.PDF)
        noun(listOf("pdfs"), plural = true, type = FileType.PDF)
        noun(
            listOf("image", "photo", "picture", "pic", "screenshot", "jpg", "jpeg", "png",
                "फोटो", "तस्वीर"),
            plural = false, type = FileType.Image
        )
        noun(
            listOf("images", "photos", "pictures", "pics", "screenshots", "तस्वीरें"),
            plural = true, type = FileType.Image
        )
        noun(listOf("txt"), plural = false, type = FileType.Text)
        noun(
            listOf("docx", "xlsx", "pptx", "ppt", "excel", "spreadsheet", "powerpoint"),
            plural = false, type = FileType.Office
        )
        noun(listOf("spreadsheets"), plural = true, type = FileType.Office)
        // "text" and "word" mean a file type only next to a file noun ("text files", "word document").
        for ((lead, type) in listOf("text" to FileType.Text, "word" to FileType.Office)) {
            for (tail in listOf("file", "document", "doc")) {
                PHRASES["$lead $tail"] = listOf(Word(Role.NOUN, Noun(type, null, true, false)))
                PHRASES["$lead ${tail}s"] = listOf(Word(Role.NOUN, Noun(type, null, true, true)))
            }
        }
        // Categories are guessed from the words in a file, so they only answer "how many" and "latest".
        noun(listOf("bill", "invoice", "receipt"), plural = false, category = Category.Bills)
        noun(listOf("bills", "invoices", "receipts"), plural = true, category = Category.Bills)
        noun(listOf("insurance"), plural = false, category = Category.Insurance)
    }
}
