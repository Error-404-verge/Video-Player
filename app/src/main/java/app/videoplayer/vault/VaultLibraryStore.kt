package app.videoplayer.vault

import android.content.Context
import android.util.AtomicFile
import app.videoplayer.vault.crypto.PvidCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.Arrays
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal data class VaultVideo(
    val id: String,
    val title: String,
    val size: Long,
    val addedAt: Long,
    val hasIndividualPassword: Boolean
)

/** The library index is encrypted with a key derived from the vault root key. */
internal class VaultLibraryStore(context: Context) {
    private val file = File(File(context.noBackupFilesDir, "vault"), "library.pvmeta")
    private val magic = "PVMD0001".toByteArray(StandardCharsets.US_ASCII)
    private val aad = "PrivateVideoVault/library/v1".toByteArray(StandardCharsets.UTF_8)

    fun load(rootKey: ByteArray): MutableList<VaultVideo> {
        if (!file.exists()) return mutableListOf()
        val bytes = file.readBytes()
        if (bytes.size < magic.size + 12 + 16 || !bytes.copyOfRange(0, magic.size).contentEquals(magic)) {
            throw SecurityException("The encrypted library index is damaged.")
        }
        val nonce = bytes.copyOfRange(magic.size, magic.size + 12)
        val encrypted = bytes.copyOfRange(magic.size + 12, bytes.size)
        val key = metadataKey(rootKey)
        val plain = try {
            PvidCrypto.decryptGcm(key, nonce, aad, encrypted)
        } catch (error: GeneralSecurityException) {
            throw SecurityException("Unable to authenticate the encrypted library index.", error)
        } finally {
            Arrays.fill(key, 0)
            Arrays.fill(encrypted, 0)
        }
        try {
            val array = JSONArray(String(plain, StandardCharsets.UTF_8))
            val result = mutableListOf<VaultVideo>()
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                result += VaultVideo(
                    id = item.getString("id"),
                    title = item.getString("title"),
                    size = item.getLong("size"),
                    addedAt = item.getLong("addedAt"),
                    hasIndividualPassword = item.getBoolean("individualPassword")
                )
            }
            return result
        } finally {
            Arrays.fill(plain, 0)
        }
    }

    fun save(rootKey: ByteArray, videos: List<VaultVideo>) {
        val array = JSONArray()
        videos.forEach { video ->
            array.put(
                JSONObject()
                    .put("id", video.id)
                    .put("title", video.title)
                    .put("size", video.size)
                    .put("addedAt", video.addedAt)
                    .put("individualPassword", video.hasIndividualPassword)
            )
        }
        val plain = array.toString().toByteArray(StandardCharsets.UTF_8)
        val nonce = PvidCrypto.randomBytes(12)
        val key = metadataKey(rootKey)
        val encrypted = try {
            PvidCrypto.encryptGcm(key, nonce, aad, plain)
        } finally {
            Arrays.fill(key, 0)
            Arrays.fill(plain, 0)
        }
        val parent = file.parentFile ?: error("Missing library directory.")
        check(parent.exists() || parent.mkdirs()) { "Unable to create the vault directory." }
        val output = AtomicFile(file)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = output.startWrite()
            stream.write(magic)
            stream.write(nonce)
            stream.write(encrypted)
            output.finishWrite(stream)
            stream = null
        } catch (error: Exception) {
            if (stream != null) output.failWrite(stream)
            throw error
        } finally {
            Arrays.fill(encrypted, 0)
        }
    }

    private fun metadataKey(rootKey: ByteArray): ByteArray {
        require(rootKey.size == 32)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(rootKey, "HmacSHA256"))
        return mac.doFinal("PrivateVideoVault/metadata-key/v1".toByteArray(StandardCharsets.UTF_8))
    }
}
