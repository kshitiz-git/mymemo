package app.m0.feature.search

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SearchResultItem
import app.m0.core.domain.repository.SemanticSearch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull

/** MVP_SCOPE 2.3: the vector leg starts after 300 ms without typing. */
const val SEMANTIC_DEBOUNCE_MS = 300L

/** What one search runs for: the query text and the two chips. */
data class SearchInputs(val query: String, val category: Category?, val fileType: FileType?)

/**
 * The fused list, laid out so that nothing already on screen moves. Rows of [shown] that [fused]
 * still has keep their current order; rows only [fused] has (the semantic-only matches) follow in
 * fused order. A row of [shown] that [fused] no longer has is dropped, because the fused list is
 * one row per document and is the newer, complete answer. Rows are matched by [SearchResultItem.id],
 * the same key the result list uses, and the fused copy of a row is the one returned.
 */
fun stableMerge(shown: List<SearchResultItem>, fused: List<SearchResultItem>): List<SearchResultItem> {
    val fusedById = fused.associateBy { it.id }
    val kept = shown.mapNotNull { fusedById[it.id] }
    val keptIds = kept.map { it.id }.toSet()
    return kept + fused.filter { it.id !in keptIds }
}

/**
 * The Search tab's result stream, keyword first and then fused.
 *
 * For every input the [keyword] list is emitted as soon as it exists, unchanged. When the query has
 * then been still for [debounceMs], or [submittedQuery] becomes exactly this query (the keyboard's
 * search action; it must be a flow that never completes, such as a StateFlow), the list is fused
 * with [semantic] and emitted again. After a typing pause the fused list goes through [stableMerge],
 * so rows already on screen keep their place and only the new ones are added; after a submit it is
 * emitted in its own best-first order. A newer input cancels the
 * older input's pending or running semantic leg, and so does a fresh keyword emission for the same
 * input (a delete), because the fused list would be built from a stale one.
 *
 * With no [semantic], a blank query, or any failure in the semantic leg, the keyword list stays as it
 * is and nothing is reported: the keyword result is already a complete answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun hybridSearch(
    inputs: Flow<SearchInputs>,
    keyword: (SearchInputs) -> Flow<List<SearchResultItem>>,
    semantic: SemanticSearch?,
    submittedQuery: Flow<String?> = MutableStateFlow(null),
    debounceMs: Long = SEMANTIC_DEBOUNCE_MS
): Flow<List<SearchResultItem>> = inputs.flatMapLatest { input ->
    val keywordResults = keyword(input)
    if (semantic == null || input.query.isBlank()) {
        keywordResults
    } else {
        keywordResults.transformLatest { list ->
            emit(list)
            var submitted = false
            val fused = try {
                // Whichever comes first: the typing pause, or a submit of exactly this query.
                submitted = withTimeoutOrNull(debounceMs) { submittedQuery.first { it == input.query } } != null
                semantic.fuse(input.query.trim(), input.category, input.fileType, list)
            } catch (failure: Throwable) {
                // A cancelled leg must stay cancelled; any other failure (no model, a native error,
                // a database error) leaves the keyword list on screen.
                currentCoroutineContext().ensureActive()
                null
            }
            if (fused != null) {
                // A typing pause is not a request to re-rank, so the rows on screen stay where they
                // are and the semantic-only rows join below them. A submit asks for the best order.
                val next = if (submitted) fused else stableMerge(list, fused)
                if (next != list) emit(next)
            }
        }
    }
}
