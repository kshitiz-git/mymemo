package app.m0.core.design.component

import android.widget.Toast
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Note
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ConfirmationStatus
import app.m0.core.domain.model.ExtractedField
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.MemoryKind
import app.m0.core.domain.model.SearchResultItem
import kotlinx.coroutines.delay

@Composable
fun ValueRow(
    field: ExtractedField,
    modifier: Modifier = Modifier,
    onOpenHistory: () -> Unit = {}
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = spacing.minTouchTarget)
            .clip(shapes.smallButton)
            .clickable {
                clipboardManager.setText(AnnotatedString(field.value))
                Toast.makeText(context, "Copied ${field.value}", Toast.LENGTH_SHORT).show()
            }
            .padding(vertical = spacing.xs, horizontal = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        if (field.status == ConfirmationStatus.Confirmed) colors.confirmed else colors.uncertain
                    )
            )
            Column {
                Text(
                    text = field.label,
                    style = typography.label
                )
                Text(
                    text = field.value,
                    style = if (field.isMonospace) typography.valueInline else typography.body
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.xs)
        ) {
            if (field.isSuperseded) {
                Box(
                    modifier = Modifier
                        .clip(shapes.chip)
                        .background(colors.surfaceHi)
                        .border(1.dp, colors.borderHi, shapes.chip)
                        .clickable(onClick = onOpenHistory)
                        .padding(horizontal = spacing.xs, vertical = spacing.xxs)
                ) {
                    Text(
                        text = "previous",
                        style = typography.chip.copy(color = colors.uncertain)
                    )
                }
            }
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = "Copy ${field.label}",
                tint = colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun MemoryCard(
    memory: MemoryItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onPinClick: () -> Unit = {}
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.card)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.card)
            .clickable(onClick = onClick)
            .padding(spacing.m)
    ) {
        // Top bar of card: Category + Pin toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs)
            ) {
                Icon(
                    imageVector = when (memory.category) {
                        Category.QR -> Icons.Outlined.QrCode
                        Category.Notes -> Icons.Outlined.Note
                        else -> when (memory.fileType) {
                            FileType.PDF -> Icons.Outlined.Description
                            FileType.Image -> Icons.Outlined.Image
                            else -> Icons.Outlined.Description
                        }
                    },
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = memory.category.displayName.uppercase(),
                    style = typography.sectionHeader
                )
                if (memory.isLearned) {
                    // Saved by a rule from something the user said, not by a "remember" command.
                    Text(
                        text = "learned",
                        style = typography.chip.copy(color = colors.textTertiary)
                    )
                }
            }

            IconButton(
                onClick = onPinClick,
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = if (memory.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                    contentDescription = if (memory.isPinned) "Unpin memory" else "Pin memory",
                    tint = if (memory.isPinned) colors.accent else colors.textTertiary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(spacing.xs))

        Text(
            text = memory.title,
            style = typography.cardTitle
        )

        if (memory.subtitle.isNotBlank() && memory.subtitle != memory.title) {
            Spacer(modifier = Modifier.height(spacing.xxs))
            Text(
                text = memory.subtitle,
                style = if (memory.kind == MemoryKind.ExtractedEntityItem || memory.kind == MemoryKind.QRCodeItem)
                    typography.valueInline
                else typography.body.copy(color = colors.textSecondary)
            )
        }

        if (memory.extractedFields.isNotEmpty()) {
            Spacer(modifier = Modifier.height(spacing.xs))
            Text(
                text = "${memory.extractedFields.size} extracted details",
                style = typography.label.copy(color = colors.textSecondary)
            )
        }

        Spacer(modifier = Modifier.height(spacing.s))
        Text(
            text = memory.addedDateFormatted,
            style = typography.timestamp
        )
    }
}

/**
 * One search result. The row is the only clickable, so a long-press reaches [onLongClick]: a
 * long-press on an outer clickable never fires through an inner one. When [onLongClick] is set,
 * TalkBack offers it as a custom "Select" action on the row.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ResultRow(
    item: SearchResultItem,
    isSelectionMode: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    onCheckedChange: (Boolean) -> Unit = {}
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shapes.smallButton)
            .combinedClickable(
                onClick = onClick,
                onLongClickLabel = if (onLongClick != null) "Select" else null,
                onLongClick = onLongClick
            )
            .padding(vertical = spacing.xs, horizontal = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.s)
    ) {
        if (isSelectionMode) {
            Checkbox(
                checked = item.isSelected,
                onCheckedChange = onCheckedChange,
                colors = CheckboxDefaults.colors(
                    checkedColor = colors.accent,
                    uncheckedColor = colors.borderHi,
                    checkmarkColor = colors.onAccent
                )
            )
        } else {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(shapes.thumbnail)
                    .background(colors.surfaceHi)
                    .border(1.dp, colors.border, shapes.thumbnail),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (item.fileType == FileType.PDF) Icons.Outlined.Description else Icons.Outlined.Image,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.filename,
                    style = typography.cardTitle.copy(fontSize = typography.body.fontSize),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = item.dateFormatted,
                    style = typography.timestamp
                )
            }

            Spacer(modifier = Modifier.height(spacing.xxs))

            // Matched snippet with SurfaceHi background highlight
            val annotatedSnippet = buildAnnotatedString {
                if (item.matchStartIndex in 0..item.matchedSnippet.length &&
                    item.matchEndIndex in item.matchStartIndex..item.matchedSnippet.length
                ) {
                    append(item.matchedSnippet.substring(0, item.matchStartIndex))
                    pushStyle(SpanStyle(background = colors.surfaceHi, color = colors.textPrimary))
                    append(item.matchedSnippet.substring(item.matchStartIndex, item.matchEndIndex))
                    pop()
                    append(item.matchedSnippet.substring(item.matchEndIndex))
                } else {
                    append(item.matchedSnippet)
                }
            }

            Text(
                text = annotatedSnippet,
                style = typography.label.copy(color = colors.textSecondary),
                maxLines = 2
            )
        }
    }
}

@Composable
fun FilterChipRow(
    categories: List<Category>,
    selectedCategory: Category?,
    onCategorySelect: (Category?) -> Unit,
    fileTypes: List<FileType>,
    selectedFileType: FileType?,
    onFileTypeSelect: (FileType?) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.xs)
    ) {
        // Category Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs)
        ) {
            categories.forEach { cat ->
                val isSelected = selectedCategory == cat
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(shapes.chip)
                        .background(if (isSelected) colors.surfaceHi else colors.surface)
                        .border(1.dp, if (isSelected) colors.accent else colors.border, shapes.chip)
                        .selectable(selected = isSelected, role = Role.Checkbox) { onCategorySelect(if (isSelected) null else cat) }
                        .padding(horizontal = spacing.s),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = cat.displayName,
                        style = typography.chip.copy(
                            color = if (isSelected) colors.accent else colors.textSecondary
                        )
                    )
                }
            }
        }

        // File Type Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs)
        ) {
            fileTypes.forEach { type ->
                val isSelected = selectedFileType == type
                Box(
                    modifier = Modifier
                        .height(28.dp)
                        .clip(shapes.chip)
                        .background(if (isSelected) colors.surfaceHi else colors.surface)
                        .border(1.dp, if (isSelected) colors.accent else colors.border, shapes.chip)
                        .selectable(selected = isSelected, role = Role.Checkbox) { onFileTypeSelect(if (isSelected) null else type) }
                        .padding(horizontal = spacing.s),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = type.displayName,
                        style = typography.chip.copy(
                            fontSize = typography.label.fontSize,
                            color = if (isSelected) colors.accent else colors.textTertiary
                        )
                    )
                }
            }
        }
    }
}

@Composable
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    placeholderText: String = "Search everything",
    modifier: Modifier = Modifier,
    /** The keyboard's search action. Null keeps the default keyboard action and does nothing on it. */
    onSearch: (() -> Unit)? = null
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(shapes.inputBar)
            .background(colors.surface)
            .border(1.dp, if (query.isNotBlank()) colors.borderHi else colors.border, shapes.inputBar)
            .padding(horizontal = spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.xs)
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = "Search",
            tint = colors.textSecondary,
            modifier = Modifier.size(20.dp)
        )

        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = placeholderText,
                    style = typography.body.copy(color = colors.textTertiary)
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                textStyle = typography.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                singleLine = true,
                keyboardOptions = if (onSearch != null) {
                    KeyboardOptions(imeAction = ImeAction.Search)
                } else {
                    KeyboardOptions.Default
                },
                keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (query.isNotEmpty()) {
            IconButton(
                onClick = onClear,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Clear search",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun Composer(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onAttach: () -> Unit,
    modifier: Modifier = Modifier,
    placeholderText: String = "Ask or tell me…",
    isGenerating: Boolean = false,
    onStop: () -> Unit = {}
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shapes.inputBar)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.inputBar)
            .padding(horizontal = spacing.xs, vertical = spacing.xxs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Attach Button (+)
        IconButton(
            onClick = onAttach,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = "Attach file or document",
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }

        // Input Field
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = spacing.xs)
        ) {
            if (text.isEmpty()) {
                Text(
                    text = placeholderText,
                    style = typography.body.copy(color = colors.textTertiary)
                )
            }
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                textStyle = typography.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Send Button, or Stop while a local answer is being written
        val canSend = text.isNotBlank()
        IconButton(
            onClick = if (isGenerating) onStop else onSend,
            enabled = isGenerating || canSend,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (isGenerating || canSend) colors.accent else colors.surfaceHi)
        ) {
            if (isGenerating) {
                // A filled square is the plain, unambiguous stop glyph.
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.onAccent)
                        .semantics { contentDescription = "Stop answering" }
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.ArrowUpward,
                    contentDescription = "Send message",
                    tint = if (canSend) colors.onAccent else colors.textTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/** What the thinking indicator shows after a given time with no answer text yet (UI_SPEC section 2). */
enum class ThinkingStage { Hidden, Dots, DotsWithLabel }

/** EXACT and LOOKUP resolve inside this time, so nothing is drawn before it (a flashed spinner reads as jank). */
const val THINKING_DOTS_AFTER_MS = 150L

/** A slower answer also gets the words "Thinking…". */
const val THINKING_LABEL_AFTER_MS = 800L

/** Pure so the timing in the spec is unit-testable without a Compose runtime. */
fun thinkingStageAt(elapsedMs: Long): ThinkingStage = when {
    elapsedMs < THINKING_DOTS_AFTER_MS -> ThinkingStage.Hidden
    elapsedMs < THINKING_LABEL_AFTER_MS -> ThinkingStage.Dots
    else -> ThinkingStage.DotsWithLabel
}

/** One step of the thinking dots; 5 frames a second look the same as 120 for three fading dots. */
const val THINKING_DOT_STEP_MS = 200L

private val THINKING_DOT_WAVE = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 0.75f, 0.5f)

/** Alpha of dot [index] at [step]: a 1.2 s triangle wave, each dot one step behind the one before. */
fun thinkingDotAlpha(step: Int, index: Int): Float =
    THINKING_DOT_WAVE[Math.floorMod(step - index, THINKING_DOT_WAVE.size)]

/**
 * Three pulsing dots, one step apart. Stepped, not a continuous animation: the dots show while the
 * on-device model answers, and a continuous animation read in composition recomposed and redrew the
 * screen every frame (~120 a second). That held 0.7-0.9 of a big core for the whole answer and
 * slowed the model's four threads, which wait for each other (measured 2026-11-22 on the phone:
 * main thread 47-62 % and RenderThread 16-25 % CPU during an answer). The alpha is read in the
 * draw layer, so a step redraws three dots without recomposing anything.
 */
@Composable
fun ThinkingDots(modifier: Modifier = Modifier) {
    val colors = M0ThemeTokens.colors
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(THINKING_DOT_STEP_MS)
            step++
        }
    }
    Row(
        modifier = modifier.semantics { contentDescription = "Working on an answer" },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(3) { index ->
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .graphicsLayer { alpha = thinkingDotAlpha(step, index) }
                    .clip(CircleShape)
                    .background(colors.textSecondary)
            )
        }
    }
}

/**
 * The VAGUE-route wait: nothing for 150 ms, then three dots, then "Thinking…" beside them once 800 ms
 * pass. Time restarts whenever this leaves and re-enters the composition, which is when a new
 * question is accepted.
 */
@Composable
fun ThinkingIndicator(modifier: Modifier = Modifier) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing

    var stage by remember { mutableStateOf(thinkingStageAt(0)) }
    LaunchedEffect(Unit) {
        delay(THINKING_DOTS_AFTER_MS)
        stage = thinkingStageAt(THINKING_DOTS_AFTER_MS)
        delay(THINKING_LABEL_AFTER_MS - THINKING_DOTS_AFTER_MS)
        stage = thinkingStageAt(THINKING_LABEL_AFTER_MS)
    }

    if (stage == ThinkingStage.Hidden) return
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.xs)
    ) {
        ThinkingDots()
        if (stage == ThinkingStage.DotsWithLabel) {
            Text(
                text = "Thinking…",
                style = typography.body.copy(color = colors.textSecondary)
            )
        }
    }
}

/**
 * The answer currently being written. An on-device model needs tens of seconds, so the reader sees
 * the thinking indicator while nothing has been decoded and then the words themselves as they arrive.
 * The card stays out of sight until the indicator has something to show, so a fast answer never
 * flashes an empty box.
 */
@Composable
fun StreamingAnswerBubble(text: String, modifier: Modifier = Modifier) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    if (text.isBlank()) {
        ThinkingIndicator(
            modifier = modifier
                .fillMaxWidth()
                .clip(shapes.card)
                .background(colors.surface)
                .border(1.dp, colors.border, shapes.card)
                .padding(spacing.m)
        )
        return
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.card)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.card)
            .padding(spacing.s),
        verticalAlignment = Alignment.Top
    ) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(14.dp)
                .semantics { contentDescription = "Writing an answer" },
            strokeWidth = 2.dp,
            color = colors.accent
        )
        Spacer(modifier = Modifier.width(spacing.xs))
        Text(
            text = text,
            style = typography.body.copy(color = colors.textPrimary)
        )
    }
}

@Composable
fun EmptyState(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: () -> Unit = {}
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = message,
            style = typography.body.copy(color = colors.textSecondary)
        )

        if (actionLabel != null) {
            Spacer(modifier = Modifier.height(spacing.m))
            Button(
                onClick = onActionClick,
                shape = shapes.primaryButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                ),
                modifier = Modifier.heightIn(min = spacing.minTouchTarget)
            ) {
                Text(
                    text = actionLabel,
                    style = typography.button.copy(color = colors.onAccent)
                )
            }
        }
    }
}

@Composable
fun InlineIndexingBanner(
    current: Int,
    total: Int,
    modifier: Modifier = Modifier
) = InlineNoticeBanner(message = "Reading $current of $total", modifier = modifier)

/**
 * [InlineNoticeBanner] with two text actions under the sentence: one that does something and one
 * that closes the notice. Same card, dot and type, so both notices read as one family.
 */
@Composable
fun ActionNoticeBanner(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    dismissLabel: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.card)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.card)
            .padding(horizontal = spacing.m, vertical = spacing.s),
        verticalArrangement = Arrangement.spacedBy(spacing.s)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.s)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(colors.uncertain)
            )
            Text(
                text = message,
                style = typography.body.copy(color = colors.textPrimary)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(spacing.m)) {
            Text(
                text = actionLabel,
                style = typography.label.copy(color = colors.accent),
                modifier = Modifier
                    .clip(shapes.card)
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(vertical = spacing.s)
            )
            Text(
                text = dismissLabel,
                style = typography.label.copy(color = colors.textSecondary),
                modifier = Modifier
                    .clip(shapes.card)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .padding(vertical = spacing.s)
            )
        }
    }
}

/** A small, non-blocking line of status text: an amber dot and a sentence that wraps. */
@Composable
fun InlineNoticeBanner(
    message: String,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.card)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.card)
            .padding(horizontal = spacing.m, vertical = spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.s)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(colors.uncertain)
        )
        Text(
            text = message,
            style = typography.body.copy(color = colors.textPrimary)
        )
    }
}
