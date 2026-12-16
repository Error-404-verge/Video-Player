package app.videoplayer.vault.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ByteArrayInputStream
import java.io.RandomAccessFile
import java.util.Random

class PvidContainerTest {
    @Test
    fun fileIsPortableWithOnlyTheMasterPassword() {
        val directory = createTempDir(prefix = "pvid-portable")
        val source = File(directory, "source.mp4")
        val encrypted = File(directory, "movie.pvid")
        val original = ByteArray(PvidHeader.CHUNK_SIZE * 2 + 777).also { Random(42L).nextBytes(it) }
        source.writeBytes(original)

        PvidContainer.encryptFile(source, encrypted, "portable-master-pass".toCharArray())
        // Opening on a clean installation needs only the encrypted file and the password.
        PvidContainer.open(encrypted, "portable-master-pass".toCharArray()).use { reader ->
            assertEquals(original.size.toLong(), reader.plaintextSize)
            val range = ByteArray(4096)
            val start = PvidHeader.CHUNK_SIZE.toLong() - 1200L
            val count = reader.readAt(start, range, 0, range.size)
            assertEquals(range.size, count)
            assertArrayEquals(original.copyOfRange(start.toInt(), start.toInt() + range.size), range)
        }
        directory.deleteRecursively()
    }

    @Test
    fun separatePasswordIsAnAdditionalFactor() {
        val directory = createTempDir(prefix = "pvid-portable")
        val source = File(directory, "source.bin").apply { writeBytes(ByteArray(200_000) { 7 }) }
        val encrypted = File(directory, "sample.pvid")
        PvidContainer.encryptFile(
            source, encrypted, "portable-master-pass".toCharArray(), "video-passphrase".toCharArray()
        )
        try {
            PvidContainer.open(encrypted, "portable-master-pass".toCharArray(), null)
            fail("Expected separate password requirement.")
        } catch (_: IndividualPasswordRequiredException) { }

        try {
            PvidContainer.open(encrypted, "wrong-master-pass".toCharArray(), "video-passphrase".toCharArray())
            fail("Expected incorrect master password.")
        } catch (_: SecurityException) { }

        try {
            PvidContainer.open(encrypted, "portable-master-pass".toCharArray(), "wrong-video-pass".toCharArray())
            fail("Expected incorrect video password.")
        } catch (_: SecurityException) { }

        PvidContainer.open(
            encrypted, "portable-master-pass".toCharArray(), "video-passphrase".toCharArray()
        ).use { assertEquals(200_000L, it.plaintextSize) }
        directory.deleteRecursively()
    }

    @Test
    fun directOutputStreamCreatesPortableContainer() {
        val original = ByteArray(250_123) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        PvidContainer.encryptStream(
            ByteArrayInputStream(original), original.size.toLong(), output,
            "portable-master-pass".toCharArray(), null
        )
        val directory = createTempDir(prefix = "pvid-stream")
        val encrypted = File(directory, "stream.pvid").apply { writeBytes(output.toByteArray()) }
        PvidContainer.open(encrypted, "portable-master-pass".toCharArray()).use { reader ->
            val result = ByteArray(original.size)
            assertEquals(original.size, reader.readAt(0, result, 0, result.size))
            assertArrayEquals(original, result)
        }
        directory.deleteRecursively()
    }

    @Test
    fun changingPasswordOnlyRewrapsTheVideoKey() {
        val directory = createTempDir(prefix = "pvid-rotate")
        val source = File(directory, "source.bin").apply {
            writeBytes(ByteArray(PvidHeader.CHUNK_SIZE + 333) { (it % 251).toByte() })
        }
        val encrypted = File(directory, "sample.pvid")
        PvidContainer.encryptFile(
            source, encrypted, "old-master-pass".toCharArray(), "old-video-pass".toCharArray()
        )
        val before = encrypted.readBytes().copyOfRange(PvidHeader.HEADER_SIZE, encrypted.length().toInt())

        PvidContainer.open(
            encrypted, "old-master-pass".toCharArray(), "old-video-pass".toCharArray()
        ).use { reader ->
            RandomAccessFile(encrypted, "rw").use { random ->
                PvidPasswordManager.changePasswords(
                    reader, random.channel, "new-master-pass".toCharArray(), "new-video-pass".toCharArray()
                )
            }
        }

        val after = encrypted.readBytes().copyOfRange(PvidHeader.HEADER_SIZE, encrypted.length().toInt())
        assertArrayEquals(before, after)
        try {
            PvidContainer.open(encrypted, "old-master-pass".toCharArray(), "old-video-pass".toCharArray())
            fail("Old credentials should no longer work.")
        } catch (_: SecurityException) { }
        PvidContainer.open(
            encrypted, "new-master-pass".toCharArray(), "new-video-pass".toCharArray()
        ).use { reader ->
            val result = ByteArray(128)
            assertEquals(128, reader.readAt(100, result, 0, result.size))
        }
        directory.deleteRecursively()
    }
}
