package app.m0.feature.chat

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.m0.core.design.component.ActionNoticeBanner
import app.m0.core.design.component.AnswerCard
import app.m0.core.design.component.AttachBottomSheet
import app.m0.core.design.component.Composer
import app.m0.core.design.component.EditMemoryBottomSheet
import app.m0.core.design.component.InlineNoticeBanner
import app.m0.core.design.component.SourceDetailBottomSheet
import app.m0.core.design.component.StreamingAnswerBubble
import app.m0.core.design.component.ValueHistoryBottomSheet
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.AnswerPayload
import app.m0.core.domain.model.ChatMessage
import app.m0.core.domain.model.SourceProvenance
import app.m0.core.domain.model.SupersededValue
import java.io.File

/** Stable key so the live answer keeps its slot while its text grows. */
private const val STREAMING_ITEM_KEY = "streaming_answer"

/** The word the model writes when the passages do not cover the question (see RAG_PLAN.md). */
private const val NOT_IN_FILES_SENTINEL = "NOT_IN_FILES"

/**
 * True while the streamed text is still only the start of [NOT_IN_FILES_SENTINEL]. The answer card
 * replaces that word with the "not in your files" card, so the reader should not see it typed out.
 */
internal fun isSentinelPrefix(partial: String): Boolean {
    val text = partial.trim()
    return text.isNotEmpty() && NOT_IN_FILES_SENTINEL.startsWith(text)
}

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onNavigateToHistory: () -> Unit,
    onNavigateToPreview: (source: SourceProvenance, query: String) -> Unit,
    onImportFiles: ((List<Uri>) -> Unit)? = null,
    /** Shown when the phone paused M0 during an answer; null hides it. */
    backgroundHintMessage: String? = null,
    onOpenBackgroundSettings: () -> Unit = {},
    onDismissBackgroundHint: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes
    val context = LocalContext.current

    val messages by viewModel.messages.collectAsState()
    val inputText by viewModel.inputText.collectAsState()
    val streamingAnswer by viewModel.streamingAnswer.collectAsState()
    val runtimeNotice by viewModel.runtimeNotice.collectAsState()
    val memoryBeingEdited by viewModel.memoryBeingEdited.collectAsState()

    // Importing is not a chat turn: the files are handed to the import path and the reader gets a
    // toast with the real count, the same feedback the Folders screen gives.
    fun startImport(uris: List<Uri>) {
        val handler = onImportFiles ?: return
        handler(uris)
        val noun = if (uris.size == 1) "document" else "documents"
        Toast.makeText(context, "Importing ${uris.size} $noun…", Toast.LENGTH_SHORT).show()
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            startImport(uris)
        }
    }

    // The camera app writes into this file. The path is saved so a photo is still imported if the
    // process was killed while the camera was in front.
    var pendingPhotoPath by rememberSaveable { mutableStateOf<String?>(null) }
    val takePicture = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { saved ->
        val photo = pendingPhotoPath?.let(::File)
        pendingPhotoPath = null
        if (photo != null) {
            if (saved && photo.length() > 0L) {
                startImport(listOf(photoUri(context, photo)))
            } else {
                // Cancelled or empty: do not leave a zero-byte file in app storage.
                photo.delete()
            }
        }
    }

    fun launchCamera() {
        val photo = newPhotoFile(context)
        pendingPhotoPath = photo.absolutePath
        try {
            takePicture.launch(photoUri(context, photo))
        } catch (_: ActivityNotFoundException) {
            photo.delete()
            pendingPhotoPath = null
            Toast.makeText(context, "No camera app found on this phone.", Toast.LENGTH_SHORT).show()
        }
    }

    var showAttachSheet by remember { mutableStateOf(false) }
    var historyValuesToShow by remember { mutableStateOf<List<SupersededValue>?>(null) }
    var historyLabel by remember { mutableStateOf("") }
    // A source row opens the source sheet (B2) first; that sheet opens the preview.
    var openedSource by remember { mutableStateOf<Pair<SourceProvenance, String>?>(null) }

    val listState = rememberLazyListState()

    // Follow both the stored messages and the answer being written, so growing text stays in view.
    LaunchedEffect(messages.size, streamingAnswer) {
        val lastIndex = messages.size - 1 + if (streamingAnswer != null) 1 else 0
        if (lastIndex >= 0) {
            listState.animateScrollToItem(lastIndex)
        }
    }

    // "Open chat" on a memory: once that chat's messages are showing, jump to the message it was saved
    // from. Declared after the follow-the-end effect above so, when both fire together, this one wins.
    val reveal by viewModel.messageToReveal.collectAsState()
    LaunchedEffect(reveal, messages) {
        val target = reveal ?: return@LaunchedEffect
        // Until the chat's own messages arrive the list is still the previous chat's.
        if (messages.none { it.sessionId == target.sessionId }) return@LaunchedEffect
        val index = messages.indexOfFirst { it.id == target.messageId }
        if (index >= 0) listState.scrollToItem(index)
        viewModel.messageRevealed()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.base)
            .imePadding()
    ) {
        // Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenPadding, vertical = spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onNavigateToHistory) {
                Icon(
                    imageVector = Icons.Outlined.Menu,
                    contentDescription = "Chat history",
                    tint = colors.textPrimary
                )
            }

            Text(
                text = "MyMemo",
                style = typography.cardTitle
            )

            IconButton(onClick = { viewModel.startNewChat() }) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = "New chat",
                    tint = colors.textPrimary
                )
            }
        }

        // Why answers are limited right now (no model fits this phone). Non-blocking; it goes away
        // by itself when the runtime recovers.
        runtimeNotice?.let { notice ->
            InlineNoticeBanner(
                message = notice,
                modifier = Modifier.padding(horizontal = spacing.screenPadding)
            )
        }

        // The phone froze M0 while an answer was running; this explains the one switch that stops it.
        backgroundHintMessage?.let { message ->
            ActionNoticeBanner(
                message = message,
                actionLabel = "Open settings",
                onAction = onOpenBackgroundSettings,
                dismissLabel = "Not now",
                onDismiss = onDismissBackgroundHint,
                modifier = Modifier.padding(horizontal = spacing.screenPadding)
            )
        }

        // Chat Body
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (messages.isEmpty()) {
                // Empty State
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = spacing.screenPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(shapes.card)
                            .background(colors.surface)
                            .border(1.dp, colors.border, shapes.card),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Psychology,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(32.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(spacing.m))

                    Text(
                        text = "Ask me anything you've saved.",
                        style = typography.cardTitle
                    )
                    Spacer(modifier = Modifier.height(spacing.xxs))
                    Text(
                        text = "Everything stays private on your device.",
                        style = typography.body.copy(color = colors.textSecondary)
                    )

                    Spacer(modifier = Modifier.height(spacing.xl))

                    // Suggestion Pills
                    val suggestions = listOf(
                        "What is my GST number?",
                        "What is my SBI bank account number?",
                        "remember: meeting Thursday 4pm"
                    )

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(spacing.s)
                    ) {
                        suggestions.forEach { suggestion ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(shapes.inputBar)
                                    .background(colors.surface)
                                    .border(1.dp, colors.border, shapes.inputBar)
                                    .clickable { viewModel.sendMessage(suggestion) }
                                    .padding(horizontal = spacing.m, vertical = spacing.s)
                            ) {
                                Text(
                                    text = suggestion,
                                    style = typography.body.copy(color = colors.textSecondary)
                                )
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = spacing.screenPadding, vertical = spacing.m),
                    verticalArrangement = Arrangement.spacedBy(spacing.m)
                ) {
                    items(messages, key = { it.id }) { message ->
                        if (message.isUser) {
                            // User Message Bubble (Right-aligned)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(colors.surface)
                                        .border(1.dp, colors.border, RoundedCornerShape(16.dp))
                                        .padding(horizontal = spacing.m, vertical = spacing.s)
                                ) {
                                    Text(
                                        text = message.userText ?: "",
                                        style = typography.body
                                    )
                                }
                            }
                        } else {
                            // Bot Answer Card (Full-width structured card)
                            message.answerPayload?.let { payload ->
                                AnswerCard(
                                    payload = payload,
                                    onSourceClick = { source ->
                                        openedSource = source to when (payload) {
                                            is AnswerPayload.Found -> payload.value
                                            is AnswerPayload.Ambiguous -> payload.primaryValue
                                            else -> ""
                                        }
                                    },
                                    onOpenValueHistory = {
                                        if (payload is AnswerPayload.Ambiguous) {
                                            historyLabel = payload.entityLabel
                                            historyValuesToShow = payload.secondaryValues
                                        }
                                    },
                                    onAddEntityClick = { entityName ->
                                        viewModel.sendMessage("remember: $entityName is ")
                                    },
                                    onRetry = if (payload is AnswerPayload.Error) {
                                        { viewModel.retry(message.id) }
                                    } else null,
                                    onEditMemory = if (payload is AnswerPayload.SavedMemory) {
                                        {
                                            viewModel.editRemembered(payload.memoryId) {
                                                Toast.makeText(context, "That memory is no longer saved.", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    } else null,
                                    onUndoMemory = if (payload is AnswerPayload.SavedMemory) {
                                        {
                                            viewModel.undoRemember(payload.memoryId)
                                            Toast.makeText(context, "Memory removed", Toast.LENGTH_SHORT).show()
                                        }
                                    } else null
                                )
                            }
                        }
                    }

                    // The answer being written right now, below the last stored message.
                    streamingAnswer?.let { partial ->
                        item(key = STREAMING_ITEM_KEY) {
                            StreamingAnswerBubble(text = if (isSentinelPrefix(partial)) "" else partial)
                        }
                    }
                }
            }
        }

        // Composer Input Bar at Bottom
        Composer(
            text = inputText,
            onTextChange = { viewModel.onInputTextChanged(it) },
            onSend = { viewModel.sendMessage() },
            onAttach = { showAttachSheet = true },
            isGenerating = streamingAnswer != null,
            onStop = { viewModel.stopGeneration() },
            modifier = Modifier.padding(horizontal = spacing.screenPadding, vertical = spacing.s)
        )
    }

    // Bottom Sheets
    if (showAttachSheet) {
        AttachBottomSheet(
            onDismiss = { showAttachSheet = false },
            onPickFile = {
                filePicker.launch(arrayOf("*/*"))
            },
            onTakePhoto = { launchCamera() }
        )
    }

    openedSource?.let { (source, query) ->
        SourceDetailBottomSheet(
            source = source,
            onDismiss = { openedSource = null },
            onOpenOriginal = { onNavigateToPreview(source, query) }
        )
    }

    memoryBeingEdited?.let { memory ->
        EditMemoryBottomSheet(
            memory = memory,
            onDismiss = { viewModel.dismissMemoryEdit() },
            onSave = { text, category, isPinned -> viewModel.saveMemoryEdit(text, category, isPinned) }
        )
    }

    historyValuesToShow?.let { values ->
        ValueHistoryBottomSheet(
            entityLabel = historyLabel,
            values = values,
            onDismiss = { historyValuesToShow = null }
        )
    }
}
