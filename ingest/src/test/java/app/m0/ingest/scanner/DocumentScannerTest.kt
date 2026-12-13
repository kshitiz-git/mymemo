package app.m0.ingest.scanner

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DocumentScannerTest {

    @Test
    fun hashesStreamWithoutRetainingSourceContent() {
        val result = DocumentScanner.computeSha256AndSize(ByteArrayInputStream("M0 local only".toByteArray()))

        assertEquals(13, result.sizeBytes)
        assertEquals("b3efd86c2ec824dd06edef203c94e3bcf40d68b60189ef473144d13e8d0fce9f", result.sha256)
    }

    @Test
    fun supportsOnlyLocallyDecodableFormatsWithConservativeExtensionFallback() {
        assertEquals("application/pdf", DocumentScanner.supportedMimeType(null, "statement.pdf"))
        assertEquals("image/heic", DocumentScanner.supportedMimeType("image/heic", "scan.heic"))
        assertEquals("text/plain", DocumentScanner.supportedMimeType("application/octet-stream", "notes.txt"))
        assertEquals(DocumentScanner.MIME_DOCX, DocumentScanner.supportedMimeType(null, "report.docx"))
        assertEquals(DocumentScanner.MIME_XLSX, DocumentScanner.supportedMimeType(null, "accounts.xlsx"))
        assertEquals(DocumentScanner.MIME_PPTX, DocumentScanner.supportedMimeType(null, "pitch.pptx"))
        assertEquals(null, DocumentScanner.supportedMimeType("image/svg+xml", "logo.svg"))
        // Read as plain text: both were skipped as unsupported on the phone, 2026-11-22.
        assertEquals("text/plain", DocumentScanner.supportedMimeType("text/markdown", "Notes.md"))
        assertEquals("text/plain", DocumentScanner.supportedMimeType("text/comma-separated-values", "Expenses.csv"))
        assertEquals("text/plain", DocumentScanner.supportedMimeType(null, "expenses.csv"))
        assertTrue(DocumentScanner.isSizeAllowed(1))
        assertFalse(DocumentScanner.isSizeAllowed(0))
    }

    @Test
    fun enforcesPlainTextLimitInBytes() {
        assertTrue(DocumentScanner.isPlainTextSizeAllowed(DocumentScanner.MAX_PLAIN_TEXT_BYTES))
        assertFalse(DocumentScanner.isPlainTextSizeAllowed(DocumentScanner.MAX_PLAIN_TEXT_BYTES + 1L))
    }
}
