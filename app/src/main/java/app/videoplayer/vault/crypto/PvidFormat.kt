package app.videoplayer.vault.crypto

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class PvidKeySlot(
    val generation: Int,
    val mode: Int,
    val nonce: ByteArray,
    val wrappedDek: ByteArray
) {
    fun toBytes(): ByteArray {
        require(nonce.size == PvidHeader.NONCE_SIZE)
        require(wrappedDek.size == PvidHeader.WRAPPED_KEY_SIZE)
        return ByteBuffer.allocate(PvidHeader.SLOT_SIZE).order(ByteOrder.BIG_ENDIAN)
            .putInt(generation).putInt(mode).put(nonce).put(wrappedDek).array()
    }

    companion object {
        fun empty() = PvidKeySlot(0, PvidHeader.MODE_MASTER,
            ByteArray(PvidHeader.NONCE_SIZE), ByteArray(PvidHeader.WRAPPED_KEY_SIZE))

        fun fromBytes(bytes: ByteArray): PvidKeySlot {
            require(bytes.size == PvidHeader.SLOT_SIZE)
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val generation = input.int
            val mode = input.int
            val nonce = ByteArray(PvidHeader.NONCE_SIZE).also(input::get)
            val wrapped = ByteArray(PvidHeader.WRAPPED_KEY_SIZE).also(input::get)
            return PvidKeySlot(generation, mode, nonce, wrapped)
        }
    }
}

internal data class PvidHeader(
    val plaintextSize: Long,
    val fileId: ByteArray,
    val passwordSalt: ByteArray,
    val noncePrefix: ByteArray,
    val slots: List<PvidKeySlot>,
    val version: Int = VERSION,
    val metadataNonce: ByteArray = ByteArray(NONCE_SIZE),
    val encryptedOriginalName: ByteArray = ByteArray(0)
) {
    val headerSize: Int get() = headerSizeForVersion(version)

    fun coreBytes(): ByteArray {
        val magic = when (version) {
            LEGACY_VERSION -> LEGACY_MAGIC
            V3_VERSION -> V3_MAGIC
            VERSION -> MAGIC
            else -> error("Unsupported encrypted-video version.")
        }
        return ByteBuffer.allocate(CORE_SIZE).order(ByteOrder.BIG_ENDIAN)
            .put(magic).putInt(version).putInt(CHUNK_SIZE).putLong(plaintextSize)
            .put(fileId).put(passwordSalt).put(noncePrefix).array()
    }

    fun metadataAad(): ByteArray =
        coreBytes() + "PVID/ORIGINAL-NAME/v4".toByteArray(Charsets.US_ASCII)

    fun serialize(): ByteArray {
        require(slots.size == SLOT_COUNT)
        val output = ByteBuffer.allocate(headerSize).order(ByteOrder.BIG_ENDIAN)
        output.put(coreBytes())
        slots.forEach { output.put(it.toBytes()) }
        if (version >= VERSION) {
            require(metadataNonce.size == NONCE_SIZE)
            require(encryptedOriginalName.size in GCM_TAG_BYTES..MAX_METADATA_CIPHERTEXT_BYTES)
            output.put(metadataNonce)
            output.putInt(encryptedOriginalName.size)
            output.put(encryptedOriginalName)
        }
        while (output.hasRemaining()) output.put(0)
        return output.array()
    }

    fun chunkNonce(index: Int): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).put(noncePrefix).putInt(index).array()

    fun wrapAad(slot: PvidKeySlot): ByteArray =
        coreBytes() + ByteBuffer.allocate(8).putInt(slot.generation).putInt(slot.mode).array()

    fun chunkAad(index: Int, length: Int): ByteArray =
        coreBytes() + ByteBuffer.allocate(8).putInt(index).putInt(length).array()

    fun chunkCount(): Long =
        if (plaintextSize == 0L) 0L else ((plaintextSize - 1L) / CHUNK_SIZE) + 1L

    fun expectedFileLength(): Long {
        val count = chunkCount()
        return Math.addExact(headerSize.toLong(),
            Math.addExact(plaintextSize, Math.multiplyExact(count, GCM_TAG_BYTES.toLong())))
    }

    companion object {
        const val HEADER_SIZE = 256
        const val CURRENT_HEADER_SIZE = 512
        const val CORE_SIZE = 64
        const val SLOT_SIZE = 68
        const val SLOT_COUNT = 2
        const val CHUNK_SIZE = 1024 * 1024
        const val GCM_TAG_BYTES = 16
        const val NONCE_SIZE = 12
        const val WRAPPED_KEY_SIZE = 48
        const val MAX_METADATA_PLAINTEXT_BYTES = 240
        const val MAX_METADATA_CIPHERTEXT_BYTES = MAX_METADATA_PLAINTEXT_BYTES + GCM_TAG_BYTES
        const val MODE_MASTER = 0
        const val MODE_INDIVIDUAL = 1
        const val LEGACY_VERSION = 2
        const val V3_VERSION = 3
        const val VERSION = 4
        val LEGACY_MAGIC = "PVID0002".toByteArray(Charsets.US_ASCII)
        val V3_MAGIC = "PVID0003".toByteArray(Charsets.US_ASCII)
        val MAGIC = "PVID0004".toByteArray(Charsets.US_ASCII)

        fun headerSizeForVersion(version: Int): Int = when (version) {
            LEGACY_VERSION, V3_VERSION -> HEADER_SIZE
            VERSION -> CURRENT_HEADER_SIZE
            else -> throw IllegalArgumentException("Unsupported encrypted-video version.")
        }

        fun versionFromPrefix(prefix: ByteArray): Int {
            require(prefix.size >= 12) { "Encrypted file is too short." }
            val input = ByteBuffer.wrap(prefix).order(ByteOrder.BIG_ENDIAN)
            val magic = ByteArray(8).also(input::get)
            val version = input.int
            val valid = when (version) {
                LEGACY_VERSION -> magic.contentEquals(LEGACY_MAGIC)
                V3_VERSION -> magic.contentEquals(V3_MAGIC)
                VERSION -> magic.contentEquals(MAGIC)
                else -> false
            }
            require(valid) { "Unsupported encrypted-video format." }
            return version
        }

        fun fromBytes(bytes: ByteArray): PvidHeader {
            require(bytes.size >= 12) { "Invalid encrypted-video header length." }
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val magic = ByteArray(8).also(input::get)
            val version = input.int
            val valid = when (version) {
                LEGACY_VERSION -> magic.contentEquals(LEGACY_MAGIC)
                V3_VERSION -> magic.contentEquals(V3_MAGIC)
                VERSION -> magic.contentEquals(MAGIC)
                else -> false
            }
            require(valid) { "Unsupported encrypted-video format." }
            require(bytes.size == headerSizeForVersion(version)) { "Invalid encrypted-video header length." }
            require(input.int == CHUNK_SIZE) { "Unsupported encrypted-video chunk size." }
            val size = input.long
            require(size >= 0L) { "Invalid media size." }
            val fileId = ByteArray(16).also(input::get)
            val salt = ByteArray(16).also(input::get)
            val noncePrefix = ByteArray(8).also(input::get)
            val slots = List(SLOT_COUNT) { PvidKeySlot.fromBytes(ByteArray(SLOT_SIZE).also(input::get)) }
            require(slots.any { it.generation > 0 }) { "No usable password envelope." }
            val metadataNonce: ByteArray
            val encryptedName: ByteArray
            if (version >= VERSION) {
                metadataNonce = ByteArray(NONCE_SIZE).also(input::get)
                val metadataLength = input.int
                require(metadataLength in GCM_TAG_BYTES..MAX_METADATA_CIPHERTEXT_BYTES) {
                    "Encrypted filename metadata is invalid."
                }
                encryptedName = ByteArray(metadataLength).also(input::get)
            } else {
                metadataNonce = ByteArray(NONCE_SIZE)
                encryptedName = ByteArray(0)
            }
            return PvidHeader(size, fileId, salt, noncePrefix, slots, version, metadataNonce, encryptedName)
        }
    }
}
