package app.channelplayer.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import app.channelplayer.data.Telegram
import app.channelplayer.data.tg
import dev.g000sha256.tdl.TdlResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.RandomAccessFile
import androidx.media3.common.PlaybackException

/**
 * Streams a track straight from Telegram. TDLib downloads the file into its own cache, starting at
 * the position the player asks for, and this class reads the bytes as soon as they arrive. Played
 * tracks stay in TDLib's cache, so they play again without internet until the cache is trimmed.
 *
 * Track URIs look like `tg://track/<chatId>/<messageId>`.
 */
@UnstableApi
class TelegramDataSource(private val telegram: Telegram) : BaseDataSource(/* isNetwork = */ true) {

    private var uri: Uri? = null
    private var fileId = 0
    private var position = 0L
    private var bytesRemaining = 0L
    private var file: RandomAccessFile? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val (chatId, messageId) = parse(dataSpec.uri)
        val tdFile = try {
            runBlocking { telegram.audioFile(chatId, messageId) }
        } catch (e: IOException) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        fileId = tdFile.id
        val size = if (tdFile.size > 0) tdFile.size else tdFile.expectedSize
        position = dataSpec.position
        if (size > 0 && position > size) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            size > 0 -> size - position
            else -> C.LENGTH_UNSET.toLong()
        }
        startDownloadAt(position)
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    private fun startDownloadAt(offset: Long) {
        runBlocking {
            telegram.client.downloadFile(fileId = fileId, priority = 32, offset = offset, limit = 0, synchronous = false)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val available = waitForBytes()
        if (available <= 0L) return C.RESULT_END_OF_INPUT

        var toRead = minOf(length.toLong(), available)
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) toRead = minOf(toRead, bytesRemaining)

        val raf = file ?: openLocalFile()
        raf.seek(position)
        val n = raf.read(buffer, offset, toRead.toInt())
        if (n <= 0) return C.RESULT_END_OF_INPUT
        position += n
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= n
        bytesTransferred(n)
        return n
    }

    /** Blocks until at least one byte at [position] is on disk, and returns how many are. */
    private fun waitForBytes(): Long = runBlocking { awaitBytes() }

    private suspend fun awaitBytes(): Long {
        var waitedMs = 0L
        var lastRestart = 0L
        while (true) {
            val prefix = telegram.client.getFileDownloadedPrefixSize(fileId, position)
            if (prefix is TdlResult.Success && prefix.result.size > 0) return prefix.result.size

            val f = tg { telegram.client.getFile(fileId) }
            val total = if (f.size > 0) f.size else f.expectedSize
            if (total in 1..position) return 0L
            // If TDLib isn't downloading the part we need (for example after a seek), restart it there.
            if (!f.local.isDownloadingActive && waitedMs - lastRestart >= 1000) {
                telegram.client.downloadFile(fileId = fileId, priority = 32, offset = position, limit = 0, synchronous = false)
                lastRestart = waitedMs
            }
            if (waitedMs > TIMEOUT_MS) {
                throw DataSourceException(
                    IOException("No data from Telegram for ${TIMEOUT_MS / 1000}s"),
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                )
            }
            // Wake up early when TDLib reports progress on this file.
            withTimeoutOrNull(POLL_MS) { telegram.client.fileUpdates.first { it.file.id == fileId } }
            waitedMs += POLL_MS
        }
    }

    private fun openLocalFile(): RandomAccessFile {
        val path = runBlocking { tg { telegram.client.getFile(fileId) } }.local.path
        if (path.isBlank()) throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        return RandomAccessFile(path, "r").also { file = it }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            file?.close()
        } finally {
            file = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    /** tg:// links stream from Telegram; anything else (a file opened from another app) is read normally. */
    class Factory(private val telegram: Telegram, private val context: android.content.Context) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            Switching(TelegramDataSource(telegram), androidx.media3.datasource.DefaultDataSource.Factory(context).createDataSource())
    }

    private class Switching(private val tg: DataSource, private val other: DataSource) : DataSource {
        private var current: DataSource? = null
        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
            tg.addTransferListener(transferListener)
            other.addTransferListener(transferListener)
        }
        override fun open(dataSpec: DataSpec): Long {
            val source = if (dataSpec.uri.scheme == "tg") tg else other
            current = source
            return source.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = current?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()
        override fun close() { current?.close(); current = null }
    }

    companion object {
        private const val POLL_MS = 250L
        private const val TIMEOUT_MS = 60_000L

        fun uriFor(chatId: Long, messageId: Long): Uri = Uri.parse("tg://track/$chatId/$messageId")

        fun parse(uri: Uri): Pair<Long, Long> {
            val seg = uri.pathSegments
            return seg[0].toLong() to seg[1].toLong()
        }
    }
}
