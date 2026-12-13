package app.m0.core.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.db.Schema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class BackupManager(
    private val context: Context,
    private val dbHelper: M0DatabaseHelper? = null
) {

    suspend fun createBackup(passphrase: CharArray, targetUri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val encryptedBytes = buildEncryptedBackupBytes(passphrase)
            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                out.write(encryptedBytes)
                out.flush()
            } ?: error("Android could not open the destination for writing.")
        }
    }

    suspend fun createBackup(passphrase: CharArray, targetFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val encryptedBytes = buildEncryptedBackupBytes(passphrase)
            FileOutputStream(targetFile).use { it.write(encryptedBytes) }
        }
    }

    private fun buildEncryptedBackupBytes(passphrase: CharArray): ByteArray {
        // 1. Checkpoint WAL so all data is flushed into the primary DB file
        dbHelper?.checkpointWal()

        val dbFile = context.getDatabasePath(Schema.DB_NAME)
        require(dbFile.exists()) { "There is no MyMemo database to back up yet." }
        val thumbFiles = File(context.filesDir, "thumbs").listFiles()?.filter { it.isFile }.orEmpty()

        val counts = queryCounts()
        val manifest = BackupManifest(
            formatVersion = BackupCryptoEngine.FORMAT_VERSION.toInt(),
            schemaVersion = Schema.DB_VERSION,
            createdAtEpochMs = System.currentTimeMillis(),
            appVersion = appVersionName(),
            documentCount = counts?.documents,
            memoryCount = counts?.memories,
            entityCount = counts?.entities,
            chatCount = counts?.chats,
            thumbnailCount = thumbFiles.size
        )

        val payload = buildBackupPayload(dbFile, Schema.DB_NAME, thumbFiles, manifest)
        return BackupCryptoEngine.encryptPayload(payload, passphrase)
    }

    /**
     * Decrypts a backup and reads only its manifest, for the import preview. Nothing is restored
     * and no file on the phone changes. A wrong passphrase fails here, before the user confirms.
     */
    suspend fun readBackupManifest(sourceUri: Uri, passphrase: CharArray): Result<BackupManifest> = withContext(Dispatchers.IO) {
        runCatching {
            val encryptedBytes = context.contentResolver.openInputStream(sourceUri)?.use { it.readBytes() }
                ?: error("Android could not read the backup file.")
            manifestOf(encryptedBytes, passphrase)
        }
    }

    suspend fun readBackupManifest(sourceFile: File, passphrase: CharArray): Result<BackupManifest> = withContext(Dispatchers.IO) {
        runCatching { manifestOf(sourceFile.readBytes(), passphrase) }
    }

    private fun manifestOf(encryptedBytes: ByteArray, passphrase: CharArray): BackupManifest {
        val containerVersion = BackupCryptoEngine.formatVersionOf(encryptedBytes)
        val payload = BackupCryptoEngine.decryptPayload(encryptedBytes, passphrase)
        return readManifestFromPayload(payload, containerVersion)
    }

    suspend fun restoreBackup(sourceUri: Uri, passphrase: CharArray): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val encryptedBytes = context.contentResolver.openInputStream(sourceUri)?.use {
                it.readBytes()
            } ?: error("Android could not read the backup file.")
            applyEncryptedBackupBytes(encryptedBytes, passphrase)
        }
    }

    suspend fun restoreBackup(sourceFile: File, passphrase: CharArray): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val encryptedBytes = sourceFile.readBytes()
            applyEncryptedBackupBytes(encryptedBytes, passphrase)
        }
    }

    private fun applyEncryptedBackupBytes(encryptedBytes: ByteArray, passphrase: CharArray) {
        val containerVersion = BackupCryptoEngine.formatVersionOf(encryptedBytes)
        val payload = BackupCryptoEngine.decryptPayload(encryptedBytes, passphrase)

        BackupRestorer(
            dbFile = context.getDatabasePath(Schema.DB_NAME),
            dbEntryName = Schema.DB_NAME,
            thumbsDir = File(context.filesDir, "thumbs"),
            maxSchemaVersion = Schema.DB_VERSION,
            verifyStagedDb = ::verifyStagedDatabase,
            closeDb = {
                // Fold WAL frames into the main file first so the rollback copy is complete.
                dbHelper?.let { helper ->
                    runCatching { helper.checkpointWal() }
                    helper.close()
                }
            },
            // Re-open to run any forward migration and prove the restored file is usable.
            reopenDb = { dbHelper?.readableDatabase }
        ).restore(payload, containerVersion)
    }

    /** Header check (pure Kotlin, schema version in range) then a read-only SQLite open and integrity check. */
    private fun verifyStagedDatabase(staged: File) {
        verifySqliteHeader(staged, Schema.DB_VERSION)
        val db = try {
            SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READONLY)
        } catch (e: SQLiteException) {
            throw BackupFormatException("The database inside this backup cannot be opened, so nothing was restored.")
        }
        try {
            val integrity = db.rawQuery("PRAGMA quick_check(1)", null).use { if (it.moveToFirst()) it.getString(0) else null }
            if (integrity != "ok") {
                throw BackupFormatException("The database inside this backup failed its integrity check, so nothing was restored.")
            }
            val hasDocuments = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'documents'",
                null
            ).use { it.moveToFirst() }
            if (!hasDocuments) {
                throw BackupFormatException("The database inside this backup is not an MyMemo database, so nothing was restored.")
            }
        } catch (e: SQLiteException) {
            throw BackupFormatException("The database inside this backup cannot be read, so nothing was restored.")
        } finally {
            db.close()
        }
    }

    private class Counts(val documents: Int, val memories: Int, val entities: Int, val chats: Int)

    /** Null when no helper is attached or a query fails: the backup is still written, just without counts. */
    private fun queryCounts(): Counts? {
        val helper = dbHelper ?: return null
        return runCatching {
            val db = helper.readableDatabase
            fun count(sql: String): Int = db.rawQuery(sql, null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            Counts(
                documents = count("SELECT COUNT(*) FROM documents WHERE deleted_at IS NULL"),
                memories = count("SELECT COUNT(*) FROM memories WHERE deleted_at IS NULL"),
                entities = count("SELECT COUNT(*) FROM entities WHERE is_current = 1"),
                chats = count("SELECT COUNT(*) FROM chats WHERE deleted_at IS NULL")
            )
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun appVersionName(): String? =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
}
