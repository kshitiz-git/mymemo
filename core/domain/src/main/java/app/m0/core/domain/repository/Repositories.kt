package app.m0.core.domain.repository

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ChatMessage
import app.m0.core.domain.model.ChatSession
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.FolderItem
import app.m0.core.domain.model.ImportStatusState
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.PreviewDocument
import app.m0.core.domain.model.SearchResultItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Shared idle value so repositories without a local model need no streaming state of their own. */
private val NO_ANSWER_IN_PROGRESS = MutableStateFlow<String?>(null)

/** Shared idle value for repositories that have no runtime to explain. */
private val NO_RUNTIME_NOTICE = MutableStateFlow<String?>(null)

interface MemoryRepository {
    fun getMemories(): Flow<List<MemoryItem>>
    fun getMemoryById(id: String): Flow<MemoryItem?>
    fun getMemoriesByCategory(category: Category): Flow<List<MemoryItem>>
    suspend fun togglePin(id: String)
    suspend fun updateMemory(id: String, title: String, category: Category, isPinned: Boolean)
    suspend fun deleteMemory(id: String)

    /**
     * "Undo" on a just-saved memory: removes it and brings back the value it replaced (a newer name,
     * for example, superseded the old one). A plain [deleteMemory] never restores anything.
     */
    suspend fun undoSavedMemory(id: String) = deleteMemory(id)
    suspend fun addTypedMemory(text: String, category: Category): MemoryItem

    /**
     * Stores a note with optional chat provenance.  The default keeps existing repository
     * implementations source-compatible while local implementations can retain the message link.
     */
    suspend fun addTypedMemory(text: String, category: Category, sourceMessageId: Long?): MemoryItem =
        addTypedMemory(text, category)

    /**
     * What [deleteMemory] would take with it when [id] is a document card (`doc_<n>`), counted for
     * the D1 dialog. Null for a typed memory, which is a plain forget (D3), and for implementations
     * that do not count.
     */
    suspend fun documentDeletionImpact(id: String): DocumentDeletionImpact? = null

    /**
     * How many current memories [forgetTopic] would remove for [topic]: those whose text, subject or
     * object contains every word of the topic as a whole word. Documents are never counted.
     */
    suspend fun countMemoriesAbout(topic: String): Int = 0

    /** Forgets every memory [countMemoriesAbout] counts, through the same delete path as one memory. Returns how many. */
    suspend fun forgetTopic(topic: String): Int = 0
}

/**
 * What deleting documents takes with them, counted before the delete so D1 can state it in numbers:
 * the documents themselves, the extracted values that exist only because of them, and the memories
 * made from them. Notes typed into M0 have no [originalFiles].
 */
data class DocumentDeletionImpact(
    val documents: Int,
    val extractedValues: Int,
    val memories: Int,
    /** Documents that came from a file in a folder, whose original M0 never touches. */
    val originalFiles: Int = documents
)

interface ChatRepository {
    fun getMessages(sessionId: String): Flow<List<ChatMessage>>
    fun getSessions(): Flow<List<ChatSession>>
    suspend fun sendMessage(sessionId: String, text: String): ChatMessage

    /**
     * The answer being written right now, or null when nothing is in flight. An empty string means
     * the request has started but no word has been decoded yet, which is what the chat screen draws
     * as "thinking". A local model takes tens of seconds, so this is what keeps the screen honest.
     */
    val streamingAnswer: StateFlow<String?> get() = NO_ANSWER_IN_PROGRESS

    /**
     * Why answers are limited right now, in words for the reader, or null when nothing is. Today that
     * is the device running without its language model, so replies are lines found in the user's own
     * documents. The chat screen shows it as a small banner.
     */
    val runtimeNotice: StateFlow<String?> get() = NO_RUNTIME_NOTICE

    suspend fun rememberFromChat(sessionId: String, text: String): MemoryItem
    suspend fun undoRemember(memoryId: String)

    /** A memory the chat saved, as stored now, or null when it was removed elsewhere. For the Edit sheet. */
    suspend fun findMemory(memoryId: String): MemoryItem?

    /** Saves an edit made on a "saved to memory" card. */
    suspend fun updateMemory(memoryId: String, text: String, category: Category, isPinned: Boolean)

    suspend fun deleteSession(sessionId: String, deletePreservedMemories: Boolean)
    suspend fun createNewSession(): String
}

interface SearchRepository {
    fun search(query: String, category: Category?, fileType: FileType?): Flow<List<SearchResultItem>>
    fun getRecentSearches(): Flow<List<String>>

    /**
     * Saves [query] as a recent search. Called when the reader commits to a query (the keyboard's
     * search action, opening a result, tapping a recent), never from [search], which runs on every
     * keystroke and on every refresh.
     */
    suspend fun recordRecentSearch(query: String)
    suspend fun clearRecentSearches()
    suspend fun deleteDocument(documentId: String)
    suspend fun bulkDelete(documentIds: List<String>)

    /**
     * Counts what [bulkDelete] of [documentIds] would take with it, for the D1 dialog. The default
     * knows only the document count, so an implementation without derived rows needs no override.
     */
    suspend fun deletionImpact(documentIds: List<String>): DocumentDeletionImpact =
        DocumentDeletionImpact(documents = documentIds.size, extractedValues = 0, memories = 0)

    /**
     * One result item per document in [documentIds] ("doc_12") that is not deleted and passes the
     * chips, in no particular order. It gives a hit the keyword leg missed (a semantic-only hit) the
     * same document-level item, so it opens like any other result.
     */
    suspend fun documentItems(
        documentIds: List<String>,
        category: Category?,
        fileType: FileType?
    ): List<SearchResultItem> = emptyList()

    /** Permanently removes documents that were previously soft-deleted. */
    suspend fun purgeDeletedDocuments(): Int = 0
}

/** Resolves one non-deleted local document for the in-app preview. */
interface DocumentPreviewRepository {
    suspend fun getDocument(documentId: String): PreviewDocument?
}

interface FolderRepository {
    fun getFolders(): Flow<List<FolderItem>>
    fun getImportStatus(): Flow<ImportStatusState>
    suspend fun toggleFolderSelection(id: String)
    suspend fun addFolder(name: String, path: String)
    suspend fun removeFolder(id: String)
    suspend fun triggerRescan()
    suspend fun importFiles(uris: List<String>): Int
}
