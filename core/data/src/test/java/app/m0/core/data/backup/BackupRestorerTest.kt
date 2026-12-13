package app.m0.core.data.backup

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupRestorerTest {

    @TempDir
    lateinit var root: File

    private lateinit var databases: File
    private lateinit var files: File
    private lateinit var liveDb: File
    private lateinit var liveThumbs: File

    private val events = mutableListOf<String>()
    private val oldDb = sqliteFile(userVersion = 8, pages = 3, fill = 0x11)
    private val newDb = sqliteFile(userVersion = 8, pages = 4, fill = 0x22)

    @BeforeEach
    fun setUp() {
        databases = File(root, "databases").apply { mkdirs() }
        files = File(root, "files").apply { mkdirs() }
        liveDb = File(databases, "m0.db").apply { writeBytes(oldDb) }
        File(databases, "m0.db-wal").writeText("old wal frames")
        File(databases, "m0.db-shm").writeText("old shm")
        liveThumbs = File(files, "thumbs").apply { mkdirs() }
        File(liveThumbs, "old1.webp").writeText("old thumb 1")
        File(liveThumbs, "42.webp").writeText("old thumb 42")
    }

    private fun restorer(
        verify: (File) -> Unit = { events += "verify" },
        reopen: () -> Unit = { events += "reopen" },
        db: File = liveDb,
        thumbs: File = liveThumbs
    ) = BackupRestorer(
        dbFile = db,
        dbEntryName = "m0.db",
        thumbsDir = thumbs,
        maxSchemaVersion = 8,
        verifyStagedDb = verify,
        closeDb = { events += "close" },
        reopenDb = reopen
    )

    @Test
    fun `restore replaces the database and thumbnails and leaves no staging files`() {
        val payload = payload(newDb, mapOf("42.webp" to "new thumb 42", "new2.webp" to "new thumb 2"))

        restorer().restore(payload, containerVersion = 2)

        assertArrayEquals(newDb, liveDb.readBytes())
        assertEquals(setOf("42.webp", "new2.webp"), liveThumbs.list()!!.toSet())
        assertEquals("new thumb 42", File(liveThumbs, "42.webp").readText())
        assertEquals(listOf("verify", "close", "reopen"), events)
        assertEquals(setOf("m0.db"), databases.list()!!.toSet(), "old -wal/-shm, staging and rollback files are gone")
        assertEquals(setOf("thumbs"), files.list()!!.toSet())
    }

    @Test
    fun `the staged database is verified while the live one is still untouched`() {
        var liveBytesDuringVerify: ByteArray? = null
        var verifiedFile: File? = null
        var walExistedDuringVerify = false

        restorer(verify = { staged ->
            verifiedFile = staged
            liveBytesDuringVerify = liveDb.readBytes()
            walExistedDuringVerify = File(databases, "m0.db-wal").exists()
            assertArrayEquals(newDb, staged.readBytes())
        }).restore(payload(newDb), 2)

        assertArrayEquals(oldDb, liveBytesDuringVerify)
        assertTrue(walExistedDuringVerify)
        assertEquals(databases, verifiedFile!!.parentFile, "staging is in the live directory so the rename is atomic")
    }

    @Test
    fun `a staged database that fails verification leaves everything as it was`() {
        val before = snapshot()

        val e = assertThrows(BackupFormatException::class.java) {
            restorer(verify = { throw BackupFormatException("corrupt") }).restore(payload(newDb, mapOf("a.webp" to "x")), 2)
        }

        assertEquals("corrupt", e.message)
        assertEquals(before, snapshot(), "live DB, WAL, SHM, thumbnails and directory listing unchanged")
        assertFalse("close" in events, "the live database connection was never closed")
    }

    @Test
    fun `a failure while writing the staged file leaves everything as it was`() {
        val before = snapshot()
        // A directory squatting on the staging path makes FileOutputStream fail mid-restore.
        File(databases, "m0.db.restore-tmp").mkdirs()
        File(databases, "m0.db.restore-tmp/blocker").writeText("x")

        assertThrows(Exception::class.java) { restorer().restore(payload(newDb), 2) }

        assertArrayEquals(oldDb, liveDb.readBytes())
        assertEquals("old wal frames", File(databases, "m0.db-wal").readText())
        assertEquals(before.filterKeys { !it.startsWith("databases/m0.db.restore-tmp") }, snapshot().filterKeys { !it.startsWith("databases/m0.db.restore-tmp") })
    }

    @Test
    fun `if reopening the restored database fails the previous database and thumbnails come back`() {
        val before = snapshot()
        var reopens = 0

        val e = assertThrows(IllegalStateException::class.java) {
            restorer(reopen = {
                reopens++
                if (reopens == 1) error("migration failed")
            }).restore(payload(newDb, mapOf("new.webp" to "n")), 2)
        }

        assertEquals("migration failed", e.message)
        assertArrayEquals(oldDb, liveDb.readBytes())
        assertEquals(setOf("old1.webp", "42.webp"), liveThumbs.list()!!.toSet())
        assertEquals(2, reopens, "rollback reopens the old database")
        assertEquals(before.filterKeys { !it.endsWith("-wal") && !it.endsWith("-shm") }, snapshot().filterKeys { !it.endsWith("-wal") && !it.endsWith("-shm") })
    }

    @Test
    fun `restoring onto a fresh install works, and a failed reopen there leaves no database behind`() {
        liveDb.delete()
        File(databases, "m0.db-wal").delete()
        File(databases, "m0.db-shm").delete()
        liveThumbs.deleteRecursively()

        restorer().restore(payload(newDb, mapOf("a.webp" to "a")), 2)
        assertArrayEquals(newDb, liveDb.readBytes())
        assertEquals("a", File(liveThumbs, "a.webp").readText())

        liveDb.delete()
        liveThumbs.deleteRecursively()
        assertThrows(IllegalStateException::class.java) {
            restorer(reopen = { error("boom") }).restore(payload(newDb, mapOf("a.webp" to "a")), 2)
        }
        assertFalse(liveDb.exists())
        assertFalse(liveThumbs.exists())
    }

    @Test
    fun `a zip-slip thumbnail entry is rejected before anything is touched`() {
        val before = snapshot()
        val evil = zip(
            "manifest.json" to manifestJson(8).toByteArray(),
            "m0.db" to newDb,
            "thumbs/../databases/m0.db" to "pwned".toByteArray()
        )

        assertThrows(IllegalArgumentException::class.java) { restorer().restore(evil, 2) }

        assertEquals(before, snapshot())
        assertTrue(events.isEmpty(), "no verify, close or reopen happened")
        assertArrayEquals(oldDb, liveDb.readBytes())
    }

    @Test
    fun `an archive without a database is rejected whole`() {
        val before = snapshot()
        val noDb = zip("manifest.json" to manifestJson(8).toByteArray(), "thumbs/a.webp" to "a".toByteArray())

        assertThrows(BackupFormatException::class.java) { restorer().restore(noDb, 2) }

        assertEquals(before, snapshot(), "the old code deleted -wal/-shm here and then wrote nothing")
        assertTrue(events.isEmpty())
    }

    @Test
    fun `an archive without a manifest is rejected`() {
        assertThrows(BackupFormatException::class.java) { restorer().restore(zip("m0.db" to newDb), 2) }
        assertArrayEquals(oldDb, liveDb.readBytes())
    }

    @Test
    fun `a backup from a newer schema is rejected before anything is touched`() {
        val before = snapshot()
        val newer = zip("manifest.json" to manifestJson(9).toByteArray(), "m0.db" to newDb)

        val e = assertThrows(BackupFormatException::class.java) { restorer().restore(newer, 2) }

        assertTrue(e.message!!.contains("newer version of MyMemo"))
        assertEquals(before, snapshot())
    }

    @Test
    fun `leftovers from a crashed earlier restore are cleaned up`() {
        File(databases, "m0.db.restore-tmp").writeText("half written")
        File(databases, "m0.db.restore-tmp-wal").writeText("x")
        File(databases, "m0.db.pre-restore").writeText("stale rollback")
        File(files, "thumbs.restore-tmp").mkdirs()
        File(files, "thumbs.restore-tmp/stale.webp").writeText("stale")
        File(files, "thumbs.pre-restore").mkdirs()

        restorer().restore(payload(newDb), 2)

        assertArrayEquals(newDb, liveDb.readBytes())
        assertEquals(setOf("m0.db"), databases.list()!!.toSet())
        assertEquals(setOf("thumbs"), files.list()!!.toSet())
        assertTrue(liveThumbs.list()!!.isEmpty())
    }

    @Test
    fun `a v1 backup with the old manifest restores through the same path`() {
        val v1Plain = zip(
            "manifest.json" to "{\n    \"schemaVersion\": 8,\n    \"createdAt\": 1731234567890\n}".toByteArray(),
            "m0.db" to newDb,
            "thumbs/v1.webp" to "v1 thumb".toByteArray()
        )
        val v1File = BackupCryptoEngine.encryptPayloadV1(v1Plain, "pw".toCharArray())

        val version = BackupCryptoEngine.formatVersionOf(v1File)
        val decrypted = BackupCryptoEngine.decryptPayload(v1File, "pw".toCharArray())
        val manifest = readManifestFromPayload(decrypted, version)
        restorer().restore(decrypted, version)

        assertEquals(1, manifest.formatVersion)
        assertNull(manifest.documentCount)
        assertArrayEquals(newDb, liveDb.readBytes())
        assertEquals("v1 thumb", File(liveThumbs, "v1.webp").readText())
    }

    @Test
    fun `the preview reads the manifest without needing a valid database entry`() {
        val manifest = BackupManifest(2, 8, 99L, "1.0.0", documentCount = 7, memoryCount = 3, entityCount = 20, chatCount = 2, thumbnailCount = 5)
        val dbFile = File(root, "src.db").apply { writeBytes(newDb) }
        val built = buildBackupPayload(dbFile, "m0.db", emptyList(), manifest)

        assertEquals(manifest, readManifestFromPayload(built, 2))
    }

    @Test
    fun `sqlite header check accepts current and older schema versions`() {
        assertEquals(8, verifySqliteHeader(sqliteFile(userVersion = 8, pages = 2).toFile(), 8))
        assertEquals(3, verifySqliteHeader(sqliteFile(userVersion = 3, pages = 2).toFile(), 8))
    }

    @Test
    fun `sqlite header check rejects non-sqlite, wrong schema, truncated and malformed files`() {
        fun check(bytes: ByteArray) = assertThrows(BackupFormatException::class.java) { verifySqliteHeader(bytes.toFile(), 8) }

        check(ByteArray(10))
        check(ByteArray(4096))
        check(sqliteFile(userVersion = 0, pages = 2))
        check(sqliteFile(userVersion = 9, pages = 2))
        check(sqliteFile(userVersion = 8, pages = 2).copyOf(4096 + 100))
        check(sqliteFile(userVersion = 8, pages = 2).also { ByteBuffer.wrap(it).putShort(16, 1000) })
        check(sqliteFile(userVersion = 8, pages = 2).also { it[0] = 'X'.code.toByte() })
    }

    // ---- helpers -------------------------------------------------------------------------------

    private fun ByteArray.toFile(): File = File.createTempFile("hdr", ".db", root).also { it.writeBytes(this) }

    /** A byte-level SQLite file header (4096-byte pages) that [verifySqliteHeader] can judge. */
    private fun sqliteFile(userVersion: Int, pages: Int, fill: Int = 0): ByteArray {
        val bytes = ByteArray(4096 * pages) { fill.toByte() }
        val header = ByteBuffer.wrap(bytes)
        "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).forEachIndexed { i, b -> bytes[i] = b }
        header.putShort(16, 4096)
        header.putInt(24, 1)
        header.putInt(28, pages)
        header.putInt(60, userVersion)
        header.putInt(92, 1)
        return bytes
    }

    private fun manifestJson(schema: Int) = "{\"schemaVersion\": $schema, \"createdAt\": 1}"

    private fun payload(db: ByteArray, thumbs: Map<String, String> = emptyMap()): ByteArray =
        zip(
            *buildList {
                add("manifest.json" to manifestJson(8).toByteArray())
                add("m0.db" to db)
                thumbs.forEach { (name, text) -> add("thumbs/$name" to text.toByteArray()) }
            }.toTypedArray()
        )

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Relative path -> content hash for every file under [root], so "unchanged" is one assertEquals. */
    private fun snapshot(): Map<String, String> =
        root.walkTopDown().filter { it.isFile }.associate { f ->
            f.relativeTo(root).invariantSeparatorsPath to java.security.MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        }
}
