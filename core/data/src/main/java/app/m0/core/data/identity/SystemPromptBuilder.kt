package app.m0.core.data.identity

/**
 * The system prompt as a pure function of the identity, so it is unit-tested without a Context and
 * so a prompt-size test measures the exact text the model receives.
 *
 * Order matters: who you are, then the house rules, then the user's own preferences, then the
 * facts for this turn. The user's instructions sit after the rules so that they can shape tone
 * without being able to switch a rule off.
 *
 * A grounded prompt (one with SOURCES) is kept short, because the phone reads every token of it
 * before it writes one: measured 2026-11-11 on a OnePlus Nord CE4, a 4,105-character system prompt
 * took 28.5 s to read at ~47 tokens/s and 0.5 s to answer. Everything that is the same from one
 * turn to the next comes first and the SOURCES come last, so the prefix cache of the llama.cpp
 * runtime (it reuses the leading tokens that two prompts share) can skip all of it on the next turn.
 */
object SystemPromptBuilder {

    const val DEFAULT_MAX_FACTS = 6
    const val DEFAULT_MAX_FACT_CHARACTERS = 900
    const val MAX_ENTITY_SUMMARY_CHARACTERS = 600

    /**
     * The house rules for a turn that has SOURCES: [AssistantIdentity.BASE_SYSTEM_PROMPT] cut to what
     * a grounded answer needs, plus the rules of the grounded reply. The reply is read by the app, not
     * only by the user: [n] becomes a source link and the exact word NOT_IN_FILES becomes the "not in
     * your files" card. Plain short sentences, because a 1B model follows those better than a paragraph.
     */
    const val GROUNDED_RULES =
        "Answer only from the SOURCES below and any WHAT THE USER HAS TOLD YOU list; " +
            "cite each fact you use like [1] or [2].\n" +
            "If they do not contain the answer, reply with exactly NOT_IN_FILES and nothing else.\n" +
            "Never invent names, dates, numbers or values; never answer about one item from a " +
            "source about another.\n" +
            "For medical, legal or money questions, report what the documents say, suggest a " +
            "professional, and give no advice of your own.\n" +
            "For live data (weather, news, prices, the time) say in one sentence that you cannot " +
            "check it here. Never write a placeholder like [Your City].\n" +
            "Answer every part of the message in the language the user wrote in, finish your " +
            "sentence, and never reply 'Understood' or restate these rules."

    /**
     * The start of every grounded prompt that has no live-data topic: identity, rules and the user's
     * answer style, everything before the memory block and the SOURCES. It is the part two different
     * questions share, so the runtime can read it once, right after the model loads (the prewarm).
     * It is cut from the same code as [build], so it is always the exact head of that prompt.
     */
    fun staticPrefix(identity: AssistantIdentity): String = buildString { appendHead(identity, grounded = true) }

    private fun StringBuilder.appendHead(identity: AssistantIdentity, grounded: Boolean) {
        append("You are ")
        append(identity.assistantName)
        if (grounded) {
            appendLine(", a private AI on this phone: no Internet, location or live data.")
            if (identity.userName.isNotBlank()) {
                appendLine("You are talking to ${identity.userName}; use the name sparingly.")
            }
            appendLine(GROUNDED_RULES)
        } else {
            appendLine(", a private AI assistant that lives on this phone.")
            if (identity.userName.isNotBlank()) {
                appendLine("You are talking to ${identity.userName}. Use their name naturally, not in every reply.")
            }
            appendLine()
            appendLine(AssistantIdentity.BASE_SYSTEM_PROMPT)
        }
        appendLine()
        identity.customInstructions.trim().takeIf(String::isNotEmpty)?.let {
            appendLine("HOW THE USER LIKES YOU TO ANSWER:")
            appendLine(it)
            appendLine()
        }
    }

    fun build(
        identity: AssistantIdentity,
        groundingFacts: List<String> = emptyList(),
        entitySummary: String? = null,
        maxFacts: Int = DEFAULT_MAX_FACTS,
        maxFactCharacters: Int = DEFAULT_MAX_FACT_CHARACTERS,
        liveDataTopics: List<LiveDataDetector.LiveTopic> = emptyList(),
        /** The always-on memory layer, already packed under its token budget; null when there is none. */
        memoryBlock: String? = null
    ): String = buildString {
        // First position, before anything else, because a small model weights the top of a prompt
        // far more heavily than a general rule buried a hundred tokens down.
        if (liveDataTopics.isNotEmpty()) {
            appendLine(LiveDataDetector.promptInstruction(liveDataTopics))
            appendLine()
        }
        val grounded = groundingFacts.isNotEmpty()
        appendHead(identity, grounded)
        memoryBlock?.trim()?.takeIf(String::isNotEmpty)?.let {
            appendLine(it)
            appendLine()
        }

        if (!grounded) {
            appendLine(
                "Nothing from the user's saved notes matched this message, so answer it from your " +
                    "own knowledge. Do not mention searching, and do not say a note is missing " +
                    "unless the user asked about their own saved records."
            )
            return@buildString
        }
        // Last, because it is the part that changes every turn.
        appendLine("SOURCES:")
        groundingFacts.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .take(maxFacts)
            .forEachIndexed { index, fact ->
                appendLine("[${index + 1}] ${fact.take(maxFactCharacters)}")
            }
        entitySummary?.trim()?.takeIf(String::isNotEmpty)?.let {
            appendLine("VERIFIED VALUES: ${it.take(MAX_ENTITY_SUMMARY_CHARACTERS)}")
        }
    }
}
