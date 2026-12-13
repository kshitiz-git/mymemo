package app.m0.intelligence.engine

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SearchResultItem
import app.m0.core.domain.repository.SearchRepository
import app.m0.core.domain.repository.SemanticSearch
import app.m0.intelligence.fusion.DocumentRankFusion

/**
 * The Search tab's semantic leg (MVP_SCOPE 2.3, DECISIONS 4.5): the Kotlin vector scan in
 * [RetrievalPipeline], mapped from chunks to documents and fused with the keyword list by
 * reciprocal rank fusion. No sqlite-vec, and no model beyond the active embedder.
 *
 * [documents] resolves a document only the vector leg found into the same result item the keyword
 * leg returns, so it still opens the original object.
 */
class LocalSemanticSearch(
    private val pipeline: RetrievalPipeline,
    private val documents: SearchRepository
) : SemanticSearch {

    override suspend fun fuse(
        query: String,
        category: Category?,
        fileType: FileType?,
        keyword: List<SearchResultItem>
    ): List<SearchResultItem> {
        val hits = pipeline.semanticDocumentRanking(query, category, fileType)
        if (hits.isEmpty()) return keyword

        val keywordById = keyword.associateBy { it.documentId }
        val missing = hits.map { documentIdOf(it.documentId) }.filter { it !in keywordById }
        val found = if (missing.isEmpty()) {
            emptyMap()
        } else {
            documents.documentItems(missing, category, fileType).associateBy { it.documentId }
        }

        val semantic = hits.mapNotNull { hit ->
            val id = documentIdOf(hit.documentId)
            keywordById[id] ?: found[id]?.copy(
                // The matching chunk, not the document's first one; no highlight to draw.
                matchedSnippet = hit.text.take(SNIPPET_CHARS),
                matchStartIndex = 0,
                matchEndIndex = 0,
                pageNumber = hit.page
            )
        }
        return DocumentRankFusion.fuse(keyword, semantic)
    }

    private fun documentIdOf(numericId: Long): String = "doc_$numericId"

    private companion object {
        const val SNIPPET_CHARS = 200
    }
}
