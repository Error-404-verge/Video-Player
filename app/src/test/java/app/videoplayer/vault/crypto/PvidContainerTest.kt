package app.videoplayer.vault.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Random

class PvidContainerTest {
    @Test
    fun masterPasswordFileIsPortableAndReadsAcrossChunkBoundaries() {
        val directory = createTempDir(prefix = "pvid-v3")
        val source = File(directory, "source.mp4")
        val encrypted = File(directory, "movie.mp4.pvid")
        val original = ByteArray(PvidHeader.CHUNK_SIZE * 2 + 777).also { Random(42L).nextBytes(it) }
        source.writeBytes(original)

        PvidContainer.encryptFile(source, encrypted, "master-pass-123".toCharArray(), PvidHeader.MODE_MASTER)

        val copy = File(directory, "copied-to-another-device.pvid")
        encrypted.copyTo(copy)
        PvidContainer.open(copy, "master-pass-123".toCharArray()).use { reader ->
            assertEquals(original.size.toLong(), reader.plaintextSize)
            assertEquals("source.mp4", reader.originalFileName)
            val range = ByteArray(4096)
            val start = PvidHeader.CHUNK_SIZE.toLong() - 1200L
            val count = reader.readAt(start, range, 0, range.size)
            assertEquals(range.size, count)
            assertArrayEquals(original.copyOfRange(start.toInt(), start.toInt() + range.size), range)
        }
        directory.deleteRecursively()
    }

    @Test
    fun individualPasswordWorksWithoutMasterPassword() {
        val directory = createTempDir(prefix = "pvid-individual")
        val source = File(directory, "source.bin").apply {
            writeBytes(ByteArray(300_000) { (it % 251).toByte() })
        }
        val encrypted = File(directory, "individual.pvid")
        PvidContainer.encryptFile(source, encrypted, "individual-only-123".toCharArray(),
            PvidHeader.MODE_INDIVIDUAL)

        val info = encrypted.inputStream().use { PvidContainer.inspect(it) }
        assertEquals(PvidHeader.MODE_INDIVIDUAL, info.credentialMode)
        PvidContainer.open(encrypted, "individual-only-123".toCharArray()).use { reader ->
            assertEquals(source.length(), reader.plaintextSize)
            assertEquals("source.bin", reader.originalFileName)
        }
        try {
            PvidContainer.open(encrypted, "wrong-password-123".toCharArray())
            fail("A wrong individual password must not open the file.")
        } catch (_: SecurityException) { }
        directory.deleteRecursively()
    }

    @Test
    fun directStreamEncryptionCanBeDecryptedToAnOutputStream() {
        val original = ByteArray(PvidHeader.CHUNK_SIZE + 1234) { (it % 239).toByte() }
        val encryptedOutput = ByteArrayOutputStream()
        PvidContainer.encryptStream(ByteArrayInputStream(original), original.size.toLong(),
            encryptedOutput, "master-pass-456".toCharArray(), PvidHeader.MODE_MASTER)

        val directory = createTempDir(prefix = "pvid-stream")
        val encrypted = File(directory, "stream.pvid").apply { writeBytes(encryptedOutput.toByteArray()) }
        val decrypted = ByteArrayOutputStream()
        PvidContainer.open(encrypted, "master-pass-456".toCharArray()).use { reader ->
            var position = 0L
            val buffer = ByteArray(PvidHeader.CHUNK_SIZE)
            while (position < reader.plaintextSize) {
                val amount = minOf(buffer.size.toLong(), reader.plaintextSize - position).toInt()
                assertEquals(amount, reader.readAt(position, buffer, 0, amount))
                decrypted.write(buffer, 0, amount)
                position += amount
            }
        }
        assertArrayEquals(original, decrypted.toByteArray())
        directory.deleteRecursively()
    }

    @Test
    fun encryptedFileDoesNotExposeOriginalNameInHeaderOrDiskName() {
        val directory = createTempDir(prefix = "pvid-private-name")
        val source = File(directory, "personal-family-video.mp4").apply {
            writeBytes(ByteArray(16_000) { (it % 211).toByte() })
        }
        val encrypted = File(directory, "1.pvid")
        PvidContainer.encryptFile(source, encrypted, "hidden-name-test".toCharArray(),
            PvidHeader.MODE_MASTER)
        val onDisk = encrypted.readBytes().toString(Charsets.ISO_8859_1)
        org.junit.Assert.assertFalse(onDisk.contains("personal-family-video.mp4"))
        PvidContainer.open(encrypted, "hidden-name-test".toCharArray()).use { reader ->
            assertEquals("personal-family-video.mp4", reader.originalFileName)
        }
        directory.deleteRecursively()
    }

    @Test
    fun changingFileCredentialDoesNotRewriteEncryptedMedia() {
        val directory = createTempDir(prefix = "pvid-password")
        val source = File(directory, "source.bin").apply {
            writeBytes(ByteArray(PvidHeader.CHUNK_SIZE + 333) { (it % 251).toByte() })
        }
        val encrypted = File(directory, "sample.pvid")
        PvidContainer.encryptFile(source, encrypted, "old-individual-123".toCharArray(),
            PvidHeader.MODE_INDIVIDUAL)
        val before = encrypted.readBytes().copyOfRange(PvidHeader.CURRENT_HEADER_SIZE, encrypted.length().toInt())

        PvidContainer.open(encrypted, "old-individual-123".toCharArray()).use { reader ->
            RandomAccessFile(encrypted, "rw").use { random ->
                PvidPasswordManager.changeCredential(reader, random.channel,
                    "new-master-12345".toCharArray(), PvidHeader.MODE_MASTER)
            }
        }

        val after = encrypted.readBytes().copyOfRange(PvidHeader.CURRENT_HEADER_SIZE, encrypted.length().toInt())
        assertArrayEquals(before, after)
        try {
            PvidContainer.open(encrypted, "old-individual-123".toCharArray())
            fail("Old password must no longer work.")
        } catch (_: SecurityException) { }
        PvidContainer.open(encrypted, "new-master-12345".toCharArray()).use { reader ->
            assertEquals(source.length(), reader.plaintextSize)
            assertEquals(PvidHeader.MODE_MASTER, reader.credentialMode)
        }
        directory.deleteRecursively()
    }
}
