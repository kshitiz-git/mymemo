package app.m0.feature.chat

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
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
import androidx.compose.ui.unit.dp
import app.m0.core.design.component.DeleteChatDialog
import app.m0.core.design.component.EmptyState
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.ChatHistoryGroup
import app.m0.core.domain.model.ChatSession

@Composable
fun ChatHistoryScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    val sessions by viewModel.sessions.collectAsState()
    var sessionToDelete by remember { mutableStateOf<ChatSession?>(null) }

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
                text = "Chat history",
                style = typography.cardTitle
            )
        }

        if (sessions.isEmpty()) {
            EmptyState(
                message = "No conversations yet.",
                modifier = Modifier.fillMaxSize()
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = spacing.screenPadding, vertical = spacing.s),
                verticalArrangement = Arrangement.spacedBy(spacing.m)
            ) {
                ChatHistoryGroup.entries.forEach { group ->
                    val groupSessions = sessions.filter { it.group == group }
                    if (groupSessions.isNotEmpty()) {
                        item {
                            Text(
                                text = group.title.uppercase(),
                                style = typography.sectionHeader,
                                modifier = Modifier.padding(top = spacing.s, bottom = spacing.xs)
                            )
                        }

                        items(groupSessions, key = { it.id }) { session ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(shapes.card)
                                    .background(colors.surface)
                                    .border(1.dp, colors.border, shapes.card)
                                    .clickable {
                                        viewModel.selectSession(session.id)
                                        onBack()
                                    }
                                    .padding(spacing.m),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = session.title,
                                        style = typography.cardTitle
                                    )
                                    Spacer(modifier = Modifier.height(spacing.xxs))
                                    Text(
                                        text = session.snippet,
                                        style = typography.label.copy(color = colors.textSecondary),
                                        maxLines = 1
                                    )
                                    Spacer(modifier = Modifier.height(spacing.xs))
                                    Text(
                                        text = session.timestampFormatted,
                                        style = typography.timestamp
                                    )
                                }

                                IconButton(
                                    onClick = { sessionToDelete = session },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = "Delete chat",
                                        tint = colors.textTertiary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    sessionToDelete?.let { session ->
        DeleteChatDialog(
            preservedMemoryCount = session.memoryCountPreserved,
            onConfirm = { deletePreservedMemories ->
                viewModel.deleteSession(session.id, deletePreservedMemories)
                sessionToDelete = null
            },
            onDismiss = { sessionToDelete = null }
        )
    }
}
