package app.m0.ui.shared

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import app.m0.core.data.backup.BackupManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.m0.core.data.identity.AssistantIdentity
import app.m0.core.data.identity.IdentityManager
import app.m0.core.data.memory.MemoryPreferences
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.m0.BuildConfig
import app.m0.core.design.component.ExportPassphraseDialog
import app.m0.core.design.component.ImportPassphraseDialog
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.M0Application
import app.m0.core.domain.model.FolderItem
import app.m0.core.domain.repository.FolderRepository
import app.m0.billing.BillingConnectionState
import app.m0.billing.BillingManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ==========================================
// X1: Onboarding Screen
// ==========================================

@Composable
fun OnboardingScreen(
    onChooseFolders: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.base)
            .padding(horizontal = spacing.screenPadding, vertical = spacing.xl),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Spacer(modifier = Modifier.height(spacing.xl))
            Text(
                text = "Everything stays on your phone.",
                style = typography.screenTitle
            )
            Spacer(modifier = Modifier.height(spacing.s))
            Text(
                text = "No account. No cloud. No login.",
                style = typography.body.copy(color = colors.textSecondary)
            )

            Spacer(modifier = Modifier.height(spacing.xl))

            // 3 Privacy & Trust Pledge Rows
            val promises = listOf(
                Pair(Icons.Outlined.WifiOff, "No MyMemo account or login"),
                Pair(Icons.Outlined.CloudOff, "Your documents are not uploaded"),
                Pair(Icons.Outlined.Shield, "You choose what MyMemo can read")
            )

            Column(verticalArrangement = Arrangement.spacedBy(spacing.m)) {
                promises.forEach { (icon, text) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.m)
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = colors.textPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(text = text, style = typography.body)
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s)
        ) {
            Button(
                onClick = onChooseFolders,
                shape = shapes.primaryButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
            ) {
                Text(
                    text = "Choose folders",
                    style = typography.button.copy(color = colors.onAccent)
                )
            }

            TextButton(
                onClick = onSkip,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget)
            ) {
                Text(
                    text = "Skip for now",
                    style = typography.button.copy(color = colors.textSecondary)
                )
            }
        }
    }
}

// ==========================================
// X2: Folders Screen
// ==========================================

@Composable
fun FoldersScreen(
    folderRepository: FolderRepository,
    onBack: () -> Unit,
    onNavigateToImportStatus: () -> Unit,
    onChooseFolder: () -> Unit,
    onToggleFolder: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes
    val context = LocalContext.current

    val folders by folderRepository.getFolders().collectAsState(initial = emptyList())
    val coroutineScope = rememberCoroutineScope()
    var folderToRemove by remember { mutableStateOf<FolderItem?>(null) }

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
            coroutineScope.launch {
                val count = folderRepository.importFiles(uris.map(Uri::toString))
                Toast.makeText(context, "Importing $count document(s)...", Toast.LENGTH_SHORT).show()
            }
        }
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.textPrimary
                    )
                }
                Text(text = "Folders", style = typography.cardTitle)
            }

            IconButton(onClick = onNavigateToImportStatus) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = "Import status",
                    tint = colors.textPrimary
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = spacing.screenPadding, vertical = spacing.s),
            verticalArrangement = Arrangement.spacedBy(spacing.m)
        ) {
            item {
                Text(
                    text = "Choose which folders MyMemo may read documents from.",
                    style = typography.body.copy(color = colors.textSecondary)
                )
            }

            items(folders, key = { it.id }) { folder ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.card)
                        .background(colors.surface)
                        .border(1.dp, colors.border, shapes.card)
                        .clickable { onToggleFolder(folder.id) }
                        .padding(spacing.m),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.s),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = colors.textSecondary
                        )
                        Column {
                            Text(text = folder.displayName, style = typography.body)
                            Text(
                                text = "${folder.documentCount} documents · ${folder.path}",
                                style = typography.timestamp,
                                maxLines = 1
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { folderToRemove = folder }) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Remove folder ${folder.displayName}",
                                tint = colors.textTertiary
                            )
                        }
                        Checkbox(
                            checked = folder.isSelected,
                            onCheckedChange = { onToggleFolder(folder.id) },
                            colors = CheckboxDefaults.colors(
                                checkedColor = colors.accent,
                                uncheckedColor = colors.borderHi,
                                checkmarkColor = colors.onAccent
                            )
                        )
                    }
                }
            }

            item {
                Button(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    shape = shapes.primaryButton,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = spacing.minTouchTarget)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileUpload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = colors.onAccent
                    )
                    Spacer(modifier = Modifier.width(spacing.xs))
                    Text("Import documents or files", style = typography.button.copy(color = colors.onAccent))
                }
            }

            item {
                Button(
                    onClick = onChooseFolder,
                    shape = shapes.primaryButton,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceHi,
                        contentColor = colors.textPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = spacing.minTouchTarget)
                ) {
                    Icon(imageVector = Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(spacing.xs))
                    Text("Add another folder", style = typography.button)
                }
            }

            item {
                Spacer(modifier = Modifier.height(spacing.s))
                Button(
                    onClick = {
                        coroutineScope.launch { folderRepository.triggerRescan() }
                        onNavigateToImportStatus()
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
                    Text("Re-scan indexed folders", style = typography.button.copy(color = colors.onAccent))
                }
            }
        }
    }

    folderToRemove?.let { folder ->
        AlertDialog(
            onDismissRequest = { folderToRemove = null },
            title = { Text("Remove this folder?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                    Text("MyMemo stops reading ${folder.displayName}.")
                    Text(
                        if (folder.documentCount > 0) {
                            "The ${folder.documentCount} documents already added stay in MyMemo until you delete them. Your files are not changed."
                        } else {
                            "Your files are not changed."
                        },
                        style = typography.label.copy(color = colors.textSecondary)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    folderToRemove = null
                    coroutineScope.launch { folderRepository.removeFolder(folder.id) }
                }) {
                    Text("Remove", color = colors.destructive)
                }
            },
            dismissButton = {
                TextButton(onClick = { folderToRemove = null }) { Text("Cancel") }
            }
        )
    }
}

// ==========================================
// X3: Settings Screen
// ==========================================

@Composable
fun SettingsScreen(
    billingManager: BillingManager?,
    backupManager: BackupManager? = null,
    identityManager: IdentityManager? = null,
    memoryPreferences: MemoryPreferences? = null,
    onBack: () -> Unit,
    onNavigateToFolders: () -> Unit,
    onNavigateToImportStatus: () -> Unit,
    onNavigateToModels: () -> Unit,
    onLaunchPurchase: (() -> Unit)?,
    onDeleteEverything: suspend () -> Result<Unit>,
    onLocalDataResetComplete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var showLegalNotices by remember { mutableStateOf(false) }
    var showIdentityDialog by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    var deleteFailure by remember { mutableStateOf<String?>(null) }

    var pendingBackupUri by remember { mutableStateOf<Uri?>(null) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var showExportPassphraseDialog by remember { mutableStateOf(false) }
    var showImportPassphraseDialog by remember { mutableStateOf(false) }
    var isBackupInProgress by remember { mutableStateOf(false) }
    var isRestoreInProgress by remember { mutableStateOf(false) }

    val createBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            pendingBackupUri = uri
            showExportPassphraseDialog = true
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingRestoreUri = uri
            showImportPassphraseDialog = true
        }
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
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Outlined.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.textPrimary
                )
            }
            Text(text = "Settings", style = typography.cardTitle)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.screenPadding, vertical = spacing.s),
            verticalArrangement = Arrangement.spacedBy(spacing.l)
        ) {
            // FOLDERS Section
            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text(text = "FOLDERS", style = typography.sectionHeader)
                SettingsRow(title = "Manage folders", onClick = onNavigateToFolders)
                SettingsRow(title = "Re-scan now", onClick = {
                    (context.applicationContext as? M0Application)?.let { app ->
                        coroutineScope.launch { app.folderRepository.triggerRescan() }
                    }
                    onNavigateToImportStatus()
                })
            }

            // YOUR DATA Section
            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text(text = "YOUR DATA", style = typography.sectionHeader)
                SettingsRow(
                    title = "Secure backup",
                    subtitle = if (isBackupInProgress) "Encrypting and exporting backup..." else "Export an encrypted backup of your memories and database.",
                    trailingText = if (isBackupInProgress) "Exporting…" else null,
                    onClick = {
                        if (!isBackupInProgress) {
                            createBackupLauncher.launch("m0_backup_${System.currentTimeMillis()}.m0")
                        }
                    }
                )
                SettingsRow(
                    title = "Restore backup",
                    subtitle = if (isRestoreInProgress) "Decrypting and restoring backup..." else "Restore an encrypted .m0 backup file.",
                    trailingText = if (isRestoreInProgress) "Restoring…" else null,
                    onClick = {
                        if (!isRestoreInProgress) {
                            openBackupLauncher.launch(arrayOf("application/octet-stream", "*/*"))
                        }
                    }
                )
                SettingsRow(
                    title = "Delete everything",
                    subtitle = "Removes MyMemo's local index, chats, saved memories, and app cache. Original files stay untouched.",
                    onClick = {
                        deleteFailure = null
                        showDeleteConfirmation = true
                    },
                    isDestructive = true
                )
            }

            // AI & IDENTITY Section
            if (identityManager != null) {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    Text(text = "AI & IDENTITY", style = typography.sectionHeader)
                    val currentIdentity by identityManager.identity.collectAsState()
                    SettingsRow(
                        title = "AI Identity & Instructions",
                        subtitle = "Name: ${currentIdentity.assistantName} · Customize system prompt, tone, and behavior.",
                        trailingText = currentIdentity.assistantName,
                        onClick = { showIdentityDialog = true }
                    )
                }
            }

            // MEMORY Section
            if (memoryPreferences != null) {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    Text(
                        text = "MEMORY",
                        style = typography.sectionHeader,
                        modifier = Modifier.semantics { heading() }
                    )
                    val learnFromChats by memoryPreferences.learnFromChats.collectAsState()
                    SettingsSwitchRow(
                        title = "Learn from chats",
                        subtitle = "Notices when you say your name, what you work on or how you like answers, " +
                            "and saves it as a \"learned\" memory you can see and delete in the Memory tab. " +
                            "\"Remember ...\" always saves, whatever this is set to.",
                        checked = learnFromChats,
                        onCheckedChange = memoryPreferences::setLearnFromChats
                    )
                }
            }

            // M0 Section
            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text(text = "MyMemo", style = typography.sectionHeader)
                SettingsRow(
                    title = "Local models",
                    subtitle = "Choose a local answer or semantic-search model.",
                    onClick = onNavigateToModels
                )
                if (BuildConfig.PERSONAL_BUILD) {
                    SettingsRow(
                        title = "Personal offline build",
                        subtitle = "Unlimited local documents. Purchases are disabled in this build.",
                        trailingText = "Local",
                        onClick = {}
                    )
                } else {
                    billingManager?.let { manager ->
                        BillingSettingsRows(
                            billingManager = manager,
                            onLaunchPurchase = onLaunchPurchase ?: {}
                        )
                    }
                }
                /* Static billing placeholders retained only for migration history; never rendered.
                SettingsRow(
                    title = "Unlock everything",
                    subtitle = "One-time $1 · Unlimited documents forever",
                    trailingText = "Unavailable",
                    onClick = {
                        billingManager.refresh()
                    }
                )
                SettingsRow(title = "Restore purchase", onClick = {
                    billingManager.restorePurchases()
                })
                */
                SettingsRow(
                    title = "Licences & model terms",
                    subtitle = "Third-party notices and the on-device model status.",
                    onClick = { showLegalNotices = true }
                )
                SettingsRow(
                    title = "Version",
                    trailingText = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    onClick = {}
                )
            }
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = {
                if (!isDeleting) showDeleteConfirmation = false
            },
            title = { Text("Delete all local MyMemo data?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                    Text(
                        "This permanently removes MyMemo's local documents, search index, chats, saved memories, folders, and temporary cache."
                    )
                    Text(
                        "Your original files and Android folder permissions will not be changed.",
                        style = typography.label.copy(color = colors.textSecondary)
                    )
                    deleteFailure?.let { failure ->
                        Text(
                            "Deletion did not finish: $failure",
                            style = typography.label.copy(color = colors.destructive)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        coroutineScope.launch {
                            isDeleting = true
                            deleteFailure = null
                            val result = onDeleteEverything()
                            isDeleting = false
                            result.onSuccess {
                                showDeleteConfirmation = false
                                Toast.makeText(
                                    context,
                                    "All local MyMemo data was deleted. Starting clean setup.",
                                    Toast.LENGTH_LONG
                                ).show()
                                onLocalDataResetComplete()
                            }.onFailure { failure ->
                                deleteFailure = failure.message?.take(180)
                                    ?: "MyMemo could not finish the local cleanup. Try again."
                            }
                        }
                    }
                ) {
                    Text(if (isDeleting) "Deleting…" else "Delete everything")
                }
            },
            dismissButton = {
                if (!isDeleting) {
                    TextButton(onClick = { showDeleteConfirmation = false }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }

    if (showLegalNotices) {
        AlertDialog(
            onDismissRequest = { showLegalNotices = false },
            title = { Text("Licences & model terms") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(spacing.s)
                ) {
                    Text("OPEN-SOURCE LIBRARIES", style = typography.sectionHeader)
                    OPEN_SOURCE_NOTICES.forEach { notice ->
                        Column {
                            Text(notice.name, style = typography.body)
                            Text(
                                notice.licence,
                                style = typography.label.copy(color = colors.accent)
                            )
                            Text(
                                notice.detail,
                                style = typography.label.copy(color = colors.textSecondary)
                            )
                            if (notice.fullTextAssets.isNotEmpty()) {
                                LicenceFullText(notice.fullTextAssets)
                            }
                        }
                    }
                    Text(
                        if (BuildConfig.PERSONAL_BUILD) {
                            "This personal build does not start Google Play Billing and has no Internet permission."
                        } else {
                            "ML Kit and Google Play Billing are used under their applicable Google service terms."
                        },
                        style = typography.body.copy(color = colors.textSecondary)
                    )
                    HorizontalDivider(color = colors.border)
                    Text("Gemma status", style = typography.cardTitle)
                    Text(
                        if (BuildConfig.PERSONAL_BUILD) {
                            "This build uses Gemma 3 1B IT as the answer model and EmbeddingGemma 300M as the embedding model, installed on this phone as separate GGUF files. Gemma is provided under and subject to the Gemma Terms of Use found at ai.google.dev/gemma/terms."
                        } else {
                            "No Gemma or EmbeddingGemma weights are packaged in this build. Until you import and select compatible local GGUF files, search stays local keyword retrieval and never pretends to provide semantic or generated answers."
                        },
                        style = typography.body.copy(color = colors.textSecondary)
                    )
                    Text(
                        "Gemma weights are subject to the Gemma Terms of Use and Prohibited Use Policy at ai.google.dev/gemma/terms. MyMemo must not use them for financial advice or automated material decisions.",
                        style = typography.body.copy(color = colors.textSecondary)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLegalNotices = false }) {
                    Text("Done")
                }
            }
        )
    }

    if (showExportPassphraseDialog) {
        ExportPassphraseDialog(
            onDismiss = {
                showExportPassphraseDialog = false
                pendingBackupUri = null
            },
            onConfirm = { passphrase ->
                showExportPassphraseDialog = false
                val uri = pendingBackupUri
                if (uri != null) {
                    isBackupInProgress = true
                    coroutineScope.launch {
                        try {
                            val result = backupManager?.createBackup(passphrase.toCharArray(), uri)
                            if (result != null && result.isSuccess) {
                                Toast.makeText(context, "Encrypted backup saved successfully.", Toast.LENGTH_LONG).show()
                            } else {
                                val err = result?.exceptionOrNull()?.message ?: "Backup failed."
                                Toast.makeText(context, "Backup failed: $err", Toast.LENGTH_LONG).show()
                            }
                        } finally {
                            isBackupInProgress = false
                            pendingBackupUri = null
                        }
                    }
                }
            }
        )
    }

    if (showImportPassphraseDialog) {
        BackupImportDialog(
            backupManager = backupManager,
            sourceUri = pendingRestoreUri,
            onDismiss = {
                showImportPassphraseDialog = false
                pendingRestoreUri = null
            },
            onConfirm = { passphrase ->
                showImportPassphraseDialog = false
                val uri = pendingRestoreUri
                if (uri != null) {
                    isRestoreInProgress = true
                    coroutineScope.launch {
                        try {
                            val result = backupManager?.restoreBackup(uri, passphrase.toCharArray())
                            if (result != null && result.isSuccess) {
                                Toast.makeText(context, "Backup restored successfully. Reloading...", Toast.LENGTH_LONG).show()
                                onLocalDataResetComplete()
                            } else {
                                val err = result?.exceptionOrNull()?.message ?: "Check your passphrase."
                                Toast.makeText(context, "Restore failed: $err", Toast.LENGTH_LONG).show()
                            }
                        } finally {
                            isRestoreInProgress = false
                            pendingRestoreUri = null
                        }
                    }
                }
            }
        )
    }

    if (showIdentityDialog && identityManager != null) {
        IdentitySettingsDialog(
            identityManager = identityManager,
            onDismiss = { showIdentityDialog = false }
        )
    }
}

@Composable
fun IdentitySettingsDialog(
    identityManager: IdentityManager,
    onDismiss: () -> Unit
) {
    val currentIdentity by identityManager.identity.collectAsState()
    var assistantName by remember(currentIdentity) { mutableStateOf(currentIdentity.assistantName) }
    var userName by remember(currentIdentity) { mutableStateOf(currentIdentity.userName) }
    var customInstructions by remember(currentIdentity) { mutableStateOf(currentIdentity.customInstructions) }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Personality") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing.s)
            ) {
                Text(
                    "Name your assistant and tell it how you like to be answered. This is stored " +
                        "on this phone in identity.json and never leaves it.",
                    style = typography.body.copy(color = colors.textSecondary)
                )

                OutlinedTextField(
                    value = assistantName,
                    onValueChange = { assistantName = it },
                    label = { Text("Assistant's name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = userName,
                    onValueChange = { userName = it },
                    label = { Text("What should it call you?") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("How it should answer", style = typography.cardTitle)
                Text(
                    "Tone, language, level of detail — anything you would tell a new assistant on " +
                        "their first day. Sent before every reply.",
                    style = typography.label.copy(color = colors.textSecondary)
                )

                OutlinedTextField(
                    value = customInstructions,
                    onValueChange = { customInstructions = it },
                    label = { Text("Your instructions") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 110.dp),
                    maxLines = 8
                )

                Text("Start from a preset", style = typography.sectionHeader)
                Column(verticalArrangement = Arrangement.spacedBy(spacing.xxs)) {
                    AssistantIdentity.PRESETS.forEach { (label, preset) ->
                        TextButton(
                            onClick = { customInstructions = preset },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(label, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }

                Text("Always on, whatever you write above", style = typography.sectionHeader)
                Text(
                    "It never invents a password, an ID or a date — those come only from your own " +
                        "saved notes. It has no Internet, so for weather, news or live prices it " +
                        "says so instead of guessing. And it never writes a fill-in-the-blank " +
                        "placeholder like [your city].",
                    style = typography.label.copy(color = colors.textSecondary)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    coroutineScope.launch {
                        identityManager.updateIdentity(
                            name = assistantName.trim().ifBlank { AssistantIdentity.DEFAULT_NAME },
                            instructions = customInstructions.trim(),
                            userName = userName.trim()
                        )
                        Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
                        onDismiss()
                    }
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                TextButton(
                    onClick = {
                        coroutineScope.launch {
                            identityManager.resetToDefault()
                            Toast.makeText(context, "Reset to default identity", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    }
                ) {
                    Text("Reset", color = colors.destructive)
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        }
    )
}

@Composable
private fun BillingSettingsRows(
    billingManager: BillingManager,
    onLaunchPurchase: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val billingState by billingManager.state.collectAsState()
    val entitlement by billingManager.entitlement.collectAsState()
    val billingProduct = billingState.product

    SettingsRow(
        title = when {
            entitlement.isProUser -> "Everything unlocked"
            billingState.isPurchasePending -> "Purchase pending"
            billingState.connection == BillingConnectionState.ConfigurationRequired -> "Unlock unavailable"
            else -> "Unlock everything"
        },
        subtitle = when {
            entitlement.isProUser -> "Verified through Google Play."
            billingState.isPurchasePending -> "Google Play approval is required before access is unlocked."
            billingState.connection == BillingConnectionState.ConfigurationRequired ->
                "A Play Console product ID has not been configured."
            billingProduct != null -> listOfNotNull(
                billingProduct.title.takeIf { it.isNotBlank() },
                billingProduct.formattedPrice
            ).joinToString(" · ").ifBlank { "One-time Google Play purchase" }
            else -> "Google Play product information is loading."
        },
        trailingText = when {
            entitlement.isProUser -> "Active"
            billingState.isPurchasePending -> "Pending"
            billingState.connection == BillingConnectionState.ConfigurationRequired -> "Unavailable"
            else -> billingState.product?.formattedPrice ?: "Loading"
        },
        onClick = when {
            entitlement.isProUser || billingState.isPurchasePending -> billingManager::restorePurchases
            billingState.connection == BillingConnectionState.Ready && billingState.product != null -> onLaunchPurchase
            else -> billingManager::refresh
        }
    )

    billingState.message?.let { message ->
        Text(
            text = message,
            style = typography.label.copy(color = colors.textSecondary),
            modifier = Modifier.padding(horizontal = spacing.xs)
        )
    }

    SettingsRow(
        title = "Restore purchase",
        subtitle = "Checks purchases currently owned in Google Play.",
        onClick = billingManager::restorePurchases
    )
}

/**
 * A settings row with a switch. The whole row is one `toggleable` with [Role.Switch], so TalkBack reads
 * "title, switch, on" and a tap anywhere on the row flips it; the Switch itself only draws the state.
 */
@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shapes.card)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.card)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = spacing.m, vertical = spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.s)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = typography.body.copy(color = colors.textPrimary))
            Spacer(modifier = Modifier.height(spacing.xxs))
            Text(text = subtitle, style = typography.label.copy(color = colors.textSecondary))
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.textSecondary,
                uncheckedTrackColor = colors.surfaceHi,
                uncheckedBorderColor = colors.borderHi
            )
        )
    }
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shapes.card)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.card)
            .clickable(onClick = onClick)
            .padding(horizontal = spacing.m, vertical = spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = typography.body.copy(
                    color = if (isDestructive) colors.destructive else colors.textPrimary
                )
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(spacing.xxs))
                Text(
                    text = subtitle,
                    style = typography.label.copy(color = colors.textSecondary)
                )
            }
        }

        if (trailingText != null) {
            Text(
                text = trailingText,
                style = typography.label.copy(color = colors.accent)
            )
        } else if (!isDestructive) {
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

// ==========================================
// X4: Import Status Screen
// ==========================================

@Composable
fun ImportStatusScreen(
    folderRepository: FolderRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    val importStatus by folderRepository.getImportStatus().collectAsState(initial = app.m0.core.domain.model.ImportStatusState())
    val coroutineScope = rememberCoroutineScope()
    val display = importStatus.let(::importStatusDisplay)
    val context = LocalContext.current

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
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Outlined.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.textPrimary
                )
            }
            Text(text = "Import status", style = typography.cardTitle)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.screenPadding, vertical = spacing.s),
            verticalArrangement = Arrangement.spacedBy(spacing.m)
        ) {
            // One card: what is ready, what is still getting smarter, and the one action.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, if (importStatus.isPassACompleted) colors.confirmed else colors.border, shapes.card)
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
                            .background(if (importStatus.isPassACompleted) colors.confirmed else colors.uncertain)
                    )
                    Text(text = display.headline, style = typography.cardTitle)
                }
                display.detail?.let { detail ->
                    Spacer(modifier = Modifier.height(spacing.xs))
                    Text(text = detail, style = typography.body.copy(color = colors.textSecondary))
                }
                display.skippedSummary?.let { summary ->
                    Spacer(modifier = Modifier.height(spacing.xxs))
                    Text(text = summary, style = typography.label.copy(color = colors.uncertain))
                }
                if (display.canRunNow) {
                    Spacer(modifier = Modifier.height(spacing.s))
                    Button(
                        onClick = {
                            coroutineScope.launch {
                                Toast.makeText(context, runPendingImportWork(context), Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = shapes.chip,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent)
                    ) {
                        Text("Run now anyway", style = typography.button.copy(color = colors.onAccent))
                    }
                }
            }

            // Skipped / Failed Files List
            if (importStatus.failedFiles.isNotEmpty()) {
                Text(
                    text = "SKIPPED FILES (${importStatus.failedFiles.size})",
                    style = typography.sectionHeader,
                    modifier = Modifier.padding(top = spacing.s)
                )

                importStatus.failedFiles.forEach { failure ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shapes.card)
                            .background(colors.surface)
                            .border(1.dp, colors.border, shapes.card)
                            .padding(spacing.m)
                    ) {
                        Text(text = failure.filename, style = typography.body)
                        Spacer(modifier = Modifier.height(spacing.xxs))
                        Text(
                            text = failure.reason,
                            style = typography.label.copy(color = colors.uncertain)
                        )
                        Text(
                            text = failure.path,
                            style = typography.timestamp
                        )
                    }
                }
            }
        }
    }
}

/**
 * "Run now anyway": starts the work the charger was holding back, right now.
 * Two things are pending after the first pass. Any unread files go to an expedited scan, which has
 * no charging requirement. The semantic index goes to the embedding worker, the same one
 * [M0Application] queues when an import finishes, so it runs in the background with a progress
 * notification and a second press never starts a second run. Returns the line to show the reader.
 */
private suspend fun runPendingImportWork(context: android.content.Context): String {
    val app = context.applicationContext as? M0Application ?: return "Could not start. Try again."
    withContext(Dispatchers.IO) { app.ingestionScheduler.enqueueScan(expedited = true) }
    return withContext(Dispatchers.IO) {
        if (app.localModelManager.activeEmbedder() == null) {
            "Install a local model in Settings to search by meaning."
        } else {
            runCatching { app.embeddingIndexScheduler.enqueue() }.fold(
                onSuccess = { "Indexing started. It keeps going in the background." },
                onFailure = { "Could not start. Try again." }
            )
        }
    }
}

/**
 * "Show licence text" under one notice: reads the verbatim licence files from the app's assets on
 * first tap. A file that cannot be read says so instead of showing nothing.
 */
@Composable
private fun LicenceFullText(assetPaths: List<String>) {
    val context = LocalContext.current
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    var shown by remember { mutableStateOf(false) }
    Text(
        if (shown) "Hide licence text" else "Show licence text",
        style = typography.label.copy(color = colors.accent),
        modifier = Modifier.clickable(role = Role.Button) { shown = !shown }
    )
    if (shown) {
        val text = remember(assetPaths) {
            assetPaths.joinToString(separator = "\n\n") { path ->
                runCatching { context.assets.open(path).bufferedReader().use { it.readText() } }
                    .getOrDefault("Licence text missing from this build: $path")
            }
        }
        Text(text, style = typography.label.copy(color = colors.textSecondary))
    }
}
