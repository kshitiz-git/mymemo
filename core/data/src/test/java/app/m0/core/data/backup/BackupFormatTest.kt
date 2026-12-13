package app.m0.core.data.backup

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.util.Base64

class BackupFormatTest {

    // Cheap Argon2 for tests that do not exercise the shipped cost.
    private val light = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
    private val plain = "M0 payload: documents, memories, thumbnails".toByteArray(Charsets.UTF_8)
    private val pass = "correct horse battery staple".toCharArray()

    /**
     * Produced by the pre-v2 `encryptPayload` (PBKDF2 100k + AES-GCM, version 1) at commit 6f3092b,
     * passphrase "legacy-pass-1". Frozen so a future change cannot quietly break existing backups.
     */
    private val legacyV1Fixture = Base64.getDecoder().decode(
        "TTBCSwABSaOnw+56HurVJW2FKZZ7zq2b/+35UY0BAK7E85JXHhiymZ7+mSkBAMKZlfAEKmanr8HzA1zuq0XwyqcAnVlb/hnzJjmfnsu3"
    )

    @Test
    fun `v2 round trip with the shipped Argon2 parameters`() {
        val encrypted = BackupCryptoEngine.encryptPayload(plain, pass)

        assertArrayEquals(plain, BackupCryptoEngine.decryptPayload(encrypted, pass))
        assertEquals(2, BackupCryptoEngine.formatVersionOf(encrypted))
    }

    @Test
    fun `v2 header carries magic, version, KDF cost, salt and nonce`() {
        val encrypted = BackupCryptoEngine.encryptPayload(plain, pass, light)

        val buffer = ByteBuffer.wrap(encrypted)
        val magic = ByteArray(4).also { buffer.get(it) }
        assertArrayEquals("M0BK".toByteArray(Charsets.US_ASCII), magic)
        assertEquals(2, buffer.short.toInt())
        assertEquals(light.memoryKiB, buffer.int)
        assertEquals(light.iterations, buffer.int)
        assertEquals(light.parallelism, buffer.int)
        // 46-byte header + ciphertext (same length as plaintext in GCM) + 16-byte tag
        assertEquals(46 + plain.size + 16, encrypted.size)
    }

    @Test
    fun `the default cost is 64 MiB, 3 passes, 1 lane`() {
        assertEquals(Argon2Params(65536, 3, 1), BackupCryptoEngine.DEFAULT_ARGON2)
    }

    @Test
    fun `two encryptions of the same data differ (fresh salt and nonce)`() {
        val a = BackupCryptoEngine.encryptPayload(plain, pass, light)
        val b = BackupCryptoEngine.encryptPayload(plain, pass, light)
        assertTrue(!a.contentEquals(b))
    }

    @Test
    fun `v1 round trip through the legacy writer`() {
        val encrypted = BackupCryptoEngine.encryptPayloadV1(plain, pass)

        assertEquals(1, BackupCryptoEngine.formatVersionOf(encrypted))
        assertArrayEquals(plain, BackupCryptoEngine.decryptPayload(encrypted, pass))
    }

    @Test
    fun `a v1 file made by the old code path still decrypts`() {
        assertEquals(1, BackupCryptoEngine.formatVersionOf(legacyV1Fixture))

        val decrypted = BackupCryptoEngine.decryptPayload(legacyV1Fixture, "legacy-pass-1".toCharArray())

        assertEquals("M0 legacy v1 fixture payload", String(decrypted, Charsets.UTF_8))
    }

    @Test
    fun `wrong passphrase fails cleanly on v2 and on v1`() {
        val v2 = BackupCryptoEngine.encryptPayload(plain, pass, light)
        val v1 = BackupCryptoEngine.encryptPayloadV1(plain, pass)
        val wrong = "not the passphrase".toCharArray()

        val e2 = assertThrows(BackupDecryptionException::class.java) { BackupCryptoEngine.decryptPayload(v2, wrong) }
        val e1 = assertThrows(BackupDecryptionException::class.java) { BackupCryptoEngine.decryptPayload(v1, wrong) }
        assertTrue(e2.message!!.contains("Wrong passphrase"))
        assertTrue(e1.message!!.contains("Wrong passphrase"))
        assertTrue(!e2.message!!.contains("not the passphrase"))
    }

    @Test
    fun `tampered ciphertext fails on v2 and on v1`() {
        val v2 = BackupCryptoEngine.encryptPayload(plain, pass, light)
        val v1 = BackupCryptoEngine.encryptPayloadV1(plain, pass)

        assertThrows(BackupDecryptionException::class.java) {
            BackupCryptoEngine.decryptPayload(v2.flipBit(46 + 3), pass)
        }
        assertThrows(BackupDecryptionException::class.java) {
            BackupCryptoEngine.decryptPayload(v1.flipBit(34 + 3), pass)
        }
    }

    @Test
    fun `tampered authentication tag fails`() {
        val v2 = BackupCryptoEngine.encryptPayload(plain, pass, light)
        assertThrows(BackupDecryptionException::class.java) {
            BackupCryptoEngine.decryptPayload(v2.flipBit(v2.size - 1), pass)
        }
    }

    @Test
    fun `tampered v2 header fails (salt, nonce, KDF cost, version)`() {
        val v2 = BackupCryptoEngine.encryptPayload(plain, pass, light)

        // salt, nonce
        for (offset in listOf(20, 40)) {
            assertThrows(BackupDecryptionException::class.java) {
                BackupCryptoEngine.decryptPayload(v2.flipBit(offset), pass)
            }
        }
        // iterations 1 -> 2: still in range, but the key and the AAD both change
        val moreIterations = v2.copyOf().also { ByteBuffer.wrap(it).putInt(10, 2) }
        assertThrows(BackupDecryptionException::class.java) {
            BackupCryptoEngine.decryptPayload(moreIterations, pass)
        }
        // version 2 -> 1: parsed as the legacy layout, which cannot authenticate
        val downgraded = v2.copyOf().also { ByteBuffer.wrap(it).putShort(4, 1) }
        assertThrows(BackupDecryptionException::class.java) {
            BackupCryptoEngine.decryptPayload(downgraded, pass)
        }
    }

    @Test
    fun `absurd KDF cost in a header is rejected without trying to derive a key`() {
        val v2 = BackupCryptoEngine.encryptPayload(plain, pass, light)

        val hugeMemory = v2.copyOf().also { ByteBuffer.wrap(it).putInt(6, Int.MAX_VALUE) }
        val negativeMemory = v2.copyOf().also { ByteBuffer.wrap(it).putInt(6, -1) }
        val hugeIterations = v2.copyOf().also { ByteBuffer.wrap(it).putInt(10, 1_000_000) }
        val zeroLanes = v2.copyOf().also { ByteBuffer.wrap(it).putInt(14, 0) }

        listOf(hugeMemory, negativeMemory, hugeIterations, zeroLanes).forEach {
            assertThrows(BackupFormatException::class.java) { BackupCryptoEngine.decryptPayload(it, pass) }
        }
    }

    @Test
    fun `foreign, truncated and future-version files are rejected as format errors`() {
        val v2 = BackupCryptoEngine.encryptPayload(plain, pass, light)

        assertThrows(BackupFormatException::class.java) { BackupCryptoEngine.decryptPayload(ByteArray(3), pass) }
        assertThrows(BackupFormatException::class.java) {
            BackupCryptoEngine.decryptPayload("PK\u0003\u0004 this is a zip, not a backup, at all....".toByteArray(), pass)
        }
        assertThrows(BackupFormatException::class.java) { BackupCryptoEngine.decryptPayload(v2.copyOf(50), pass) }
        val future = v2.copyOf().also { ByteBuffer.wrap(it).putShort(4, 3) }
        val e = assertThrows(BackupFormatException::class.java) { BackupCryptoEngine.decryptPayload(future, pass) }
        assertTrue(e.message!!.contains("Update MyMemo"))
    }

    @Test
    fun `an empty passphrase cannot create a backup`() {
        assertThrows(IllegalArgumentException::class.java) { BackupCryptoEngine.encryptPayload(plain, CharArray(0), light) }
    }

    @Test
    fun `composed and decomposed spellings of one passphrase open the same v2 backup`() {
        // "cafe + acute" and a Devanagari qa: precomposed code points vs base + combining mark.
        val composed = String(intArrayOf(0x63, 0x61, 0x66, 0xE9, 0x20, 0x958), 0, 6).toCharArray()
        val decomposed = String(intArrayOf(0x63, 0x61, 0x66, 0x65, 0x301, 0x20, 0x915, 0x93C), 0, 8).toCharArray()
        assertNotEquals(String(composed), String(decomposed))
        val encrypted = BackupCryptoEngine.encryptPayload(plain, composed, light)

        assertArrayEquals(plain, BackupCryptoEngine.decryptPayload(encrypted, decomposed))
    }

    @Test
    fun `passphrases that differ by one character do not open each other's backup`() {
        val encrypted = BackupCryptoEngine.encryptPayload(plain, "passphrase-A".toCharArray(), light)
        assertThrows(BackupDecryptionException::class.java) {
            BackupCryptoEngine.decryptPayload(encrypted, "passphrase-B".toCharArray())
        }
    }

    private fun ByteArray.flipBit(offset: Int): ByteArray = copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
}
