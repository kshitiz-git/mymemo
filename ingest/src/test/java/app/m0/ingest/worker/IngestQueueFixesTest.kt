package app.m0.ingest.worker

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import app.m0.ingest.scanner.DocumentScanner
import kotlin.test.Test
import kotlin.test.assertEquals

/** 2026-11-27: Markdown/CSV picked one by one went to the image reader, and new imports waited behind a backoff. */
class IngestQueueFixesTest {

    @Test
    fun storedProviderTypesOfTextFilesReadAsPlainText() {
        assertEquals("text/plain", DocumentScanner.passAMimeType("text/markdown", "Gym_Membership.md"))
        assertEquals("text/plain", DocumentScanner.passAMimeType("text/comma-separated-values", "Expenses.csv"))
        assertEquals("text/plain", DocumentScanner.passAMimeType("application/octet-stream", "notes.md"))
        assertEquals("text/plain", DocumentScanner.passAMimeType(null, "notes.txt"))
    }

    @Test
    fun supportedTypesAreUnchanged() {
        assertEquals("image/jpeg", DocumentScanner.passAMimeType("image/jpeg", "PUC.jpg"))
        assertEquals("application/pdf", DocumentScanner.passAMimeType("application/pdf", "bill.pdf"))
        assertEquals("text/plain", DocumentScanner.passAMimeType("text/plain", "PAN_Card.txt"))
    }

    @Test
    fun anUnknownTypeKeepsItsStoredValue() {
        assertEquals("application/zip", DocumentScanner.passAMimeType("application/zip", "archive.zip"))
        assertEquals("application/octet-stream", DocumentScanner.passAMimeType(null, "unknown.bin"))
    }

    @Test
    fun aUserScanReplacesAQueuedScanButWaitsForARunningOne() {
        assertEquals(ExistingWorkPolicy.REPLACE, userScanPolicy(emptyList()))
        assertEquals(ExistingWorkPolicy.REPLACE, userScanPolicy(listOf(WorkInfo.State.ENQUEUED)))
        assertEquals(ExistingWorkPolicy.REPLACE, userScanPolicy(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)))
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, userScanPolicy(listOf(WorkInfo.State.RUNNING)))
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, userScanPolicy(listOf(WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)))
    }
}
