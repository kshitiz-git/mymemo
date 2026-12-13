package app.m0.ingest.engine

/**
 * What the index holds for one live (not soft-deleted) file document of a selected folder. A
 * document is one row per SHA-256 with exactly one current source `uri`; there is no separate
 * sources table, so identical files share a row whose `uri` points at the last one discovered.
 */
internal data class SyncDocument(
    val id: Long,
    val uri: String,
    val sizeBytes: Long,
    val modifiedAt: Long?,
    /** The last read of this source failed because access was revoked or the file vanished. */
    val sourceUnavailable: Boolean,
    val passADone: Boolean
)

/** Documents to hide because their file is gone, or the reason nothing may be hidden this scan. */
internal data class MissingPlan(val documentIds: List<Long>, val skippedReason: String? = null)

/**
 * The pure decisions behind automatic folder sync, kept free of Android so they can be unit tested.
 * The worker feeds them what the folder listing and the database say and acts on the answer.
 */
internal object FolderSyncPlanner {

    /**
     * Returns the document id to keep when the file at a URI is unchanged and need not be hashed,
     * else null (hash it). Skipping needs exactly one live row for the URI, a provider that reports
     * both size and modified time, and both equal to what was stored. Anything doubtful hashes: the
     * cost of a wrong "unchanged" is a stale index, the cost of a wrong "changed" is one file read.
     */
    fun unchangedDocumentId(
        known: List<SyncDocument>?,
        providerSizeBytes: Long,
        providerModifiedAt: Long?
    ): Long? {
        val only = known?.singleOrNull() ?: return null
        if (only.sourceUnavailable) return null
        if (providerSizeBytes <= 0L || providerModifiedAt == null || only.modifiedAt == null) return null
        return only.id.takeIf { only.sizeBytes == providerSizeBytes && only.modifiedAt == providerModifiedAt }
    }

    /**
     * Documents of a folder whose file was not seen in a finished listing. Nothing is returned when
     * the listing was incomplete (a directory failed, the provider was still loading, access was
     * revoked), and nothing when it found no files at all while the folder holds documents: an
     * unmounted card or a revoked grant looks exactly like an emptied folder, and wiping a whole
     * folder on that guess is not recoverable without re-reading every file.
     */
    fun missingDocuments(
        live: List<SyncDocument>,
        seenUris: Set<String>,
        enumerationComplete: Boolean
    ): MissingPlan {
        if (!enumerationComplete) return MissingPlan(emptyList(), "folder listing was incomplete")
        if (seenUris.isEmpty() && live.isNotEmpty()) {
            return MissingPlan(emptyList(), "folder listing returned no files for ${live.size} known document(s)")
        }
        return MissingPlan(live.filter { it.uri !in seenUris }.map { it.id })
    }

    /**
     * Old versions of files whose content changed. [currentDocumentIdByUri] maps each file URI that
     * was read this scan to the document holding its current content. A live document at the same
     * URI with another id is the previous version. It is only replaced once the new version has
     * finished Pass A, so a failed or interrupted read never leaves the file with no searchable text.
     */
    fun replacedDocumentIds(
        live: List<SyncDocument>,
        currentDocumentIdByUri: Map<String, Long>
    ): List<Long> {
        val passADoneById = live.associate { it.id to it.passADone }
        return live.filter { document ->
            val currentId = currentDocumentIdByUri[document.uri]
            currentId != null && currentId != document.id && passADoneById[currentId] == true
        }.map { it.id }
    }
}
