package app.m0.core.domain.repository

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SearchResultItem

/**
 * The semantic leg of the Search tab (MVP_SCOPE 2.3). The Search feature module does not depend on
 * the intelligence module, so the vector scan and the reciprocal rank fusion sit behind this
 * interface and the application supplies the implementation.
 */
fun interface SemanticSearch {
    /**
     * Fuses [keyword] (the keyword leg for [query], best first) with the on-device vector leg and
     * returns one item per document, best first. A document only the vector leg found is included
     * with its original document id, so it opens like any keyword result. [category] and
     * [fileType] are the active chips and apply to both legs.
     *
     * Returns [keyword] unchanged when no embedder is active, nothing is indexed for it, or nothing
     * is similar enough. May throw; the caller then keeps the keyword list.
     */
    suspend fun fuse(
        query: String,
        category: Category?,
        fileType: FileType?,
        keyword: List<SearchResultItem>
    ): List<SearchResultItem>
}
