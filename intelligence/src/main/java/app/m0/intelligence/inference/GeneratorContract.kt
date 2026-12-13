package app.m0.intelligence.inference

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList

/** One earlier message in the same chat, replayed so the model can resolve follow-up questions. */
data class ConversationTurn(val role: String, val text: String) {
    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
    }
}

interface Generator {
    val modelId: String

    /**
     * Emits the answer one decoded piece at a time. Streaming is the primary contract because a
     * local model needs tens of seconds to finish a reply, and a reader should see the first words
     * immediately rather than an empty screen. Cancelling the collector stops decoding.
     */
    fun generateAnswerStream(
        question: String,
        groundingFacts: List<String> = emptyList(),
        extractedEntitiesSummary: String? = null,
        systemPromptOverride: String? = null,
        history: List<ConversationTurn> = emptyList()
    ): Flow<String>

    suspend fun generateAnswer(
        question: String,
        groundingFacts: List<String> = emptyList(),
        extractedEntitiesSummary: String? = null,
        systemPromptOverride: String? = null,
        history: List<ConversationTurn> = emptyList()
    ): String? = generateAnswerStream(
        question = question,
        groundingFacts = groundingFacts,
        extractedEntitiesSummary = extractedEntitiesSummary,
        systemPromptOverride = systemPromptOverride,
        history = history
    ).toList().joinToString("").trim().takeIf(String::isNotEmpty)
}

/**
 * The locked Gemma runtime/model asset has not been added to this repository. Returning a
 * template that merely pretends to be a generated answer would make the on-device model status
 * dishonest, so callers must use retrieval excerpts until a verified runtime is integrated.
 */
object LocalGeneratorRuntimeAvailability {
    const val MODEL_ID = "gemma-3-1b-it"
    const val IS_AVAILABLE = false
    const val UNAVAILABLE_REASON =
        "Gemma native runtime and model asset are not packaged in this build."
}

class GeneratorRuntimeUnavailableException : IllegalStateException(
    LocalGeneratorRuntimeAvailability.UNAVAILABLE_REASON
)

class UnavailableLocalGenerator : Generator {
    override val modelId: String = LocalGeneratorRuntimeAvailability.MODEL_ID

    override fun generateAnswerStream(
        question: String,
        groundingFacts: List<String>,
        extractedEntitiesSummary: String?,
        systemPromptOverride: String?,
        history: List<ConversationTurn>
    ): Flow<String> = throw GeneratorRuntimeUnavailableException()
}
