package app.m0.core.data.memory

/**
 * Decides which memories "forget this topic" removes (PERSONAL_MEMORY_ARCHITECTURE.md §7). It is a
 * destructive action, so it errs toward matching too little: whole words only ("cat" never matches
 * "category"), every word of the topic must be present, and a topic made only of filler words
 * ("the", "my") matches nothing. The Memory tab shows the count before anything is removed.
 */
object ForgetTopicMatcher {

    private val STOP_WORDS = setOf(
        "the", "a", "an", "and", "or", "of", "to", "in", "on", "at", "is", "are", "was", "my", "me", "i", "it",
        "for", "with", "mera", "meri", "mere", "main", "hai", "ka", "ki", "ke", "aur"
    )

    // Letters, digits and combining marks (Devanagari vowel signs are marks, not letters). An apostrophe
    // ends a word, so "Rohan's" holds the word "rohan" and forgetting "rohan" finds it.
    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+")

    /** The words of [topic] that carry meaning, lower-cased. Empty means "match nothing". */
    fun topicWords(topic: String): List<String> =
        WORD.findAll(topic).map { it.value.lowercase() }.filter { it !in STOP_WORDS }.distinct().toList()

    /**
     * True when every word of [topic] appears as a whole word in [text], in [objectText], or in
     * [subject]. The subject `"user"` stands for the person using the app, so it never matches a
     * topic: forgetting "user" must not erase everything M0 knows.
     */
    fun matches(topic: String, text: String, subject: String?, objectText: String?): Boolean {
        val wanted = topicWords(topic)
        if (wanted.isEmpty() || wanted.all { it.length < 2 }) return false
        val present = HashSet<String>()
        fun addWordsOf(value: String?) {
            if (value != null) WORD.findAll(value).forEach { present += it.value.lowercase() }
        }
        addWordsOf(text)
        addWordsOf(objectText)
        if (subject != null && !subject.equals(MemoryRuleExtractor.SUBJECT_USER, ignoreCase = true)) addWordsOf(subject)
        return wanted.all { it in present }
    }
}
