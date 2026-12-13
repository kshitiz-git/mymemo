package app.m0.feature.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SearchResultItem

/**
 * The idle state's recent grid (SCREEN_INVENTORY 6.2): the newest documents, [columns] to a row.
 * A tile opens its document like a result row does, and a long press starts selection.
 */
@Composable
internal fun RecentDocumentGrid(
    rows: List<List<SearchResultItem>>,
    columns: Int,
    isSelectionMode: Boolean,
    onClick: (SearchResultItem) -> Unit,
    onLongClick: (SearchResultItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val spacing = M0ThemeTokens.spacing
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.s)
    ) {
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.s)
            ) {
                row.forEach { item ->
                    RecentDocumentTile(
                        item = item,
                        isSelectionMode = isSelectionMode,
                        onClick = { onClick(item) },
                        onLongClick = { onLongClick(item) },
                        modifier = Modifier.weight(1f)
                    )
                }
                // A short last row keeps its tiles the width of the rows above it.
                repeat(columns - row.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentDocumentTile(
    item: SearchResultItem,
    isSelectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Column(
        modifier = modifier
            .heightIn(min = 96.dp)
            .clip(shapes.card)
            .background(if (item.isSelected) colors.surfaceHi else colors.surface)
            .border(1.dp, if (item.isSelected) colors.accent else colors.border, shapes.card)
            .combinedClickable(
                onClickLabel = if (isSelectionMode) "Toggle selection" else "Open",
                onClick = onClick,
                onLongClickLabel = "Select",
                onLongClick = onLongClick,
                role = Role.Button
            )
            .semantics(mergeDescendants = true) {
                contentDescription = "${item.filename}, ${item.category.displayName}, ${item.fileType.displayName}"
                if (isSelectionMode) selected = item.isSelected
            }
            .padding(spacing.s),
        verticalArrangement = Arrangement.spacedBy(spacing.xxs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (item.fileType == FileType.PDF) Icons.Outlined.Description else Icons.Outlined.Image,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(24.dp)
            )
            // Selection is shown by a mark as well as the border colour.
            if (isSelectionMode && item.isSelected) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Text(
            text = item.filename,
            style = typography.cardTitle.copy(fontSize = typography.body.fontSize),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacing.xxs)
        )
        Text(
            text = item.category.displayName,
            style = typography.label.copy(color = colors.textSecondary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
