package app.m0.core.design.component

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ConfirmationStatus
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.SourceProvenance
import app.m0.core.domain.model.SupersededValue
import app.m0.core.domain.repository.DocumentDeletionImpact

// ==========================================
// 1. BOTTOM SHEETS (B1 - B6)
// ==========================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachBottomSheet(
    onDismiss: () -> Unit,
    onPickFile: () -> Unit = {},
    onTakePhoto: () -> Unit = {}
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenPadding, vertical = spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.s)
        ) {
            Text(
                text = "Attach document",
                style = typography.screenTitle.copy(fontSize = typography.cardTitle.fontSize)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onPickFile()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(
                    imageVector = Icons.Outlined.UploadFile,
                    contentDescription = null,
                    tint = colors.textPrimary
                )
                Text(text = "Choose from files", style = typography.body)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onTakePhoto()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(
                    imageVector = Icons.Outlined.CameraAlt,
                    contentDescription = null,
                    tint = colors.textPrimary
                )
                Text(text = "Take a photograph", style = typography.body)
            }

            Spacer(modifier = Modifier.height(spacing.m))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceDetailBottomSheet(
    source: SourceProvenance,
    onDismiss: () -> Unit,
    onOpenOriginal: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenPadding, vertical = spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.m)
        ) {
            Text(text = "Source document", style = typography.cardTitle)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surfaceHi)
                    .border(1.dp, colors.border, shapes.card)
                    .padding(spacing.m)
            ) {
                Text(text = source.filename, style = typography.body)
                Spacer(modifier = Modifier.height(spacing.xxs))
                val sizeKb = source.fileSizeBytes / 1024
                val details = listOfNotNull(
                    "${source.fileType.displayName}",
                    if (source.pageNumber != null) "Page ${source.pageNumber}" else null,
                    if (sizeKb > 0) "${sizeKb} KB" else null,
                    if (source.addedDateFormatted.isNotBlank()) "Added ${source.addedDateFormatted}" else null
                ).joinToString(" · ")
                Text(text = details, style = typography.timestamp)

                if (source.contentSnippet.isNotBlank()) {
                    Spacer(modifier = Modifier.height(spacing.s))
                    Text(
                        text = "EXCERPT",
                        style = typography.sectionHeader
                    )
                    Spacer(modifier = Modifier.height(spacing.xxs))
                    Text(
                        text = source.contentSnippet,
                        style = typography.label.copy(color = colors.textSecondary)
                    )
                }
            }

            Button(
                onClick = {
                    onOpenOriginal()
                    onDismiss()
                },
                shape = shapes.primaryButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
            ) {
                Text(text = "Open preview", style = typography.button.copy(color = colors.onAccent))
            }

            Spacer(modifier = Modifier.height(spacing.xs))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ValueHistoryBottomSheet(
    entityLabel: String,
    values: List<SupersededValue>,
    onDismiss: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenPadding, vertical = spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.m)
        ) {
            Text(
                text = "$entityLabel history",
                style = typography.cardTitle
            )

            values.forEach { item ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.card)
                        .background(colors.surfaceHi)
                        .border(1.dp, if (item.isCurrent) colors.confirmed else colors.border, shapes.card)
                        .padding(spacing.m)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (item.isCurrent) colors.confirmed else colors.uncertain)
                        )
                        Text(
                            text = if (item.isCurrent) "CURRENT" else "SUPERSEDED",
                            style = typography.sectionHeader.copy(
                                color = if (item.isCurrent) colors.confirmed else colors.uncertain
                            )
                        )
                    }
                    Spacer(modifier = Modifier.height(spacing.xs))
                    Text(
                        text = item.value,
                        style = typography.valueInline
                    )
                    Spacer(modifier = Modifier.height(spacing.xxs))
                    Text(
                        text = item.dateFormatted,
                        style = typography.timestamp
                    )
                }
            }

            Spacer(modifier = Modifier.height(spacing.s))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultActionsBottomSheet(
    documentName: String,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenPadding, vertical = spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.s)
        ) {
            Text(text = documentName, style = typography.cardTitle)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onOpen()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(imageVector = Icons.Outlined.FileOpen, contentDescription = null, tint = colors.textPrimary)
                Text(text = "Open preview", style = typography.body)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onShare()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(imageVector = Icons.Outlined.IosShare, contentDescription = null, tint = colors.textPrimary)
                Text(text = "Share document", style = typography.body)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onExport()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(imageVector = Icons.Outlined.SaveAlt, contentDescription = null, tint = colors.textPrimary)
                Text(text = "Export to a folder", style = typography.body)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onDelete()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(imageVector = Icons.Outlined.Delete, contentDescription = null, tint = colors.destructive)
                Text(text = "Delete document", style = typography.body.copy(color = colors.destructive))
            }

            Spacer(modifier = Modifier.height(spacing.s))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BulkActionsBottomSheet(
    selectedCount: Int,
    onDismiss: () -> Unit,
    onShareAll: () -> Unit,
    onExportAll: () -> Unit,
    onDeleteAll: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenPadding, vertical = spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.s)
        ) {
            Text(text = "$selectedCount items selected", style = typography.cardTitle)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onShareAll()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(imageVector = Icons.Outlined.IosShare, contentDescription = null, tint = colors.textPrimary)
                Text(text = "Share selected", style = typography.body)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onExportAll()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(imageVector = Icons.Outlined.SaveAlt, contentDescription = null, tint = colors.textPrimary)
                Text(text = "Export selected to a folder", style = typography.body)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
                    .clickable {
                        onDeleteAll()
                        onDismiss()
                    }
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                Icon(imageVector = Icons.Outlined.Delete, contentDescription = null, tint = colors.destructive)
                Text(text = "Delete selected", style = typography.body.copy(color = colors.destructive))
            }

            Spacer(modifier = Modifier.height(spacing.s))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditMemoryBottomSheet(
    memory: MemoryItem,
    onDismiss: () -> Unit,
    onSave: (title: String, category: Category, isPinned: Boolean) -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    var title by remember { mutableStateOf(memory.title) }
    var selectedCategory by remember { mutableStateOf(memory.category) }
    var isPinned by remember { mutableStateOf(memory.isPinned) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenPadding, vertical = spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.m)
        ) {
            Text(text = "Edit memory", style = typography.cardTitle)

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Memory text / title", style = typography.label) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.border,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Text(text = "CATEGORY", style = typography.sectionHeader)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.xs)
            ) {
                Category.entries.take(4).forEach { cat ->
                    val isSelected = selectedCategory == cat
                    Box(
                        modifier = Modifier
                            .clip(shapes.chip)
                            .background(if (isSelected) colors.surfaceHi else colors.surface)
                            .border(1.dp, if (isSelected) colors.accent else colors.border, shapes.chip)
                            .selectable(selected = isSelected, role = Role.RadioButton) { selectedCategory = cat }
                            .padding(horizontal = spacing.s, vertical = spacing.xs)
                    ) {
                        Text(
                            text = cat.displayName,
                            style = typography.chip.copy(color = if (isSelected) colors.accent else colors.textSecondary)
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs)
            ) {
                Checkbox(
                    checked = isPinned,
                    onCheckedChange = { isPinned = it },
                    colors = CheckboxDefaults.colors(
                        checkedColor = colors.accent,
                        uncheckedColor = colors.borderHi,
                        checkmarkColor = colors.onAccent
                    )
                )
                Text(text = "Pin to top of Memory", style = typography.body)
            }

            Button(
                onClick = {
                    onSave(title, selectedCategory, isPinned)
                    onDismiss()
                },
                shape = shapes.primaryButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
            ) {
                Text(text = "Save changes", style = typography.button.copy(color = colors.onAccent))
            }

            Spacer(modifier = Modifier.height(spacing.xs))
        }
    }
}

// ==========================================
// 2. DIALOGS (D1 - D5)
// ==========================================

@Composable
fun DeleteDocumentDialog(
    documentName: String,
    impact: DocumentDeletionImpact?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    documentCount: Int = 1
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Text(
                if (documentCount > 1) "Delete $documentCount documents?" else "Delete document?",
                style = typography.cardTitle
            )
        },
        text = {
            Text(
                deleteDocumentMessage(documentName, documentCount, impact),
                style = typography.body
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
                onDismiss()
            }) {
                Text("Delete", style = typography.button.copy(color = colors.destructive))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = typography.button.copy(color = colors.textSecondary))
            }
        }
    )
}

/**
 * D1 body text. States in numbers what goes with the document(s). "Permanently deleted" is true:
 * the soft delete hides them at once and the background purge removes every derived row. What stays
 * is the original file in its folder, which M0 only ever read, so that is stated too (a re-scan
 * of a selected folder imports a file that is still there).
 */
fun deleteDocumentMessage(documentName: String, documentCount: Int, impact: DocumentDeletionImpact?): String {
    val subject = if (documentCount > 1) "$documentCount documents" else "\"$documentName\""
    val along = if (impact == null) {
        "anything extracted or remembered from ${if (documentCount > 1) "them" else "it"}"
    } else {
        listOfNotNull(
            impact.extractedValues.takeIf { it > 0 }?.let { "$it extracted ${if (it == 1) "detail" else "details"}" },
            impact.memories.takeIf { it > 0 }?.let { "$it ${if (it == 1) "memory" else "memories"}" }
        ).joinToString(" and ")
    }
    val removed = if (along.isEmpty()) {
        "$subject will be permanently deleted from this phone."
    } else {
        "$subject will be permanently deleted from this phone, together with $along."
    }
    val originals = when {
        impact == null || impact.originalFiles == 0 -> ""
        impact.originalFiles == 1 -> " The original file stays in its folder, so a re-scan can add it again."
        else -> " The original files stay in their folders, so a re-scan can add them again."
    }
    return removed + originals
}

@Composable
fun DeleteChatDialog(
    preservedMemoryCount: Int,
    onConfirm: (deletePreservedMemories: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    var deleteMemoriesToo by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Delete this chat?", style = typography.cardTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                Text(
                    text = if (preservedMemoryCount > 0)
                        "$preservedMemoryCount memories created here will be kept."
                    else
                        "This conversation will be deleted.",
                    style = typography.body
                )

                if (preservedMemoryCount > 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs)
                    ) {
                        Checkbox(
                            checked = deleteMemoriesToo,
                            onCheckedChange = { deleteMemoriesToo = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = colors.accent,
                                uncheckedColor = colors.borderHi,
                                checkmarkColor = colors.onAccent
                            )
                        )
                        Text("Delete those too", style = typography.body)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(deleteMemoriesToo)
                onDismiss()
            }) {
                Text("Delete", style = typography.button.copy(color = colors.destructive))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = typography.button.copy(color = colors.textSecondary))
            }
        }
    )
}

@Composable
fun ForgetMemoryDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Forget this memory?", style = typography.cardTitle) },
        text = {
            Text(
                "MyMemo will permanently forget this fact.",
                style = typography.body
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
                onDismiss()
            }) {
                Text("Forget", style = typography.button.copy(color = colors.destructive))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = typography.button.copy(color = colors.textSecondary))
            }
        }
    )
}

@Composable
fun ExportPassphraseDialog(
    onConfirm: (passphrase: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Export encrypted backup", style = typography.cardTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                Text(
                    "Set a passphrase to encrypt your backup. If you forget this passphrase, your backup file cannot be recovered.",
                    style = typography.body
                )
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPassphrase,
                    onValueChange = { confirmPassphrase = it },
                    label = { Text("Confirm passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (passphrase.isNotEmpty() && passphrase == confirmPassphrase) {
                        onConfirm(passphrase)
                        onDismiss()
                    }
                },
                enabled = passphrase.isNotEmpty() && passphrase == confirmPassphrase
            ) {
                Text("Export", style = typography.button.copy(color = colors.accent))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = typography.button.copy(color = colors.textSecondary))
            }
        }
    )
}

@Composable
fun ImportPassphraseDialog(
    onConfirm: (passphrase: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    var passphrase by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Import backup", style = typography.cardTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                Text(
                    "Enter the passphrase used when creating this backup file.",
                    style = typography.body
                )
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (passphrase.isNotEmpty()) {
                        onConfirm(passphrase)
                        onDismiss()
                    }
                },
                enabled = passphrase.isNotEmpty()
            ) {
                Text("Restore", style = typography.button.copy(color = colors.accent))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = typography.button.copy(color = colors.textSecondary))
            }
        }
    )
}
