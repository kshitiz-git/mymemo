package app.m0.intelligence.engine

/**
 * The last query vector, kept for a few seconds so the second search of the same chat question
 * does not embed it again. One entry: a new question replaces it, a different embedder never
 * matches it (the key holds its index key), and it expires on its own so a stale vector cannot
 * outlive a model change by long. Pure, so it is unit-tested with a fake clock.
 */
internal class QueryVectorCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private class Entry(val indexKey: String, val query: String, val vector: FloatArray, val storedAtMs: Long)

    @Volatile private var entry: Entry? = null

    fun get(indexKey: String, query: String): FloatArray? {
        val current = entry ?: return null
        if (current.indexKey != indexKey || current.query != query) return null
        if (nowMs() - current.storedAtMs > ttlMs) return null
        return current.vector
    }

    fun put(indexKey: String, query: String, vector: FloatArray) {
        entry = Entry(indexKey, query, vector, nowMs())
    }

    companion object {
        /** Both searches of one question run within a second or two of each other. */
        const val DEFAULT_TTL_MS = 30_000L
    }
}
