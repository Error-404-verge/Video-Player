package app.videoplayer.vault.crypto

import java.io.File
import java.io.RandomAccessFile
import java.util.Arrays

object PvidPasswordManager {
    /**
     * Re-wraps the existing DEK in the inactive header slot, syncs it, then
     * erases the previous slot. Media chunks are not read or re-encrypted.
     *
     * Pass null for newIndividualPassword to remove the per-video password
     * requirement while retaining the master-vault requirement.
     */
    @JvmStatic
    fun changeVideoPassword(
        file: File,
        vaultRootKey: ByteArray,
        currentIndividualPassword: CharArray?,
        newIndividualPassword: CharArray?
    ) {
        PvidContainer.open(file, vaultRootKey, currentIndividualPassword).use { reader ->
            val generations = reader.header.slots.map { it.generation }
            val nextGeneration = (generations.maxOrNull() ?: 0) + 1
            check(nextGeneration > 0) { "Password slot generation exhausted." }

            val replacement = PvidContainer.createSlot(
                reader.header,
                reader.dekCopyForRewrap(),
                vaultRootKey,
                newIndividualPassword,
                nextGeneration
            )
            val targetIndex = 1 - reader.activeSlotIndex

            RandomAccessFile(file, "rw").use { raf ->
                val targetOffset = PvidHeader.CORE_SIZE.toLong() +
                    targetIndex.toLong() * PvidHeader.SLOT_SIZE
                raf.seek(targetOffset)
                raf.write(replacement.toBytes())
                raf.fd.sync()

                // Only after the new envelope is durable do we erase every
                // previous envelope. A crash before this point leaves the
                // file recoverable with the old password rather than corrupt.
                for (index in reader.header.slots.indices) {
                    if (index != targetIndex) {
                        raf.seek(PvidHeader.CORE_SIZE.toLong() + index.toLong() * PvidHeader.SLOT_SIZE)
                        raf.write(ByteArray(PvidHeader.SLOT_SIZE))
                    }
                }
                raf.fd.sync()
            }
        }
    }

    private fun PvidReader.dekCopyForRewrap(): ByteArray {
        val field = PvidReader::class.java.getDeclaredField("dek")
        field.isAccessible = true
        return (field.get(this) as ByteArray).copyOf()
    }
}
