package app.m0.core.design.component

import android.widget.Toast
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
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.AnswerPayload
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SourceProvenance

/** A grounded answer lists at most this many sources, so the card stays short. */
private const val MAX_VISIBLE_SOURCES = 6

@Composable
fun AnswerCard(
    payload: AnswerPayload,
    modifier: Modifier = Modifier,
    onSourceClick: (SourceProvenance) -> Unit = {},
    onOpenValueHistory: () -> Unit = {},
    onAddEntityClick: (String) -> Unit = {},
    /** Shown on an error card. Null hides the button. */
    onRetry: (() -> Unit)? = null,
    /** Shown on the "saved to memory" card. Null hides the button. */
    onEditMemory: (() -> Unit)? = null,
    onUndoMemory: (() -> Unit)? = null
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val shapes = M0ThemeTokens.shapes
    val spacing = M0ThemeTokens.spacing
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    when (payload) {
        is AnswerPayload.Found -> {
            val announcement = "${payload.entityLabel}, ${payload.value}, from ${payload.source.filename}" +
                if (payload.source.pageNumber != null) ", page ${payload.source.pageNumber}" else ""

            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, colors.border, shapes.card)
                    .padding(spacing.m)
                    .semantics(mergeDescendants = true) {
                        contentDescription = announcement
                    }
            ) {
                // Header: Status Dot + Label
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (payload.isConfirmed) colors.confirmed else colors.uncertain)
                    )
                    Text(
                        text = payload.entityLabel.uppercase(),
                        style = typography.sectionHeader
                    )
                }

                Spacer(modifier = Modifier.height(spacing.xs))

                // Large Monospace Value Row (Full-row clickable copy target)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = spacing.minTouchTarget)
                        .clip(shapes.smallButton)
                        .clickable {
                            clipboardManager.setText(AnnotatedString(payload.value))
                            Toast.makeText(context, "Copied ${payload.value}", Toast.LENGTH_SHORT).show()
                        }
                        .padding(vertical = spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = payload.value,
                        style = typography.value,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Copy value",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.height(spacing.xs))
                HorizontalDivider(color = colors.border, thickness = 1.dp)
                Spacer(modifier = Modifier.height(spacing.xs))

                // Source Row
                SourceRow(
                    source = payload.source,
                    onClick = { onSourceClick(payload.source) }
                )
            }
        }

        is AnswerPayload.Ambiguous -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, colors.border, shapes.card)
                    .padding(spacing.m)
            ) {
                // Header: Amber dot + Label + 2 values chip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(colors.uncertain)
                        )
                        Text(
                            text = payload.entityLabel.uppercase(),
                            style = typography.sectionHeader
                        )
                    }

                    // "2 values" chip affordance
                    Box(
                        modifier = Modifier
                            .clip(shapes.chip)
                            .background(colors.surfaceHi)
                            .border(1.dp, colors.borderHi, shapes.chip)
                            .clickable { onOpenValueHistory() }
                            .padding(horizontal = spacing.xs, vertical = spacing.xxs)
                    ) {
                        Text(
                            text = "${payload.totalValuesCount} values",
                            style = typography.chip.copy(color = colors.uncertain)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(spacing.xs))

                // Primary Value Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = spacing.minTouchTarget)
                        .clip(shapes.smallButton)
                        .clickable {
                            clipboardManager.setText(AnnotatedString(payload.primaryValue))
                            Toast.makeText(context, "Copied ${payload.primaryValue}", Toast.LENGTH_SHORT).show()
                        }
                        .padding(vertical = spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = payload.primaryValue,
                        style = typography.value,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Copy value",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.height(spacing.xs))
                HorizontalDivider(color = colors.border, thickness = 1.dp)
                Spacer(modifier = Modifier.height(spacing.xs))

                // Source Row
                SourceRow(
                    source = payload.source,
                    onClick = { onSourceClick(payload.source) }
                )
            }
        }

        is AnswerPayload.NotFound -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, colors.uncertain, shapes.card)
                    .padding(spacing.m)
            ) {
                Text(
                    text = "I've never been given this.",
                    style = typography.cardTitle
                )
                Spacer(modifier = Modifier.height(spacing.xxs))
                Text(
                    text = "No document on your phone contains a ${payload.suggestedEntityName.lowercase()}.",
                    style = typography.body.copy(color = colors.textSecondary)
                )
                Spacer(modifier = Modifier.height(spacing.m))
                Button(
                    onClick = { onAddEntityClick(payload.suggestedEntityName) },
                    shape = shapes.primaryButton,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent
                    ),
                    modifier = Modifier
                        .heightIn(min = spacing.minTouchTarget)
                ) {
                    Text(
                        text = "Add ${payload.suggestedEntityName}",
                        style = typography.button.copy(color = colors.onAccent)
                    )
                }
            }
        }

        is AnswerPayload.SavedMemory -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, if (payload.isUndone) colors.borderHi else colors.border, shapes.card)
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
                            .background(if (payload.isUndone) colors.textTertiary else colors.confirmed)
                    )
                    Text(
                        text = if (payload.isUndone) "MEMORY REMOVED" else "SAVED TO MEMORY",
                        style = typography.sectionHeader.copy(
                            color = if (payload.isUndone) colors.textTertiary else colors.confirmed
                        )
                    )
                }
                Spacer(modifier = Modifier.height(spacing.xs))
                Text(
                    text = payload.title,
                    style = typography.cardTitle.copy(
                        color = if (payload.isUndone) colors.textSecondary else colors.textPrimary
                    )
                )
                if (payload.snippet.isNotBlank() && payload.snippet != payload.title && !payload.isUndone) {
                    Spacer(modifier = Modifier.height(spacing.xxs))
                    Text(
                        text = payload.snippet,
                        style = typography.body.copy(color = colors.textSecondary)
                    )
                }
                Spacer(modifier = Modifier.height(spacing.s))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(spacing.m)
                ) {
                    Text(
                        text = if (payload.isUndone) "[Removed]" else "[${payload.category.displayName}]",
                        style = typography.chip.copy(color = colors.textSecondary)
                    )
                }
                if (!payload.isUndone && (onEditMemory != null || onUndoMemory != null)) {
                    Spacer(modifier = Modifier.height(spacing.xs))
                    Row(horizontalArrangement = Arrangement.spacedBy(spacing.s)) {
                        onEditMemory?.let { edit ->
                            TextButton(onClick = edit) {
                                Text(text = "Edit", style = typography.button.copy(color = colors.textPrimary))
                            }
                        }
                        onUndoMemory?.let { undo ->
                            TextButton(onClick = undo) {
                                Text(text = "Undo", style = typography.button.copy(color = colors.textSecondary))
                            }
                        }
                    }
                }
            }
        }

        is AnswerPayload.Error -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, colors.destructive, shapes.card)
                    .padding(spacing.m)
            ) {
                Text(
                    text = payload.errorMessage,
                    style = typography.cardTitle.copy(color = colors.textPrimary)
                )
                onRetry?.let { retry ->
                    Spacer(modifier = Modifier.height(spacing.s))
                    Button(
                        onClick = retry,
                        shape = shapes.primaryButton,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        ),
                        modifier = Modifier.heightIn(min = spacing.minTouchTarget)
                    ) {
                        Text(text = "Retry", style = typography.button.copy(color = colors.onAccent))
                    }
                }
            }
        }

        AnswerPayload.VagueThinking -> {
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, colors.border, shapes.card)
                    .padding(spacing.m),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs)
            ) {
                ThinkingDots()
                Text(
                    text = "Thinking…",
                    style = typography.body.copy(color = colors.textSecondary)
                )
            }
        }

        is AnswerPayload.Conversation -> {
            Row(
                modifier = modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start
            ) {
                Box(
                    modifier = Modifier
                        .clip(shapes.card)
                        .background(colors.surface)
                        .border(1.dp, colors.border, shapes.card)
                        .padding(horizontal = spacing.m, vertical = spacing.s)
                ) {
                    Text(
                        text = payload.message,
                        style = typography.body.copy(color = colors.textPrimary)
                    )
                }
            }
        }

        is AnswerPayload.Grounded -> {
            val visibleSources = payload.sources.take(MAX_VISIBLE_SOURCES)
            val headerLabel = if (payload.foundInFiles) "ANSWER FROM YOUR FILES" else "NOT IN YOUR FILES"
            val sourcesLabel = if (payload.foundInFiles) "Sources" else "Closest passages"
            val pendingLine = if (payload.pendingFileCount == 1) {
                "1 file is still being read — the answer may be incomplete."
            } else {
                "${payload.pendingFileCount} files are still being read — the answer may be incomplete."
            }

            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shapes.card)
                    .background(colors.surface)
                    .border(1.dp, colors.border, shapes.card)
                    .padding(spacing.m)
            ) {
                // Header: Status Dot + Label. The dot is amber because the local model wrote the
                // answer and nothing confirmed it.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(colors.uncertain)
                            .semantics { contentDescription = "Written by the on-device model, not confirmed" }
                    )
                    Text(
                        text = headerLabel,
                        style = typography.sectionHeader
                    )
                }

                Spacer(modifier = Modifier.height(spacing.xs))

                // Answer text (Full-row clickable copy target)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = spacing.minTouchTarget)
                        .clip(shapes.smallButton)
                        .clickable {
                            clipboardManager.setText(AnnotatedString(payload.answer))
                            Toast.makeText(context, "Copied answer", Toast.LENGTH_SHORT).show()
                        }
                        .padding(vertical = spacing.xs),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    Text(
                        text = payload.answer,
                        style = typography.body.copy(color = colors.textPrimary),
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Copy answer",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                if (payload.pendingFileCount > 0) {
                    Spacer(modifier = Modifier.height(spacing.xxs))
                    Text(
                        text = pendingLine,
                        style = typography.label.copy(color = colors.textSecondary)
                    )
                }

                if (visibleSources.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(spacing.xs))
                    HorizontalDivider(color = colors.border, thickness = 1.dp)
                    Spacer(modifier = Modifier.height(spacing.xs))

                    Text(
                        text = sourcesLabel,
                        style = typography.chip.copy(color = colors.textSecondary)
                    )

                    // One row per source. The number matches the [n] citation in the answer.
                    visibleSources.forEachIndexed { index, source ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = spacing.minTouchTarget)
                                    .width(28.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = "[${index + 1}]",
                                    style = typography.chip.copy(color = colors.textSecondary)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                SourceRow(
                                    source = source,
                                    onClick = { onSourceClick(source) }
                                )
                                if (source.contentSnippet.isNotBlank()) {
                                    Text(
                                        text = source.contentSnippet,
                                        style = typography.label.copy(color = colors.textSecondary),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        // No rounded clip here: with no top padding, a 12 dp corner
                                        // cuts the first letter of the snippet.
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onSourceClick(source) }
                                            .padding(bottom = spacing.xs)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SourceRow(
    source: SourceProvenance,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {}
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = spacing.minTouchTarget)
            .clip(shapes.smallButton)
            .clickable(onClick = onClick)
            .padding(vertical = spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = if (source.fileType == FileType.PDF) Icons.Outlined.Description else Icons.Outlined.Image,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(16.dp)
            )
            Column {
                val pageDetail = if (source.pageNumber != null) " · page ${source.pageNumber}" else ""
                Text(
                    text = "${source.filename}$pageDetail",
                    style = typography.label.copy(color = colors.textPrimary)
                )
                if (source.addedDateFormatted.isNotBlank()) {
                    Text(
                        text = "added ${source.addedDateFormatted}",
                        style = typography.timestamp
                    )
                }
            }
        }
        Icon(
            imageVector = Icons.Outlined.KeyboardArrowRight,
            contentDescription = "View source document",
            tint = colors.textTertiary,
            modifier = Modifier.size(18.dp)
        )
    }
}
