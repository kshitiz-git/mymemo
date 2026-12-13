package app.m0.core.data.backup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class BackupThumbTargetTest {

    @TempDir
    lateinit var root: File

    private val thumbs get() = File(root, "thumbs").apply { mkdirs() }

    @Test
    fun `plain thumbnail name resolves inside the thumbs directory`() {
        assertEquals(File(thumbs, "42.webp"), resolveBackupThumbTarget(thumbs, "thumbs/42.webp"))
    }

    @Test
    fun `parent traversal is rejected`() {
        assertNull(resolveBackupThumbTarget(thumbs, "thumbs/../databases/m0.db"))
        assertNull(resolveBackupThumbTarget(thumbs, "thumbs/.."))
    }

    @Test
    fun `nested and backslash paths are rejected`() {
        assertNull(resolveBackupThumbTarget(thumbs, "thumbs/a/b.webp"))
        assertNull(resolveBackupThumbTarget(thumbs, "thumbs/..\\evil"))
    }

    @Test
    fun `directory entry resolves to nothing`() {
        assertNull(resolveBackupThumbTarget(thumbs, "thumbs/"))
    }
}
