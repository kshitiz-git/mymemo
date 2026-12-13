package app.m0.ui.preview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreviewSupportTest {

    @Test
    fun `match excerpt only returns a genuine case insensitive local match`() {
        val excerpt = previewMatchExcerpt("First line\nGSTIN is 27ABCDE1234F1Z5\nLast line", "27abcde1234f1z5")

        assertTrue(excerpt?.contains("27ABCDE1234F1Z5") == true)
        assertNull(previewMatchExcerpt("No identifier here", "GSTIN"))
        assertNull(previewMatchExcerpt("Has text", "x"))
    }

    @Test
    fun `image transform clamps pan and resets it at base zoom`() {
        val constrained = constrainPreviewTransform(
            scale = 3f,
            translationX = 2_000f,
            translationY = -2_000f,
            viewportWidth = 1_000,
            viewportHeight = 1_000,
            bitmapWidth = 2_000,
            bitmapHeight = 1_000
        )
        assertEquals(3f, constrained.scale)
        assertTrue(constrained.translationX < 2_000f)
        assertTrue(constrained.translationY > -2_000f)

        val reset = constrainPreviewTransform(1f, 120f, -120f, 1_000, 1_000, 2_000, 1_000)
        assertEquals(0f, reset.translationX)
        assertEquals(0f, reset.translationY)
    }

    @Test
    fun `QR preview accepts only marked normalized bounds and rejects legacy pixels`() {
        assertEquals(
            NormalizedQrPreviewBounds(left = 0.12f, top = 0.34f, right = 0.56f, bottom = 0.78f),
            parseNormalizedQrPreviewBounds(
                "{\"coordinateSpace\":\"normalized_v1\",\"left\":0.12,\"top\":0.34,\"right\":0.56,\"bottom\":0.78}"
            )
        )
        assertNull(parseNormalizedQrPreviewBounds("{\"left\":12,\"top\":34,\"right\":56,\"bottom\":78}"))
        assertNull(
            parseNormalizedQrPreviewBounds(
                "{\"coordinateSpace\":\"normalized_v1\",\"left\":0.56,\"top\":0.34,\"right\":0.12,\"bottom\":0.78}"
            )
        )
    }

    @Test
    fun `QR highlight maps normalized coordinates to the fitted preview bitmap`() {
        val rect = qrHighlightRect(
            bounds = NormalizedQrPreviewBounds(0.25f, 0.25f, 0.75f, 0.75f),
            viewportWidth = 1_000f,
            viewportHeight = 1_000f,
            bitmapWidth = 2_000,
            bitmapHeight = 1_000,
            scale = 1f,
            translationX = 0f,
            translationY = 0f
        )

        assertEquals(250f, rect?.left)
        assertEquals(375f, rect?.top)
        assertEquals(500f, rect?.width)
        assertEquals(250f, rect?.height)
    }

    @Test
    fun `PDF match rect maps page points through the pillarboxed bitmap`() {
        // 100x200 pt page rendered at 2x into 200x400 px, fitted into a 400x400 viewport:
        // 100 px side bars, 2 px per point.
        val rects = pdfMatchHighlightRects(
            rects = listOf(PdfPageRect(10f, 20f, 50f, 40f)),
            pageWidthPoints = 100f,
            pageHeightPoints = 200f,
            viewportWidth = 400f,
            viewportHeight = 400f,
            bitmapWidth = 200,
            bitmapHeight = 400,
            scale = 1f,
            translationX = 0f,
            translationY = 0f
        )

        assertEquals(1, rects.size)
        assertClose(120f, rects[0].left)
        assertClose(40f, rects[0].top)
        assertClose(80f, rects[0].width)
        assertClose(40f, rects[0].height)
    }

    @Test
    fun `PDF match rect maps through the letterboxed bitmap`() {
        // Landscape page: the whole page must land exactly on the fitted frame (100 px top and bottom bars).
        val rects = pdfMatchHighlightRects(
            rects = listOf(PdfPageRect(0f, 0f, 200f, 100f)),
            pageWidthPoints = 200f,
            pageHeightPoints = 100f,
            viewportWidth = 400f,
            viewportHeight = 400f,
            bitmapWidth = 400,
            bitmapHeight = 200,
            scale = 1f,
            translationX = 0f,
            translationY = 0f
        )

        assertEquals(1, rects.size)
        assertClose(0f, rects[0].left)
        assertClose(100f, rects[0].top)
        assertClose(400f, rects[0].width)
        assertClose(200f, rects[0].height)
    }

    @Test
    fun `PDF match rect follows zoom and pan`() {
        // Same page as the pillarbox case, zoomed 2x and panned: frame becomes 400x800 at (10, -220).
        val rects = pdfMatchHighlightRects(
            rects = listOf(PdfPageRect(10f, 20f, 50f, 40f)),
            pageWidthPoints = 100f,
            pageHeightPoints = 200f,
            viewportWidth = 400f,
            viewportHeight = 400f,
            bitmapWidth = 200,
            bitmapHeight = 400,
            scale = 2f,
            translationX = 10f,
            translationY = -20f
        )

        assertEquals(1, rects.size)
        assertClose(50f, rects[0].left)
        assertClose(-140f, rects[0].top)
        assertClose(160f, rects[0].width)
        assertClose(80f, rects[0].height)
    }

    @Test
    fun `PDF match rects are clipped to the page and degenerate ones dropped`() {
        val rects = pdfMatchHighlightRects(
            rects = listOf(
                PdfPageRect(-10f, 0f, 50f, 10f),
                PdfPageRect(60f, 60f, 60f, 80f),
                PdfPageRect(70f, 10f, 20f, 30f),
                PdfPageRect(Float.NaN, 0f, 10f, 10f),
                PdfPageRect(200f, 0f, 300f, 10f)
            ),
            pageWidthPoints = 100f,
            pageHeightPoints = 100f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            bitmapWidth = 100,
            bitmapHeight = 100,
            scale = 1f,
            translationX = 0f,
            translationY = 0f
        )

        assertEquals(1, rects.size)
        assertClose(0f, rects[0].left)
        assertClose(50f, rects[0].width)
        assertClose(10f, rects[0].height)
    }

    @Test
    fun `PDF match rects are empty for an unusable page or viewport`() {
        val one = listOf(PdfPageRect(0f, 0f, 10f, 10f))
        assertTrue(pdfMatchHighlightRects(one, 0f, 100f, 100f, 100f, 100, 100, 1f, 0f, 0f).isEmpty())
        assertTrue(pdfMatchHighlightRects(one, 100f, 100f, 0f, 100f, 100, 100, 1f, 0f, 0f).isEmpty())
        assertTrue(pdfMatchHighlightRects(one, 100f, 100f, 100f, 100f, 0, 100, 1f, 0f, 0f).isEmpty())
        assertTrue(pdfMatchHighlightRects(emptyList(), 100f, 100f, 100f, 100f, 100, 100, 1f, 0f, 0f).isEmpty())
    }

    @Test
    fun `next match searches pages after the current one then wraps and skips the current page`() {
        assertEquals(listOf(4, 5, 1, 2), pdfSearchPageOrder(currentPage = 3, pageCount = 5))
        assertEquals(listOf(1, 2, 3, 4), pdfSearchPageOrder(currentPage = 5, pageCount = 5))
        assertEquals(listOf(2, 3), pdfSearchPageOrder(currentPage = 1, pageCount = 3))
        assertEquals(listOf(1, 2), pdfSearchPageOrder(currentPage = 99, pageCount = 3))
        assertTrue(pdfSearchPageOrder(currentPage = 1, pageCount = 1).isEmpty())
        assertTrue(pdfSearchPageOrder(currentPage = 1, pageCount = 0).isEmpty())
    }

    @Test
    fun `PDF search query and accessibility text`() {
        assertEquals("GSTIN", pdfSearchQuery("  GSTIN "))
        assertNull(pdfSearchQuery("x"))
        assertNull(pdfSearchQuery("   "))

        assertEquals("1 match highlighted on page 4", pdfMatchDescription(page = 4, matchCount = 1))
        assertEquals("3 matches highlighted on page 2", pdfMatchDescription(page = 2, matchCount = 3))
        assertNull(pdfMatchDescription(page = 2, matchCount = 0))
    }

    private fun assertClose(expected: Float, actual: Float) {
        assertTrue(kotlin.math.abs(expected - actual) < 0.01f, "expected $expected but was $actual")
    }
}
