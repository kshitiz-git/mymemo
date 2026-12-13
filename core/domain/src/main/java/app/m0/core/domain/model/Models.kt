package app.m0.core.domain.model

enum class Category(val displayName: String) {
    IDs("IDs"),
    Bank("Bank"),
    Business("Business"),
    Insurance("Insurance"),
    Bills("Bills"),
    QR("QR"),
    Notes("Notes")
}

enum class FileType(val displayName: String, val extension: String) {
    PDF("PDF", "pdf"),
    Image("Image", "jpg"),
    Text("Text", "txt"),
    Office("Office", "docx")
}

enum class ConfirmationStatus {
    Confirmed,
    Uncertain,
    Destructive
}

data class ExtractedField(
    val id: String,
    val label: String,
    val value: String,
    val status: ConfirmationStatus = ConfirmationStatus.Confirmed,
    val isMonospace: Boolean = true,
    val isSuperseded: Boolean = false,
    val historyValues: List<SupersededValue> = emptyList()
)

data class SupersededValue(
    val value: String,
    val dateFormatted: String,
    val isCurrent: Boolean = false
)

data class SourceProvenance(
    val documentId: String,
    val filename: String,
    val fileType: FileType,
    val pageNumber: Int? = null,
    val fileSizeBytes: Long = 0L,
    val addedDateFormatted: String = "",
    val contentSnippet: String = "",
    val isAvailableOnDevice: Boolean = true,
    /** Raw QR bounds from the scanner. Preview receives it without inventing a crop transform. */
    val qrBoundsJson: String? = null
)

/**
 * The chat message a memory was saved from (MVP 2.6, "provenance back to the chat message").
 *
 * Three states, all carried in one value so the screen needs no extra lookups:
 *  - chat still there: [sessionId] and [messageId] are set, [excerpt] is the start of the user's message;
 *  - chat gone but the message row survives (chat marked deleted): [excerpt] shown, [sessionId] null;
 *  - chat deleted with "keep memories": the message row is gone with it, so [sessionId], [messageId]
 *    and [excerpt] are all empty and only the memory's own date remains.
 */
data class ChatProvenance(
    /** Chat session id as [app.m0.core.domain.repository.ChatRepository] uses it ("chat_12"); null once the chat cannot be opened. */
    val sessionId: String?,
    /** The user message inside that chat ("message_345"), for scrolling to it; null when the message no longer exists. */
    val messageId: String?,
    /** Start of the user's message, whitespace collapsed, at most 120 characters; blank when the message no longer exists. */
    val excerpt: String,
    /** "12 Mar 2026": when the message was sent, or when the memory was saved if the message is gone. Blank if unknown. */
    val dateFormatted: String
) {
    /** True when "Open chat" can work. */
    val isChatAvailable: Boolean get() = sessionId != null
}

enum class MemoryKind {
    DocumentWithEntities,
    DocumentWithoutEntities,
    TypedMemory,
    ExtractedEntityItem,
    QRCodeItem
}

data class MemoryItem(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val category: Category,
    val fileType: FileType? = null,
    val kind: MemoryKind,
    val isPinned: Boolean = false,
    val addedDateFormatted: String,
    val extractedFields: List<ExtractedField> = emptyList(),
    val source: SourceProvenance? = null,
    val rawText: String? = null,
    val qrPayload: String? = null,
    val thumbnailPlaceholder: String? = null,
    /** What a typed memory is (explicit / about you / preference / project / note). Null for documents. */
    val memoryType: MemoryType? = null,
    /** True when M0 noticed this in a chat by a rule, rather than the user asking for it to be saved. */
    val isLearned: Boolean = false,
    /** The chat message this memory was saved from; null for documents and notes typed outside a chat. */
    val sourceChat: ChatProvenance? = null
) {
    /**
     * The file the user imported this memory from, or null when there is none to point at. A typed
     * memory (saved from a chat or typed in) keeps its words in an internal `m0://memory/` text
     * document, so its [source] only leads back to the text the note card already shows, and for a
     * chat memory the "From chat" card already says where it came from. Showing a second "Source"
     * card for either was the same thing twice. Documents and QR codes keep their file.
     */
    val importedFileSource: SourceProvenance?
        get() = source.takeIf { kind != MemoryKind.TypedMemory && sourceChat == null }
}

/**
 * The stored `memories.kind` values the Memory tab groups by (PERSONAL_MEMORY_ARCHITECTURE.md §2).
 * `note` is the value every memory had before kinds existed; it is read as an explicit save.
 * [heading] is the group title shown in the Memory tab.
 */
enum class MemoryType(val storedKind: String, val heading: String) {
    Explicit("explicit", "Explicit"),
    Identity("identity", "About you"),
    Preference("preference", "Preferences"),
    Project("project", "Projects"),
    Note("note", "Notes");

    companion object {
        /** An unknown or missing stored kind is a note, the safe reading of an old row. */
        fun fromStoredKind(kind: String?): MemoryType = entries.firstOrNull { it.storedKind == kind } ?: Note
    }
}

sealed interface AnswerPayload {
    data class Found(
        val entityLabel: String,
        val value: String,
        val source: SourceProvenance,
        val isConfirmed: Boolean = true
    ) : AnswerPayload

    data class Ambiguous(
        val entityLabel: String,
        val primaryValue: String,
        val secondaryValues: List<SupersededValue>,
        val source: SourceProvenance,
        val totalValuesCount: Int = 2
    ) : AnswerPayload

    data class NotFound(
        val query: String,
        val suggestedEntityName: String,
        val addActionLabel: String = "Add value"
    ) : AnswerPayload

    data class SavedMemory(
        val memoryId: String,
        val title: String,
        val category: Category,
        val snippet: String,
        val isUndone: Boolean = false
    ) : AnswerPayload

    data object VagueThinking : AnswerPayload

    data class Error(
        val errorMessage: String = "Something went wrong."
    ) : AnswerPayload

    data class Conversation(
        val message: String
    ) : AnswerPayload

    /**
     * An answer written by the local model from several retrieved passages (RAG).
     * [sources] is ordered by citation number: sources[0] is "[1]" in [answer].
     * [foundInFiles] is false when the model reported that the passages do not answer the
     * question; [sources] then holds the closest passages so the user can check them.
     * [pendingFileCount] is how many files were still being read when the answer was written.
     */
    data class Grounded(
        val answer: String,
        val sources: List<SourceProvenance>,
        val foundInFiles: Boolean = true,
        val pendingFileCount: Int = 0
    ) : AnswerPayload
}

data class ChatMessage(
    val id: String,
    val sessionId: String,
    val isUser: Boolean,
    val timestampFormatted: String,
    val userText: String? = null,
    val answerPayload: AnswerPayload? = null
)

data class ChatSession(
    val id: String,
    val title: String,
    val snippet: String,
    val timestampFormatted: String,
    val group: ChatHistoryGroup,
    val memoryCountPreserved: Int = 0
)

enum class ChatHistoryGroup(val title: String) {
    Today("Today"),
    Yesterday("Yesterday"),
    ThisWeek("This week"),
    Earlier("Earlier")
}

data class SearchResultItem(
    val id: String,
    val documentId: String,
    val filename: String,
    val category: Category,
    val fileType: FileType,
    val matchedSnippet: String,
    val matchStartIndex: Int,
    val matchEndIndex: Int,
    val dateFormatted: String,
    val extractedEntitiesCount: Int = 0,
    val pageNumber: Int? = null,
    val isSelected: Boolean = false
)

data class SearchFilterState(
    val selectedCategory: Category? = null,
    val selectedFileType: FileType? = null
)

/**
 * Metadata and locally indexed text needed to display an original document without exposing a
 * storage implementation to the UI. The URI is always an app-owned, persisted SAF URI for an
 * imported document; [indexedText] is retained local extraction text and is only used as a
 * fallback when the original SAF stream is no longer available.
 */
data class PreviewDocument(
    val id: String,
    val uri: String,
    val displayName: String,
    val mimeType: String,
    val pageCount: Int?,
    val availabilityState: String,
    val availabilityReason: String?,
    val indexedText: String,
    val isInternalText: Boolean
)

data class FolderItem(
    val id: String,
    val displayName: String,
    val path: String,
    val documentCount: Int,
    val isSelected: Boolean = true,
    val isSuggested: Boolean = false
)

data class FailedFileItem(
    val filename: String,
    val path: String,
    val reason: String
)

data class ImportStatusState(
    val passACurrent: Int = 0,
    val passATotal: Int = 0,
    val passBCurrent: Int = 0,
    val passBTotal: Int = 0,
    val isPassACompleted: Boolean = false,
    val isPassBCompleted: Boolean = false,
    val isPausedOnCharger: Boolean = false,
    val totalDocuments: Int = 0,
    val failedFiles: List<FailedFileItem> = emptyList()
)
