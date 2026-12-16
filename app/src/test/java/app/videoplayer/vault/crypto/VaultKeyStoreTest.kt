package app.videoplayer.vault.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.io.File

class VaultKeyStoreTest {
    @Test
    fun masterPasswordChangePreservesVaultRootKey() {
        val directory = createTempDir(prefix = "vault-key-test")
        val keyFile = File(directory, "vault.pvkey")
        val created = VaultKeyStore.create(keyFile, "old-master-pass".toCharArray())
        val before = VaultKeyStore.unlock(keyFile, "old-master-pass".toCharArray())
        assertArrayEquals(created, before)

        VaultKeyStore.changeMasterPassword(
            keyFile,
            "old-master-pass".toCharArray(),
            "new-master-pass".toCharArray()
        )

        val after = VaultKeyStore.unlock(keyFile, "new-master-pass".toCharArray())
        assertArrayEquals(created, after)
        directory.deleteRecursively()
    }
}
