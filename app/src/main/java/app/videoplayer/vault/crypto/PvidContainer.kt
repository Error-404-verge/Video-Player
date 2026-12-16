package app.videoplayer.vault.crypto

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.util.Arrays

/**
 * PVID v1 encrypted container.
 *
 * Media is encrypted in independently authenticated 1 MiB AES-GCM chunks.
 * Two key-envelope slots allow password rotation without rewriting media.
 */
object PvidContainer {
    @JvmStatic
    fun encryptFile(
        source: File,
        destination: File,
        vaultRootKey: ByteArray,
        individualPassword: CharArray? = null
    ) {
        require(source.isFile) { "Source video does not exist." }
        require(source.absoluteFile != destination.absoluteFile) { "Source and destination must differ." }
        FileInputStream(source).use { input ->
            encryptStream(input, source.length(), destination, vaultRootKey, individualPassword)
        }
    }

    /**
     * Encrypts a known-length stream directly into a PVID file. This is used
     * for SAF imports so the app does not need to create a plaintext staging copy.
     * The caller owns and closes the input stream.
     */
    @JvmStatic
    fun encryptStream(
        input: InputStream,
        plaintextSize: Long,
        destination: File,
        vaultRootKey: ByteArray,
        individualPassword: CharArray? = null
    ) {
        require(plaintextSize >= 0L) { "Invalid source length." }
        require(vaultRootKey.size == 32) { "Invalid vault key." }

        val parent = destination.absoluteFile.parentFile
            ?: throw IllegalArgumentException("Destination has no parent directory.")
        check(parent.exists() || parent.mkdirs()) { "Unable to create destination directory." }
        val part = File.createTempFile(destination.name, ".part", parent)
        val (header, dek) = createHeader(plaintextSize, vaultRootKey, individualPassword)

        try {
            FileOutputStream(part).use { rawOutput ->
                val output = BufferedOutputStream(rawOutput, 128 * 1024)
                output.write(header.serialize())
                encryptChunks(input, output, plaintextSize, header, dek)
                output.flush()
                rawOutput.fd.sync()
            }
            check(part.length() == header.expectedFileLength()) { "Encrypted file length check failed." }
            try {
                Files.move(
                    part.toPath(), destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Exception) {
                Files.move(part.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Exception) {
            part.delete()
            throw error
        } finally {
            Arrays.fill(dek, 0)
        }
    }

    @JvmStatic
    fun open(
        file: File,
        vaultRootKey: ByteArray,
        individualPassword: CharArray? = null
    ): PvidReader = PvidReader(file, vaultRootKey, individualPassword)

    private fun createHeader(
        size: Long,
        vaultRootKey: ByteArray,
        individualPassword: CharArray?
    ): Pair<PvidHeader, ByteArray> {
        require(size >= 0L)
        val chunkCount = if (size == 0L) 0L else ((size - 1L) / PvidHeader.CHUNK_SIZE) + 1L
        require(chunkCount <= Int.MAX_VALUE.toLong()) { "Video is too large for PVID v1." }

        val baseHeader = PvidHeader(
            plaintextSize = size,
            fileId = PvidCrypto.randomBytes(16),
            passwordSalt = PvidCrypto.randomBytes(16),
            noncePrefix = PvidCrypto.randomBytes(8),
            slots = listOf(PvidKeySlot.empty(), PvidKeySlot.empty())
        )
        val dek = PvidCrypto.randomBytes(32)
        try {
            val slot = createSlot(baseHeader, dek, vaultRootKey, individualPassword, generation = 1)
            return baseHeader.copy(slots = listOf(slot, PvidKeySlot.empty())) to dek
        } catch (error: Exception) {
            Arrays.fill(dek, 0)
            throw error
        }
    }

    internal fun createSlot(
        header: PvidHeader,
        dek: ByteArray,
        vaultRootKey: ByteArray,
        individualPassword: CharArray?,
        generation: Int
    ): PvidKeySlot {
        val mode = if (individualPassword == null) {
            PvidHeader.MODE_VAULT
        } else {
            PvidHeader.MODE_INDIVIDUAL
        }
        val slot = PvidKeySlot(
            generation,
            mode,
            PvidCrypto.randomBytes(PvidHeader.NONCE_SIZE),
            ByteArray(PvidHeader.WRAPPED_KEY_SIZE)
        )
        val passwordKey = individualPassword?.let {
            PvidCrypto.derivePasswordKey(it, header.passwordSalt)
        }
        val wrappingKey = PvidCrypto.deriveWrappingKey(vaultRootKey, passwordKey, header.fileId)
        return try {
            slot.copy(
                wrappedDek = PvidCrypto.encryptGcm(
                    wrappingKey, slot.nonce, header.wrapAad(slot), dek
                )
            )
        } finally {
            Arrays.fill(wrappingKey, 0)
            passwordKey?.let { Arrays.fill(it, 0) }
        }
    }

    private fun encryptChunks(
        input: InputStream,
        output: BufferedOutputStream,
        totalLength: Long,
        header: PvidHeader,
        dek: ByteArray
    ) {
        val plain = ByteArray(PvidHeader.CHUNK_SIZE)
        var remaining = totalLength
        var index = 0
        try {
            while (remaining > 0L) {
                val wanted = minOf(plain.size.toLong(), remaining).toInt()
                readFully(input, plain, wanted)
                val chunk = plain.copyOfRange(0, wanted)
                val encrypted = try {
                    PvidCrypto.encryptGcm(
                        dek,
                        header.chunkNonce(index),
                        header.chunkAad(index, wanted),
                        chunk
                    )
                } finally {
                    Arrays.fill(chunk, 0)
                }
                output.write(encrypted)
                Arrays.fill(encrypted, 0)
                Arrays.fill(plain, 0, wanted, 0.toByte())
                remaining -= wanted.toLong()
                index++
            }
            check(input.read() == -1) { "Source changed while it was being encrypted." }
        } finally {
            Arrays.fill(plain, 0)
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw java.io.EOFException("Source ended before its recorded length.")
            if (read == 0) {
                val single = input.read()
                if (single < 0) throw java.io.EOFException("Source ended before its recorded length.")
                buffer[offset++] = single.toByte()
            } else {
                offset += read
            }
        }
    }
}

class PvidReader internal constructor(
    file: File,
    vaultRootKey: ByteArray,
    individualPassword: CharArray?
) : AutoCloseable {
    private val randomAccess = RandomAccessFile(file, "r")
    internal val header: PvidHeader
    private val dek: ByteArray
    internal val activeSlotIndex: Int
    private var cachedChunkIndex = -1
    private var cachedPlaintext = ByteArray(0)
    private var closed = false

    init {
        require(vaultRootKey.size == 32) { "Invalid vault key." }
        require(randomAccess.length() >= PvidHeader.HEADER_SIZE) { "File is too short." }
        val rawHeader = ByteArray(PvidHeader.HEADER_SIZE)
        randomAccess.seek(0)
        randomAccess.readFully(rawHeader)
        header = PvidHeader.fromBytes(rawHeader)
        require(randomAccess.length() == header.expectedFileLength()) { "PVID file length is inconsistent." }

        val candidates = header.slots.withIndex()
            .filter { it.value.generation > 0 }
            .sortedByDescending { it.value.generation }
        var openedKey: ByteArray? = null
        var openedIndex = -1
        var sawIndividual = false

        for ((index, slot) in candidates) {
            if (slot.mode == PvidHeader.MODE_INDIVIDUAL && individualPassword == null) {
                sawIndividual = true
                continue
            }
            if (slot.mode != PvidHeader.MODE_VAULT && slot.mode != PvidHeader.MODE_INDIVIDUAL) continue

            val passwordKey = if (slot.mode == PvidHeader.MODE_INDIVIDUAL) {
                PvidCrypto.derivePasswordKey(individualPassword!!, header.passwordSalt)
            } else null
            val wrappingKey = PvidCrypto.deriveWrappingKey(vaultRootKey, passwordKey, header.fileId)
            try {
                openedKey = PvidCrypto.decryptGcm(
                    wrappingKey, slot.nonce, header.wrapAad(slot), slot.wrappedDek
                )
                openedIndex = index
                break
            } catch (_: GeneralSecurityException) {
                // A second slot can remain valid if power is lost during rotation.
            } finally {
                Arrays.fill(wrappingKey, 0)
                passwordKey?.let { Arrays.fill(it, 0) }
            }
        }

        if (openedKey == null) {
            randomAccess.close()
            if (sawIndividual) throw IndividualPasswordRequiredException()
            throw SecurityException("Incorrect password or damaged encrypted file.")
        }
        dek = openedKey
        activeSlotIndex = openedIndex
    }

    val plaintextSize: Long get() = header.plaintextSize

    internal fun copyDekForRewrap(): ByteArray {
        check(!closed) { "Reader is closed." }
        return dek.copyOf()
    }

    @Synchronized
    fun readAt(position: Long, target: ByteArray, offset: Int, length: Int): Int {
        check(!closed) { "Reader is closed." }
        require(offset >= 0 && length >= 0 && length <= target.size - offset)
        require(position >= 0L)
        if (length == 0) return 0
        if (position >= header.plaintextSize) return -1

        var sourcePosition = position
        var targetOffset = offset
        var remaining = minOf(length.toLong(), header.plaintextSize - position).toInt()
        val requested = remaining

        while (remaining > 0) {
            val chunkIndex = (sourcePosition / PvidHeader.CHUNK_SIZE).toInt()
            val withinChunk = (sourcePosition % PvidHeader.CHUNK_SIZE).toInt()
            loadChunk(chunkIndex)
            val amount = minOf(remaining, cachedPlaintext.size - withinChunk)
            check(amount > 0) { "Invalid encrypted chunk layout." }
            System.arraycopy(cachedPlaintext, withinChunk, target, targetOffset, amount)
            sourcePosition += amount
            targetOffset += amount
            remaining -= amount
        }
        return requested
    }

    private fun loadChunk(index: Int) {
        if (cachedChunkIndex == index) return
        Arrays.fill(cachedPlaintext, 0)
        cachedPlaintext = ByteArray(0)
        cachedChunkIndex = -1

        val plainLength = minOf(
            PvidHeader.CHUNK_SIZE.toLong(),
            header.plaintextSize - index.toLong() * PvidHeader.CHUNK_SIZE
        ).toInt()
        val fileOffset = PvidHeader.HEADER_SIZE.toLong() +
            index.toLong() * (PvidHeader.CHUNK_SIZE + PvidHeader.GCM_TAG_BYTES)
        val encrypted = ByteArray(plainLength + PvidHeader.GCM_TAG_BYTES)
        randomAccess.seek(fileOffset)
        randomAccess.readFully(encrypted)
        try {
            cachedPlaintext = PvidCrypto.decryptGcm(
                dek,
                header.chunkNonce(index),
                header.chunkAad(index, plainLength),
                encrypted
            )
            cachedChunkIndex = index
        } finally {
            Arrays.fill(encrypted, 0)
        }
    }

    override fun close() {
        synchronized(this) {
            if (!closed) {
                closed = true
                Arrays.fill(dek, 0)
                Arrays.fill(cachedPlaintext, 0)
                cachedPlaintext = ByteArray(0)
                cachedChunkIndex = -1
                randomAccess.close()
            }
        }
    }
}

class IndividualPasswordRequiredException :
    SecurityException("This video also requires its individual password.")
