package app.m0.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SearchResultItem
import app.m0.core.domain.repository.DocumentDeletionImpact
import app.m0.core.domain.repository.SearchRepository
import app.m0.core.domain.repository.SemanticSearch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

import kotlinx.coroutines.flow.map

/** A delete waiting on the D1 dialog. [impact] is null only if counting it failed. */
data class PendingDelete(
    val documentIds: List<String>,
    val label: String,
    val impact: DocumentDeletionImpact?
)

/**
 * [semanticSearch] is the vector leg; null (a demo or test build, or a device without an embedder
 * wired up) leaves Search keyword-only.
 */
class SearchViewModel(
    private val searchRepository: SearchRepository,
    private val semanticSearch: SemanticSearch? = null
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _selectedCategory = MutableStateFlow<Category?>(null)
    val selectedCategory: StateFlow<Category?> = _selectedCategory.asStateFlow()

    private val _selectedFileType = MutableStateFlow<FileType?>(null)
    val selectedFileType: StateFlow<FileType?> = _selectedFileType.asStateFlow()

    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode: StateFlow<Boolean> = _isSelectionMode.asStateFlow()

    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()

    private val _latencyMs = MutableStateFlow(0)
    val latencyMs: StateFlow<Int> = _latencyMs.asStateFlow()

    /** False until the repository has answered once, so an empty library is not shown while loading. */
    private val _hasLoaded = MutableStateFlow(false)
    val hasLoaded: StateFlow<Boolean> = _hasLoaded.asStateFlow()

    private val _pendingDelete = MutableStateFlow<PendingDelete?>(null)
    val pendingDelete: StateFlow<PendingDelete?> = _pendingDelete.asStateFlow()

    val recentSearches: StateFlow<List<String>> = searchRepository.getRecentSearches()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * The query the keyboard's search action last submitted, or null. It ends the typing pause early
     * so the semantic leg runs at once. Any later keystroke clears it.
     */
    private val submittedQuery = MutableStateFlow<String?>(null)

    // Keyword results arrive on every keystroke, as before. The semantic leg then follows after
    // SEMANTIC_DEBOUNCE_MS of stillness or on submit, and replaces the list with the fused one.
    val searchResults: StateFlow<List<SearchResultItem>> = hybridSearch(
        inputs = combine(_query, _selectedCategory, _selectedFileType) { q, cat, type ->
            SearchInputs(q, cat, type)
        },
        keyword = { (q, cat, type) ->
            val start = System.currentTimeMillis()
            var measured = false
            searchRepository.search(q, cat, type).map { results ->
                // Only the first answer to this query is the query's own time. Later emissions are
                // refreshes (a delete, a purge) and would otherwise report the time since the search began.
                if (!measured) {
                    measured = true
                    _latencyMs.value = (System.currentTimeMillis() - start).coerceAtLeast(1L).toInt()
                }
                _hasLoaded.value = true
                results
            }
        },
        semantic = semanticSearch,
        submittedQuery = submittedQuery
    ).combine(_selectedIds) { list, selectedSet ->
        list.map { item -> item.copy(isSelected = item.id in selectedSet) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun onQueryChange(newQuery: String) {
        submittedQuery.value = null
        _query.value = newQuery
    }

    /** The keyboard's search action: do not wait out the typing pause. */
    fun onSearchSubmit() {
        submittedQuery.value = _query.value
        saveRecentSearch()
    }

    /** A result was opened: the query that found it is worth keeping as a recent search. */
    fun onResultOpened() = saveRecentSearch()

    /** A recent search was tapped: run it again and move it to the top of the list. */
    fun onRecentSearchSelected(recent: String) {
        onQueryChange(recent)
        saveRecentSearch()
    }

    private fun saveRecentSearch() {
        val query = _query.value
        if (query.isBlank()) return
        viewModelScope.launch { runCatching { searchRepository.recordRecentSearch(query) } }
    }

    fun onCategorySelect(category: Category?) {
        _selectedCategory.value = category
    }

    fun onFileTypeSelect(fileType: FileType?) {
        _selectedFileType.value = fileType
    }

    fun clearFilters() {
        _selectedCategory.value = null
        _selectedFileType.value = null
    }

    fun clearQuery() {
        onQueryChange("")
    }

    fun enterSelectionMode(initialId: String? = null) {
        _isSelectionMode.value = true
        if (initialId != null) {
            _selectedIds.value = setOf(initialId)
        }
    }

    fun exitSelectionMode() {
        _isSelectionMode.value = false
        _selectedIds.value = emptySet()
    }

    fun toggleItemSelection(id: String) {
        val current = _selectedIds.value.toMutableSet()
        if (id in current) {
            current.remove(id)
            if (current.isEmpty()) {
                _isSelectionMode.value = false
            }
        } else {
            current.add(id)
        }
        _selectedIds.value = current
    }

    /** Counts what [items] take with them, then raises D1. Nothing is deleted until [confirmDelete]. */
    fun requestDelete(items: List<SearchResultItem>) {
        if (items.isEmpty()) return
        val documentIds = items.map { it.documentId }.distinct()
        viewModelScope.launch {
            val impact = runCatching { searchRepository.deletionImpact(documentIds) }.getOrNull()
            _pendingDelete.value = PendingDelete(documentIds, items.first().filename, impact)
        }
    }

    fun confirmDelete() {
        val pending = _pendingDelete.value ?: return
        _pendingDelete.value = null
        viewModelScope.launch {
            searchRepository.bulkDelete(pending.documentIds)
            exitSelectionMode()
        }
    }

    fun cancelDelete() {
        _pendingDelete.value = null
    }
}
