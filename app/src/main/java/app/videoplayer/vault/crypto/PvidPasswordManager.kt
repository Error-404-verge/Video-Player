package app.videoplayer.vault.crypto

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Arrays

object PvidPasswordManager {
    @JvmStatic
    fun changeCredential(
        reader: PvidReader,
        writableChannel: FileChannel,
        newPassword: CharArray,
        newCredentialMode: Int
    ) {
        require(reader.header.version == PvidHeader.VERSION || reader.header.version == PvidHeader.V3_VERSION) {
            "This older encrypted file must be decrypted and encrypted again before changing its password type."
        }
        require(newPassword.size >= 8) { "Password must contain at least 8 characters." }
        require(newCredentialMode == PvidHeader.MODE_MASTER ||
            newCredentialMode == PvidHeader.MODE_INDIVIDUAL) { "Unsupported password type." }
        val nextGeneration = (reader.header.slots.maxOfOrNull { it.generation } ?: 0) + 1
        check(nextGeneration > 0) { "Password generation exhausted." }
        val dek = reader.copyDekForRewrap()
        val replacement = try {
            PvidContainer.createSlot(reader.header, dek, newPassword, newCredentialMode, nextGeneration)
        } finally { Arrays.fill(dek, 0) }
        val targetIndex = 1 - reader.activeSlotIndex
        writeFully(writableChannel,
            PvidHeader.CORE_SIZE.toLong() + targetIndex.toLong() * PvidHeader.SLOT_SIZE,
            replacement.toBytes())
        writableChannel.force(true)
        for (index in reader.header.slots.indices) {
            if (index != targetIndex) writeFully(writableChannel,
                PvidHeader.CORE_SIZE.toLong() + index.toLong() * PvidHeader.SLOT_SIZE,
                ByteArray(PvidHeader.SLOT_SIZE))
        }
        writableChannel.force(true)
    }

    private fun writeFully(channel: FileChannel, offset: Long, bytes: ByteArray) {
        channel.position(offset)
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) channel.write(buffer)
    }
}
