package app.videoplayer.vault.crypto

import android.os.ParcelFileDescriptor
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.util.Arrays

data class PvidFileInfo(
    val plaintextSize: Long,
    val credentialMode: Int,
    val requiresLegacySecondPassword: Boolean = false,
    val isLegacyFormat: Boolean = false
) {
    val usesIndividualPassword: Boolean get() = credentialMode == PvidHeader.MODE_INDIVIDUAL
}

object PvidContainer {
    @JvmStatic
    fun encryptFile(source: File, destination: File, password: CharArray, credentialMode: Int) {
        require(source.isFile) { "Source video does not exist." }
        require(source.absoluteFile != destination.absoluteFile) { "Source and destination must differ." }
        FileInputStream(source).use { encryptStream(it, source.length(), destination, password, credentialMode) }
    }

    @JvmStatic
    fun encryptStream(input: InputStream, plaintextSize: Long, destination: File,
                      password: CharArray, credentialMode: Int) {
        require(plaintextSize > 0L) { "The selected video is empty or has an unknown length." }
        val parent = destination.absoluteFile.parentFile ?: error("Destination has no parent directory.")
        check(parent.exists() || parent.mkdirs()) { "Unable to create destination directory." }
        val part = File.createTempFile(destination.name, ".part", parent)
        try {
            FileOutputStream(part).use { raw ->
                encryptStream(input, plaintextSize, raw, password, credentialMode)
                raw.fd.sync()
            }
            check(part.length() == expectedEncryptedLength(plaintextSize)) { "Encrypted file length check failed." }
            try {
                Files.move(part.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                Files.move(part.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Exception) { part.delete(); throw error }
    }

    @JvmStatic
    fun encryptStream(input: InputStream, plaintextSize: Long, output: OutputStream,
                      password: CharArray, credentialMode: Int) {
        require(plaintextSize > 0L) { "The selected video is empty or has an unknown length." }
        require(password.size >= 8) { "Password must contain at least 8 characters." }
        require(credentialMode == PvidHeader.MODE_MASTER ||
            credentialMode == PvidHeader.MODE_INDIVIDUAL) { "Unsupported password type." }
        val count = ((plaintextSize - 1L) / PvidHeader.CHUNK_SIZE) + 1L
        require(count <= Int.MAX_VALUE.toLong()) { "Video is too large for PVID v3." }
        val base = PvidHeader(plaintextSize, PvidCrypto.randomBytes(16), PvidCrypto.randomBytes(16),
            PvidCrypto.randomBytes(8), listOf(PvidKeySlot.empty(), PvidKeySlot.empty()))
        val dek = PvidCrypto.randomBytes(32)
        try {
            val slot = createSlot(base, dek, password, credentialMode, 1)
            val header = base.copy(slots = listOf(slot, PvidKeySlot.empty()))
            val buffered = BufferedOutputStream(output, 128 * 1024)
            buffered.write(header.serialize())
            encryptChunks(input, buffered, plaintextSize, header, dek)
            buffered.flush()
        } finally { Arrays.fill(dek, 0) }
    }

    @JvmStatic
    fun open(file: File, password: CharArray, legacySecondPassword: CharArray? = null): PvidReader =
        PvidReader(FilePvidAccess(file), password, legacySecondPassword)

    @JvmStatic
    fun open(descriptor: ParcelFileDescriptor, password: CharArray,
             legacySecondPassword: CharArray? = null): PvidReader =
        PvidReader(DescriptorPvidAccess(descriptor), password, legacySecondPassword)

    @JvmStatic
    fun inspect(input: InputStream): PvidFileInfo {
        val raw = ByteArray(PvidHeader.HEADER_SIZE)
        readFully(input, raw, raw.size)
        val header = PvidHeader.fromBytes(raw)
        val active = header.slots.filter { it.generation > 0 }.maxByOrNull { it.generation }
            ?: throw SecurityException("No password envelope is present.")
        return PvidFileInfo(header.plaintextSize, active.mode,
            header.version == PvidHeader.LEGACY_VERSION && active.mode == PvidHeader.MODE_INDIVIDUAL,
            header.version == PvidHeader.LEGACY_VERSION)
    }

    internal fun createSlot(header: PvidHeader, dek: ByteArray, password: CharArray,
                            credentialMode: Int, generation: Int): PvidKeySlot {
        require(credentialMode == PvidHeader.MODE_MASTER ||
            credentialMode == PvidHeader.MODE_INDIVIDUAL)
        val slot = PvidKeySlot(generation, credentialMode, PvidCrypto.randomBytes(PvidHeader.NONCE_SIZE),
            ByteArray(PvidHeader.WRAPPED_KEY_SIZE))
        val wrappingKey = PvidCrypto.deriveWrappingKey(password, header.passwordSalt, header.fileId)
        return try {
            slot.copy(wrappedDek = PvidCrypto.encryptGcm(wrappingKey, slot.nonce, header.wrapAad(slot), dek))
        } finally { Arrays.fill(wrappingKey, 0) }
    }

    private fun encryptChunks(input: InputStream, output: BufferedOutputStream, totalLength: Long,
                              header: PvidHeader, dek: ByteArray) {
        val plain = ByteArray(PvidHeader.CHUNK_SIZE)
        var remaining = totalLength
        var index = 0
        try {
            while (remaining > 0L) {
                val wanted = minOf(plain.size.toLong(), remaining).toInt()
                readFully(input, plain, wanted)
                val chunk = plain.copyOfRange(0, wanted)
                val encrypted = try {
                    PvidCrypto.encryptGcm(dek, header.chunkNonce(index), header.chunkAad(index, wanted), chunk)
                } finally { Arrays.fill(chunk, 0) }
                output.write(encrypted)
                Arrays.fill(encrypted, 0)
                Arrays.fill(plain, 0, wanted, 0.toByte())
                remaining -= wanted.toLong()
                index++
            }
            check(input.read() == -1) { "Source changed while it was being encrypted." }
        } finally { Arrays.fill(plain, 0) }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw EOFException("Source ended before its recorded length.")
            if (read == 0) {
                val single = input.read()
                if (single < 0) throw EOFException("Source ended before its recorded length.")
                buffer[offset++] = single.toByte()
            } else offset += read
        }
    }

    private fun expectedEncryptedLength(size: Long): Long {
        val chunks = if (size == 0L) 0L else ((size - 1L) / PvidHeader.CHUNK_SIZE) + 1L
        return Math.addExact(PvidHeader.HEADER_SIZE.toLong(),
            Math.addExact(size, Math.multiplyExact(chunks, PvidHeader.GCM_TAG_BYTES.toLong())))
    }
}

internal interface PvidRandomAccess : Closeable {
    val length: Long
    fun readFully(position: Long, target: ByteArray)
}

private class FilePvidAccess(file: File) : PvidRandomAccess {
    private val random = RandomAccessFile(file, "r")
    override val length: Long get() = random.length()
    @Synchronized override fun readFully(position: Long, target: ByteArray) {
        random.seek(position); random.readFully(target)
    }
    override fun close() = random.close()
}

private class DescriptorPvidAccess(descriptor: ParcelFileDescriptor) : PvidRandomAccess {
    private val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
    private val channel: FileChannel = stream.channel
    override val length: Long
        get() = try { channel.size() } catch (error: Exception) {
            throw IllegalStateException("This storage provider does not support random access. Copy the .pvid file to local storage or SD card.", error)
        }

    init {
        try { channel.position(0L) } catch (error: Exception) {
            stream.close()
            throw IllegalStateException("This storage provider does not support seeking.", error)
        }
    }

    @Synchronized override fun readFully(position: Long, target: ByteArray) {
        try {
            channel.position(position)
            val buffer = ByteBuffer.wrap(target)
            while (buffer.hasRemaining()) {
                val count = channel.read(buffer)
                if (count < 0) throw EOFException("Encrypted file ended unexpectedly.")
                if (count == 0) continue
            }
        } catch (error: Exception) { throw IllegalStateException("Unable to seek in the encrypted video file.", error) }
    }
    override fun close() = stream.close()
}

class PvidReader internal constructor(
    private val access: PvidRandomAccess,
    password: CharArray,
    legacySecondPassword: CharArray?
) : AutoCloseable {
    internal val header: PvidHeader
    private val dek: ByteArray
    internal val activeSlotIndex: Int
    val credentialMode: Int get() = header.slots[activeSlotIndex].mode
    private var cachedChunkIndex = -1
    private var cachedPlaintext = ByteArray(0)
    private var closed = false

    init {
        try {
            require(password.size >= 8) { "Password must contain at least 8 characters." }
            require(access.length >= PvidHeader.HEADER_SIZE) { "Encrypted file is too short." }
            val rawHeader = ByteArray(PvidHeader.HEADER_SIZE)
            access.readFully(0L, rawHeader)
            header = PvidHeader.fromBytes(rawHeader)
            require(access.length == header.expectedFileLength()) { "Encrypted file length is inconsistent." }

            val candidates = header.slots.withIndex().filter { it.value.generation > 0 }
                .sortedByDescending { it.value.generation }
            var openedKey: ByteArray? = null
            var openedIndex = -1
            for ((index, slot) in candidates) {
                if (slot.mode != PvidHeader.MODE_MASTER && slot.mode != PvidHeader.MODE_INDIVIDUAL) continue
                val wrappingKey = if (header.version == PvidHeader.LEGACY_VERSION) {
                    PvidCrypto.deriveLegacyWrappingKey(
                        password,
                        if (slot.mode == PvidHeader.MODE_INDIVIDUAL) legacySecondPassword else null,
                        header.passwordSalt,
                        header.fileId
                    )
                } else {
                    PvidCrypto.deriveWrappingKey(password, header.passwordSalt, header.fileId)
                }
                try {
                    openedKey = PvidCrypto.decryptGcm(wrappingKey, slot.nonce, header.wrapAad(slot), slot.wrappedDek)
                    openedIndex = index
                    break
                } catch (_: GeneralSecurityException) {
                    // A redundant slot may remain valid after an interrupted password change.
                } finally { Arrays.fill(wrappingKey, 0) }
            }
            if (openedKey == null) throw SecurityException("Incorrect password or damaged encrypted file.")
            dek = openedKey
            activeSlotIndex = openedIndex
        } catch (error: Exception) {
            access.close()
            throw error
        }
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
            sourcePosition += amount; targetOffset += amount; remaining -= amount
        }
        return requested
    }

    private fun loadChunk(index: Int) {
        if (cachedChunkIndex == index) return
        Arrays.fill(cachedPlaintext, 0)
        cachedPlaintext = ByteArray(0)
        cachedChunkIndex = -1
        val plainLength = minOf(PvidHeader.CHUNK_SIZE.toLong(),
            header.plaintextSize - index.toLong() * PvidHeader.CHUNK_SIZE).toInt()
        val fileOffset = PvidHeader.HEADER_SIZE.toLong() +
            index.toLong() * (PvidHeader.CHUNK_SIZE + PvidHeader.GCM_TAG_BYTES)
        val encrypted = ByteArray(plainLength + PvidHeader.GCM_TAG_BYTES)
        access.readFully(fileOffset, encrypted)
        try {
            cachedPlaintext = PvidCrypto.decryptGcm(
                dek, header.chunkNonce(index), header.chunkAad(index, plainLength), encrypted
            )
            cachedChunkIndex = index
        } finally { Arrays.fill(encrypted, 0) }
    }

    override fun close() {
        synchronized(this) {
            if (!closed) {
                closed = true
                Arrays.fill(dek, 0)
                Arrays.fill(cachedPlaintext, 0)
                cachedPlaintext = ByteArray(0)
                cachedChunkIndex = -1
                access.close()
            }
        }
    }
}
