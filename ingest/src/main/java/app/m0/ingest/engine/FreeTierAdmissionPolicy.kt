package app.m0.ingest.engine

/**
 * Keeps the free cap decision independent from storage so edge cases are testable without an
 * Android database. The database transaction owns the count and SHA lookup used as inputs.
 */
internal object FreeTierAdmissionPolicy {
    const val MAX_FREE_IMPORTED_DOCUMENTS = 100

    fun permitsDiscovery(
        hasExistingSha: Boolean,
        activeImportedDocumentCount: Int,
        hasVerifiedProEntitlement: Boolean
    ): Boolean {
        require(activeImportedDocumentCount >= 0) { "Imported document count cannot be negative" }
        return hasExistingSha ||
            hasVerifiedProEntitlement ||
            activeImportedDocumentCount < MAX_FREE_IMPORTED_DOCUMENTS
    }
}
