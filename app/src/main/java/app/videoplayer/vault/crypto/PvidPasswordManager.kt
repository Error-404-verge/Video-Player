package app.videoplayer.vault.crypto

import java.io.File
import java.io.RandomAccessFile
import java.util.Arrays

object PvidPasswordManager {
    /**
     * Re-wraps the existing DEK in the inactive header slot, syncs it, then
     * erases previous slots. Media chunks are never read or re-encrypted.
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

            val dek = reader.copyDekForRewrap()
            val replacement = try {
                PvidContainer.createSlot(
                    reader.header,
                    dek,
                    vaultRootKey,
                    newIndividualPassword,
                    nextGeneration
                )
            } finally {
                Arrays.fill(dek, 0)
            }
            val targetIndex = 1 - reader.activeSlotIndex

            RandomAccessFile(file, "rw").use { raf ->
                val targetOffset = PvidHeader.CORE_SIZE.toLong() +
                    targetIndex.toLong() * PvidHeader.SLOT_SIZE
                raf.seek(targetOffset)
                raf.write(replacement.toBytes())
                raf.fd.sync()

                // The new envelope is durable before old envelopes are erased.
                // If power is lost before cleanup, either credential may still
                // open the file, but the media remains intact and authenticated.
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
}
