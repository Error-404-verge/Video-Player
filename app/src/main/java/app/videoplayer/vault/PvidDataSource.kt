package app.videoplayer.vault

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.videoplayer.vault.crypto.PvidReader
import java.io.IOException

/**
 * Random-access Media3 source. Only requested authenticated chunks are decrypted;
 * no plaintext copy of the video is written to storage.
 */
internal class PvidDataSourceFactory(
    private val reader: PvidReader
) : DataSource.Factory {
    override fun createDataSource(): DataSource = PvidDataSource(reader)
}

private class PvidDataSource(
    private val reader: PvidReader
) : BaseDataSource(false) {
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        if (dataSpec.position < 0L || dataSpec.position > reader.plaintextSize) {
            throw IOException("Invalid encrypted-video seek position.")
        }
        uri = dataSpec.uri
        position = dataSpec.position
        val available = reader.plaintextSize - position
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            available
        } else {
            minOf(available, dataSpec.length)
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!opened) throw IOException("Encrypted video source is not open.")
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val requested = minOf(length.toLong(), remaining).toInt()
        val count = try {
            reader.readAt(position, buffer, offset, requested)
        } catch (error: Exception) {
            throw IOException("Unable to authenticate or read this video chunk.", error)
        }
        if (count < 0) return C.RESULT_END_OF_INPUT
        position += count.toLong()
        remaining -= count.toLong()
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (opened) {
            opened = false
            uri = null
            transferEnded()
        }
    }
}
