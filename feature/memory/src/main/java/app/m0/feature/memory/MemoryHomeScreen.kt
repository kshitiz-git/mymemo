package app.m0.feature.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Settings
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.m0.core.design.component.EmptyState
import app.m0.core.design.component.InlineIndexingBanner
import app.m0.core.design.component.MemoryCard
import app.m0.core.design.component.SearchField
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.MemoryItem

@Composable
fun MemoryHomeScreen(
    viewModel: MemoryViewModel,
    onNavigateToDetail: (memoryId: String) -> Unit,
    onNavigateToCategoryView: (category: Category) -> Unit,
    onNavigateToFolders: () -> Unit,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    val memories by viewModel.filteredMemories.collectAsState()
    val allMemories by viewModel.allMemories.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val indexingProgress by viewModel.indexingProgress.collectAsState()
    val query by viewModel.query.collectAsState()
    val isLoaded by viewModel.isLoaded.collectAsState()

    val pinnedMemories = memories.filter { it.isPinned }
    val recentMemories = memories.filter { !it.isPinned }
    var showForgetDialog by remember { mutableStateOf(false) }
    // "Forget a topic" is about what M0 learned of the user, so it only shows once such a memory exists.
    val hasTypedMemories = allMemories.any { it.memoryType != null }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.base)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenPadding, vertical = spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "Memory",
                    style = typography.screenTitle
                )
                Text(
                    text = "${allMemories.size} ${if (allMemories.size == 1) "thing" else "things"} I know",
                    style = typography.label.copy(color = colors.textSecondary)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                IconButton(onClick = onNavigateToFolders) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = "Manage folders",
                        tint = colors.textPrimary
                    )
                }
                IconButton(onClick = onNavigateToSettings) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "Settings",
                        tint = colors.textPrimary
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = spacing.screenPadding,
                vertical = spacing.s
            ),
            verticalArrangement = Arrangement.spacedBy(spacing.m)
        ) {
            // Search within memory
            item {
                SearchField(
                    query = query,
                    onQueryChange = { viewModel.onQueryChange(it) },
                    onClear = { viewModel.onQueryChange("") },
                    placeholderText = "Search memory"
                )
            }

            if (hasTypedMemories) {
                item {
                    Text(
                        text = "Forget a topic",
                        style = typography.label.copy(color = colors.accent),
                        modifier = Modifier
                            .heightIn(min = spacing.minTouchTarget)
                            .clickable(role = Role.Button) { showForgetDialog = true }
                            .wrapContentHeight(Alignment.CenterVertically)
                    )
                }
            }

            // Category Chips Row
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    Category.entries.forEach { category ->
                        val isSelected = selectedCategory == category
                        Box(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(shapes.chip)
                                .background(if (isSelected) colors.surfaceHi else colors.surface)
                                .border(1.dp, if (isSelected) colors.accent else colors.border, shapes.chip)
                                // selectable, not clickable: the filter state is exposed to
                                // TalkBack and UI tests instead of living only in the colours.
                                .selectable(selected = isSelected, role = Role.Checkbox) {
                                    if (isSelected) {
                                        viewModel.selectCategory(null)
                                    } else {
                                        viewModel.selectCategory(category)
                                    }
                                }
                                .padding(horizontal = spacing.s),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = category.displayName,
                                style = typography.chip.copy(
                                    color = if (isSelected) colors.accent else colors.textSecondary
                                )
                            )
                        }
                    }
                }
            }

            // Inline indexing banner if active; sits under the chips and never blocks the content
            indexingProgress?.let { (current, total) ->
                item {
                    InlineIndexingBanner(current = current, total = total)
                }
            }

            // M3 is reachable from the chosen category even when it has nothing (or little) in it.
            selectedCategory?.let { category ->
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = category.displayName.uppercase(),
                            style = typography.sectionHeader,
                            modifier = Modifier.padding(top = spacing.xs)
                        )
                        Text(
                            text = "See all",
                            style = typography.label.copy(color = colors.accent),
                            modifier = Modifier
                                .heightIn(min = spacing.minTouchTarget)
                                .clickable { onNavigateToCategoryView(category) }
                                .wrapContentHeight(Alignment.CenterVertically)
                        )
                    }
                }
            }

            if (memories.isEmpty() && allMemories.isNotEmpty()) {
                // The library has cards, so a filter or the search hid them all.
                item {
                    EmptyState(
                        message = emptyFilterMessage(query, selectedCategory),
                        actionLabel = if (query.isNotBlank() && selectedCategory != null) "Clear filters" else "Clear filter",
                        onActionClick = { viewModel.clearFilters() },
                        modifier = Modifier.padding(top = spacing.xl)
                    )
                }
            } else if (memories.isEmpty()) {
                if (isLoaded) {
                    item {
                        EmptyState(
                            message = "MyMemo doesn't know anything yet.",
                            actionLabel = "Choose folders",
                            onActionClick = onNavigateToFolders,
                            modifier = Modifier.padding(top = spacing.xl)
                        )
                    }
                }
            } else {
                // Pinned Section
                if (pinnedMemories.isNotEmpty() && selectedCategory == null) {
                    item {
                        Text(
                            text = "PINNED",
                            style = typography.sectionHeader,
                            modifier = Modifier
                                .padding(top = spacing.xs)
                                .semantics { heading() }
                        )
                    }

                    items(pinnedMemories, key = { it.id }) { memory ->
                        MemoryCard(
                            memory = memory,
                            onClick = { onNavigateToDetail(memory.id) },
                            onPinClick = { viewModel.togglePin(memory.id) }
                        )
                    }
                }

                // Everything else, grouped by kind: Explicit, About you, Preferences, Projects, Notes,
                // then imported documents. A chosen category has its own header above and shows every
                // match, pinned or not.
                val listToShow = if (selectedCategory != null) memories else recentMemories
                groupMemoriesByType(listToShow).forEach { group ->
                    item(key = "group_${group.title}") {
                        Text(
                            text = group.title.uppercase(),
                            style = typography.sectionHeader,
                            modifier = Modifier
                                .padding(top = spacing.xs)
                                .semantics { heading() }
                        )
                    }
                    items(group.memories, key = { it.id }) { memory ->
                        MemoryCard(
                            memory = memory,
                            onClick = { onNavigateToDetail(memory.id) },
                            onPinClick = { viewModel.togglePin(memory.id) }
                        )
                    }
                }
            }
        }
    }

    if (showForgetDialog) {
        ForgetTopicDialog(
            countMatches = viewModel::countMemoriesAbout,
            onForget = viewModel::forgetTopic,
            onDismiss = { showForgetDialog = false }
        )
    }
}

/** What the empty state says when the library has cards but the search and/or category hid them all. */
fun emptyFilterMessage(query: String, category: Category?): String {
    val trimmed = query.trim()
    return when {
        trimmed.isNotEmpty() && category != null -> "Nothing matches \"$trimmed\" in ${category.displayName}."
        trimmed.isNotEmpty() -> "Nothing matches \"$trimmed\"."
        category != null -> "Nothing in ${category.displayName} yet."
        else -> "Nothing to show."
    }
}
