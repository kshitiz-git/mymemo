package app.m0.core.data.repository

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DocumentPreviewIdTest {

    @Test
    fun `only a canonical document id reaches the preview database query`() {
        assertEquals(42L, "doc_42".previewDocumentNumericIdOrNull())
        assertNull("42".previewDocumentNumericIdOrNull())
        assertNull("doc_".previewDocumentNumericIdOrNull())
        assertNull("doc_42?uri=content://untrusted".previewDocumentNumericIdOrNull())
        assertNull("mem_42".previewDocumentNumericIdOrNull())
    }
}
