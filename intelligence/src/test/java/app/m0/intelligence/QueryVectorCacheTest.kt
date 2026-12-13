package app.m0.intelligence

import app.m0.intelligence.engine.QueryVectorCache

import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class QueryVectorCacheTest {

    @Test
    fun reusesTheVectorForTheSameQueryAndEmbedder() {
        var now = 1_000L
        val cache = QueryVectorCache(ttlMs = 30_000L, nowMs = { now })
        val vector = floatArrayOf(0.6f, 0.8f)
        cache.put("embedder-a", "made up question", vector)
        now += 2_000L
        assertSame(vector, cache.get("embedder-a", "made up question"))
    }

    @Test
    fun missesForAnotherQueryAnotherEmbedderOrAfterTheTimeLimit() {
        var now = 1_000L
        val cache = QueryVectorCache(ttlMs = 30_000L, nowMs = { now })
        cache.put("embedder-a", "made up question", floatArrayOf(1f))
        assertNull(cache.get("embedder-a", "another question"))
        assertNull(cache.get("embedder-b", "made up question"))
        now += 30_001L
        assertNull(cache.get("embedder-a", "made up question"))
    }
}
