package app.m0.core.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal const val MANIFEST_ENTRY = "manifest.json"
internal const val THUMBS_PREFIX = "thumbs/"

/**
 * Builds the plaintext zip (Deflate) that gets encrypted: manifest first so a preview can stop
 * reading right after it, then the database, then thumbnails.
 */
internal fun buildBackupPayload(dbFile: File, dbEntryName: String, thumbFiles: List<File>, manifest: BackupManifest): ByteArray {
    val byteOut = ByteArrayOutputStream()
    ZipOutputStream(byteOut).use { zipOut ->
        zipOut.putNextEntry(ZipEntry(MANIFEST_ENTRY))
        zipOut.write(manifest.toJson().toByteArray(Charsets.UTF_8))
        zipOut.closeEntry()

        zipOut.putNextEntry(ZipEntry(dbEntryName))
        FileInputStream(dbFile).use { it.copyTo(zipOut) }
        zipOut.closeEntry()

        thumbFiles.forEach { thumb ->
            zipOut.putNextEntry(ZipEntry(THUMBS_PREFIX + thumb.name))
            FileInputStream(thumb).use { it.copyTo(zipOut) }
            zipOut.closeEntry()
        }
    }
    return byteOut.toByteArray()
}

/**
 * Reads only `manifest.json` out of a decrypted payload and stops there; the database entry is
 * never inflated. [containerVersion] fills in manifests that predate `formatVersion`.
 */
internal fun readManifestFromPayload(payload: ByteArray, containerVersion: Int): BackupManifest {
    ZipInputStream(ByteArrayInputStream(payload)).use { zipIn ->
        var entry = zipIn.nextEntry
        while (entry != null) {
            if (entry.name == MANIFEST_ENTRY) {
                val json = zipIn.readNBytesCapped(MAX_MANIFEST_BYTES).toString(Charsets.UTF_8)
                return BackupManifest.fromJson(json, containerVersion)
            }
            entry = zipIn.nextEntry
        }
    }
    throw BackupFormatException("This backup has no manifest, so it is not a complete MyMemo backup.")
}

private const val MAX_MANIFEST_BYTES = 64 * 1024

private fun ZipInputStream.readNBytesCapped(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        out.write(buffer, 0, read)
        if (out.size() > limit) throw BackupFormatException("This backup's manifest is unreasonably large.")
    }
    return out.toByteArray()
}

/**
 * Maps a `thumbs/<name>` archive entry to a file directly inside [thumbsDir]. Returns null for an
 * empty name, a nested path, or anything that resolves outside the directory ("zip slip").
 */
internal fun resolveBackupThumbTarget(thumbsDir: File, entryName: String): File? {
    val fileName = entryName.removePrefix(THUMBS_PREFIX)
    if (fileName.isEmpty() || fileName.contains('/') || fileName.contains('\\')) return null
    val target = File(thumbsDir, fileName)
    val root = thumbsDir.canonicalFile
    return target.takeIf { it.canonicalFile.parentFile == root }
}

/**
 * Structural check of a SQLite file without opening it: the 16-byte magic, a sane page size, a file
 * at least as long as the header's page count says, and `user_version` (offset 60) in
 * `1..maxSchemaVersion`. Returns the file's schema version.
 *
 * M0 stores its schema version in `PRAGMA user_version` (SQLiteOpenHelper), so this is the same
 * number the database helper would read. An older version is allowed because the helper's
 * forward-only migrations upgrade it on first open; a newer one is refused because this app would
 * have to downgrade it.
 */
internal fun verifySqliteHeader(file: File, maxSchemaVersion: Int): Int {
    val header = ByteArray(SQLITE_HEADER_BYTES)
    val fileLength = file.length()
    try {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < SQLITE_HEADER_BYTES) {
                throw BackupFormatException("The database inside this backup is not a SQLite file.")
            }
            raf.readFully(header)
        }
    } catch (e: IOException) {
        throw BackupFormatException("The database inside this backup could not be read.")
    }

    if (!header.copyOfRange(0, SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC)) {
        throw BackupFormatException("The database inside this backup is not a SQLite file.")
    }
    val buffer = ByteBuffer.wrap(header)
    val rawPageSize = buffer.getShort(16).toInt() and 0xFFFF
    val pageSize = if (rawPageSize == 1) 65536 else rawPageSize
    if (pageSize < 512 || pageSize > 65536 || (pageSize and (pageSize - 1)) != 0) {
        throw BackupFormatException("The database inside this backup has an invalid page size.")
    }
    val changeCounter = buffer.getInt(24)
    val pageCount = buffer.getInt(28).toLong() and 0xFFFFFFFFL
    val versionValidFor = buffer.getInt(92)
    if (pageCount > 0 && versionValidFor == changeCounter && fileLength < pageCount * pageSize) {
        throw BackupFormatException("The database inside this backup is truncated.")
    }

    val schemaVersion = buffer.getInt(60)
    if (schemaVersion < 1) {
        throw BackupFormatException("The database inside this backup is not an MyMemo database.")
    }
    if (schemaVersion > maxSchemaVersion) {
        throw BackupFormatException(
            "This backup was made by a newer version of MyMemo (database version $schemaVersion; " +
                "this app supports up to $maxSchemaVersion). Update MyMemo and try again."
        )
    }
    return schemaVersion
}

private const val SQLITE_HEADER_BYTES = 100
private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
