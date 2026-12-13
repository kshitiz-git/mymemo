package app.m0.feature.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ImportStatusState
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.MemoryType
import app.m0.core.domain.repository.DocumentDeletionImpact
import app.m0.core.domain.repository.MemoryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MemoryViewModel(
    private val memoryRepository: MemoryRepository
) : ViewModel() {

    /** False until the repository has answered once, so "nothing yet" is not shown while loading. */
    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    val allMemories: StateFlow<List<MemoryItem>> = memoryRepository.getMemories()
        .onEach { _isLoaded.value = true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedCategory = MutableStateFlow<Category?>(null)
    val selectedCategory: StateFlow<Category?> = _selectedCategory.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _indexingProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val indexingProgress: StateFlow<Pair<Int, Int>?> = _indexingProgress.asStateFlow()

    /**
     * Drives the "Reading 220 of 500" banner from the one real source, the folder repository's import
     * status (the same numbers as the Import status screen). Suspends for as long as it is collected,
     * so the caller scopes it to the screen that shows the banner.
     */
    suspend fun trackImportStatus(importStatus: Flow<ImportStatusState>) {
        importStatus
            .map(::indexingProgressOf)
            .catch { emit(null) }
            .collect { _indexingProgress.value = it }
    }

    val filteredMemories: StateFlow<List<MemoryItem>> = combine(
        allMemories,
        _selectedCategory,
        _query
    ) { memories, category, query ->
        filterMemories(memories, category, query)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun selectCategory(category: Category?) {
        _selectedCategory.value = category
    }

    fun onQueryChange(newQuery: String) {
        _query.value = newQuery
    }

    fun clearFilters() {
        _query.value = ""
        _selectedCategory.value = null
    }

    fun togglePin(id: String) {
        viewModelScope.launch {
            memoryRepository.togglePin(id)
        }
    }

    fun updateMemory(id: String, title: String, category: Category, isPinned: Boolean) {
        viewModelScope.launch {
            memoryRepository.updateMemory(id, title, category, isPinned)
        }
    }

    /** For a document card: what [deleteMemory] takes with it, so D1 can say so. Null for a typed memory. */
    suspend fun documentDeletionImpact(id: String): DocumentDeletionImpact? =
        runCatching { memoryRepository.documentDeletionImpact(id) }.getOrNull()

    fun deleteMemory(id: String) {
        viewModelScope.launch {
            memoryRepository.deleteMemory(id)
        }
    }

    fun addTypedMemory(text: String, category: Category) {
        viewModelScope.launch {
            memoryRepository.addTypedMemory(text, category)
        }
    }

    /** How many memories "forget [topic]" would remove, so the dialog can say so before anything goes. */
    suspend fun countMemoriesAbout(topic: String): Int =
        runCatching { memoryRepository.countMemoriesAbout(topic) }.getOrDefault(0)

    fun forgetTopic(topic: String) {
        viewModelScope.launch {
            memoryRepository.forgetTopic(topic)
        }
    }
}

/** One headed block of the Memory tab. */
data class MemoryGroup(val title: String, val memories: List<MemoryItem>)

/** Title of the block that holds imported documents, which have no memory type. */
const val DOCUMENTS_GROUP_TITLE = "Documents"

/**
 * Groups the Memory tab by kind: Explicit, About you, Preferences, Projects, Notes, then Documents.
 * Empty groups are left out and the incoming order is kept inside each group.
 */
fun groupMemoriesByType(memories: List<MemoryItem>): List<MemoryGroup> {
    val byType = memories.groupBy { it.memoryType }
    return buildList {
        MemoryType.entries.forEach { type ->
            byType[type]?.let { add(MemoryGroup(type.heading, it)) }
        }
        byType[null]?.let { add(MemoryGroup(DOCUMENTS_GROUP_TITLE, it)) }
    }
}

/** The banner shows while Pass A is still reading documents; null (no banner) otherwise. */
fun indexingProgressOf(status: ImportStatusState): Pair<Int, Int>? =
    if (status.passATotal > 0 && !status.isPassACompleted) status.passACurrent to status.passATotal else null

/**
 * The Memory tab's "search within": a card matches when every word of [query] appears (case
 * insensitive) in its title, subtitle, category, note text, source file name or extracted fields.
 * A blank query keeps everything; [category] narrows first.
 */
fun filterMemories(memories: List<MemoryItem>, category: Category?, query: String): List<MemoryItem> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return memories.filter { memory ->
        (category == null || memory.category == category) &&
            (words.isEmpty() || memory.searchableText().let { text -> words.all { it in text } })
    }
}

private fun MemoryItem.searchableText(): String = buildString {
    append(title).append('\n')
    append(subtitle).append('\n')
    append(category.displayName).append('\n')
    rawText?.let { append(it).append('\n') }
    source?.let { append(it.filename).append('\n') }
    extractedFields.forEach { append(it.label).append(' ').append(it.value).append('\n') }
}.lowercase()
