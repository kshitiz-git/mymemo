package app.m0.core.data.memory

/** What the chat does with one user message, as far as memory is concerned. */
sealed interface MemoryCapture {
    /** "remember ..." and its forms: saved at once, shown as a Saved card with Undo. [payload] is the part to keep. */
    data class Explicit(val payload: String) : MemoryCapture

    /** A deterministic rule found a fact: saved silently with confidence 0.6, never shown as a Saved card. */
    data class Learned(val fact: RuleMemory) : MemoryCapture

    /** The older sentence-shape auto-save: the whole sentence, shown as a Saved card with Undo. */
    data class SentenceShape(val sentence: String) : MemoryCapture

    data object None : MemoryCapture

    companion object {
        /**
         * Order matters: a command is always honoured; only then do the two learning paths run, and
         * only when [learnFromChats] is on. A rule match wins over the sentence-shape save so one
         * message is never saved twice. [explicit] and [sentenceShape] are the chat's own matchers,
         * passed in because they share the chat's question and lookup guards.
         */
        fun decide(
            message: String,
            learnFromChats: Boolean,
            explicit: (String) -> String?,
            sentenceShape: (String) -> String?
        ): MemoryCapture {
            explicit(message)?.let { return Explicit(it) }
            if (!learnFromChats) return None
            MemoryRuleExtractor.extract(message)?.let { return Learned(it) }
            sentenceShape(message)?.let { return SentenceShape(it) }
            return None
        }
    }
}
