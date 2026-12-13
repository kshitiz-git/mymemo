package app.m0.intelligence.fusion

import app.m0.intelligence.model.RankedChunk

object ReciprocalRankFusion {

    const val DEFAULT_K = 60.0

    /**
     * Fuses multiple ranked lists of chunk IDs using Reciprocal Rank Fusion:
     * score(d) = Σ 1 / (k + rank(d))
     */
    fun fuse(
        ftsRanked: List<RankedChunk>,
        vecRanked: List<RankedChunk>,
        k: Double = DEFAULT_K
    ): List<RankedChunk> {
        val scores = mutableMapOf<Long, Double>()
        val chunkMap = mutableMapOf<Long, RankedChunk>()

        // 1. FTS ranks (1-based index)
        ftsRanked.forEachIndexed { index, chunk ->
            val rank = index + 1
            scores[chunk.chunkId] = (scores[chunk.chunkId] ?: 0.0) + (1.0 / (k + rank))
            chunkMap[chunk.chunkId] = chunk
        }

        // 2. Vector distance ranks (1-based index)
        vecRanked.forEachIndexed { index, chunk ->
            val rank = index + 1
            scores[chunk.chunkId] = (scores[chunk.chunkId] ?: 0.0) + (1.0 / (k + rank))
            if (!chunkMap.containsKey(chunk.chunkId)) {
                chunkMap[chunk.chunkId] = chunk
            }
        }

        // 3. Sort descending by combined RRF score
        return scores.entries
            .sortedByDescending { it.value }
            .mapNotNull { (chunkId, score) ->
                chunkMap[chunkId]?.copy(score = score)
            }
    }
}
