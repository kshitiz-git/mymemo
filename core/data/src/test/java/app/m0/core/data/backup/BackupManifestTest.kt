package app.m0.core.data.backup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BackupManifestTest {

    @Test
    fun `manifest with counts round trips through JSON`() {
        val manifest = BackupManifest(
            formatVersion = 2,
            schemaVersion = 8,
            createdAtEpochMs = 1_731_234_567_890L,
            appVersion = "1.0.0-personal",
            documentCount = 128,
            memoryCount = 54,
            entityCount = 311,
            chatCount = 12,
            thumbnailCount = 120
        )

        assertEquals(manifest, BackupManifest.fromJson(manifest.toJson(), containerVersion = 2))
    }

    @Test
    fun `an app version with quotes, backslashes and control characters survives`() {
        val manifest = BackupManifest(2, 8, 1L, appVersion = "v\"1\"\\x\n\u0001 \u0939\u093F")

        assertEquals(manifest.appVersion, BackupManifest.fromJson(manifest.toJson(), 2).appVersion)
    }

    @Test
    fun `unknown counts are omitted, never written as zero`() {
        val json = BackupManifest(2, 8, 5L).toJson()

        assertFalse(json.contains("documents"))
        assertFalse(json.contains("memories"))
        val parsed = BackupManifest.fromJson(json, 2)
        assertNull(parsed.documentCount)
        assertNull(parsed.thumbnailCount)
    }

    @Test
    fun `a manifest written by the v1 code still parses and takes its version from the header`() {
        // Exactly what the old buildEncryptedBackupBytes produced (trimIndent of the raw string).
        val legacy = "{\n    \"schemaVersion\": 8,\n    \"createdAt\": 1731234567890\n}"

        val parsed = BackupManifest.fromJson(legacy, containerVersion = 1)

        assertEquals(1, parsed.formatVersion)
        assertEquals(8, parsed.schemaVersion)
        assertEquals(1_731_234_567_890L, parsed.createdAtEpochMs)
        assertNull(parsed.documentCount)
        assertNull(parsed.appVersion)
    }

    @Test
    fun `a manifest without a usable schema version is rejected`() {
        assertThrows(BackupFormatException::class.java) { BackupManifest.fromJson("{\"createdAt\": 1}", 2) }
        assertThrows(BackupFormatException::class.java) { BackupManifest.fromJson("{\"schemaVersion\": 0}", 2) }
        assertThrows(BackupFormatException::class.java) { BackupManifest.fromJson("not json", 2) }
    }

    @Test
    fun `out of range counts are dropped rather than trusted`() {
        val parsed = BackupManifest.fromJson("{\"schemaVersion\": 8, \"documents\": -5, \"memories\": 99999999999}", 2)

        assertNull(parsed.documentCount)
        assertNull(parsed.memoryCount)
    }
}
