package app.m0.feature.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.m0.core.design.component.DeleteDocumentDialog
import app.m0.core.design.component.EditMemoryBottomSheet
import app.m0.core.design.component.ForgetMemoryDialog
import app.m0.core.design.component.ValueHistoryBottomSheet
import app.m0.core.design.component.ValueRow
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.ChatProvenance
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.SupersededValue
import app.m0.core.domain.repository.DocumentDeletionImpact
import kotlinx.coroutines.launch

@Composable
fun MemoryDetailScreen(
    memoryId: String,
    viewModel: MemoryViewModel,
    onBack: () -> Unit,
    onNavigateToPreview: (documentId: String, page: Int) -> Unit,
    /** Opens the chat a memory was saved from; [messageId] lets the chat scroll to that message. */
    onOpenChat: (sessionId: String, messageId: String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    val memories by viewModel.allMemories.collectAsState()
    val memory = memories.find { it.id == memoryId }

    var showEditSheet by remember { mutableStateOf(false) }
    var showForgetDialog by remember { mutableStateOf(false) }
    // A document card's Forget deletes the document, so it gets D1 (with counts) instead of D3.
    var showDeleteDocumentDialog by remember { mutableStateOf(false) }
    var deleteDocumentImpact by remember { mutableStateOf<DocumentDeletionImpact?>(null) }
    val scope = rememberCoroutineScope()
    var activeHistoryValues by remember { mutableStateOf<List<SupersededValue>?>(null) }
    var activeHistoryLabel by remember { mutableStateOf("") }

    if (memory == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(colors.base)
                .padding(spacing.screenPadding),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Memory not found", style = typography.cardTitle)
            Spacer(modifier = Modifier.height(spacing.m))
            Button(onClick = onBack) { Text("Go back") }
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.base)
    ) {
        // Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.s, vertical = spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Outlined.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.textPrimary
                )
            }
            IconButton(onClick = { showEditSheet = true }) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = "More actions",
                    tint = colors.textPrimary
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.screenPadding, vertical = spacing.s),
            verticalArrangement = Arrangement.spacedBy(spacing.m)
        ) {
            // Document Preview Hero Card
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, colors.border, shapes.card)
                    .clickable {
                        memory.source?.let { src ->
                            onNavigateToPreview(src.documentId, src.pageNumber ?: 1)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = when (memory.fileType) {
                            FileType.PDF -> Icons.Outlined.Description
                            FileType.Image -> Icons.Outlined.Image
                            else -> Icons.Outlined.Description
                        },
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(modifier = Modifier.height(spacing.xs))
                    Text(
                        text = "Tap to open preview",
                        style = typography.timestamp
                    )
                }
            }

            // Document Title & Category
            Column {
                Text(
                    text = memory.title,
                    style = typography.screenTitle.copy(fontSize = typography.cardTitle.fontSize)
                )
                Spacer(modifier = Modifier.height(spacing.xxs))
                Text(
                    text = "${memory.category.displayName} · added ${memory.addedDateFormatted}",
                    style = typography.label.copy(color = colors.textSecondary)
                )
            }

            // Raw Text for typed memories
            memory.rawText?.let { rawText ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.card)
                        .background(colors.surface)
                        .border(1.dp, colors.border, shapes.card)
                        .padding(spacing.m)
                ) {
                    Text(text = "NOTE CONTENT", style = typography.sectionHeader)
                    Spacer(modifier = Modifier.height(spacing.xs))
                    Text(text = rawText, style = typography.body)
                }
            }

            // The chat message this memory was saved from (MVP 2.6)
            memory.sourceChat?.let { chat ->
                ChatProvenanceCard(chat = chat, onOpenChat = onOpenChat)
            }

            // Extracted Fields Section
            if (memory.extractedFields.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.card)
                        .background(colors.surface)
                        .border(1.dp, colors.border, shapes.card)
                        .padding(spacing.m),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    Text(
                        text = "EXTRACTED",
                        style = typography.sectionHeader
                    )
                    Spacer(modifier = Modifier.height(spacing.xxs))

                    memory.extractedFields.forEach { field ->
                        ValueRow(
                            field = field,
                            onOpenHistory = {
                                activeHistoryLabel = field.label
                                activeHistoryValues = field.historyValues
                            }
                        )
                    }
                }
            }

            // Source Section: only for a file the user imported. A typed memory's source is its own
            // internal text copy, which repeats the note card or the "From chat" card above.
            memory.importedFileSource?.let { src ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.card)
                        .background(colors.surface)
                        .border(1.dp, colors.border, shapes.card)
                        .padding(spacing.m),
                    verticalArrangement = Arrangement.spacedBy(spacing.s)
                ) {
                    Text(text = "SOURCE", style = typography.sectionHeader)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs)
                    ) {
                        val sizeKb = src.fileSizeBytes / 1024
                        val sizeText = if (sizeKb > 0) " · ${sizeKb} KB" else ""
                        Text(
                            text = "${src.filename}$sizeText",
                            style = typography.body
                        )
                    }

                    Button(
                        onClick = { onNavigateToPreview(src.documentId, src.pageNumber ?: 1) },
                        shape = shapes.primaryButton,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.surfaceHi,
                            contentColor = colors.textPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = spacing.minTouchTarget)
                    ) {
                        Text("Open original", style = typography.button)
                    }
                }
            }

            // Bottom Actions (Edit & Forget)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = spacing.m),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { showEditSheet = true }) {
                    Text(text = "Edit", style = typography.button.copy(color = colors.textPrimary))
                }

                TextButton(onClick = {
                    if (memory.id.startsWith("doc_")) {
                        scope.launch {
                            deleteDocumentImpact = viewModel.documentDeletionImpact(memory.id)
                            showDeleteDocumentDialog = true
                        }
                    } else {
                        showForgetDialog = true
                    }
                }) {
                    Text(text = "Forget", style = typography.button.copy(color = colors.destructive))
                }
            }
        }
    }

    if (showEditSheet) {
        EditMemoryBottomSheet(
            memory = memory,
            onDismiss = { showEditSheet = false },
            onSave = { newTitle, newCategory, isPinned ->
                viewModel.updateMemory(memory.id, newTitle, newCategory, isPinned)
            }
        )
    }

    if (showForgetDialog) {
        ForgetMemoryDialog(
            onConfirm = {
                viewModel.deleteMemory(memory.id)
                onBack()
            },
            onDismiss = { showForgetDialog = false }
        )
    }

    if (showDeleteDocumentDialog) {
        DeleteDocumentDialog(
            documentName = memory.title,
            impact = deleteDocumentImpact,
            onConfirm = {
                viewModel.deleteMemory(memory.id)
                onBack()
            },
            onDismiss = { showDeleteDocumentDialog = false }
        )
    }

    activeHistoryValues?.let { values ->
        ValueHistoryBottomSheet(
            entityLabel = activeHistoryLabel,
            values = values,
            onDismiss = { activeHistoryValues = null }
        )
    }
}

/**
 * "FROM CHAT": the start of the message the memory was saved from, when it was sent, and a way back to
 * that chat. A deleted chat keeps the card (the memory still came from somewhere) but has nothing to open.
 */
@Composable
private fun ChatProvenanceCard(
    chat: ChatProvenance,
    onOpenChat: (sessionId: String, messageId: String?) -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes
    val sessionId = chat.sessionId

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.card)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.card)
            .padding(spacing.m),
        verticalArrangement = Arrangement.spacedBy(spacing.s)
    ) {
        Text(
            text = "FROM CHAT",
            style = typography.sectionHeader,
            modifier = Modifier.semantics { heading() }
        )

        if (chat.excerpt.isNotBlank()) {
            Text(text = "\"${chat.excerpt}\"", style = typography.body)
        }
        if (chat.dateFormatted.isNotBlank()) {
            val verb = if (chat.excerpt.isNotBlank()) "Sent" else "Saved"
            Text(
                text = "$verb ${chat.dateFormatted}",
                style = typography.label.copy(color = colors.textSecondary)
            )
        }

        if (sessionId != null) {
            Button(
                onClick = { onOpenChat(sessionId, chat.messageId) },
                shape = shapes.primaryButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceHi,
                    contentColor = colors.textPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
            ) {
                Text("Open chat", style = typography.button)
            }
        } else {
            Text(
                text = "The chat was deleted",
                style = typography.body.copy(color = colors.textSecondary)
            )
        }
    }
}
