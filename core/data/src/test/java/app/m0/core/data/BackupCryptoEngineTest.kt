package app.m0.core.data

import app.m0.core.data.backup.BackupCryptoEngine
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackupCryptoEngineTest {

    @Test
    fun `test encrypt and decrypt payload round trip`() {
        val originalText = "M0 Secret Database Payload Snapshot"
        val originalBytes = originalText.toByteArray(Charsets.UTF_8)
        val passphrase = "SecurePassphrase123!".toCharArray()

        val encrypted = BackupCryptoEngine.encryptPayload(originalBytes, passphrase)
        assertTrue(encrypted.size > originalBytes.size)

        val decrypted = BackupCryptoEngine.decryptPayload(encrypted, passphrase)
        val decryptedText = String(decrypted, Charsets.UTF_8)

        assertEquals(originalText, decryptedText)
        assertArrayEquals(originalBytes, decrypted)
    }

    @Test
    fun `test wrong passphrase fails decryption`() {
        val originalBytes = "Data to protect".toByteArray(Charsets.UTF_8)
        val passphrase = "CorrectPassword".toCharArray()
        val wrongPassphrase = "WrongPassword".toCharArray()

        val encrypted = BackupCryptoEngine.encryptPayload(originalBytes, passphrase)

        assertThrows(Exception::class.java) {
            BackupCryptoEngine.decryptPayload(encrypted, wrongPassphrase)
        }
    }
}
