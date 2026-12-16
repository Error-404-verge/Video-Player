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
 * Portable PVID v2 cryptographic primitives.
 *
 * The per-file data key is wrapped using a password-derived key. No Android
 * Keystore key, app-private vault key, account, or device identifier is used.
 * Argon2id runs only on import/unlock/password change, never per media chunk.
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
            return ByteArray(KEY_BYTES).also { output ->
                Argon2BytesGenerator().apply { init(parameters) }
                    .generateBytes(passwordBytes, output)
            }
        } finally {
            Arrays.fill(passwordBytes, 0)
            if (encoded.hasArray()) Arrays.fill(encoded.array(), 0)
        }
    }

    /**
     * One Argon2id operation protects the file. A NUL separator and a
     * format-specific prefix make the optional second password unambiguous.
     */
    fun derivePortableWrappingKey(
        masterPassword: CharArray,
        individualPassword: CharArray?,
        salt: ByteArray,
        fileId: ByteArray
    ): ByteArray {
        require(masterPassword.size >= 8) { "Master password must contain at least 8 characters." }
        require(fileId.size == 16)
        val prefix = "PVID/PORTABLE/v2".toCharArray()
        val combined = CharArray(prefix.size + masterPassword.size +
            (if (individualPassword == null) 0 else 1 + individualPassword.size))
        var offset = 0
        prefix.copyInto(combined, offset); offset += prefix.size
        masterPassword.copyInto(combined, offset); offset += masterPassword.size
        if (individualPassword != null) {
            combined[offset++] = '\u0000'
            individualPassword.copyInto(combined, offset)
        }
        val passwordKey = try {
            derivePasswordKey(combined, salt)
        } finally {
            Arrays.fill(combined, '\u0000')
        }
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(fileId, "HmacSHA256"))
            val prk = mac.doFinal(passwordKey)
            try {
                val expand = Mac.getInstance("HmacSHA256")
                expand.init(SecretKeySpec(prk, "HmacSHA256"))
                expand.update("PVID/DEK-WRAP/v2".toByteArray(StandardCharsets.UTF_8))
                expand.update(0x01.toByte())
                expand.doFinal().copyOf(KEY_BYTES)
            } finally {
                Arrays.fill(prk, 0)
            }
        } finally {
            Arrays.fill(passwordKey, 0)
        }
    }

    fun encryptGcm(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun decryptGcm(key: ByteArray, nonce: ByteArray, aad: ByteArray, ciphertextAndTag: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertextAndTag)
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean =
        MessageDigest.isEqual(a, b)
}
