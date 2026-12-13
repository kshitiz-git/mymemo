package app.m0.intelligence.inference

/**
 * Reads a question and a candidate passage together and says how well the passage answers it. That
 * is more accurate than comparing two separately computed vectors (a cross-encoder), and costs one
 * model pass per passage, so it only ever sees the few candidates the retrievers already picked.
 * Optional: when no reranker model is installed there is no [Reranker] and retrieval keeps its own
 * order.
 */
interface Reranker {
    val modelId: String

    /**
     * One raw relevance score per entry of [passages], in the same order; higher is more relevant.
     * Only the order and the gaps carry meaning, not the absolute number. Null when the passages
     * could not all be scored within the reranker's time budget, or it has stopped trying after
     * repeated failures; the caller then keeps the order it already has. Throws on a real failure.
     */
    suspend fun score(query: String, passages: List<String>): FloatArray?
}
