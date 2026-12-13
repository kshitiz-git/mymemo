package app.m0.ingest.scanner

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.ArrayDeque

/** One file of a SAF tree, with the metadata its directory listing already carried. */
data class SafFileEntry(
    val uri: Uri,
    val displayName: String,
    val mimeType: String?,
    /** 0 when the provider does not report a size. */
    val sizeBytes: Long,
    /** Epoch milliseconds; 0 when the provider does not report one. */
    val lastModified: Long
)

/**
 * Iterative, local-only traversal of a persisted SAF tree. It hands the caller metadata, never
 * bytes, so scanning never copies a user's original file.
 *
 * It queries each directory once through [DocumentsContract] instead of through DocumentFile. A
 * DocumentFile property (name, type, length, modified time) is one provider query each, so listing
 * a folder that way costs several queries per file; and DocumentFile.listFiles swallows a failed
 * query and returns an empty array, which makes a revoked grant or an unmounted card look like an
 * emptied folder. Here a failed listing is an exception and is reported.
 */
class SafTreeEnumerator(
    private val context: Context
) {

    /**
     * Calls [onFile] for every file and [onFailure] for anything that could not be read.
     *
     * @return true only when every directory of the tree was listed in full. False means files may
     * exist that were never reported, so the caller must not conclude that an unseen file is gone.
     */
    suspend fun enumerate(
        treeUri: Uri,
        onFile: suspend (SafFileEntry) -> Unit,
        onFailure: suspend (uri: String, displayName: String, reason: String) -> Unit
    ): Boolean {
        val rootDocumentId = try {
            // Same resolution as DocumentFile.fromTreeUri, so persisted URIs keep resolving.
            var documentId = DocumentsContract.getTreeDocumentId(treeUri)
            if (DocumentsContract.isDocumentUri(context, treeUri)) {
                documentId = DocumentsContract.getDocumentId(treeUri)
            }
            documentId
        } catch (failure: Exception) {
            onFailure(treeUri.toString(), treeUri.toString(), failure.safeMessage())
            return false
        }

        var complete = true
        val pending = ArrayDeque<Directory>()
        val visited = mutableSetOf<String>()
        pending.add(Directory(rootDocumentId, treeUri.toString(), isRoot = true))

        while (pending.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val directory = pending.removeLast()
            if (!visited.add(directory.documentId)) continue

            val listing = try {
                listChildren(treeUri, directory.documentId)
            } catch (failure: Exception) {
                complete = false
                // A root failure revokes the whole selected source, so it is reported under the
                // selected tree's own URI; a child directory is reported under its own URI.
                val failedUri = if (directory.isRoot) {
                    treeUri
                } else {
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, directory.documentId)
                }
                onFailure(failedUri.toString(), directory.displayName, failure.safeMessage())
                continue
            }
            if (!listing.complete) complete = false

            for (child in listing.children) {
                currentCoroutineContext().ensureActive()
                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.documentId)
                when {
                    child.mimeType == Document.MIME_TYPE_DIR -> pending.addLast(
                        Directory(child.documentId, child.displayName.ifBlank { "Unnamed folder" }, isRoot = false)
                    )

                    !child.mimeType.isNullOrEmpty() -> onFile(
                        SafFileEntry(
                            uri = childUri,
                            displayName = child.displayName,
                            mimeType = child.mimeType,
                            sizeBytes = child.sizeBytes,
                            lastModified = child.lastModified
                        )
                    )

                    else -> onFailure(
                        childUri.toString(),
                        child.displayName.ifBlank { "Unnamed document" },
                        "SAF provider did not expose this item as a readable file"
                    )
                }
            }
        }
        return complete
    }

    private fun listChildren(treeUri: Uri, parentDocumentId: String): Listing {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val cursor = context.contentResolver.query(childrenUri, CHILD_PROJECTION, null, null, null)
            ?: throw IllegalStateException("The storage provider did not answer the directory listing")
        return cursor.use { rows ->
            val extras = rows.extras
            extras?.getString(DocumentsContract.EXTRA_ERROR)?.let { error ->
                throw IllegalStateException("The storage provider reported an error: $error")
            }
            // A cloud provider can answer with the part of a directory it has fetched so far.
            val stillLoading = extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) == true
            val children = buildList {
                while (rows.moveToNext()) {
                    val documentId = rows.getString(0) ?: continue
                    add(
                        Child(
                            documentId = documentId,
                            displayName = rows.getString(1).orEmpty(),
                            mimeType = rows.getString(2),
                            sizeBytes = if (rows.isNull(3)) 0L else rows.getLong(3),
                            lastModified = if (rows.isNull(4)) 0L else rows.getLong(4)
                        )
                    )
                }
            }
            Listing(children, complete = !stillLoading)
        }
    }

    private fun Exception.safeMessage(): String =
        (message ?: javaClass.simpleName).take(MAX_FAILURE_REASON_LENGTH)

    private class Directory(val documentId: String, val displayName: String, val isRoot: Boolean)

    private class Child(
        val documentId: String,
        val displayName: String,
        val mimeType: String?,
        val sizeBytes: Long,
        val lastModified: Long
    )

    private class Listing(val children: List<Child>, val complete: Boolean)

    private companion object {
        const val MAX_FAILURE_REASON_LENGTH = 500
        val CHILD_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED
        )
    }
}
