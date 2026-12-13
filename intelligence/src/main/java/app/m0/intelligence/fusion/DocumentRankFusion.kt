package app.m0.intelligence.fusion

import app.m0.core.domain.model.SearchResultItem
import app.m0.intelligence.model.RankedChunk

/**
 * Reciprocal rank fusion over the Search tab's document-level results. It runs the existing
 * [ReciprocalRankFusion] on one stand-in entry per document, so the two legs and the weights are the
 * same as chat's, and then hands back the original items.
 */
object DocumentRankFusion {

    /**
     * [keyword] and [semantic] are each best first. A document in both lists is boosted; one in a
     * single list keeps its rank there. The keyword item is kept for a document in both lists,
     * because it carries the highlighted match. A repeated document inside one list counts once.
     */
    fun fuse(
        keyword: List<SearchResultItem>,
        semantic: List<SearchResultItem>,
        k: Double = ReciprocalRankFusion.DEFAULT_K
    ): List<SearchResultItem> {
        val keyByDocument = HashMap<String, Long>()
        val itemByKey = HashMap<Long, SearchResultItem>()

        fun ranked(items: List<SearchResultItem>): List<RankedChunk> =
            items.distinctBy { it.documentId }.map { item ->
                val key = keyByDocument.getOrPut(item.documentId) { keyByDocument.size.toLong() }
                itemByKey.putIfAbsent(key, item)
                RankedChunk(
                    chunkId = key,
                    documentId = key,
                    documentName = item.filename,
                    page = item.pageNumber,
                    text = item.matchedSnippet,
                    score = 0.0
                )
            }

        // Keyword first, so putIfAbsent keeps its item (and its highlight) over the semantic one.
        val keywordRanked = ranked(keyword)
        val semanticRanked = ranked(semantic)
        return ReciprocalRankFusion.fuse(keywordRanked, semanticRanked, k).mapNotNull { itemByKey[it.chunkId] }
    }
}
