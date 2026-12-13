package app.m0.ui.preview

import kotlin.math.max
import kotlin.math.min

internal data class PreviewTransform(
    val scale: Float,
    val translationX: Float,
    val translationY: Float
)

/** New imports store QR bounds as a resolution-independent, explicitly versioned rectangle. */
internal data class NormalizedQrPreviewBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

internal data class PreviewRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
)

/** Legacy unmarked pixel coordinates deliberately return null and must never be rescaled. */
internal fun parseNormalizedQrPreviewBounds(boundsJson: String?): NormalizedQrPreviewBounds? {
    val match = NORMALIZED_QR_BOUNDS_JSON.matchEntire(boundsJson.orEmpty()) ?: return null
    val (left, top, right, bottom) = match.destructured.toList().mapNotNull(String::toFloatOrNull)
        .takeIf { it.size == 4 }
        ?: return null
    if (left !in 0f..1f || top !in 0f..1f || right !in 0f..1f || bottom !in 0f..1f ||
        left >= right || top >= bottom
    ) return null
    return NormalizedQrPreviewBounds(left, top, right, bottom)
}

/** Where the fitted + zoomed bitmap sits inside the preview viewport (ContentScale.Fit, centred, then graphicsLayer scale + pan). */
private data class FittedFrame(val originX: Float, val originY: Float, val width: Float, val height: Float)

private fun fittedFrame(
    viewportWidth: Float,
    viewportHeight: Float,
    bitmapWidth: Int,
    bitmapHeight: Int,
    scale: Float,
    translationX: Float,
    translationY: Float
): FittedFrame? {
    if (viewportWidth <= 0f || viewportHeight <= 0f || bitmapWidth <= 0 || bitmapHeight <= 0) return null
    val safeScale = scale.coerceIn(1f, MAX_PREVIEW_ZOOM)
    val fitScale = min(viewportWidth / bitmapWidth.toFloat(), viewportHeight / bitmapHeight.toFloat())
    val renderedWidth = bitmapWidth * fitScale * safeScale
    val renderedHeight = bitmapHeight * fitScale * safeScale
    return FittedFrame(
        originX = (viewportWidth - renderedWidth) / 2f + translationX,
        originY = (viewportHeight - renderedHeight) / 2f + translationY,
        width = renderedWidth,
        height = renderedHeight
    )
}

/** Maps marked normalized bounds onto the exact fitted/zoomed image viewport used for preview. */
internal fun qrHighlightRect(
    bounds: NormalizedQrPreviewBounds,
    viewportWidth: Float,
    viewportHeight: Float,
    bitmapWidth: Int,
    bitmapHeight: Int,
    scale: Float,
    translationX: Float,
    translationY: Float
): PreviewRect? {
    val frame = fittedFrame(viewportWidth, viewportHeight, bitmapWidth, bitmapHeight, scale, translationX, translationY)
        ?: return null
    return PreviewRect(
        left = frame.originX + (bounds.left * frame.width),
        top = frame.originY + (bounds.top * frame.height),
        width = (bounds.right - bounds.left) * frame.width,
        height = (bounds.bottom - bounds.top) * frame.height
    )
}

/** A rectangle in PDF page space: points (1/72"), origin top-left, as PdfRenderer.Page#searchText reports it. */
internal data class PdfPageRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

/**
 * Maps search-match rectangles from page points onto the preview viewport. The page is rendered
 * stretched over the whole bitmap, the bitmap is letterboxed by ContentScale.Fit, then zoomed and
 * panned, so this reuses the same frame as [qrHighlightRect]. Rectangles are clipped to the page;
 * degenerate or non-finite ones are dropped.
 */
internal fun pdfMatchHighlightRects(
    rects: List<PdfPageRect>,
    pageWidthPoints: Float,
    pageHeightPoints: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    bitmapWidth: Int,
    bitmapHeight: Int,
    scale: Float,
    translationX: Float,
    translationY: Float
): List<PreviewRect> {
    if (!(pageWidthPoints > 0f) || !(pageHeightPoints > 0f)) return emptyList()
    val frame = fittedFrame(viewportWidth, viewportHeight, bitmapWidth, bitmapHeight, scale, translationX, translationY)
        ?: return emptyList()
    val pxPerPointX = frame.width / pageWidthPoints
    val pxPerPointY = frame.height / pageHeightPoints
    return rects.mapNotNull { rect ->
        val left = rect.left.coerceIn(0f, pageWidthPoints)
        val right = rect.right.coerceIn(0f, pageWidthPoints)
        val top = rect.top.coerceIn(0f, pageHeightPoints)
        val bottom = rect.bottom.coerceIn(0f, pageHeightPoints)
        if (!(right > left) || !(bottom > top)) return@mapNotNull null
        PreviewRect(
            left = frame.originX + left * pxPerPointX,
            top = frame.originY + top * pxPerPointY,
            width = (right - left) * pxPerPointX,
            height = (bottom - top) * pxPerPointY
        )
    }
}

/**
 * Pages to search for the next match, 1-based: every page after [currentPage], wrapping around to
 * the pages before it. The current page is excluded; the caller already knows what is on it.
 */
internal fun pdfSearchPageOrder(currentPage: Int, pageCount: Int): List<Int> {
    if (pageCount < 2) return emptyList()
    val current = currentPage.coerceIn(1, pageCount)
    return (current + 1..pageCount) + (1 until current)
}

/** Same phrase rule as [previewMatchExcerpt]: trimmed, at least two characters. */
internal fun pdfSearchQuery(highlightQuery: String): String? =
    highlightQuery.trim().takeIf { it.length >= 2 }

internal fun pdfMatchCountLabel(matchCount: Int): String =
    if (matchCount == 1) "1 match" else "$matchCount matches"

/** Screen-reader text for a page image that carries highlights; null when nothing is highlighted. */
internal fun pdfMatchDescription(page: Int, matchCount: Int): String? =
    if (matchCount > 0) "${pdfMatchCountLabel(matchCount)} highlighted on page $page" else null

/** Keeps pan inside the scaled image instead of exposing an empty canvas edge. */
internal fun constrainPreviewTransform(
    scale: Float,
    translationX: Float,
    translationY: Float,
    viewportWidth: Int,
    viewportHeight: Int,
    bitmapWidth: Int,
    bitmapHeight: Int
): PreviewTransform {
    val safeScale = scale.coerceIn(1f, MAX_PREVIEW_ZOOM)
    if (safeScale == 1f || viewportWidth <= 0 || viewportHeight <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) {
        return PreviewTransform(safeScale, 0f, 0f)
    }
    val fitScale = min(
        viewportWidth.toFloat() / bitmapWidth.toFloat(),
        viewportHeight.toFloat() / bitmapHeight.toFloat()
    )
    val maxX = ((bitmapWidth * fitScale * safeScale) - viewportWidth).coerceAtLeast(0f) / 2f
    val maxY = ((bitmapHeight * fitScale * safeScale) - viewportHeight).coerceAtLeast(0f) / 2f
    return PreviewTransform(
        scale = safeScale,
        translationX = translationX.coerceIn(-maxX, maxX),
        translationY = translationY.coerceIn(-maxY, maxY)
    )
}

/** Returns visible retained text around a genuine local match, or null if no phrase was indexed. */
internal fun previewMatchExcerpt(text: String, query: String, contextChars: Int = 72): String? {
    val phrase = query.trim()
    if (phrase.length < 2) return null
    val matchIndex = text.indexOf(phrase, ignoreCase = true)
    if (matchIndex < 0) return null
    val start = max(0, matchIndex - contextChars)
    val end = min(text.length, matchIndex + phrase.length + contextChars)
    return text.substring(start, end)
}

private const val MAX_PREVIEW_ZOOM = 4f
private val NORMALIZED_QR_BOUNDS_JSON = Regex(
    """\s*\{\s*"coordinateSpace"\s*:\s*"normalized_v1"\s*,\s*"left"\s*:\s*(\d+(?:\.\d+)?)\s*,\s*"top"\s*:\s*(\d+(?:\.\d+)?)\s*,\s*"right"\s*:\s*(\d+(?:\.\d+)?)\s*,\s*"bottom"\s*:\s*(\d+(?:\.\d+)?)\s*\}\s*"""
)

