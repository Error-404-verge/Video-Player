package app.videoplayer.vault.crypto

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic primitives for PVID v1.
 *
 * Argon2id runs only when a password is created/verified/changed. Playback
 * uses the already-unwrapped DEK and AES-GCM chunk operations.
 */
internal object PvidCrypto {
    private const val KEY_BYTES = 32
    private const val GCM_TAG_BITS = 128
    private const val ARGON_MEMORY_KIB = 64 * 1024
    private const val ARGON_ITERATIONS = 3
    private const val ARGON_PARALLELISM = 1

    fun randomBytes(size: Int): ByteArray =
        ByteArray(size).also { SecureRandom().nextBytes(it) }

    fun derivePasswordKey(password: CharArray, salt: ByteArray): ByteArray {
        require(password.isNotEmpty()) { "Password must not be empty." }
        require(salt.size >= 16) { "KDF salt must be at least 16 bytes." }

        val encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password))
        val passwordBytes = ByteArray(encoded.remaining())
        encoded.get(passwordBytes)
        try {
            val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withIterations(ARGON_ITERATIONS)
                .withMemoryAsKB(ARGON_MEMORY_KIB)
                .withParallelism(ARGON_PARALLELISM)
                .withSalt(salt)
                .build()

            val output = ByteArray(KEY_BYTES)
            Argon2BytesGenerator().apply { init(parameters) }.generateBytes(passwordBytes, output)
            return output
        } finally {
            Arrays.fill(passwordBytes, 0)
            if (encoded.hasArray()) Arrays.fill(encoded.array(), 0)
        }
    }

    /**
     * HKDF-SHA256 combines the vault root with an optional per-video password
     * key. Individual-password videos therefore require both factors.
     */
    fun deriveWrappingKey(
        vaultRootKey: ByteArray,
        individualPasswordKey: ByteArray?,
        fileId: ByteArray
    ): ByteArray {
        require(vaultRootKey.size == KEY_BYTES)
        require(fileId.size == 16)
        val ikm = if (individualPasswordKey == null) {
            vaultRootKey.copyOf()
        } else {
            vaultRootKey + individualPasswordKey
        }

        val extract = Mac.getInstance("HmacSHA256")
        extract.init(SecretKeySpec(fileId, "HmacSHA256"))
        val prk = extract.doFinal(ikm)
        Arrays.fill(ikm, 0)

        return try {
            val expand = Mac.getInstance("HmacSHA256")
            expand.init(SecretKeySpec(prk, "HmacSHA256"))
            expand.update("PVID/DEK-WRAP/v1".toByteArray(StandardCharsets.UTF_8))
            expand.update(0x01.toByte())
            expand.doFinal().copyOf(KEY_BYTES)
        } finally {
            Arrays.fill(prk, 0)
        }
    }

    fun encryptGcm(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun decryptGcm(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        ciphertextAndTag: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertextAndTag)
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean =
        MessageDigest.isEqual(a, b)
}
