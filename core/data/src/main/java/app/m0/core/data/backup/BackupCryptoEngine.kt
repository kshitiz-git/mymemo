package app.m0.core.data.backup

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** The file is not a backup this app can read: bad magic, truncated, unsupported version, absurd KDF cost. */
class BackupFormatException(message: String) : IllegalArgumentException(message)

/**
 * AES-GCM refused the data. GCM cannot tell a wrong passphrase from a tampered or damaged file, so
 * the message names both. No key material, passphrase or cipher internals are carried.
 */
class BackupDecryptionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Argon2id cost parameters, stored in every v2 header so they can be raised later without a format bump. */
data class Argon2Params(val memoryKiB: Int, val iterations: Int, val parallelism: Int)

/**
 * `.m0` container. Two versions exist; writers produce v2, readers accept both.
 *
 * v1 (legacy, 34 bytes of header, big-endian):
 * ```
 * 0   4  magic "M0BK"
 * 4   2  version = 1
 * 6   16 salt
 * 22  12 nonce
 * 34  .. AES-256-GCM(key = PBKDF2-HMAC-SHA256(passphrase, salt, 100_000), no AAD) ciphertext || 16-byte tag
 * ```
 * v2 (46 bytes of header, big-endian):
 * ```
 * 0   4  magic "M0BK"
 * 4   2  version = 2
 * 6   4  Argon2id memory, KiB
 * 10  4  Argon2id iterations (t)
 * 14  4  Argon2id parallelism (p)
 * 18  16 salt
 * 34  12 nonce
 * 46  .. AES-256-GCM(key = Argon2id(NFKC(passphrase) as UTF-8, salt, m, t, p, v1.3), AAD = bytes 0..45) ciphertext || 16-byte tag
 * ```
 * The whole v2 header is authenticated as GCM associated data, so changing the version, the KDF
 * cost or the salt makes the tag fail instead of silently deriving a different key.
 * The plaintext in both versions is a zip archive (Deflate): `manifest.json`, `m0.db`, the thumbs folder.
 */
object BackupCryptoEngine {

    val MAGIC_HEADER = "M0BK".toByteArray(Charsets.US_ASCII)
    const val FORMAT_VERSION_1: Short = 1
    const val FORMAT_VERSION_2: Short = 2

    /** Version written by [encryptPayload]. */
    const val FORMAT_VERSION: Short = FORMAT_VERSION_2

    const val SALT_LENGTH = 16
    const val NONCE_LENGTH = 12
    const val TAG_LENGTH_BITS = 128
    const val PBKDF2_ITERATIONS = 100_000

    private const val TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8
    private const val HEADER_V1_LENGTH = 4 + 2 + SALT_LENGTH + NONCE_LENGTH
    private const val HEADER_V2_LENGTH = 4 + 2 + 4 + 4 + 4 + SALT_LENGTH + NONCE_LENGTH

    /**
     * Argon2id, 64 MiB, 3 passes, 1 lane. Above OWASP's minimums (46 MiB t=1, 19 MiB t=2, 12 MiB t=3,
     * all p=1) and equal in memory and passes to RFC 9106 section 4's "second recommended option"
     * (t=3, p=4, m=64 MiB). p=1 because BouncyCastle runs lanes sequentially, so extra lanes would
     * cost the phone the same time and buy nothing. 64 MiB fits the Java heap of a 4 GB phone next
     * to the app's own use.
     * Sources, both opened 2026-11-10: OWASP Password Storage Cheat Sheet (Argon2id section) and RFC 9106.
     */
    val DEFAULT_ARGON2 = Argon2Params(memoryKiB = 64 * 1024, iterations = 3, parallelism = 1)

    // A hostile file must not be able to demand gigabytes of heap or minutes of CPU before the tag is checked.
    private const val MAX_ARGON2_MEMORY_KIB = 128 * 1024
    private const val MAX_ARGON2_ITERATIONS = 10
    private const val MAX_ARGON2_PARALLELISM = 8

    private val random = SecureRandom()

    /** Writes the current format (v2). */
    fun encryptPayload(
        plainBytes: ByteArray,
        passphrase: CharArray,
        params: Argon2Params = DEFAULT_ARGON2
    ): ByteArray {
        requireUsable(passphrase)
        requireWithinLimits(params)

        val salt = ByteArray(SALT_LENGTH).also { random.nextBytes(it) }
        val nonce = ByteArray(NONCE_LENGTH).also { random.nextBytes(it) }

        val header = ByteBuffer.allocate(HEADER_V2_LENGTH)
            .put(MAGIC_HEADER)
            .putShort(FORMAT_VERSION_2)
            .putInt(params.memoryKiB)
            .putInt(params.iterations)
            .putInt(params.parallelism)
            .put(salt)
            .put(nonce)
            .array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKeyV2(passphrase, salt, params), GCMParameterSpec(TAG_LENGTH_BITS, nonce))
        cipher.updateAAD(header)
        val cipherBytes = cipher.doFinal(plainBytes)

        return ByteBuffer.allocate(header.size + cipherBytes.size).put(header).put(cipherBytes).array()
    }

    /**
     * Writes the legacy v1 container. Production never calls this; it exists so tests can prove
     * that files made by the old code path keep restoring.
     */
    internal fun encryptPayloadV1(plainBytes: ByteArray, passphrase: CharArray): ByteArray {
        val salt = ByteArray(SALT_LENGTH).also { random.nextBytes(it) }
        val nonce = ByteArray(NONCE_LENGTH).also { random.nextBytes(it) }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKeyV1(passphrase, salt), GCMParameterSpec(TAG_LENGTH_BITS, nonce))
        val cipherBytes = cipher.doFinal(plainBytes)

        return ByteBuffer.allocate(HEADER_V1_LENGTH + cipherBytes.size)
            .put(MAGIC_HEADER)
            .putShort(FORMAT_VERSION_1)
            .put(salt)
            .put(nonce)
            .put(cipherBytes)
            .array()
    }

    /** Reads v1 and v2. Throws [BackupFormatException] for a foreign file, [BackupDecryptionException] for a bad key or damage. */
    fun decryptPayload(encryptedBytes: ByteArray, passphrase: CharArray): ByteArray = when (formatVersionOf(encryptedBytes)) {
        FORMAT_VERSION_1.toInt() -> decryptV1(encryptedBytes, passphrase)
        else -> decryptV2(encryptedBytes, passphrase)
    }

    /** Container version from the header alone (no passphrase needed). Throws [BackupFormatException]. */
    fun formatVersionOf(encryptedBytes: ByteArray): Int {
        if (encryptedBytes.size < 6) throw BackupFormatException("This file is too small to be an MyMemo backup.")
        val buffer = ByteBuffer.wrap(encryptedBytes)
        val magic = ByteArray(4).also { buffer.get(it) }
        if (!magic.contentEquals(MAGIC_HEADER)) throw BackupFormatException("This file is not an MyMemo backup.")
        val version = buffer.short.toInt()
        if (version != FORMAT_VERSION_1.toInt() && version != FORMAT_VERSION_2.toInt()) {
            throw BackupFormatException("This backup uses format $version, which this version of MyMemo cannot read. Update MyMemo and try again.")
        }
        return version
    }

    private fun decryptV1(data: ByteArray, passphrase: CharArray): ByteArray {
        if (data.size < HEADER_V1_LENGTH + TAG_LENGTH_BYTES) {
            throw BackupFormatException("This file is too small to be an MyMemo backup.")
        }
        val buffer = ByteBuffer.wrap(data)
        buffer.position(6)
        val salt = ByteArray(SALT_LENGTH).also { buffer.get(it) }
        val nonce = ByteArray(NONCE_LENGTH).also { buffer.get(it) }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKeyV1(passphrase, salt), GCMParameterSpec(TAG_LENGTH_BITS, nonce))
        return finish(cipher, data, HEADER_V1_LENGTH)
    }

    private fun decryptV2(data: ByteArray, passphrase: CharArray): ByteArray {
        if (data.size < HEADER_V2_LENGTH + TAG_LENGTH_BYTES) {
            throw BackupFormatException("This file is too small to be an MyMemo backup.")
        }
        val buffer = ByteBuffer.wrap(data)
        buffer.position(6)
        val params = Argon2Params(memoryKiB = buffer.int, iterations = buffer.int, parallelism = buffer.int)
        try {
            requireWithinLimits(params)
        } catch (e: IllegalArgumentException) {
            throw BackupFormatException("This backup's key settings are out of range, so the file is damaged or not from MyMemo.")
        }
        val salt = ByteArray(SALT_LENGTH).also { buffer.get(it) }
        val nonce = ByteArray(NONCE_LENGTH).also { buffer.get(it) }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKeyV2(passphrase, salt, params), GCMParameterSpec(TAG_LENGTH_BITS, nonce))
        cipher.updateAAD(data, 0, HEADER_V2_LENGTH)
        return finish(cipher, data, HEADER_V2_LENGTH)
    }

    private fun finish(cipher: Cipher, data: ByteArray, headerLength: Int): ByteArray = try {
        cipher.doFinal(data, headerLength, data.size - headerLength)
    } catch (e: GeneralSecurityException) {
        throw BackupDecryptionException("Wrong passphrase, or the backup file is damaged.", e)
    }

    /** v1 key: PBKDF2-HMAC-SHA256, 100k iterations. Kept byte-for-byte as shipped so old backups open. */
    internal fun deriveKeyV1(passphrase: CharArray, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, 256)
        try {
            return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    /**
     * v2 key: Argon2id version 1.3, 32-byte output. The passphrase is NFKC-normalised first so a
     * composed and a decomposed spelling of the same text (common with Devanagari and accented
     * keyboards) open the same backup.
     */
    internal fun deriveKeyV2(passphrase: CharArray, salt: ByteArray, params: Argon2Params): SecretKeySpec {
        val passwordBytes = Normalizer.normalize(String(passphrase), Normalizer.Form.NFKC).toByteArray(Charsets.UTF_8)
        val keyBytes = ByteArray(32)
        try {
            val generator = Argon2BytesGenerator()
            generator.init(
                Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withSalt(salt)
                    .withMemoryAsKB(params.memoryKiB)
                    .withIterations(params.iterations)
                    .withParallelism(params.parallelism)
                    .build()
            )
            generator.generateBytes(passwordBytes, keyBytes)
            return SecretKeySpec(keyBytes, "AES")
        } finally {
            passwordBytes.fill(0)
            keyBytes.fill(0)
        }
    }

    private fun requireUsable(passphrase: CharArray) {
        require(passphrase.isNotEmpty()) { "A backup passphrase cannot be empty." }
    }

    private fun requireWithinLimits(params: Argon2Params) {
        require(params.parallelism in 1..MAX_ARGON2_PARALLELISM) { "Argon2 parallelism out of range" }
        require(params.iterations in 1..MAX_ARGON2_ITERATIONS) { "Argon2 iterations out of range" }
        require(params.memoryKiB in (8 * params.parallelism)..MAX_ARGON2_MEMORY_KIB) { "Argon2 memory out of range" }
    }
}
