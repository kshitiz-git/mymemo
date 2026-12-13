package app.m0.ingest.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FolderSyncPlannerTest {

    private fun document(
        id: Long,
        uri: String = "content://tree/doc$id",
        sizeBytes: Long = 100L,
        modifiedAt: Long? = 1_000L,
        sourceUnavailable: Boolean = false,
        passADone: Boolean = true
    ) = SyncDocument(id, uri, sizeBytes, modifiedAt, sourceUnavailable, passADone)

    // --- skip hashing when size and modified time match ---

    @Test
    fun `same size and modified time skips the read and keeps the document`() {
        assertEquals(
            7L,
            FolderSyncPlanner.unchangedDocumentId(listOf(document(7)), 100L, 1_000L)
        )
    }

    @Test
    fun `a different size is read`() {
        assertNull(FolderSyncPlanner.unchangedDocumentId(listOf(document(7)), 101L, 1_000L))
    }

    @Test
    fun `a different modified time is read`() {
        assertNull(FolderSyncPlanner.unchangedDocumentId(listOf(document(7)), 100L, 2_000L))
    }

    @Test
    fun `a file with no stored document is read`() {
        assertNull(FolderSyncPlanner.unchangedDocumentId(null, 100L, 1_000L))
        assertNull(FolderSyncPlanner.unchangedDocumentId(emptyList(), 100L, 1_000L))
    }

    @Test
    fun `two live documents at one URI force a read so the newer one can be resolved`() {
        assertNull(
            FolderSyncPlanner.unchangedDocumentId(listOf(document(7), document(8)), 100L, 1_000L)
        )
    }

    @Test
    fun `a provider that reports no modified time or no size is always read`() {
        assertNull(FolderSyncPlanner.unchangedDocumentId(listOf(document(7)), 100L, null))
        assertNull(FolderSyncPlanner.unchangedDocumentId(listOf(document(7)), 0L, 1_000L))
        assertNull(
            FolderSyncPlanner.unchangedDocumentId(listOf(document(7, modifiedAt = null)), 100L, 1_000L)
        )
    }

    @Test
    fun `a document whose source was unavailable is read again so it can recover`() {
        assertNull(
            FolderSyncPlanner.unchangedDocumentId(
                listOf(document(7, sourceUnavailable = true)),
                100L,
                1_000L
            )
        )
    }

    // --- documents whose file disappeared ---

    @Test
    fun `a document whose file is not in a finished listing is reported missing`() {
        val live = listOf(document(1, uri = "content://a"), document(2, uri = "content://b"))
        val plan = FolderSyncPlanner.missingDocuments(live, setOf("content://a"), enumerationComplete = true)
        assertEquals(listOf(2L), plan.documentIds)
        assertNull(plan.skippedReason)
    }

    @Test
    fun `nothing is reported missing when every file was seen`() {
        val live = listOf(document(1, uri = "content://a"))
        val plan = FolderSyncPlanner.missingDocuments(live, setOf("content://a"), enumerationComplete = true)
        assertEquals(emptyList(), plan.documentIds)
        assertNull(plan.skippedReason)
    }

    @Test
    fun `an incomplete listing never reports a document missing`() {
        val live = listOf(document(1, uri = "content://a"), document(2, uri = "content://b"))
        val plan = FolderSyncPlanner.missingDocuments(live, setOf("content://a"), enumerationComplete = false)
        assertEquals(emptyList(), plan.documentIds)
        assertNotNull(plan.skippedReason)
    }

    @Test
    fun `a listing with no files for a folder that holds documents is treated as unavailable storage`() {
        val live = listOf(document(1), document(2), document(3))
        val plan = FolderSyncPlanner.missingDocuments(live, emptySet(), enumerationComplete = true)
        assertEquals(emptyList(), plan.documentIds)
        assertNotNull(plan.skippedReason)
    }

    @Test
    fun `an empty folder with no documents has nothing to report`() {
        val plan = FolderSyncPlanner.missingDocuments(emptyList(), emptySet(), enumerationComplete = true)
        assertEquals(emptyList(), plan.documentIds)
        assertNull(plan.skippedReason)
    }

    @Test
    fun `a file that exists but could not be read still counts as seen`() {
        // The worker adds failed URIs to the seen set, so a read error never deletes a document.
        val live = listOf(document(1, uri = "content://locked"), document(2, uri = "content://gone"))
        val plan = FolderSyncPlanner.missingDocuments(live, setOf("content://locked"), enumerationComplete = true)
        assertEquals(listOf(2L), plan.documentIds)
    }

    // --- previous versions of changed files ---

    @Test
    fun `the old version is replaced once the new version finished Pass A`() {
        val live = listOf(
            document(1, uri = "content://report", passADone = true),
            document(2, uri = "content://report", passADone = true)
        )
        assertEquals(
            listOf(1L),
            FolderSyncPlanner.replacedDocumentIds(live, mapOf("content://report" to 2L))
        )
    }

    @Test
    fun `the old version stays while the new version is still unread`() {
        val live = listOf(
            document(1, uri = "content://report", passADone = true),
            document(2, uri = "content://report", passADone = false)
        )
        assertEquals(
            emptyList(),
            FolderSyncPlanner.replacedDocumentIds(live, mapOf("content://report" to 2L))
        )
    }

    @Test
    fun `an unchanged file replaces nothing`() {
        val live = listOf(document(1, uri = "content://report"))
        assertEquals(
            emptyList(),
            FolderSyncPlanner.replacedDocumentIds(live, mapOf("content://report" to 1L))
        )
    }

    @Test
    fun `a URI that was not read this scan replaces nothing`() {
        val live = listOf(
            document(1, uri = "content://report"),
            document(2, uri = "content://report")
        )
        assertEquals(emptyList(), FolderSyncPlanner.replacedDocumentIds(live, emptyMap()))
    }

    @Test
    fun `identical files that share one document do not replace each other`() {
        // Two files with the same bytes share document 1, whose URI points at the last one read.
        val live = listOf(document(1, uri = "content://copy-b"))
        val current = mapOf("content://copy-a" to 1L, "content://copy-b" to 1L)
        assertEquals(emptyList(), FolderSyncPlanner.replacedDocumentIds(live, current))
    }
}
