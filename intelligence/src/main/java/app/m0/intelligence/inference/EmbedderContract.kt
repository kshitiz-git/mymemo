package app.m0.intelligence.inference

interface Embedder {
    val modelId: String
    val dimension: Int

    suspend fun embed(text: String): ByteArray

    /**
     * Stored vectors are keyed by this, not by [modelId]. It changes whenever the text fed to the
     * model changes (for example a task prompt is added), so vectors written the old way are
     * rebuilt instead of being compared with query vectors written the new way.
     */
    val indexKey: String get() = modelId

    /** Embeds a search query. Models trained with task prompts add theirs here. */
    suspend fun embedQuery(query: String): ByteArray = embed(query)

    /** Embeds a stored passage; [title] is the file it came from, when known. */
    suspend fun embedDocument(title: String?, text: String): ByteArray = embed(text)

    /**
     * Called once after a single query has been embedded, before anything else needs the memory.
     * A runtime that holds native memory frees it here unless it may stay resident beside the
     * answer model. Indexing, which embeds thousands of chunks in a row, never calls it.
     */
    suspend fun onQueryEmbedded() {}
}

/**
 * EmbeddingGemma was trained with task prompts. These are the model card's defaults for retrieval
 * (https://ai.google.dev/gemma/docs/embeddinggemma/model_card, read 2026-11-10): queries use
 * "task: search result | query: ", documents use "title: {title | none} | text: ". The card also
 * says a real title improves document embeddings, so the file name is passed as the title.
 */
object EmbeddingGemmaPrompts {
    /** Part of [Embedder.indexKey]; bump it whenever the prompt text below changes. */
    const val FORMAT_VERSION = "gemma-prompts-v1"

    fun query(text: String): String = "task: search result | query: $text"

    fun document(title: String?, text: String): String {
        val cleanTitle = title?.replace('|', ' ')?.trim()?.takeIf(String::isNotEmpty) ?: "none"
        return "title: $cleanTitle | text: $text"
    }

    /** True for an EmbeddingGemma file or model id; other embedders get the text unchanged. */
    fun appliesTo(vararg names: String): Boolean = names.any { name ->
        val compact = name.lowercase().replace("-", "").replace("_", "")
        "embeddinggemma" in compact
    }
}

/**
 * There is deliberately no deterministic/hash embedding fallback. The native EmbeddingGemma
 * runtime and model asset are not packaged in this project, so treating arbitrary bytes as a
 * semantic vector would make retrieval appear to work while returning meaningless results.
 */
object EmbeddingGemmaRuntimeAvailability {
    const val MODEL_ID = "embeddinggemma-308m-q-256d"
    const val DIMENSION = 768
    const val IS_AVAILABLE = false
    const val UNAVAILABLE_REASON =
        "EmbeddingGemma native runtime and model asset are not packaged in this build."
}

class EmbeddingRuntimeUnavailableException : IllegalStateException(
    EmbeddingGemmaRuntimeAvailability.UNAVAILABLE_REASON
)

class LocalEmbeddingGemma : Embedder {
    override val modelId: String = EmbeddingGemmaRuntimeAvailability.MODEL_ID
    override val dimension: Int = EmbeddingGemmaRuntimeAvailability.DIMENSION

    override suspend fun embed(text: String): ByteArray {
        throw EmbeddingRuntimeUnavailableException()
    }
}
