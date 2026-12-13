package app.m0.core.domain.demo

import app.m0.core.domain.model.AnswerPayload
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ChatHistoryGroup
import app.m0.core.domain.model.ChatMessage
import app.m0.core.domain.model.ChatProvenance
import app.m0.core.domain.model.ChatSession
import app.m0.core.domain.model.ConfirmationStatus
import app.m0.core.domain.model.ExtractedField
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.FolderItem
import app.m0.core.domain.model.ImportStatusState
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.MemoryKind
import app.m0.core.domain.model.SearchResultItem
import app.m0.core.domain.model.SourceProvenance
import app.m0.core.domain.model.SupersededValue
import app.m0.core.domain.repository.ChatRepository
import app.m0.core.domain.repository.FolderRepository
import app.m0.core.domain.repository.MemoryRepository
import app.m0.core.domain.repository.SearchRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

object DemoData {

    val demoProvenanceGst = SourceProvenance(
        documentId = "doc_gst_01",
        filename = "GST_Certificate_2026.pdf",
        fileType = FileType.PDF,
        pageNumber = 1,
        fileSizeBytes = 1_450_000L,
        addedDateFormatted = "12 Mar 2026",
        contentSnippet = "FORM GST REG-06 ... Registration Certificate ... GSTIN: 27AAAPA1234A1Z5 ... Legal Name: Demo Enterprise Pvt Ltd"
    )

    val demoProvenancePassbook = SourceProvenance(
        documentId = "doc_passbook_01",
        filename = "passbook_front.jpg",
        fileType = FileType.Image,
        pageNumber = null,
        fileSizeBytes = 2_100_000L,
        addedDateFormatted = "12 Mar 2026",
        contentSnippet = "STATE BANK OF INDIA - A/C NO: 00123456789 - IFSC: SBIN0001234 - Branch: Andheri East"
    )

    val demoProvenanceInsurance = SourceProvenance(
        documentId = "doc_insurance_01",
        filename = "Health_Policy_Renewal_2026.pdf",
        fileType = FileType.PDF,
        pageNumber = 2,
        fileSizeBytes = 890_000L,
        addedDateFormatted = "05 Feb 2026",
        contentSnippet = "Policy Schedule: Policy No: HDFC-ERGO-99281 (Renewed from 2024 policy HDFC-ERGO-11029)"
    )

    val demoProvenanceQR = SourceProvenance(
        documentId = "doc_qr_01",
        filename = "store_counter_upi_qr.png",
        fileType = FileType.Image,
        pageNumber = null,
        fileSizeBytes = 450_000L,
        addedDateFormatted = "18 Jan 2026",
        contentSnippet = "UPI QR Code - Scan to Pay: upi://pay?pa=demostore@sbi&pn=DemoStore"
    )

    val demoMemories: List<MemoryItem> = listOf(
        MemoryItem(
            id = "mem_01",
            title = "GST Certificate",
            subtitle = "27AAAPA1234A1Z5",
            category = Category.Business,
            fileType = FileType.PDF,
            kind = MemoryKind.DocumentWithEntities,
            isPinned = true,
            addedDateFormatted = "12 Mar 2026",
            extractedFields = listOf(
                ExtractedField(
                    id = "f_gst",
                    label = "GSTIN",
                    value = "27AAAPA1234A1Z5",
                    status = ConfirmationStatus.Confirmed,
                    isMonospace = true
                ),
                ExtractedField(
                    id = "f_biz_name",
                    label = "Legal Name",
                    value = "Demo Enterprise Pvt Ltd",
                    status = ConfirmationStatus.Confirmed,
                    isMonospace = false
                ),
                ExtractedField(
                    id = "f_reg_date",
                    label = "Date of Reg",
                    value = "01/04/2022",
                    status = ConfirmationStatus.Confirmed,
                    isMonospace = true
                )
            ),
            source = demoProvenanceGst
        ),
        MemoryItem(
            id = "mem_02",
            title = "SBI Passbook",
            subtitle = "A/C 00123456789",
            category = Category.Bank,
            fileType = FileType.Image,
            kind = MemoryKind.DocumentWithEntities,
            isPinned = true,
            addedDateFormatted = "12 Mar 2026",
            extractedFields = listOf(
                ExtractedField(
                    id = "f_acc",
                    label = "Account number",
                    value = "00123456789",
                    status = ConfirmationStatus.Confirmed,
                    isMonospace = true
                ),
                ExtractedField(
                    id = "f_ifsc",
                    label = "IFSC",
                    value = "SBIN0001234",
                    status = ConfirmationStatus.Confirmed,
                    isMonospace = true
                ),
                ExtractedField(
                    id = "f_branch",
                    label = "Branch",
                    value = "Andheri East",
                    status = ConfirmationStatus.Uncertain,
                    isMonospace = false
                )
            ),
            source = demoProvenancePassbook
        ),
        MemoryItem(
            id = "mem_03",
            title = "PAN Card",
            subtitle = "ABCDE1234F",
            category = Category.IDs,
            fileType = FileType.Image,
            kind = MemoryKind.ExtractedEntityItem,
            isPinned = true,
            addedDateFormatted = "10 Jan 2026",
            extractedFields = listOf(
                ExtractedField(
                    id = "f_pan",
                    label = "PAN",
                    value = "ABCDE1234F",
                    status = ConfirmationStatus.Confirmed,
                    isMonospace = true
                )
            ),
            source = SourceProvenance(
                documentId = "doc_pan_01",
                filename = "pan_card_scan.jpg",
                fileType = FileType.Image,
                addedDateFormatted = "10 Jan 2026"
            )
        ),
        MemoryItem(
            id = "mem_04",
            title = "Meeting — Thursday, 7th",
            subtitle = "Discussion with CA regarding GST filing",
            category = Category.Notes,
            fileType = null,
            kind = MemoryKind.TypedMemory,
            isPinned = false,
            addedDateFormatted = "Yesterday",
            rawText = "Meeting — Thursday, 7th at 4:00 PM with Sharmaji for quarterly returns.",
            sourceChat = ChatProvenance(
                sessionId = "session_01",
                messageId = "msg_1",
                excerpt = "remember meeting Thursday 7th at 4 PM with Sharmaji for quarterly returns",
                dateFormatted = "Yesterday"
            )
        ),
        MemoryItem(
            id = "mem_05",
            title = "Health Insurance Policy",
            subtitle = "HDFC-ERGO-99281 (2 values)",
            category = Category.Insurance,
            fileType = FileType.PDF,
            kind = MemoryKind.DocumentWithEntities,
            isPinned = false,
            addedDateFormatted = "05 Feb 2026",
            extractedFields = listOf(
                ExtractedField(
                    id = "f_policy",
                    label = "Policy Number",
                    value = "HDFC-ERGO-99281",
                    status = ConfirmationStatus.Uncertain,
                    isMonospace = true,
                    isSuperseded = true,
                    historyValues = listOf(
                        SupersededValue(value = "HDFC-ERGO-99281", dateFormatted = "05 Feb 2026 (Current)", isCurrent = true),
                        SupersededValue(value = "HDFC-ERGO-11029", dateFormatted = "14 Jan 2024 (Superseded)", isCurrent = false)
                    )
                )
            ),
            source = demoProvenanceInsurance
        ),
        MemoryItem(
            id = "mem_06",
            title = "Store UPI Payment QR",
            subtitle = "upi://pay?pa=demostore@sbi",
            category = Category.QR,
            fileType = FileType.Image,
            kind = MemoryKind.QRCodeItem,
            isPinned = false,
            addedDateFormatted = "18 Jan 2026",
            qrPayload = "upi://pay?pa=demostore@sbi&pn=DemoStore",
            source = demoProvenanceQR
        ),
        MemoryItem(
            id = "mem_07",
            title = "Electricity Bill June 2026",
            subtitle = "Consumer No: 02819283719",
            category = Category.Bills,
            fileType = FileType.PDF,
            kind = MemoryKind.DocumentWithEntities,
            isPinned = false,
            addedDateFormatted = "20 Jun 2026",
            extractedFields = listOf(
                ExtractedField(
                    id = "f_elec",
                    label = "Consumer Number",
                    value = "02819283719",
                    status = ConfirmationStatus.Confirmed,
                    isMonospace = true
                )
            ),
            source = SourceProvenance(
                documentId = "doc_bill_01",
                filename = "MSEB_June_2026.pdf",
                fileType = FileType.PDF,
                addedDateFormatted = "20 Jun 2026"
            )
        )
    )

    val demoChatSessions: List<ChatSession> = listOf(
        ChatSession(
            id = "session_01",
            title = "mera gst kya hai",
            snippet = "GST NUMBER: 27AAAPA1234A1Z5",
            timestampFormatted = "10:42 AM",
            group = ChatHistoryGroup.Today,
            memoryCountPreserved = 1
        ),
        ChatSession(
            id = "session_02",
            title = "What is my SBI bank account number?",
            snippet = "Account number: 00123456789",
            timestampFormatted = "Yesterday",
            group = ChatHistoryGroup.Yesterday,
            memoryCountPreserved = 2
        ),
        ChatSession(
            id = "session_03",
            title = "Health insurance policy",
            snippet = "HDFC-ERGO-99281 (2 values found)",
            timestampFormatted = "28 Aug",
            group = ChatHistoryGroup.ThisWeek,
            memoryCountPreserved = 0
        ),
        ChatSession(
            id = "session_04",
            title = "Office rent agreement details",
            snippet = "Found rent agreement from Downloads",
            timestampFormatted = "14 Aug",
            group = ChatHistoryGroup.Earlier,
            memoryCountPreserved = 1
        )
    )

    val demoSearchResults: List<SearchResultItem> = listOf(
        SearchResultItem(
            id = "sr_01",
            documentId = "doc_gst_01",
            filename = "GST_Certificate_2026.pdf",
            category = Category.Business,
            fileType = FileType.PDF,
            matchedSnippet = "Registration Certificate ... GSTIN: 27AAAPA1234A1Z5 ... Issued at Mumbai",
            matchStartIndex = 36,
            matchEndIndex = 51,
            dateFormatted = "12 Mar 2026",
            extractedEntitiesCount = 3,
            pageNumber = 1
        ),
        SearchResultItem(
            id = "sr_02",
            documentId = "doc_passbook_01",
            filename = "passbook_front.jpg",
            category = Category.Bank,
            fileType = FileType.Image,
            matchedSnippet = "STATE BANK OF INDIA - A/C NO: 00123456789 - IFSC: SBIN0001234",
            matchStartIndex = 30,
            matchEndIndex = 41,
            dateFormatted = "12 Mar 2026",
            extractedEntitiesCount = 3
        ),
        SearchResultItem(
            id = "sr_03",
            documentId = "doc_pan_01",
            filename = "pan_card_scan.jpg",
            category = Category.IDs,
            fileType = FileType.Image,
            matchedSnippet = "INCOME TAX DEPARTMENT - PERMANENT ACCOUNT NUMBER: ABCDE1234F",
            matchStartIndex = 50,
            matchEndIndex = 60,
            dateFormatted = "10 Jan 2026",
            extractedEntitiesCount = 1
        ),
        SearchResultItem(
            id = "sr_04",
            documentId = "doc_insurance_01",
            filename = "Health_Policy_Renewal_2026.pdf",
            category = Category.Insurance,
            fileType = FileType.PDF,
            matchedSnippet = "Policy Schedule: Policy No: HDFC-ERGO-99281",
            matchStartIndex = 28,
            matchEndIndex = 43,
            dateFormatted = "05 Feb 2026",
            extractedEntitiesCount = 1,
            pageNumber = 2
        ),
        SearchResultItem(
            id = "sr_05",
            documentId = "doc_bill_01",
            filename = "MSEB_June_2026.pdf",
            category = Category.Bills,
            fileType = FileType.PDF,
            matchedSnippet = "Maharashtra State Electricity Bill ... Consumer ID: 02819283719",
            matchStartIndex = 52,
            matchEndIndex = 63,
            dateFormatted = "20 Jun 2026",
            extractedEntitiesCount = 1,
            pageNumber = 1
        ),
        SearchResultItem(
            id = "sr_06",
            documentId = "doc_qr_01",
            filename = "store_counter_upi_qr.png",
            category = Category.QR,
            fileType = FileType.Image,
            matchedSnippet = "QR Payload: upi://pay?pa=demostore@sbi&pn=DemoStore",
            matchStartIndex = 12,
            matchEndIndex = 51,
            dateFormatted = "18 Jan 2026",
            extractedEntitiesCount = 1
        )
    )

    val demoFolders: List<FolderItem> = listOf(
        FolderItem(id = "f_dl", displayName = "Download", path = "/storage/emulated/0/Download", documentCount = 184, isSelected = true, isSuggested = true),
        FolderItem(id = "f_dcim", displayName = "DCIM / Camera", path = "/storage/emulated/0/DCIM/Camera", documentCount = 210, isSelected = true, isSuggested = true),
        FolderItem(id = "f_screenshots", displayName = "Pictures / Screenshots", path = "/storage/emulated/0/Pictures/Screenshots", documentCount = 64, isSelected = true, isSuggested = true),
        FolderItem(id = "f_w_docs", displayName = "WhatsApp Documents", path = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents", documentCount = 38, isSelected = true, isSuggested = true),
        FolderItem(id = "f_w_images", displayName = "WhatsApp Images", path = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images", documentCount = 4, isSelected = false, isSuggested = true)
    )
}

class DemoMemoryRepository : MemoryRepository {
    private val memoriesFlow = MutableStateFlow(DemoData.demoMemories)

    override fun getMemories(): Flow<List<MemoryItem>> = memoriesFlow.asStateFlow()

    override fun getMemoryById(id: String): Flow<MemoryItem?> =
        memoriesFlow.map { list -> list.find { it.id == id } }

    override fun getMemoriesByCategory(category: Category): Flow<List<MemoryItem>> =
        memoriesFlow.map { list -> list.filter { it.category == category } }

    override suspend fun togglePin(id: String) {
        val current = memoriesFlow.value.toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index != -1) {
            val item = current[index]
            current[index] = item.copy(isPinned = !item.isPinned)
            memoriesFlow.value = current
        }
    }

    override suspend fun updateMemory(id: String, title: String, category: Category, isPinned: Boolean) {
        val current = memoriesFlow.value.toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index != -1) {
            val item = current[index]
            current[index] = item.copy(title = title, category = category, isPinned = isPinned)
            memoriesFlow.value = current
        }
    }

    override suspend fun deleteMemory(id: String) {
        val current = memoriesFlow.value.toMutableList()
        current.removeAll { it.id == id }
        memoriesFlow.value = current
    }

    override suspend fun addTypedMemory(text: String, category: Category): MemoryItem {
        val newMemory = MemoryItem(
            id = "mem_${UUID.randomUUID().toString().take(8)}",
            title = text.take(30),
            subtitle = text,
            category = category,
            fileType = null,
            kind = MemoryKind.TypedMemory,
            isPinned = false,
            addedDateFormatted = "Just now",
            rawText = text
        )
        memoriesFlow.value = listOf(newMemory) + memoriesFlow.value
        return newMemory
    }
}

class DemoChatRepository(
    private val memoryRepo: MemoryRepository
) : ChatRepository {

    private val sessionsFlow = MutableStateFlow(DemoData.demoChatSessions)
    private val activeMessages = MutableStateFlow<List<ChatMessage>>(
        listOf(
            ChatMessage(
                id = "msg_1",
                sessionId = "session_01",
                isUser = true,
                timestampFormatted = "10:42 AM",
                userText = "mera gst kya hai"
            ),
            ChatMessage(
                id = "msg_2",
                sessionId = "session_01",
                isUser = false,
                timestampFormatted = "10:42 AM",
                answerPayload = AnswerPayload.Found(
                    entityLabel = "GST NUMBER",
                    value = "27AAAPA1234A1Z5",
                    source = DemoData.demoProvenanceGst,
                    isConfirmed = true
                )
            )
        )
    )

    override fun getMessages(sessionId: String): Flow<List<ChatMessage>> = activeMessages.asStateFlow()

    override fun getSessions(): Flow<List<ChatSession>> = sessionsFlow.asStateFlow()

    override suspend fun sendMessage(sessionId: String, text: String): ChatMessage {
        val userMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            isUser = true,
            timestampFormatted = "Just now",
            userText = text
        )
        activeMessages.value = activeMessages.value + userMsg

        val normalized = text.trim().lowercase()
        val botPayload: AnswerPayload = when {
            normalized.startsWith("remember") || normalized.startsWith("yaad") || normalized.startsWith("note:") -> {
                val cleanText = text.replace(Regex("^(remember|yaad rakhna|note:?)\\s*", RegexOption.IGNORE_CASE), "").trim()
                val saved = memoryRepo.addTypedMemory(cleanText.ifEmpty { text }, Category.Notes)
                AnswerPayload.SavedMemory(
                    memoryId = saved.id,
                    title = saved.title,
                    category = Category.Notes,
                    snippet = cleanText.ifEmpty { text }
                )
            }
            normalized.contains("gst") || normalized.contains("जीएसटी") -> {
                AnswerPayload.Found(
                    entityLabel = "GST NUMBER",
                    value = "27AAAPA1234A1Z5",
                    source = DemoData.demoProvenanceGst,
                    isConfirmed = true
                )
            }
            normalized.contains("bank") || normalized.contains("account") || normalized.contains("khata") || normalized.contains("passbook") -> {
                AnswerPayload.Found(
                    entityLabel = "SBI ACCOUNT NUMBER",
                    value = "00123456789",
                    source = DemoData.demoProvenancePassbook,
                    isConfirmed = true
                )
            }
            normalized.contains("pan") || normalized.contains("pan card") -> {
                AnswerPayload.Found(
                    entityLabel = "PAN NUMBER",
                    value = "ABCDE1234F",
                    source = SourceProvenance("doc_pan_01", "pan_card_scan.jpg", FileType.Image, addedDateFormatted = "10 Jan 2026"),
                    isConfirmed = true
                )
            }
            normalized.contains("insurance") || normalized.contains("policy") -> {
                AnswerPayload.Ambiguous(
                    entityLabel = "HEALTH POLICY NUMBER",
                    primaryValue = "HDFC-ERGO-99281",
                    secondaryValues = listOf(
                        SupersededValue("HDFC-ERGO-99281", "05 Feb 2026 (Current)", true),
                        SupersededValue("HDFC-ERGO-11029", "14 Jan 2024 (Superseded)", false)
                    ),
                    source = DemoData.demoProvenanceInsurance,
                    totalValuesCount = 2
                )
            }
            normalized.contains("passport") || normalized.contains("voter") || normalized.contains("dl") || normalized.contains("license") -> {
                AnswerPayload.NotFound(
                    query = text,
                    suggestedEntityName = if (normalized.contains("passport")) "Passport number" else "Document number",
                    addActionLabel = "Add value"
                )
            }
            else -> {
                // Vague or complex query
                AnswerPayload.Found(
                    entityLabel = "BUSINESS SUMMARY",
                    value = "Demo Enterprise Pvt Ltd",
                    source = DemoData.demoProvenanceGst,
                    isConfirmed = true
                )
            }
        }

        val botMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            isUser = false,
            timestampFormatted = "Just now",
            answerPayload = botPayload
        )
        activeMessages.value = activeMessages.value + botMsg
        return botMsg
    }

    override suspend fun rememberFromChat(sessionId: String, text: String): MemoryItem {
        return memoryRepo.addTypedMemory(text, Category.Notes)
    }

    override suspend fun undoRemember(memoryId: String) {
        memoryRepo.deleteMemory(memoryId)
    }

    override suspend fun findMemory(memoryId: String): MemoryItem? = memoryRepo.getMemoryById(memoryId).first()

    override suspend fun updateMemory(memoryId: String, text: String, category: Category, isPinned: Boolean) {
        memoryRepo.updateMemory(memoryId, text, category, isPinned)
    }

    override suspend fun deleteSession(sessionId: String, deletePreservedMemories: Boolean) {
        val current = sessionsFlow.value.toMutableList()
        current.removeAll { it.id == sessionId }
        sessionsFlow.value = current
        if (activeMessages.value.any { it.sessionId == sessionId }) {
            activeMessages.value = emptyList()
        }
    }

    override suspend fun createNewSession(): String {
        val newId = "session_${UUID.randomUUID().toString().take(8)}"
        activeMessages.value = emptyList()
        return newId
    }
}

class DemoSearchRepository : SearchRepository {
    private val allResults = MutableStateFlow(DemoData.demoSearchResults)
    private val recentQueries = MutableStateFlow(listOf("gst", "bank passbook", "insurance"))

    override fun search(
        query: String,
        category: Category?,
        fileType: FileType?
    ): Flow<List<SearchResultItem>> = allResults.map { list ->
        val cleanQuery = query.trim().lowercase()
        list.filter { item ->
            val matchQuery = if (cleanQuery.isEmpty()) true else {
                item.filename.lowercase().contains(cleanQuery) ||
                item.matchedSnippet.lowercase().contains(cleanQuery) ||
                item.category.displayName.lowercase().contains(cleanQuery)
            }
            val matchCat = category == null || item.category == category
            val matchType = fileType == null || item.fileType == fileType
            matchQuery && matchCat && matchType
        }
    }

    override fun getRecentSearches(): Flow<List<String>> = recentQueries.asStateFlow()

    override suspend fun recordRecentSearch(query: String) {
        val display = query.trim()
        if (display.isBlank()) return
        recentQueries.value = (listOf(display) + recentQueries.value.filterNot { it.equals(display, ignoreCase = true) }).take(10)
    }

    override suspend fun clearRecentSearches() {
        recentQueries.value = emptyList()
    }

    override suspend fun deleteDocument(documentId: String) {
        allResults.value = allResults.value.filterNot { it.documentId == documentId }
    }

    override suspend fun bulkDelete(documentIds: List<String>) {
        allResults.value = allResults.value.filterNot { it.documentId in documentIds }
    }
}

class DemoFolderRepository : FolderRepository {
    private val foldersFlow = MutableStateFlow(DemoData.demoFolders)
    private val importStatusFlow = MutableStateFlow(ImportStatusState())

    override fun getFolders(): Flow<List<FolderItem>> = foldersFlow.asStateFlow()

    override fun getImportStatus(): Flow<ImportStatusState> = importStatusFlow.asStateFlow()

    override suspend fun toggleFolderSelection(id: String) {
        val current = foldersFlow.value.toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index != -1) {
            val item = current[index]
            current[index] = item.copy(isSelected = !item.isSelected)
            foldersFlow.value = current
        }
    }

    override suspend fun addFolder(name: String, path: String) {
        val newFolder = FolderItem(
            id = "folder_${UUID.randomUUID().toString().take(6)}",
            displayName = name,
            path = path,
            documentCount = 0,
            isSelected = true
        )
        foldersFlow.value = foldersFlow.value + newFolder
    }

    override suspend fun removeFolder(id: String) {
        foldersFlow.value = foldersFlow.value.filterNot { it.id == id }
    }

    override suspend fun triggerRescan() {
        importStatusFlow.value = ImportStatusState(
            passACurrent = 500,
            passATotal = 500,
            passBCurrent = 120,
            passBTotal = 500,
            isPassACompleted = true,
            isPassBCompleted = false
        )
    }

    override suspend fun importFiles(uris: List<String>): Int = uris.size
}
