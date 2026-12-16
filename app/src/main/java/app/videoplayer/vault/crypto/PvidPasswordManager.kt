package app.videoplayer.vault.crypto

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Arrays

/** Re-wraps the tiny per-file DEK envelope. The encrypted video chunks do not change. */
object PvidPasswordManager {
    @JvmStatic
    fun changePasswords(
        reader: PvidReader,
        writableChannel: FileChannel,
        newMasterPassword: CharArray,
        newIndividualPassword: CharArray?
    ) {
        require(newMasterPassword.size >= 8) { "Master password must contain at least 8 characters." }
        val nextGeneration = (reader.header.slots.maxOfOrNull { it.generation } ?: 0) + 1
        check(nextGeneration > 0) { "Password slot generation exhausted." }
        val dek = reader.copyDekForRewrap()
        val replacement = try {
            PvidContainer.createSlot(
                reader.header, dek, newMasterPassword, newIndividualPassword, nextGeneration
            )
        } finally {
            Arrays.fill(dek, 0)
        }
        val targetIndex = 1 - reader.activeSlotIndex
        writeFully(
            writableChannel,
            PvidHeader.CORE_SIZE.toLong() + targetIndex.toLong() * PvidHeader.SLOT_SIZE,
            replacement.toBytes()
        )
        writableChannel.force(true)

        // The new envelope is durable before the old one is erased.
        for (index in reader.header.slots.indices) {
            if (index != targetIndex) {
                writeFully(
                    writableChannel,
                    PvidHeader.CORE_SIZE.toLong() + index.toLong() * PvidHeader.SLOT_SIZE,
                    ByteArray(PvidHeader.SLOT_SIZE)
                )
            }
        }
        writableChannel.force(true)
    }

    /** Convenience overload for local-file crypto tests. */
    @JvmStatic
    fun changeVideoPassword(
        file: File,
        masterPassword: CharArray,
        currentIndividualPassword: CharArray?,
        newIndividualPassword: CharArray?
    ) {
        PvidContainer.open(file, masterPassword, currentIndividualPassword).use { reader ->
            RandomAccessFile(file, "rw").use { random ->
                changePasswords(reader, random.channel, masterPassword, newIndividualPassword)
            }
        }
    }

    private fun writeFully(channel: FileChannel, offset: Long, bytes: ByteArray) {
        channel.position(offset)
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) channel.write(buffer)
    }
}
