package app.videoplayer.vault.crypto

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Arrays

/**
 * Stores one random vault root key wrapped by the master password.
 * Changing the master password re-wraps this 32-byte key; video data is
 * untouched. Individual-password videos additionally require their password.
 */
object VaultKeyStore {
    private val magic = "PVKEY001".toByteArray(Charsets.US_ASCII)
    private const val SALT_SIZE = 16
    private const val NONCE_SIZE = 12
    private const val ROOT_KEY_SIZE = 32
    private const val WRAPPED_SIZE = 48

    @JvmStatic
    fun create(file: File, masterPassword: CharArray): ByteArray {
        require(!file.exists()) { "Vault key file already exists." }
        require(masterPassword.size >= 8) { "Master password must contain at least 8 characters." }
        val rootKey = PvidCrypto.randomBytes(ROOT_KEY_SIZE)
        try {
            writeWrappedKey(file, masterPassword, rootKey)
            return rootKey.copyOf()
        } finally {
            Arrays.fill(rootKey, 0)
        }
    }

    @JvmStatic
    fun unlock(file: File, masterPassword: CharArray): ByteArray {
        require(file.isFile) { "Vault has not been initialized." }
        DataInputStream(FileInputStream(file)).use { input ->
            val readMagic = ByteArray(magic.size).also { input.readFully(it) }
            if (!readMagic.contentEquals(magic)) throw SecurityException("Invalid vault key file.")
            val salt = ByteArray(SALT_SIZE).also { input.readFully(it) }
            val nonce = ByteArray(NONCE_SIZE).also { input.readFully(it) }
            val wrapped = ByteArray(WRAPPED_SIZE).also { input.readFully(it) }
            if (input.read() != -1) throw SecurityException("Invalid vault key file length.")
            val passwordKey = PvidCrypto.derivePasswordKey(masterPassword, salt)
            return try {
                PvidCrypto.decryptGcm(passwordKey, nonce, magic + salt, wrapped)
            } catch (_: Exception) {
                throw SecurityException("Incorrect master password or damaged vault key.")
            } finally {
                Arrays.fill(passwordKey, 0)
                Arrays.fill(wrapped, 0)
            }
        }
    }

    @JvmStatic
    fun changeMasterPassword(file: File, oldPassword: CharArray, newPassword: CharArray) {
        require(newPassword.size >= 8) { "Master password must contain at least 8 characters." }
        val rootKey = unlock(file, oldPassword)
        try {
            writeWrappedKey(file, newPassword, rootKey)
        } finally {
            Arrays.fill(rootKey, 0)
        }
    }

    private fun writeWrappedKey(file: File, password: CharArray, rootKey: ByteArray) {
        val parent = file.absoluteFile.parentFile
            ?: throw IllegalArgumentException("Vault key file has no parent directory.")
        check(parent.exists() || parent.mkdirs()) { "Unable to create vault directory." }
        val salt = PvidCrypto.randomBytes(SALT_SIZE)
        val nonce = PvidCrypto.randomBytes(NONCE_SIZE)
        val key = PvidCrypto.derivePasswordKey(password, salt)
        val wrapped = try {
            PvidCrypto.encryptGcm(key, nonce, magic + salt, rootKey)
        } finally {
            Arrays.fill(key, 0)
        }
        val part = File.createTempFile(file.name, ".part", parent)
        try {
            FileOutputStream(part).use { raw ->
                val output = DataOutputStream(raw)
                output.write(magic)
                output.write(salt)
                output.write(nonce)
                output.write(wrapped)
                output.flush()
                // Sync before FileOutputStream closes the descriptor.
                raw.fd.sync()
            }
            try {
                Files.move(
                    part.toPath(), file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Exception) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Exception) {
            part.delete()
            throw error
        } finally {
            Arrays.fill(wrapped, 0)
        }
    }
}
