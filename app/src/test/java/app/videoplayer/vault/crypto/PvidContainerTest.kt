package app.videoplayer.vault.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Random

class PvidContainerTest {
    @Test
    fun encryptsAndReadsRandomRangesAcrossChunkBoundaries() {
        val directory = createTempDir(prefix = "pvid-test")
        val source = File(directory, "source.bin")
        val encrypted = File(directory, "sample.pvid")
        val original = ByteArray(PvidHeader.CHUNK_SIZE * 2 + 777).also {
            Random(42L).nextBytes(it)
        }
        source.writeBytes(original)
        val root = ByteArray(32) { it.toByte() }

        PvidContainer.encryptFile(source, encrypted, root, "video-passphrase".toCharArray())
        PvidContainer.open(encrypted, root, "video-passphrase".toCharArray()).use { reader ->
            assertEquals(original.size.toLong(), reader.plaintextSize)
            val range = ByteArray(4096)
            val start = PvidHeader.CHUNK_SIZE.toLong() - 1200L
            val count = reader.readAt(start, range, 0, range.size)
            assertEquals(range.size, count)
            assertArrayEquals(
                original.copyOfRange(start.toInt(), start.toInt() + range.size),
                range
            )
        }
        directory.deleteRecursively()
    }

    @Test
    fun requiresAndChecksIndividualPassword() {
        val directory = createTempDir(prefix = "pvid-test")
        val source = File(directory, "source.bin").apply { writeBytes(ByteArray(200_000) { 7 }) }
        val encrypted = File(directory, "sample.pvid")
        val root = ByteArray(32) { (it + 1).toByte() }
        PvidContainer.encryptFile(source, encrypted, root, "right-password".toCharArray())

        try {
            PvidContainer.open(encrypted, root, null)
            fail("Expected individual password requirement.")
        } catch (_: IndividualPasswordRequiredException) {
            // Expected.
        }

        try {
            PvidContainer.open(encrypted, root, "wrong-password".toCharArray())
            fail("Expected incorrect password.")
        } catch (_: SecurityException) {
            // Expected.
        }
        directory.deleteRecursively()
    }

    @Test
    fun rotatesIndividualPasswordWithoutChangingMediaBytes() {
        val directory = createTempDir(prefix = "pvid-test")
        val source = File(directory, "source.bin").apply {
            writeBytes(ByteArray(PvidHeader.CHUNK_SIZE + 333) { (it % 251).toByte() })
        }
        val encrypted = File(directory, "sample.pvid")
        val root = ByteArray(32) { (255 - it).toByte() }
        PvidContainer.encryptFile(source, encrypted, root, "old-password".toCharArray())
        val mediaBefore = encrypted.readBytes().copyOfRange(PvidHeader.HEADER_SIZE, encrypted.readBytes().size)

        PvidPasswordManager.changeVideoPassword(
            encrypted, root, "old-password".toCharArray(), "new-password".toCharArray()
        )

        val mediaAfter = encrypted.readBytes().copyOfRange(PvidHeader.HEADER_SIZE, encrypted.readBytes().size)
        assertArrayEquals(mediaBefore, mediaAfter)

        try {
            PvidContainer.open(encrypted, root, "old-password".toCharArray())
            fail("Old password should no longer work.")
        } catch (_: SecurityException) {
            // Expected.
        }
        PvidContainer.open(encrypted, root, "new-password".toCharArray()).use { reader ->
            val result = ByteArray(128)
            assertEquals(128, reader.readAt(100, result, 0, result.size))
        }
        directory.deleteRecursively()
    }
}
