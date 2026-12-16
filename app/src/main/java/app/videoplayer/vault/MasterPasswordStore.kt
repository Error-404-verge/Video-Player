package app.videoplayer.vault

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Convenience storage only: this Keystore key never participates in opening portable .pvid files. */
internal object MasterPasswordStore {
    private const val ALIAS = "private_video_player_master_v1"
    private const val PREFS = "private_video_player_credentials"
    private const val CIPHER_KEY = "master_ciphertext"
    private const val IV_KEY = "master_iv"

    fun hasPassword(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(CIPHER_KEY)

    fun save(context: Context, password: CharArray) {
        require(password.size >= 8) { "Master password must contain at least 8 characters." }
        val encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password))
        val bytes = ByteArray(encoded.remaining())
        encoded.get(bytes)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val encrypted = cipher.doFinal(bytes)
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(IV_KEY, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString(CIPHER_KEY, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .commit()
            Arrays.fill(encrypted, 0)
            check(saved) { "Could not securely save the master password on this device." }
        } finally {
            Arrays.fill(bytes, 0)
            if (encoded.hasArray()) Arrays.fill(encoded.array(), 0)
        }
    }

    fun load(context: Context): CharArray? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val encryptedText = prefs.getString(CIPHER_KEY, null) ?: return null
        val ivText = prefs.getString(IV_KEY, null)
            ?: throw SecurityException("Saved master password is damaged. Enter it again in Settings.")
        val encrypted = Base64.decode(encryptedText, Base64.NO_WRAP)
        val iv = Base64.decode(ivText, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val bytes = cipher.doFinal(encrypted)
        return try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().toCharArray()
        } finally {
            Arrays.fill(bytes, 0)
            Arrays.fill(encrypted, 0)
            Arrays.fill(iv, 0)
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(CIPHER_KEY).remove(IV_KEY).commit()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS)
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ALIAS, null)
        if (existing is SecretKey) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }
}
