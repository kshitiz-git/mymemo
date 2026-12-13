package app.m0.feature.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.m0.core.design.component.BulkActionsBottomSheet
import app.m0.core.design.component.DeleteDocumentDialog
import app.m0.core.design.component.EmptyState
import app.m0.core.design.component.FilterChipRow
import app.m0.core.design.component.ResultActionsBottomSheet
import app.m0.core.design.component.ResultRow
import app.m0.core.design.component.SearchField
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SearchResultItem

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onNavigateToPreview: (documentId: String, page: Int, sourceQuery: String) -> Unit,
    onNavigateToFolders: () -> Unit,
    onShareDocuments: (List<SearchResultItem>) -> Unit,
    onExportDocuments: (List<SearchResultItem>) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    val query by viewModel.query.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val selectedFileType by viewModel.selectedFileType.collectAsState()
    val isSelectionMode by viewModel.isSelectionMode.collectAsState()
    val selectedIds by viewModel.selectedIds.collectAsState()
    val results by viewModel.searchResults.collectAsState()
    val recentSearches by viewModel.recentSearches.collectAsState()
    val latencyMs by viewModel.latencyMs.collectAsState()
    val hasLoaded by viewModel.hasLoaded.collectAsState()
    val pendingDelete by viewModel.pendingDelete.collectAsState()

    // B4 (one item selected) and B5 (several) are both opened from the "Actions" button.
    var showActionsSheet by remember { mutableStateOf(false) }

    val selectedItems = results.filter { it.id in selectedIds }
    val isIdle = query.isEmpty() && selectedCategory == null && selectedFileType == null
    val listBottomPadding = if (isSelectionMode && selectedIds.isNotEmpty()) 88.dp else spacing.s

    val enterOrToggleSelection: (SearchResultItem) -> Unit = { item ->
        if (isSelectionMode) viewModel.toggleItemSelection(item.id) else viewModel.enterSelectionMode(item.id)
    }
    val openOrToggle: (SearchResultItem) -> Unit = { item ->
        if (isSelectionMode) {
            viewModel.toggleItemSelection(item.id)
        } else {
            viewModel.onResultOpened()
            onNavigateToPreview(item.documentId, item.pageNumber ?: 1, query)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.base)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar / Selection Mode Top Bar
            if (isSelectionMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.screenPadding, vertical = spacing.s),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${selectedIds.size} selected",
                        style = typography.cardTitle
                    )
                    IconButton(onClick = { viewModel.exitSelectionMode() }) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Exit selection mode",
                            tint = colors.textPrimary
                        )
                    }
                }
            } else {
                // Standard Search Field
                Box(modifier = Modifier.padding(horizontal = spacing.screenPadding, vertical = spacing.s)) {
                    SearchField(
                        query = query,
                        onQueryChange = { viewModel.onQueryChange(it) },
                        onClear = { viewModel.clearQuery() },
                        onSearch = { viewModel.onSearchSubmit() }
                    )
                }
            }

            // Filter Chips Row
            Box(modifier = Modifier.padding(horizontal = spacing.screenPadding, vertical = spacing.xs)) {
                FilterChipRow(
                    categories = Category.entries,
                    selectedCategory = selectedCategory,
                    onCategorySelect = { viewModel.onCategorySelect(it) },
                    fileTypes = FileType.entries,
                    selectedFileType = selectedFileType,
                    onFileTypeSelect = { viewModel.onFileTypeSelect(it) }
                )
            }

            // Search Content / Results
            if (isIdle && results.isEmpty() && hasLoaded) {
                // Empty library: nothing to search yet, so the only useful next step is adding folders.
                EmptyState(
                    message = "MyMemo doesn't know anything yet.",
                    actionLabel = "Choose folders",
                    onActionClick = onNavigateToFolders,
                    modifier = Modifier.padding(top = spacing.xl)
                )
            } else if (isIdle) {
                // Idle State: Recent Searches + Library Summary
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = spacing.screenPadding,
                        end = spacing.screenPadding,
                        top = spacing.s,
                        bottom = listBottomPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(spacing.m)
                ) {
                    if (recentSearches.isNotEmpty()) {
                        item {
                            Text(
                                text = "RECENT SEARCHES",
                                style = typography.sectionHeader,
                                modifier = Modifier.semantics { heading() }
                            )
                        }

                        items(recentSearches) { recent ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .clip(shapes.smallButton)
                                    .clickable { viewModel.onRecentSearchSelected(recent) }
                                    .padding(vertical = spacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(spacing.s)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.History,
                                    contentDescription = null,
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = recent,
                                    style = typography.body.copy(color = colors.textSecondary)
                                )
                            }
                        }
                    }

                    if (hasLoaded) {
                        // The idle list is the whole library, newest first: its size is the live item
                        // count and its head is the recent grid. The grid replaces the long flat
                        // list; every document is still reachable through the chips and the search field.
                        item {
                            val itemCount = formatItemCount(results.size)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = spacing.s)
                                    .semantics(mergeDescendants = true) {
                                        heading()
                                        contentDescription = "Recently added, $itemCount"
                                    },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "RECENTLY ADDED",
                                    style = typography.sectionHeader
                                )
                                Text(
                                    text = itemCount,
                                    style = typography.sectionHeader
                                )
                            }
                        }

                        item {
                            RecentDocumentGrid(
                                rows = remember(results) { recentGridRows(results) },
                                columns = RECENT_GRID_COLUMNS,
                                isSelectionMode = isSelectionMode,
                                onClick = openOrToggle,
                                onLongClick = enterOrToggleSelection
                            )
                        }
                    }
                }
            } else if (results.isEmpty()) {
                // No Results State (Shows active filters honestly)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(spacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = if (query.isNotEmpty()) "Nothing matches \"$query\"." else "No documents found.",
                        style = typography.cardTitle
                    )

                    val activeFilterNames = listOfNotNull(
                        selectedCategory?.displayName,
                        selectedFileType?.displayName
                    )

                    if (activeFilterNames.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(spacing.xs))
                        Text(
                            text = "Filters on: ${activeFilterNames.joinToString(", ")}",
                            style = typography.label.copy(color = colors.textSecondary)
                        )
                    }

                    Spacer(modifier = Modifier.height(spacing.l))
                    Button(
                        onClick = {
                            viewModel.clearFilters()
                            viewModel.clearQuery()
                        },
                        shape = shapes.primaryButton,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text("Clear filters", style = typography.button.copy(color = colors.onAccent))
                    }
                }
            } else {
                // Typing / Results State (no animation, instant results, measured latency badge),
                // grouped by category under sticky headers.
                val groups = remember(results) { groupByCategory(results) }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = spacing.screenPadding,
                        end = spacing.screenPadding,
                        top = spacing.s,
                        bottom = listBottomPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(spacing.s)
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${results.size} RESULTS",
                                style = typography.sectionHeader
                            )
                            // Wall-clock time of the repository query for this search, measured in
                            // SearchViewModel (not a fixed or simulated value).
                            Text(
                                text = "$latencyMs ms",
                                style = typography.timestamp
                            )
                        }
                    }

                    groups.forEach { group ->
                        stickyHeader(key = "group_${group.category.name}") {
                            Text(
                                text = "${group.category.displayName.uppercase()} · ${group.items.size}",
                                style = typography.sectionHeader,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.base)
                                    .padding(vertical = spacing.xs)
                            )
                        }

                        items(group.items, key = { it.id }) { item ->
                            ResultRow(
                                item = item,
                                isSelectionMode = isSelectionMode,
                                onClick = { openOrToggle(item) },
                                onLongClick = { enterOrToggleSelection(item) },
                                onCheckedChange = { openOrToggle(item) }
                            )
                        }
                    }
                }
            }
        }

        // Selection: the Actions button sits at the bottom; B4 (one item) or B5 (several) opens from it.
        if (isSelectionMode && selectedIds.isNotEmpty()) {
            Button(
                onClick = { showActionsSheet = true },
                shape = shapes.primaryButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                ),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(spacing.screenPadding)
                    .heightIn(min = spacing.minTouchTarget)
            ) {
                Text(
                    text = "Actions for ${formatItemCount(selectedIds.size)}",
                    style = typography.button.copy(color = colors.onAccent)
                )
            }
        }
    }

    if (showActionsSheet) {
        val single = selectedItems.singleOrNull()
        if (single != null) {
            ResultActionsBottomSheet(
                documentName = single.filename,
                onDismiss = { showActionsSheet = false },
                onOpen = {
                    viewModel.exitSelectionMode()
                    viewModel.onResultOpened()
                    onNavigateToPreview(single.documentId, single.pageNumber ?: 1, query)
                },
                onShare = {
                    onShareDocuments(listOf(single))
                    viewModel.exitSelectionMode()
                },
                onExport = { onExportDocuments(listOf(single)) },
                onDelete = { viewModel.requestDelete(listOf(single)) }
            )
        } else {
            BulkActionsBottomSheet(
                selectedCount = selectedIds.size,
                onDismiss = { showActionsSheet = false },
                onShareAll = {
                    onShareDocuments(selectedItems)
                    viewModel.exitSelectionMode()
                },
                onExportAll = { onExportDocuments(selectedItems) },
                onDeleteAll = { viewModel.requestDelete(selectedItems) }
            )
        }
    }

    // D1: every document delete, single or bulk, is confirmed here with what goes along with it.
    pendingDelete?.let { pending ->
        DeleteDocumentDialog(
            documentName = pending.label,
            documentCount = pending.documentIds.size,
            impact = pending.impact,
            onConfirm = { viewModel.confirmDelete() },
            onDismiss = { viewModel.cancelDelete() }
        )
    }
}
