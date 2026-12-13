package app.m0.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.m0.LocalDataResetter
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.SearchResultItem
import app.m0.core.domain.navigation.Screen
import app.m0.core.domain.repository.DocumentPreviewRepository
import app.m0.billing.BillingManager
import app.m0.feature.chat.ChatHistoryScreen
import app.m0.feature.chat.ChatScreen
import app.m0.feature.chat.ChatViewModel
import app.m0.feature.memory.CategoryViewScreen
import app.m0.feature.memory.MemoryDetailScreen
import app.m0.feature.memory.MemoryHomeScreen
import app.m0.feature.memory.MemoryViewModel
import app.m0.feature.search.SearchScreen
import app.m0.feature.search.SearchViewModel
import app.m0.ui.preview.PreviewScreen
import app.m0.ui.preview.PreviewViewModel
import app.m0.ui.models.ModelManagerScreen
import app.m0.ui.shared.FoldersScreen
import app.m0.ui.shared.ImportStatusScreen
import app.m0.ui.shared.OnboardingScreen
import app.m0.ui.shared.SettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class BottomTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    Memory(Screen.MemoryTab.route, "Memory", Icons.Filled.Psychology, Icons.Outlined.Psychology),
    Chat(Screen.ChatTab.route, "Chat", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    Search(Screen.SearchTab.route, "Search", Icons.Filled.Search, Icons.Outlined.Search)
}

@Composable
fun M0Scaffold(
    chatViewModel: ChatViewModel,
    memoryViewModel: MemoryViewModel,
    searchViewModel: SearchViewModel,
    previewViewModel: PreviewViewModel,
    folderRepository: app.m0.core.domain.repository.FolderRepository,
    localModelManager: app.m0.models.LocalModelManager,
    adaptiveRuntime: app.m0.runtime.AdaptiveRuntime,
    documentPreviewRepository: DocumentPreviewRepository,
    localDataResetter: LocalDataResetter,
    billingManager: BillingManager?,
    backupManager: app.m0.core.data.backup.BackupManager? = null,
    identityManager: app.m0.core.data.identity.IdentityManager? = null,
    memoryPreferences: app.m0.core.data.memory.MemoryPreferences? = null,
    backgroundAnswerHint: app.m0.answering.BackgroundAnswerHint? = null,
    onLaunchPurchase: (() -> Unit)?,
    showOnboarding: Boolean,
    onOnboardingComplete: () -> Unit,
    onLocalDataResetComplete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing

    val navController = rememberNavController()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val grantedFlags = result.data?.flags?.let { flags ->
            flags and (
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
        } ?: 0
        if (grantedFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return@rememberLauncherForActivityResult
        val persistResult = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, grantedFlags)
        }
        if (persistResult.isFailure) return@rememberLauncherForActivityResult
        val folderName = runCatching { DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':').ifBlank { "Selected folder" } }
            .getOrDefault("Selected folder")
        coroutineScope.launch {
            folderRepository.addFolder(folderName, uri.toString())
            if (showOnboarding) {
                onOnboardingComplete()
                navController.navigate(Screen.ChatTab.route) {
                    popUpTo(Screen.Onboarding.route) { inclusive = true }
                    launchSingleTop = true
                }
            }
        }
    }
    val folderPickerIntent = remember {
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
    }
    // Export (B4/B5): the document ids wait here while the user picks a destination folder. Saved
    // across recreation so a rotation while the picker is open does not drop the export.
    var pendingExportIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val exportFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        val documentIds = pendingExportIds
        pendingExportIds = emptyList()
        if (treeUri == null || documentIds.isEmpty()) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val outcome = exportSearchDocuments(context, documentPreviewRepository, treeUri, documentIds)
            Toast.makeText(
                context,
                when {
                    outcome.exported == 0 -> "None of the selected originals could be exported."
                    outcome.exported == outcome.requested -> "Exported ${outcome.exported} to the chosen folder."
                    else -> "Exported ${outcome.exported} of ${outcome.requested}. The others are not available."
                },
                Toast.LENGTH_LONG
            ).show()
            if (outcome.exported > 0) searchViewModel.exitSelectionMode()
        }
    }
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val isTopLevelDestination = currentRoute in BottomTab.entries.map { it.route }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(colors.base)
            .statusBarsPadding()
            .navigationBarsPadding(),
        containerColor = colors.base,
        bottomBar = {
            if (isTopLevelDestination) {
                Column {
                    HorizontalDivider(color = colors.border, thickness = 1.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .background(colors.base),
                        horizontalArrangement = Arrangement.SpaceAround,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BottomTab.entries.forEach { tab ->
                            val isSelected = currentRoute == tab.route
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .selectable(selected = isSelected, role = Role.Tab) {
                                        if (currentRoute != tab.route) {
                                            navController.navigate(tab.route) {
                                                popUpTo(Screen.ChatTab.route) {
                                                    saveState = true
                                                }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        }
                                    }
                                    .padding(vertical = spacing.xs),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label,
                                    tint = if (isSelected) colors.accent else colors.textTertiary,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.height(spacing.xxs))
                                Text(
                                    text = tab.label,
                                    style = typography.label.copy(
                                        fontSize = typography.timestamp.fontSize,
                                        color = if (isSelected) colors.accent else colors.textTertiary
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = if (showOnboarding) Screen.Onboarding.route else Screen.ChatTab.route,
            modifier = Modifier.padding(innerPadding)
        ) {
            // Tab 1: Chat (Default Landing)
            composable(Screen.ChatTab.route) {
                val showBackgroundHint = backgroundAnswerHint?.visible?.collectAsState()?.value == true
                ChatScreen(
                    backgroundHintMessage = if (showBackgroundHint) {
                        app.m0.answering.BackgroundAnswerHint.MESSAGE
                    } else {
                        null
                    },
                    onOpenBackgroundSettings = {
                        backgroundAnswerHint?.let { hint ->
                            runCatching { context.startActivity(hint.settingsIntent()) }
                        }
                    },
                    onDismissBackgroundHint = { backgroundAnswerHint?.dismiss() },
                    viewModel = chatViewModel,
                    onNavigateToHistory = { navController.navigate(Screen.ChatHistory.route) },
                    onNavigateToPreview = { source, sourceQuery ->
                        navController.navigate(
                            Screen.Preview.createRoute(
                                documentId = source.documentId,
                                page = source.pageNumber ?: 1,
                                query = sourceQuery,
                                qrBoundsJson = source.qrBoundsJson
                            )
                        )
                    },
                    onImportFiles = { uris ->
                        coroutineScope.launch {
                            folderRepository.importFiles(uris.map(Uri::toString))
                        }
                    }
                )
            }

            // Tab 2: Memory
            composable(Screen.MemoryTab.route) {
                // The "Reading 220 of 500" banner follows the same import status as screen X4.
                LaunchedEffect(memoryViewModel, folderRepository) {
                    memoryViewModel.trackImportStatus(folderRepository.getImportStatus())
                }
                MemoryHomeScreen(
                    viewModel = memoryViewModel,
                    onNavigateToDetail = { memoryId ->
                        navController.navigate(Screen.MemoryDetail.createRoute(memoryId))
                    },
                    onNavigateToCategoryView = { category ->
                        navController.navigate(Screen.CategoryView.createRoute(category.name))
                    },
                    onNavigateToFolders = { navController.navigate(Screen.Folders.route) },
                    onNavigateToSettings = { navController.navigate(Screen.Settings.route) }
                )
            }

            // Tab 3: Search
            composable(Screen.SearchTab.route) {
                SearchScreen(
                    viewModel = searchViewModel,
                    onNavigateToPreview = { docId, page, sourceQuery ->
                        navController.navigate(Screen.Preview.createRoute(docId, page, sourceQuery))
                    },
                    onNavigateToFolders = { navController.navigate(Screen.Folders.route) },
                    onShareDocuments = { items ->
                        coroutineScope.launch {
                            shareSearchDocuments(context, documentPreviewRepository, items)
                        }
                    },
                    onExportDocuments = { items ->
                        pendingExportIds = items.map(SearchResultItem::documentId)
                        exportFolderPicker.launch(null)
                    }
                )
            }

            // Chat History Screen C2
            composable(Screen.ChatHistory.route) {
                ChatHistoryScreen(
                    viewModel = chatViewModel,
                    onBack = { navController.popBackStack() }
                )
            }

            // Memory Detail Screen M2
            composable(Screen.MemoryDetail.route) { backStackEntry ->
                val memoryId = backStackEntry.arguments?.getString("memoryId") ?: ""
                MemoryDetailScreen(
                    memoryId = memoryId,
                    viewModel = memoryViewModel,
                    onBack = { navController.popBackStack() },
                    onNavigateToPreview = { docId, page ->
                        navController.navigate(Screen.Preview.createRoute(docId, page))
                    },
                    // Same hop as tapping the Chat tab, so the chat screen is not stacked twice.
                    onOpenChat = { sessionId, messageId ->
                        chatViewModel.openSession(sessionId, messageId)
                        navController.navigate(Screen.ChatTab.route) {
                            popUpTo(Screen.ChatTab.route) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }

            // Category View Screen M3
            composable(Screen.CategoryView.route) { backStackEntry ->
                val categoryName = backStackEntry.arguments?.getString("categoryName") ?: ""
                val category = Category.entries.find { it.name == categoryName } ?: Category.Business
                CategoryViewScreen(
                    category = category,
                    viewModel = memoryViewModel,
                    onBack = { navController.popBackStack() },
                    onNavigateToDetail = { memoryId ->
                        navController.navigate(Screen.MemoryDetail.createRoute(memoryId))
                    }
                )
            }

            // In-app Preview Screen P1
            composable(Screen.Preview.route) { backStackEntry ->
                val docId = backStackEntry.arguments?.getString("documentId") ?: ""
                val pageStr = backStackEntry.arguments?.getString("page") ?: "1"
                val query = backStackEntry.arguments?.getString("query") ?: ""
                val qrBoundsJson = backStackEntry.arguments?.getString("qrBounds")?.ifBlank { null }
                PreviewScreen(
                    documentId = docId,
                    initialPage = pageStr.toIntOrNull() ?: 1,
                    highlightQuery = query,
                    qrBoundsJson = qrBoundsJson,
                    viewModel = previewViewModel,
                    onBack = { navController.popBackStack() }
                )
            }

            // Onboarding Screen X1
            composable(Screen.Onboarding.route) {
                OnboardingScreen(
                    onChooseFolders = { folderPicker.launch(folderPickerIntent) },
                    onSkip = {
                        onOnboardingComplete()
                        navController.navigate(Screen.ChatTab.route) {
                            popUpTo(Screen.Onboarding.route) { inclusive = true }
                        }
                    }
                )
            }

            // Folders Screen X2
            composable(Screen.Folders.route) {
                FoldersScreen(
                    folderRepository = folderRepository,
                    onBack = { navController.popBackStack() },
                    onNavigateToImportStatus = {
                        coroutineScope.launch { folderRepository.triggerRescan() }
                        navController.navigate(Screen.ImportStatus.route)
                    },
                    onChooseFolder = { folderPicker.launch(folderPickerIntent) },
                    onToggleFolder = { folderId ->
                        coroutineScope.launch { folderRepository.toggleFolderSelection(folderId) }
                    }
                )
            }

            // Settings Screen X3
            composable(Screen.Settings.route) {
                SettingsScreen(
                    billingManager = billingManager,
                    backupManager = backupManager,
                    identityManager = identityManager,
                    memoryPreferences = memoryPreferences,
                    onBack = { navController.popBackStack() },
                    onNavigateToFolders = { navController.navigate(Screen.Folders.route) },
                    onNavigateToImportStatus = {
                        coroutineScope.launch { folderRepository.triggerRescan() }
                        navController.navigate(Screen.ImportStatus.route)
                    },
                    onNavigateToModels = { navController.navigate(Screen.Models.route) },
                    onLaunchPurchase = onLaunchPurchase,
                    onDeleteEverything = localDataResetter::deleteEverything,
                    onLocalDataResetComplete = onLocalDataResetComplete
                )
            }

            composable(Screen.Models.route) {
                ModelManagerScreen(
                    modelManager = localModelManager,
                    adaptiveRuntime = adaptiveRuntime,
                    onBack = { navController.popBackStack() }
                )
            }

            // Import Status Screen X4
            composable(Screen.ImportStatus.route) {
                ImportStatusScreen(
                    folderRepository = folderRepository,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}

/**
 * Shares only originals whose canonical local document record resolves to a persisted content
 * URI. Typed memories and inaccessible/missing originals are deliberately excluded rather than
 * exporting indexed content without an explicit export feature.
 */
private suspend fun shareSearchDocuments(
    context: Context,
    documentPreviewRepository: DocumentPreviewRepository,
    searchItems: List<SearchResultItem>
) {
    val shareable = searchItems.mapNotNull { item ->
        documentPreviewRepository.getDocument(item.documentId)
            ?.takeIf { document -> !document.isInternalText }
            ?.let { document ->
                Uri.parse(document.uri)
                    .takeIf { uri -> uri.scheme == "content" }
                    ?.let { uri -> ShareableOriginal(uri, document.mimeType) }
            }
    }
    val unavailableCount = searchItems.size - shareable.size
    if (shareable.isEmpty()) {
        Toast.makeText(
            context,
            "None of the selected originals are available to share.",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    val shareIntent = Intent(
        if (shareable.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE
    ).apply {
        type = shareable.map(ShareableOriginal::mimeType).distinct().singleOrNull() ?: "*/*"
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (shareable.size == 1) {
            putExtra(Intent.EXTRA_STREAM, shareable.single().uri)
        } else {
            putParcelableArrayListExtra(
                Intent.EXTRA_STREAM,
                ArrayList(shareable.map(ShareableOriginal::uri))
            )
        }
    }
    try {
        context.startActivity(Intent.createChooser(shareIntent, "Share original document"))
        if (unavailableCount > 0) {
            Toast.makeText(
                context,
                "$unavailableCount selected original(s) could not be shared.",
                Toast.LENGTH_LONG
            ).show()
        }
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No app is available to share this original.", Toast.LENGTH_LONG).show()
    }
}

private data class ShareableOriginal(val uri: Uri, val mimeType: String)

private data class ExportOutcome(val requested: Int, val exported: Int)

/**
 * Saves copies of the original files into [treeUri], a folder the user just picked with the system
 * folder picker (a scoped grant, so no storage permission and no network). Typed notes have no
 * original file and are skipped, as in sharing. A copy that fails half way is deleted again so the
 * chosen folder never holds a truncated file. Runs off the main thread; the caller shows the result.
 */
private suspend fun exportSearchDocuments(
    context: Context,
    documentPreviewRepository: DocumentPreviewRepository,
    treeUri: Uri,
    documentIds: List<String>
): ExportOutcome = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val folder = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
    var exported = 0
    for (documentId in documentIds.distinct()) {
        val document = documentPreviewRepository.getDocument(documentId)?.takeIf { !it.isInternalText } ?: continue
        val source = Uri.parse(document.uri).takeIf { it.scheme == "content" } ?: continue
        val copied = runCatching {
            val target = DocumentsContract.createDocument(resolver, folder, document.mimeType, document.displayName)
                ?: error("The chosen folder refused a new file")
            try {
                val input = resolver.openInputStream(source) ?: error("The original could not be opened")
                input.use { from ->
                    val output = resolver.openOutputStream(target) ?: error("The new file could not be opened")
                    output.use { to -> from.copyTo(to) }
                }
            } catch (failure: Throwable) {
                runCatching { DocumentsContract.deleteDocument(resolver, target) }
                throw failure
            }
        }.isSuccess
        if (copied) exported++
    }
    ExportOutcome(requested = documentIds.distinct().size, exported = exported)
}
