"""One-off patch (2026-11-27): files imported one by one get the same MIME normalisation as folder
scans, and a user's import replaces a scan that is only waiting out a retry backoff.
Run from the repository root: python -I scripts/patch_ingest_queue.py
"""
from pathlib import Path


def patch(path, pairs):
    p = Path(path)
    s = p.read_bytes().decode("utf-8")
    for a, b in pairs:
        assert s.count(a) == 1, (path, a[:70])
        s = s.replace(a, b)
    p.write_bytes(s.encode("utf-8"))
    print("patched", path)


patch("ingest/src/main/java/app/m0/ingest/scanner/DocumentScanner.kt", [(
    "    fun isSupportedMimeType(mimeType: String): Boolean =",
    """    /**
     * The reader type for a row waiting for Pass A. A file picked one by one is stored with the
     * provider's own MIME type ("text/markdown", "text/comma-separated-values", or a generic
     * "application/octet-stream"), and Pass A sent every type it did not recognise to the image
     * reader: Markdown and CSV notes failed as "could not decode this image format" and were retried
     * every 15 minutes (emulator, 2026-11-27). Folder scans already normalise through
     * [supportedMimeType]; this applies the same rule to stored rows.
     */
    fun passAMimeType(storedMimeType: String?, displayName: String?): String =
        supportedMimeType(storedMimeType, displayName) ?: storedMimeType ?: "application/octet-stream"

    fun isSupportedMimeType(mimeType: String): Boolean =""")])

patch("ingest/src/main/java/app/m0/ingest/worker/IngestionWorker.kt", [(
    "                            mimeType = cursor.getString(2),\n",
    "                            mimeType = DocumentScanner.passAMimeType(cursor.getString(2), cursor.getString(1)),\n")])

patch("ingest/src/main/java/app/m0/ingest/worker/IngestionScheduler.kt", [
    ("""        val request = requestBuilder.build()

        WorkManager.getInstance(appContext).enqueueUniqueWork(
            UNIQUE_SCAN_WORK,
            // Keep one rescan behind an active scan; KEEP would discard a folder-selection change
            // made after the active worker captured its selected-tree snapshot.
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }
""", """        val request = requestBuilder.build()
        val policy = if (expedited) {
            // A user's import must not wait behind a scan that is only sitting out a retry backoff
            // (15, 30, 60 ... minutes): on 2026-11-27 two new files waited 11 minutes for one
            // unreadable file's retry. Same rule as refreshQueuedScan: replace a queued scan, never
            // a running one. Callers are off the main thread (the query blocks briefly).
            val states = runCatching {
                WorkManager.getInstance(appContext).getWorkInfosForUniqueWork(UNIQUE_SCAN_WORK).get().map { it.state }
            }.getOrDefault(emptyList())
            userScanPolicy(states)
        } else {
            // Keep one rescan behind an active scan; KEEP would discard a folder-selection change
            // made after the active worker captured its selected-tree snapshot.
            ExistingWorkPolicy.APPEND_OR_REPLACE
        }

        WorkManager.getInstance(appContext).enqueueUniqueWork(UNIQUE_SCAN_WORK, policy, request)
    }
"""),
    ("""class IngestionScheduler(""", """/**
 * The policy for a scan the user asked for: wait behind a scan that is running (it may have captured
 * the folders before a change), otherwise replace whatever is queued so the new work starts now.
 */
internal fun userScanPolicy(existing: List<WorkInfo.State>): ExistingWorkPolicy =
    if (existing.any { it == WorkInfo.State.RUNNING }) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE

class IngestionScheduler("""),
])

patch("app/src/main/java/app/m0/ui/shared/SharedScreens.kt", [(
    """    app.ingestionScheduler.enqueueScan(expedited = true)
    return withContext(Dispatchers.IO) {""",
    """    withContext(Dispatchers.IO) { app.ingestionScheduler.enqueueScan(expedited = true) }
    return withContext(Dispatchers.IO) {""")])
