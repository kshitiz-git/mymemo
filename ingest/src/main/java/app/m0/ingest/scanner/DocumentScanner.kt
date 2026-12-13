package app.m0.ingest.scanner

import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

object DocumentScanner {

    const val MAX_FILE_SIZE_BYTES = 50 * 1024 * 1024L // 50 MB
    const val MAX_PLAIN_TEXT_BYTES = 1 * 1024 * 1024L // 1 MiB

    /**
     * Hashes an input stream without retaining its content. The byte count is checked while
     * reading because SAF providers are allowed to report an unknown or stale document length.
     */
    fun computeSha256AndSize(inputStream: InputStream): HashResult {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var totalBytes = 0L
        var bytesRead: Int
        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
            totalBytes += bytesRead
            if (totalBytes > MAX_FILE_SIZE_BYTES) {
                throw FileTooLargeException(totalBytes)
            }
            digest.update(buffer, 0, bytesRead)
        }
        val hashBytes = digest.digest()
        return HashResult(
            sha256 = hashBytes.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) },
            sizeBytes = totalBytes
        )
    }

    fun computeSha256(inputStream: InputStream): String = computeSha256AndSize(inputStream).sha256

    /**
     * Returns the exact MIME form supported by the local extractors. Providers frequently return
     * null or application/octet-stream for perfectly ordinary files, so a conservative extension
     * fallback is used only for the formats we explicitly support.
     */
    fun supportedMimeType(providerMimeType: String?, displayName: String?): String? {
        val mimeType = providerMimeType?.lowercase(Locale.US)?.trim()
        if (mimeType in SUPPORTED_MIME_TYPES) return mimeType
        // Markdown and CSV are text the plain-text reader already handles; they were skipped as
        // unsupported, so a .md note or a .csv expense sheet never reached search.
        if (mimeType in PLAIN_TEXT_ALIASES) return "text/plain"

        return when (displayName?.substringAfterLast('.', "")?.lowercase(Locale.US)) {
            "pdf" -> "application/pdf"
            "txt", "md", "markdown", "csv", "tsv" -> "text/plain"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "docx", "doc" -> MIME_DOCX
            "xlsx", "xls" -> MIME_XLSX
            "pptx", "ppt" -> MIME_PPTX
            else -> null
        }
    }

    /**
     * The reader type for a row waiting for Pass A. A file picked one by one is stored with the
     * provider's own MIME type ("text/markdown", "text/comma-separated-values", or a generic
     * "application/octet-stream"), and Pass A sent every type it did not recognise to the image
     * reader: Markdown and CSV notes failed as "could not decode this image format" and were retried
     * every 15 minutes (emulator, 2026-11-27). Folder scans already normalise through
     * [supportedMimeType]; this applies the same rule to stored rows.
     */
    fun passAMimeType(storedMimeType: String?, displayName: String?): String =
        supportedMimeType(storedMimeType, displayName) ?: storedMimeType ?: "application/octet-stream"

    fun isSupportedMimeType(mimeType: String): Boolean =
        mimeType.lowercase(Locale.US) in SUPPORTED_MIME_TYPES

    fun isSizeAllowed(sizeBytes: Long): Boolean {
        return sizeBytes in 1..MAX_FILE_SIZE_BYTES
    }

    /** Plain text is retained in memory for deterministic local extraction, so use a byte cap. */
    fun isPlainTextSizeAllowed(sizeBytes: Long): Boolean =
        sizeBytes in 1..MAX_PLAIN_TEXT_BYTES

    data class HashResult(val sha256: String, val sizeBytes: Long)

    class FileTooLargeException(actualSizeBytes: Long) : IllegalArgumentException(
        "File exceeds the 50 MB import limit (read $actualSizeBytes bytes)"
    )

    const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    const val MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"

    private val PLAIN_TEXT_ALIASES = setOf(
        "text/markdown", "text/x-markdown", "text/csv", "text/comma-separated-values",
        "text/tab-separated-values"
    )

    private val SUPPORTED_MIME_TYPES = setOf(
        "application/pdf",
        "text/plain",
        "image/jpeg",
        "image/png",
        "image/webp",
        "image/heic",
        "image/heif",
        MIME_DOCX,
        MIME_XLSX,
        MIME_PPTX,
        "application/msword",
        "application/vnd.ms-excel",
        "application/vnd.ms-powerpoint"
    )
}
