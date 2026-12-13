package app.m0.ui.preview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.NavigateBefore
import androidx.compose.material.icons.outlined.NavigateNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import app.m0.core.design.theme.JetBrainsMonoFamily
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.core.domain.model.PreviewDocument
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

@Composable
fun PreviewScreen(
    documentId: String,
    initialPage: Int,
    highlightQuery: String,
    qrBoundsJson: String? = null,
    viewModel: PreviewViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val state by viewModel.state.collectAsState()
    val normalizedQrBounds = remember(qrBoundsJson) { parseNormalizedQrPreviewBounds(qrBoundsJson) }
    val hasLegacyOrUnmappedQrBounds = !qrBoundsJson.isNullOrBlank() && normalizedQrBounds == null

    LaunchedEffect(documentId) {
        viewModel.load(documentId)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.base)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.s, vertical = spacing.s),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.textPrimary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when (state) {
                        is PreviewDocumentState.Ready -> (state as PreviewDocumentState.Ready).document.displayName
                        else -> "Preview"
                    },
                    style = typography.cardTitle,
                    maxLines = 1
                )
                if (highlightQuery.isNotBlank()) {
                    Text(
                        text = "Search phrase: $highlightQuery",
                        style = typography.timestamp.copy(color = colors.accent),
                        maxLines = 1
                    )
                }
                if (normalizedQrBounds != null) {
                    Text(
                        text = "QR region highlighted from local import metadata",
                        style = typography.timestamp.copy(color = colors.textSecondary),
                        maxLines = 1
                    )
                }
                if (hasLegacyOrUnmappedQrBounds) {
                    Text(
                        text = "QR location uses legacy coordinates; showing the full page",
                        style = typography.timestamp.copy(color = colors.textSecondary),
                        maxLines = 1
                    )
                }
            }
        }

        when (val documentState = state) {
            PreviewDocumentState.Loading -> LoadingBody()
            PreviewDocumentState.Missing -> PreviewMessage(
                title = "Document not found",
                body = "This document may have been deleted from MyMemo.",
                modifier = Modifier.fillMaxSize()
            )
            is PreviewDocumentState.Ready -> PreviewBody(
                document = documentState.document,
                initialPage = initialPage,
                highlightQuery = highlightQuery,
                normalizedQrBounds = normalizedQrBounds,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun PreviewBody(
    document: PreviewDocument,
    initialPage: Int,
    highlightQuery: String,
    normalizedQrBounds: NormalizedQrPreviewBounds?,
    modifier: Modifier = Modifier
) {
    when (document.availabilityState) {
        "locked" -> PreviewMessage(
            title = "Document is locked",
            body = document.availabilityReason ?: "This file is password protected and cannot be previewed.",
            modifier = modifier
        )
        "unavailable" -> RetainedTextPreview(
            indexedText = document.indexedText,
            highlightQuery = highlightQuery,
            title = "Original is unavailable",
            body = document.availabilityReason
                ?: "MyMemo no longer has permission to read this file. Re-select its folder and rescan.",
            modifier = modifier
        )
        "unreadable" -> RetainedTextPreview(
            indexedText = document.indexedText,
            highlightQuery = highlightQuery,
            title = "Document cannot be previewed",
            body = document.availabilityReason
                ?: "MyMemo could not read this file safely on this device.",
            modifier = modifier
        )
        else -> when {
            document.isInternalText -> TextPreview(document.indexedText, highlightQuery, modifier)
            document.mimeType.startsWith("text/", ignoreCase = true) -> ExternalTextPreview(
                document = document,
                highlightQuery = highlightQuery,
                modifier = modifier
            )
            document.mimeType.startsWith("image/", ignoreCase = true) -> ImagePreview(
                document = document,
                highlightQuery = highlightQuery,
                normalizedQrBounds = normalizedQrBounds,
                modifier = modifier
            )
            document.mimeType.startsWith("application/pdf", ignoreCase = true) -> PdfPreview(
                document = document,
                initialPage = initialPage,
                highlightQuery = highlightQuery,
                normalizedQrBounds = normalizedQrBounds,
                modifier = modifier
            )
            document.mimeType.contains("word", ignoreCase = true) ||
                    document.mimeType.contains("excel", ignoreCase = true) ||
                    document.mimeType.contains("powerpoint", ignoreCase = true) ||
                    document.mimeType.contains("openxmlformats", ignoreCase = true) -> RetainedTextPreview(
                indexedText = document.indexedText,
                highlightQuery = highlightQuery,
                title = document.displayName,
                body = "Office document text extracted locally by MyMemo.",
                modifier = modifier
            )
            else -> PreviewMessage(
                title = "Preview not supported",
                body = "MyMemo can preview locally indexed text, image, and PDF files.",
                modifier = modifier
            )
        }
    }
}

@Composable
private fun RetainedTextPreview(
    indexedText: String,
    highlightQuery: String,
    title: String,
    body: String,
    modifier: Modifier = Modifier
) {
    if (indexedText.isBlank()) {
        PreviewMessage(title, body, modifier)
        return
    }
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    Column(modifier = modifier.padding(horizontal = spacing.screenPadding)) {
        Text(title, style = typography.cardTitle, color = colors.textPrimary)
        Spacer(modifier = Modifier.height(spacing.xxs))
        Text(
            text = "$body Showing text MyMemo retained during local import.",
            style = typography.timestamp.copy(color = colors.textSecondary)
        )
        TextPreview(
            text = indexedText,
            highlightQuery = highlightQuery,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = spacing.s)
        )
    }
}

@Composable
private fun LoadingBody() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun PreviewMessage(title: String, body: String, modifier: Modifier = Modifier) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    Column(
        modifier = modifier.padding(spacing.screenPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(title, style = typography.cardTitle, color = colors.textPrimary)
        Spacer(modifier = Modifier.height(spacing.s))
        Text(body, style = typography.body.copy(color = colors.textSecondary))
    }
}

private sealed interface ContentLoadState<out T> {
    data object Loading : ContentLoadState<Nothing>
    data class Ready<T>(val value: T) : ContentLoadState<T>
    data class Error(val message: String) : ContentLoadState<Nothing>
}

@Composable
private fun ExternalTextPreview(
    document: PreviewDocument,
    highlightQuery: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var state by remember(document.uri) { mutableStateOf<ContentLoadState<String>>(ContentLoadState.Loading) }
    LaunchedEffect(document.uri) {
        state = withContext(Dispatchers.IO) {
            loadPreviewContent { readTextSource(context, document.uri) }
        }
    }
    when (val content = state) {
        ContentLoadState.Loading -> LoadingBody()
        is ContentLoadState.Error -> RetainedTextPreview(
            indexedText = document.indexedText,
            highlightQuery = highlightQuery,
            title = "Text is unavailable",
            body = content.message,
            modifier = modifier
        )
        is ContentLoadState.Ready -> TextPreview(content.value, highlightQuery, modifier)
    }
}

@Composable
private fun TextPreview(text: String, highlightQuery: String, modifier: Modifier = Modifier) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(spacing.screenPadding)
            .clip(shapes.card)
            .background(colors.surface)
            .border(1.dp, colors.border, shapes.card)
            .padding(spacing.m)
    ) {
        if (text.isBlank()) {
            Text("This text document is empty.", style = typography.body.copy(color = colors.textSecondary))
        } else {
            SelectionContainer {
                Text(
                    text = highlightedText(text, highlightQuery, colors.accent.copy(alpha = 0.26f)),
                    style = typography.body.copy(fontFamily = JetBrainsMonoFamily),
                    color = colors.textPrimary
                )
            }
        }
    }
}

@Composable
private fun ImagePreview(
    document: PreviewDocument,
    highlightQuery: String,
    normalizedQrBounds: NormalizedQrPreviewBounds?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var state by remember(document.uri) { mutableStateOf<ContentLoadState<Bitmap>>(ContentLoadState.Loading) }
    LaunchedEffect(document.uri) {
        state = withContext(Dispatchers.IO) {
            loadPreviewContent { decodeImageSource(context, document.uri) }
        }
    }
    val bitmap = (state as? ContentLoadState.Ready)?.value
    DisposableEffect(bitmap) {
        onDispose { bitmap?.takeUnless { it.isRecycled }?.recycle() }
    }
    when (val content = state) {
        ContentLoadState.Loading -> LoadingBody()
        is ContentLoadState.Error -> RetainedTextPreview(
            indexedText = document.indexedText,
            highlightQuery = highlightQuery,
            title = "Image is unavailable",
            body = content.message,
            modifier = modifier
        )
        is ContentLoadState.Ready -> ZoomableBitmap(
            bitmap = content.value,
            normalizedQrBounds = normalizedQrBounds,
            modifier = modifier
        )
    }
}

@Composable
private fun ZoomableBitmap(
    bitmap: Bitmap,
    normalizedQrBounds: NormalizedQrPreviewBounds? = null,
    pdfSearch: PdfPageSearch? = null,
    contentDescription: String = IMAGE_PREVIEW_DESCRIPTION,
    modifier: Modifier = Modifier
) {
    val accent = M0ThemeTokens.colors.accent
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var translationX by remember(bitmap) { mutableFloatStateOf(0f) }
    var translationY by remember(bitmap) { mutableFloatStateOf(0f) }
    var viewportSize by remember(bitmap) { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(bitmap, viewportSize, scale) {
        val constrained = constrainPreviewTransform(
            scale = scale,
            translationX = translationX,
            translationY = translationY,
            viewportWidth = viewportSize.width,
            viewportHeight = viewportSize.height,
            bitmapWidth = bitmap.width,
            bitmapHeight = bitmap.height
        )
        scale = constrained.scale
        translationX = constrained.translationX
        translationY = constrained.translationY
    }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val constrained = constrainPreviewTransform(
            scale = scale * zoomChange,
            translationX = translationX + panChange.x,
            translationY = translationY + panChange.y,
            viewportWidth = viewportSize.width,
            viewportHeight = viewportSize.height,
            bitmapWidth = bitmap.width,
            bitmapHeight = bitmap.height
        )
        scale = constrained.scale
        translationX = constrained.translationX
        translationY = constrained.translationY
    }
    Box(
        modifier = modifier
            .background(M0ThemeTokens.colors.surface)
            .onSizeChanged { viewportSize = it }
            .transformable(transformState),
        contentAlignment = Alignment.Center
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = translationX,
                    translationY = translationY
                )
        )
        normalizedQrBounds?.let { bounds ->
            Canvas(modifier = Modifier.fillMaxSize()) {
                qrHighlightRect(
                    bounds = bounds,
                    viewportWidth = size.width,
                    viewportHeight = size.height,
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                    scale = scale,
                    translationX = translationX,
                    translationY = translationY
                )?.let { rect ->
                    drawRect(
                        color = accent.copy(alpha = 0.22f),
                        topLeft = androidx.compose.ui.geometry.Offset(rect.left, rect.top),
                        size = androidx.compose.ui.geometry.Size(rect.width, rect.height)
                    )
                    drawRect(
                        color = accent,
                        topLeft = androidx.compose.ui.geometry.Offset(rect.left, rect.top),
                        size = androidx.compose.ui.geometry.Size(rect.width, rect.height),
                        style = Stroke(width = 3.dp.toPx())
                    )
                }
            }
        }
        pdfSearch?.takeIf { it.rects.isNotEmpty() }?.let { search ->
            Canvas(modifier = Modifier.fillMaxSize()) {
                pdfMatchHighlightRects(
                    rects = search.rects,
                    pageWidthPoints = search.pageWidthPoints,
                    pageHeightPoints = search.pageHeightPoints,
                    viewportWidth = size.width,
                    viewportHeight = size.height,
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                    scale = scale,
                    translationX = translationX,
                    translationY = translationY
                ).forEach { rect ->
                    drawRect(
                        color = accent.copy(alpha = 0.35f),
                        topLeft = androidx.compose.ui.geometry.Offset(rect.left, rect.top),
                        size = androidx.compose.ui.geometry.Size(rect.width, rect.height)
                    )
                }
            }
        }
        if (scale > 1f) {
            TextButton(
                onClick = {
                    scale = 1f
                    translationX = 0f
                    translationY = 0f
                },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(M0ThemeTokens.spacing.s)
            ) {
                Text("Reset view")
            }
        }
    }
}

private data class PreparedPdf(val file: File, val pageCount: Int)

@Composable
private fun PdfPreview(
    document: PreviewDocument,
    initialPage: Int,
    highlightQuery: String,
    normalizedQrBounds: NormalizedQrPreviewBounds?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var sourceState by remember(document.uri) { mutableStateOf<ContentLoadState<PreparedPdf>>(ContentLoadState.Loading) }
    var currentPage by remember(document.uri, initialPage) { mutableStateOf(max(1, initialPage)) }

    LaunchedEffect(document.uri) {
        sourceState = withContext(Dispatchers.IO) {
            loadPreviewContent { preparePdf(context, document.uri) }
        }
    }

    val prepared = (sourceState as? ContentLoadState.Ready)?.value
    DisposableEffect(prepared) {
        onDispose { prepared?.file?.delete() }
    }
    when (val source = sourceState) {
        ContentLoadState.Loading -> LoadingBody()
        is ContentLoadState.Error -> RetainedTextPreview(
            indexedText = document.indexedText,
            highlightQuery = highlightQuery,
            title = "PDF is unavailable",
            body = source.message,
            modifier = modifier
        )
        is ContentLoadState.Ready -> {
            val safePage = currentPage.coerceIn(1, source.value.pageCount)
            if (safePage != currentPage) {
                currentPage = safePage
            } else {
                RenderedPdfPage(
                    pdf = source.value,
                    page = safePage,
                    highlightQuery = highlightQuery,
                    indexedText = document.indexedText,
                    initialPage = initialPage.coerceIn(1, source.value.pageCount),
                    // QR metadata is tied to the routed source page; never draw it on another
                    // PDF page just because the user navigated there.
                    normalizedQrBounds = normalizedQrBounds?.takeIf { safePage == initialPage.coerceIn(1, source.value.pageCount) },
                    onPrevious = { currentPage -= 1 },
                    onNext = { currentPage += 1 },
                    onSelectPage = { currentPage = it },
                    modifier = modifier
                )
            }
        }
    }
}

@Composable
private fun RenderedPdfPage(
    pdf: PreparedPdf,
    page: Int,
    highlightQuery: String,
    indexedText: String,
    initialPage: Int,
    normalizedQrBounds: NormalizedQrPreviewBounds?,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSelectPage: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val searchQuery = pdfSearchQuery(highlightQuery)
    var state by remember(pdf.file, page, searchQuery) {
        mutableStateOf<ContentLoadState<RenderedPdfContent>>(ContentLoadState.Loading)
    }
    LaunchedEffect(pdf.file, page, searchQuery) {
        state = withContext(Dispatchers.IO) {
            loadPreviewContent { renderPdfPage(pdf.file, page - 1, searchQuery) }
        }
    }
    val bitmap = (state as? ContentLoadState.Ready)?.value?.bitmap
    DisposableEffect(bitmap) {
        onDispose { bitmap?.takeUnless { it.isRecycled }?.recycle() }
    }
    // null = platform search unavailable (below API 35) or failed: today's retained-text excerpt only.
    val pageSearch = (state as? ContentLoadState.Ready)?.value?.search

    val scope = rememberCoroutineScope()
    var searching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var searchNote by remember(pdf.file, page, searchQuery) { mutableStateOf<String?>(null) }
    DisposableEffect(pdf.file, page, searchQuery) {
        onDispose { searchJob?.cancel() }
    }
    val onNextMatch: () -> Unit = {
        // One search at a time: a tap while one runs is ignored instead of cancelling it and
        // starting over, which also keeps the old run's `finally` from clearing the new run's flag.
        if (searchQuery != null && searchJob?.isActive != true) {
            searchJob = scope.launch {
                // Looking through a few pages takes milliseconds. Greying the button and swapping
                // its label for that long made the control flash on every tap, so the busy look
                // only appears for a search that is really slow.
                val busyLook = launch {
                    delay(SEARCHING_LOOK_DELAY_MS)
                    searching = true
                }
                try {
                    when (val next = findNextPdfMatchPage(pdf.file, searchQuery, page)) {
                        is PdfNextMatch.Found -> onSelectPage(next.page)
                        PdfNextMatch.None -> searchNote = "No other page contains this phrase."
                        PdfNextMatch.Unavailable -> searchNote = "Page search is unavailable for this PDF."
                    }
                } finally {
                    busyLook.cancel()
                    searching = false
                }
            }
        }
    }
    Column(modifier = modifier) {
        PdfPageNavigator(
            page = page,
            pageCount = pdf.pageCount,
            highlightQuery = highlightQuery,
            indexedText = indexedText,
            initialPage = initialPage,
            pageSearch = pageSearch,
            searching = searching,
            searchNote = searchNote,
            onNextMatch = onNextMatch,
            onSelectPage = onSelectPage
        )
        Box(modifier = Modifier.weight(1f)) {
            when (val content = state) {
                ContentLoadState.Loading -> LoadingBody()
                is ContentLoadState.Error -> RetainedTextPreview(
                    indexedText = indexedText,
                    highlightQuery = highlightQuery,
                    title = "PDF page cannot be rendered",
                    body = content.message,
                    modifier = Modifier.fillMaxSize()
                )
                is ContentLoadState.Ready -> ZoomableBitmap(
                    bitmap = content.value.bitmap,
                    normalizedQrBounds = normalizedQrBounds,
                    pdfSearch = content.value.search,
                    contentDescription = pdfMatchDescription(page, content.value.search?.matchCount ?: 0)
                        ?: IMAGE_PREVIEW_DESCRIPTION,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = M0ThemeTokens.spacing.screenPadding, vertical = M0ThemeTokens.spacing.s),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = onPrevious, enabled = page > 1) {
                Icon(Icons.Outlined.NavigateBefore, contentDescription = null)
                Text("Previous")
            }
            Text("Page $page of ${pdf.pageCount}", style = M0ThemeTokens.typography.label)
            OutlinedButton(onClick = onNext, enabled = page < pdf.pageCount) {
                Text("Next")
                Icon(Icons.Outlined.NavigateNext, contentDescription = null)
            }
        }
    }
}

@Composable
private fun PdfPageNavigator(
    page: Int,
    pageCount: Int,
    highlightQuery: String,
    indexedText: String,
    initialPage: Int,
    pageSearch: PdfPageSearch?,
    searching: Boolean,
    searchNote: String?,
    onNextMatch: () -> Unit,
    onSelectPage: (Int) -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val shapes = M0ThemeTokens.shapes
    val matchExcerpt = previewMatchExcerpt(indexedText, highlightQuery)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.screenPadding, vertical = spacing.xs)
    ) {
        Text("Page $page of $pageCount", style = typography.label, color = colors.textSecondary)
        if (highlightQuery.isNotBlank()) {
            val pageMatchCount = pageSearch?.matchCount ?: 0
            if (pageMatchCount > 0) {
                // The match is drawn on the page itself, so the retained-text excerpt would repeat it.
                Text(
                    text = "${pdfMatchCountLabel(pageMatchCount)} highlighted on page $page.",
                    style = typography.timestamp.copy(color = colors.accent)
                )
            } else {
                val matchMessage = if (matchExcerpt == null) {
                    "Search phrase is not in the text retained during import."
                } else {
                    "Match found in text retained during import; opened page $initialPage."
                }
                Text(
                    text = matchMessage,
                    style = typography.timestamp.copy(color = if (matchExcerpt == null) colors.textSecondary else colors.accent)
                )
                matchExcerpt?.let { excerpt ->
                    SelectionContainer {
                        Text(
                            text = highlightedText(excerpt, highlightQuery, colors.accent.copy(alpha = 0.26f)),
                            style = typography.timestamp.copy(fontFamily = JetBrainsMonoFamily),
                            maxLines = 3
                        )
                    }
                }
                if (pageSearch != null) {
                    Text(
                        text = "Not found in this page's PDF text.",
                        style = typography.timestamp.copy(color = colors.textSecondary)
                    )
                }
            }
            if (pageSearch != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onNextMatch, enabled = !searching) {
                        Text(if (searching) "Searching..." else "Next match")
                    }
                    searchNote?.let { note ->
                        Text(note, style = typography.timestamp.copy(color = colors.textSecondary))
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(top = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs)
        ) {
            for (pageNumber in 1..pageCount) {
                val selected = pageNumber == page
                Box(
                    modifier = Modifier
                        .clip(shapes.inputBar)
                        .background(if (selected) colors.accent else colors.surface)
                        .border(1.dp, if (selected) colors.accent else colors.border, shapes.inputBar)
                        .clickable { onSelectPage(pageNumber) }
                        .padding(horizontal = spacing.s, vertical = spacing.xs),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = pageNumber.toString(),
                        style = typography.label.copy(color = if (selected) colors.base else colors.textPrimary)
                    )
                }
            }
        }
    }
}

private fun highlightedText(text: String, query: String, highlight: androidx.compose.ui.graphics.Color) =
    buildAnnotatedString {
        if (query.trim().length < 2) {
            append(text)
            return@buildAnnotatedString
        }
        var start = 0
        while (start < text.length) {
            val matchIndex = text.indexOf(query, start, ignoreCase = true)
            if (matchIndex < 0) {
                append(text.substring(start))
                return@buildAnnotatedString
            }
            append(text.substring(start, matchIndex))
            withStyle(SpanStyle(background = highlight)) {
                append(text.substring(matchIndex, matchIndex + query.length))
            }
            start = matchIndex + query.length
        }
    }

private fun readTextSource(context: Context, uriString: String): String {
    val uri = Uri.parse(uriString)
    return context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
        val buffer = CharArray(8 * 1024)
        val text = StringBuilder()
        while (true) {
            val read = reader.read(buffer)
            if (read < 0) break
            if (text.length + read > MAX_TEXT_PREVIEW_CHARS) {
                throw IllegalStateException("Text preview is limited to 1 MB")
            }
            text.append(buffer, 0, read)
        }
        text.toString()
    } ?: throw FileNotFoundException("The selected document could not be opened")
}

private fun decodeImageSource(context: Context, uriString: String): Bitmap {
    val uri = Uri.parse(uriString)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    // A bounds-only decode always returns null; only a null stream means the file did not open.
    val boundsStream = context.contentResolver.openInputStream(uri)
        ?: throw FileNotFoundException("The selected image could not be opened")
    boundsStream.use { stream -> BitmapFactory.decodeStream(stream, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        throw IllegalStateException("The image data is unreadable")
    }
    val options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.RGB_565
        inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, MAX_IMAGE_EDGE)
    }
    val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, options)
    } ?: throw FileNotFoundException("The selected image could not be opened")
    return bitmap ?: throw IllegalStateException("The image data is unreadable")
}

private fun sampleSize(width: Int, height: Int, maxEdge: Int): Int {
    var sample = 1
    var largest = max(width, height)
    while (largest > maxEdge) {
        sample *= 2
        largest /= 2
    }
    return sample
}

private fun preparePdf(context: Context, uriString: String): PreparedPdf {
    val file = File.createTempFile("m0-preview-", ".pdf", context.cacheDir)
    try {
        context.contentResolver.openInputStream(Uri.parse(uriString))?.use { input ->
            file.outputStream().buffered().use { output -> copyPdfSource(input, output) }
        } ?: throw FileNotFoundException("The selected PDF could not be opened")
        val pageCount = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer -> renderer.pageCount }
        }
        check(pageCount > 0) { "The PDF has no pages" }
        return PreparedPdf(file, pageCount)
    } catch (failure: Throwable) {
        file.delete()
        throw failure
    }
}

private fun copyPdfSource(input: java.io.InputStream, output: java.io.OutputStream) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var totalBytes = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return
        totalBytes += read
        check(totalBytes <= MAX_PDF_SOURCE_BYTES) { "PDF preview is limited to 50 MB" }
        output.write(buffer, 0, read)
    }
}

private data class RenderedPdfContent(val bitmap: Bitmap, val search: PdfPageSearch?)

/** Renders the page, then (when [searchQuery] is set) asks the platform for match rectangles on it. */
private fun renderPdfPage(file: File, pageIndex: Int, searchQuery: String?): RenderedPdfContent =
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        PdfRenderer(descriptor).use { renderer ->
            check(pageIndex in 0 until renderer.pageCount) { "That PDF page is not available" }
            renderer.openPage(pageIndex).use { page ->
                val scale = min(2f, MAX_PDF_EDGE.toFloat() / max(page.width, page.height).toFloat())
                val width = max(1, (page.width * scale).toInt())
                val height = max(1, (page.height * scale).toInt())
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
                RenderedPdfContent(bitmap, searchQuery?.let { searchPdfPageOrNull(page, it) })
            }
        }
    }

private fun previewFailureMessage(failure: Throwable): String = when (failure) {
    is SecurityException, is FileNotFoundException ->
        "MyMemo no longer has permission to read this original. Re-select its folder and rescan."
    else -> "MyMemo could not render this file safely on this device."
}

private inline fun <T> loadPreviewContent(block: () -> T): ContentLoadState<T> = try {
    ContentLoadState.Ready(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Throwable) {
    ContentLoadState.Error(previewFailureMessage(failure))
}

private const val IMAGE_PREVIEW_DESCRIPTION = "Document image preview"
private const val MAX_TEXT_PREVIEW_CHARS = 1_048_576
private const val MAX_IMAGE_EDGE = 2_048
private const val MAX_PDF_EDGE = 2_048
private const val MAX_PDF_SOURCE_BYTES = 50L * 1024L * 1024L

/** How long a "Next match" search runs before the button shows it is busy. */
private const val SEARCHING_LOOK_DELAY_MS = 250L
