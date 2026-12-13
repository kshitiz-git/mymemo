package app.m0.core.data.memory

import app.m0.core.domain.model.MemoryType

/**
 * A fact a deterministic rule found in one chat message (PERSONAL_MEMORY_ARCHITECTURE.md §4, path 2).
 * [text] is the user's own sentence, so the Memory tab shows what they typed. [subject] is always
 * `"user"`; the forget-topic matcher ignores that value so it never matches every memory.
 */
data class RuleMemory(
    val type: MemoryType,
    val subject: String,
    val predicate: String,
    val objectText: String,
    val text: String
)

/**
 * Finds who the user is, what they work on and how they like to be answered, with no model call and
 * no allocation beyond a few regex matches, so the result is available for the very next message.
 *
 * It is deliberately strict. A message must be one short statement that is, from its first word to its
 * last, one of the shapes below. A miss costs the user one "remember ..." command; a false positive
 * writes something untrue into the prompt of every later turn. So:
 *  - a question never matches (a `?`, or a first word that opens a question);
 *  - a second clause never matches (`and`, `but`, `because` ... anywhere in the captured part);
 *  - a negated or vague capture never matches ("my name is not ...", "I work on it", "I work on weekends").
 *
 * Shapes (English, then the common Hinglish form):
 *  - identity:   "my name is X" / "mera naam X hai"
 *  - project:    "I work on X", "I'm working on X", "I'm building X" / "main X pe kaam kar raha hoon"
 *  - preference: "I prefer X", "I don't like X", "I dislike X", "don't use X" / "mujhe X pasand hai"
 */
object MemoryRuleExtractor {

    const val SUBJECT_USER = "user"
    const val PREDICATE_NAME = "name"
    const val PREDICATE_WORKS_ON = "works_on"
    const val PREDICATE_PREFERS = "prefers"
    const val PREDICATE_DISLIKES = "dislikes"
    const val PREDICATE_AVOIDS = "avoids"

    private const val MAX_MESSAGE_CHARS = 160
    private const val MAX_OBJECT_CHARS = 80

    private const val APOSTROPHE = "['’]"

    // One word: letters or digits first, then the characters that appear inside names of things (M0, C++, node.js, e-mail).
    private const val WORD = "[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}'’._+#/-]*"
    private fun words(max: Int) = "$WORD(?:\\s+$WORD){0,${max - 1}}"

    private val OPTIONAL = RegexOption.IGNORE_CASE

    private val LEADING_GREETING = Regex("^(?:(?:hi+|hey+|hello|namaste)\\b[,!.\\s]*)", OPTIONAL)
    private val TRAILING_PUNCTUATION = Regex("[.!\\s]+$")
    private val WHITESPACE = Regex("\\s+")

    private val QUESTION_START = Regex(
        "^(?:what|whats|who|whom|whose|where|when|why|how|which|is|are|am|was|were|can|could|will|would|" +
            "should|shall|kya|kaun|kab|kahan|kaha|kaise|kyun|kyu|kitna|kitne|kitni|kis|kiska|kiski)\\b" +
            "|^(?:do|does|did)\\s+(?!not\\b)",
        OPTIONAL
    )

    /**
     * Hindi puts the question word anywhere, most often near the end: "mera naam kya hai" matched the
     * Hinglish name shape with the name "kya" and was saved as the user's name (phone, 2026-11-22).
     */
    private val HINDI_QUESTION_WORD = Regex(
        "(?<![\\p{L}\\p{M}])(?:kya|kaun|kab|kahan|kaha|kaise|kyun|kyu|kitna|kitne|kitni|kiska|kiski|" +
            "क्या|कौन|कब|कहाँ|कहां|कैसे|क्यों|कितना|कितने|कितनी)(?![\\p{L}\\p{M}])",
        OPTIONAL
    )

    private val NAME_ENGLISH = Regex("^my\\s+name(?:\\s+is|${APOSTROPHE}s)\\s+(${words(3)})$", OPTIONAL)
    private val NAME_HINGLISH = Regex("^mera\\s+(?:naam|name)\\s+(${words(3)})\\s+(?:hai|h)$", OPTIONAL)

    private val PROJECT_ENGLISH = Regex(
        "^i(?:\\s+am|${APOSTROPHE}m)?\\s+(?:work\\s+on|working\\s+on|building|developing)\\s+(${words(6)})$",
        OPTIONAL
    )
    private val PROJECT_HINGLISH_WORKING = Regex(
        "^(?:main|mai|mein)\\s+(${words(5)})\\s+(?:pe|par|per)\\s+kaam\\s+kar\\s+(?:raha|rahi)\\s+(?:hoon|hun|hu)$",
        OPTIONAL
    )
    private val PROJECT_HINGLISH_BUILDING = Regex(
        "^(?:main|mai|mein)\\s+(${words(5)})\\s+bana\\s+(?:raha|rahi)\\s+(?:hoon|hun|hu)$",
        OPTIONAL
    )

    private val PREFER_ENGLISH = Regex("^i\\s+prefer\\s+(${words(8)})$", OPTIONAL)
    private val DISLIKE_ENGLISH = Regex(
        "^i\\s+(?:don${APOSTROPHE}?t|do\\s+not)\\s+like\\s+(${words(8)})$|^i\\s+dislike\\s+(${words(8)})$",
        OPTIONAL
    )
    private val AVOID_ENGLISH = Regex(
        "^(?:please\\s+)?(?:don${APOSTROPHE}?t|do\\s+not|never)\\s+" +
            "((?:use|add|write|explain|repeat|show|say|mention|include|ask|start|apologi[sz]e|summari[sz]e|" +
            "translate|reply|respond|answer|be\\s+(?:verbose|wordy|lengthy|chatty|formal|robotic|repetitive))" +
            "(?:\\s+${words(5)})?)$",
        OPTIONAL
    )
    private val PREFER_HINGLISH = Regex("^mujhe\\s+(${words(6)})\\s+pasand\\s+(?:hai|hain|h)$", OPTIONAL)
    private val DISLIKE_HINGLISH = Regex(
        "^mujhe\\s+(${words(6)})\\s+(?:pasand\\s+nahi(?:\\s+(?:hai|hain|h))?|nahi\\s+pasand(?:\\s+(?:hai|hain|h))?)$",
        OPTIONAL
    )

    /** A second clause or a question word inside a capture means the sentence is not a plain statement. */
    private val CLAUSE_WORDS = setOf(
        "and", "or", "but", "because", "so", "which", "that", "who", "while", "when", "if", "then", "also",
        "since", "though", "although", "as", "how", "what", "why", "where",
        "aur", "lekin", "kyunki", "jab", "agar"
    )

    /** A pronoun or filler as the first word: the sentence points at something the message does not name. */
    private val VAGUE_FIRST_WORDS = setOf(
        "it", "this", "that", "these", "those", "them", "him", "her", "you", "me", "us", "something",
        "anything", "nothing", "everything", "stuff", "things", "thing", "one", "not", "no",
        "ye", "yeh", "wo", "woh", "vo", "ise", "use", "kuch", "koi", "sab", "sabhi", "bahut", "bohot",
        "zyada", "jyada", "bhi", "nahi"
    )

    /** Words that make a statement about right now, not about the user. */
    private val MOMENTARY_WORDS = setOf(
        "today", "tomorrow", "tonight", "yesterday", "now", "later", "again", "soon", "aaj", "kal", "abhi"
    )

    /** "I work on weekends" is a schedule, not a project. */
    private val SCHEDULE_WORDS = setOf(
        "weekend", "weekends", "weekday", "weekdays", "monday", "mondays", "tuesday", "tuesdays", "wednesday",
        "wednesdays", "thursday", "thursdays", "friday", "fridays", "saturday", "saturdays", "sunday", "sundays",
        "morning", "mornings", "evening", "evenings", "night", "nights", "afternoon", "afternoons"
    )

    /** A name that starts with one of these is not a name: "my name is not Raj" must not store "not Raj". */
    private val NOT_A_NAME = setOf(
        "not", "no", "none", "nothing", "unknown", "secret", "private", "a", "an", "the", "what", "who", "sure",
        "sorry", "also", "nahi", "koi", "kuch"
    )

    /** Function words that never sit inside a person's name: "my name is on the list" is not a name. */
    private val NAME_BAD_TOKENS = setOf(
        "i", "is", "am", "are", "hai", "hoon", "hu", "on", "in", "at", "the", "a", "an", "for", "to", "with",
        "from", "by", "here", "there", "now", "today", "tomorrow", "again", "too", "just", "really", "very"
    )

    /** Returns the fact in [message], or null when the message is not exactly one of the known shapes. */
    fun extract(message: String): RuleMemory? {
        var text = message.trim()
        if (text.isEmpty() || text.length > MAX_MESSAGE_CHARS) return null
        if (text.any { it == '?' || it == '\n' || it == '\r' }) return null
        text = text.replace(LEADING_GREETING, "").replace(TRAILING_PUNCTUATION, "").trim()
        if (text.isEmpty() || QUESTION_START.containsMatchIn(text) || HINDI_QUESTION_WORD.containsMatchIn(text)) {
            return null
        }
        text = text.replace(WHITESPACE, " ")

        return identity(text)
            ?: project(text)
            ?: preference(text)
    }

    private fun identity(text: String): RuleMemory? {
        val name = (NAME_ENGLISH.matchEntire(text) ?: NAME_HINGLISH.matchEntire(text))
            ?.groupValues?.get(1) ?: return null
        val tokens = tokensOf(name)
        if (tokens.first() in NOT_A_NAME || tokens.any { it in CLAUSE_WORDS }) return null
        if (tokens.any { it in NAME_BAD_TOKENS }) return null
        if (name.length > MAX_OBJECT_CHARS || name.none(Char::isLetter)) return null
        return RuleMemory(MemoryType.Identity, SUBJECT_USER, PREDICATE_NAME, name, text)
    }

    private fun project(text: String): RuleMemory? {
        val target = (PROJECT_ENGLISH.matchEntire(text)
            ?: PROJECT_HINGLISH_WORKING.matchEntire(text)
            ?: PROJECT_HINGLISH_BUILDING.matchEntire(text))
            ?.groupValues?.get(1) ?: return null
        if (!isSpecific(target, rejectFirst = VAGUE_FIRST_WORDS, rejectAnywhere = CLAUSE_WORDS + MOMENTARY_WORDS + SCHEDULE_WORDS)) {
            return null
        }
        return RuleMemory(MemoryType.Project, SUBJECT_USER, PREDICATE_WORKS_ON, target, text)
    }

    private fun preference(text: String): RuleMemory? {
        val reject = CLAUSE_WORDS + MOMENTARY_WORDS
        PREFER_ENGLISH.matchEntire(text)?.let { match ->
            val target = match.groupValues[1]
            return if (isSpecific(target, VAGUE_FIRST_WORDS, reject)) {
                RuleMemory(MemoryType.Preference, SUBJECT_USER, PREDICATE_PREFERS, target, text)
            } else null
        }
        DISLIKE_ENGLISH.matchEntire(text)?.let { match ->
            val target = match.groupValues[1].ifEmpty { match.groupValues[2] }
            return if (isSpecific(target, VAGUE_FIRST_WORDS, reject)) {
                RuleMemory(MemoryType.Preference, SUBJECT_USER, PREDICATE_DISLIKES, target, text)
            } else null
        }
        AVOID_ENGLISH.matchEntire(text)?.let { match ->
            val target = match.groupValues[1]
            // The first word is the verb ("use", "be"); the vague-pronoun check belongs to what follows it.
            val rest = tokensOf(target).drop(1).joinToString(" ")
            val restOk = rest.isEmpty() || isSpecific(rest, VAGUE_FIRST_WORDS, reject)
            return if (restOk && isSpecific(target, emptySet(), reject)) {
                RuleMemory(MemoryType.Preference, SUBJECT_USER, PREDICATE_AVOIDS, target, text)
            } else null
        }
        PREFER_HINGLISH.matchEntire(text)?.let { match ->
            val target = match.groupValues[1]
            return if (isSpecific(target, VAGUE_FIRST_WORDS, reject)) {
                RuleMemory(MemoryType.Preference, SUBJECT_USER, PREDICATE_PREFERS, target, text)
            } else null
        }
        DISLIKE_HINGLISH.matchEntire(text)?.let { match ->
            val target = match.groupValues[1]
            return if (isSpecific(target, VAGUE_FIRST_WORDS, reject)) {
                RuleMemory(MemoryType.Preference, SUBJECT_USER, PREDICATE_DISLIKES, target, text)
            } else null
        }
        return null
    }

    /** True when [target] names something: it is not too long, starts with a real word and holds no second clause. */
    private fun isSpecific(target: String, rejectFirst: Set<String>, rejectAnywhere: Set<String>): Boolean {
        if (target.length > MAX_OBJECT_CHARS || target.none(Char::isLetter)) return false
        val tokens = tokensOf(target)
        if (tokens.isEmpty()) return false
        if (tokens.first() in rejectFirst) return false
        return tokens.none { it in rejectAnywhere }
    }

    private fun tokensOf(value: String): List<String> =
        value.lowercase().split(' ').filter(String::isNotEmpty)
}
