package app.m0.feature.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.m0.core.design.component.EmptyState
import app.m0.core.design.component.MemoryCard
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.Category

@Composable
fun CategoryViewScreen(
    category: Category,
    viewModel: MemoryViewModel,
    onBack: () -> Unit,
    onNavigateToDetail: (memoryId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing

    val memories by viewModel.allMemories.collectAsState()
    val categoryMemories = memories.filter { it.category == category }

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
            Text(
                text = category.displayName,
                style = typography.cardTitle
            )
        }

        if (categoryMemories.isEmpty()) {
            EmptyState(
                message = "No documents found in ${category.displayName}.",
                modifier = Modifier.fillMaxSize()
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    horizontal = spacing.screenPadding,
                    vertical = spacing.s
                ),
                verticalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                items(categoryMemories, key = { it.id }) { memory ->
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
