package app.m0.core.data.backup

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream

/**
 * Applies a decrypted backup payload so that a failure at any point leaves the phone with the
 * database and thumbnails it had before.
 *
 * ```
 * 1. read the manifest, validate every entry name        (nothing on disk touched)
 * 2. write m0.db to m0.db.restore-tmp and thumbs to thumbs.restore-tmp, in the live directories
 * 3. verify the staged database (SQLite header, schema version, integrity)
 * 4. close the live database, drop its -wal/-shm, copy it to m0.db.pre-restore (rollback copy)
 * 5. atomic rename staged -> live for the database, then for thumbnails
 * 6. reopen the database; on any failure from 4 on, put the rollback copy back
 * ```
 * Staging lives next to the live files, so every rename stays on one filesystem and is atomic: the
 * live database path never points at a half-written file and never goes missing.
 *
 * Platform pieces are injected so the file logic runs in plain JVM tests:
 * [verifyStagedDb] opens the staged file read-only, [closeDb] / [reopenDb] drive the SQLiteOpenHelper.
 */
internal class BackupRestorer(
    private val dbFile: File,
    private val dbEntryName: String,
    thumbsDir: File,
    private val maxSchemaVersion: Int,
    private val verifyStagedDb: (File) -> Unit,
    private val closeDb: () -> Unit,
    private val reopenDb: () -> Unit
) {
    private val liveThumbs = thumbsDir.absoluteFile
    private val stagedDb = sibling(dbFile, ".restore-tmp")
    private val rollbackDb = sibling(dbFile, ".pre-restore")
    private val stagedThumbs = sibling(liveThumbs, ".restore-tmp")
    private val rollbackThumbs = sibling(liveThumbs, ".pre-restore")

    fun restore(payload: ByteArray, containerVersion: Int) {
        // Pass 1: reject the whole archive before any file is created.
        val manifest = readManifestFromPayload(payload, containerVersion)
        if (manifest.schemaVersion > maxSchemaVersion) {
            throw BackupFormatException(
                "This backup was made by a newer version of MyMemo (database version ${manifest.schemaVersion}; " +
                    "this app supports up to $maxSchemaVersion). Update MyMemo and try again."
            )
        }
        validateEntries(payload)

        // Pass 2: stage and verify. Live files are still untouched.
        discardLeftovers()
        try {
            stage(payload)
            verifyStagedDb(stagedDb)
        } catch (t: Throwable) {
            discardStaging()
            throw t
        } finally {
            // A read-only open of a WAL-mode file can leave sidecars named after the staged file.
            sidecars(stagedDb).forEach { it.delete() }
        }

        swapIn()
    }

    private fun validateEntries(payload: ByteArray) {
        var dbEntries = 0
        ZipInputStream(ByteArrayInputStream(payload)).use { zipIn ->
            var entry = zipIn.nextEntry
            while (entry != null) {
                when {
                    entry.name == dbEntryName -> dbEntries++
                    entry.name.startsWith(THUMBS_PREFIX) && entry.name != THUMBS_PREFIX ->
                        requireNotNull(resolveBackupThumbTarget(liveThumbs, entry.name)) {
                            "Backup entry escapes the thumbnail directory: ${entry.name}"
                        }
                }
                entry = zipIn.nextEntry
            }
        }
        if (dbEntries != 1) {
            throw BackupFormatException("This backup does not contain exactly one database, so it cannot be restored.")
        }
    }

    private fun stage(payload: ByteArray) {
        dbFile.absoluteFile.parentFile?.mkdirs()
        stagedThumbs.mkdirs()
        ZipInputStream(ByteArrayInputStream(payload)).use { zipIn ->
            var entry = zipIn.nextEntry
            while (entry != null) {
                if (entry.name == dbEntryName) {
                    FileOutputStream(stagedDb).use { out ->
                        zipIn.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                } else if (entry.name.startsWith(THUMBS_PREFIX) && !entry.isDirectory) {
                    resolveBackupThumbTarget(stagedThumbs, entry.name)?.let { target ->
                        FileOutputStream(target).use { zipIn.copyTo(it) }
                    }
                }
                entry = zipIn.nextEntry
            }
        }
    }

    private fun swapIn() {
        val hadDb = dbFile.exists()
        val hadThumbs = liveThumbs.exists()
        var dbReplaced = false
        var thumbsMovedAside = false
        var thumbsInstalled = false
        try {
            closeDb()
            // Stale frames from the old database must never be replayed onto the restored file.
            sidecars(dbFile).forEach { it.delete() }
            if (hadDb) Files.copy(dbFile.toPath(), rollbackDb.toPath(), StandardCopyOption.REPLACE_EXISTING)
            atomicMove(stagedDb, dbFile)
            dbReplaced = true
            if (hadThumbs) {
                atomicMove(liveThumbs, rollbackThumbs)
                thumbsMovedAside = true
            }
            atomicMove(stagedThumbs, liveThumbs)
            thumbsInstalled = true
            reopenDb()
        } catch (t: Throwable) {
            rollBack(hadDb, dbReplaced, thumbsMovedAside, thumbsInstalled)
            throw t
        } finally {
            discardStaging()
        }
        rollbackDb.delete()
        rollbackThumbs.deleteRecursively()
    }

    private fun rollBack(hadDb: Boolean, dbReplaced: Boolean, thumbsMovedAside: Boolean, thumbsInstalled: Boolean) {
        runCatching { closeDb() }
        if (dbReplaced) {
            runCatching {
                sidecars(dbFile).forEach { it.delete() }
                if (hadDb) atomicMove(rollbackDb, dbFile) else dbFile.delete()
            }
        }
        if (thumbsInstalled) runCatching { liveThumbs.deleteRecursively() }
        if (thumbsMovedAside) runCatching { atomicMove(rollbackThumbs, liveThumbs) }
        // If the swap happened and moving the copy back failed, the copy is the only old database left: keep it.
        if (!dbReplaced) rollbackDb.delete()
        runCatching { reopenDb() }
    }

    private fun discardLeftovers() {
        discardStaging()
        rollbackDb.delete()
        rollbackThumbs.deleteRecursively()
    }

    private fun discardStaging() {
        stagedDb.delete()
        sidecars(stagedDb).forEach { it.delete() }
        stagedThumbs.deleteRecursively()
    }

    private fun atomicMove(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun sidecars(db: File): List<File> = listOf(File(db.path + "-wal"), File(db.path + "-shm"))

    private fun sibling(file: File, suffix: String): File = File(file.absoluteFile.parentFile, file.name + suffix)
}
