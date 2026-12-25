package app.channelplayer.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.InputAudio
import dev.g000sha256.tdl.dto.InputFileLocal
import dev.g000sha256.tdl.dto.InputMessageAudio
import dev.g000sha256.tdl.dto.InputThumbnail
import dev.g000sha256.tdl.dto.MessageAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Puts edited tags and covers into the songs in Telegram, by swapping the file inside the existing
 * post (Telegram's "edit media"). The post keeps its place, date and link, so sync still pairs it
 * with the phone's copy by post number and file name, and the phone's file is never touched.
 * The old file stays in the post until Telegram confirms the new one.
 */
class SongWriter(
    private val context: Context,
    private val prefs: Prefs,
    private val db: AppDatabase,
    private val telegram: Telegram,
    private val library: LibraryRepository,
) {
    data class Change(
        val title: String, val artist: String, val album: String, val year: String, val genre: String,
        /** A JPEG for the cover, or null to keep the current one. */
        val coverPath: String? = null,
        /** True to take the cover out. */
        val removeCover: Boolean = false,
    )

    /** Null when the post can be changed, otherwise why not. */
    suspend fun whyNot(chatId: Long, messageId: Long): String? {
        val m = (telegram.client.getMessage(chatId, messageId) as? TdlResult.Success)?.result ?: return "Post not found"
        if (m.content !is MessageAudio) return "Sent as a file, not as a song"
        val p = (telegram.client.getMessageProperties(chatId, messageId) as? TdlResult.Success)?.result ?: return "Can't check this post"
        return if (p.canEditMedia) null else "You can't edit posts in this channel"
    }

    /** Writes one song. Returns null when done, or an error to show. */
    suspend fun write(chatId: Long, messageId: Long, change: Change): String? {
        whyNot(chatId, messageId)?.let { return it }
        val m = (telegram.client.getMessage(chatId, messageId) as? TdlResult.Success)?.result ?: return "Post not found"
        val content = m.content as MessageAudio
        val audio = content.audio
        val name = audio.fileName.ifBlank { "song.mp3" }.replace('/', '_')
        val dir = File(context.cacheDir, "song-edit/$messageId").apply { deleteRecursively(); mkdirs() }
        // Same file name as before, so the phone's copy still matches the post by name.
        val temp = File(dir, name)
        try {
            if (!copySource(chatId, messageId, audio.audio, temp)) return "Couldn't get the song file"

            // Tags inside the file (album, year and genre only live there).
            val tagged = withContext(Dispatchers.IO) { writeFileTags(temp, change) }

            // The cover Telegram shows: the new one, else the one already there.
            val thumbFile = File(dir, "cover.jpg")
            val thumb: InputThumbnail? = if (change.removeCover) null else withContext(Dispatchers.IO) {
                val src = change.coverPath?.let { File(it).readBytes() }
                    ?: embedded(temp)
                    ?: audio.albumCoverThumbnail?.file?.let { f -> telegram.fetchFile(f, 16, 30_000)?.let { File(it).readBytes() } }
                src?.let { scaledJpeg(it, 320) }?.let { (bytes, w, h) ->
                    thumbFile.writeBytes(bytes)
                    InputThumbnail(InputFileLocal(thumbFile.absolutePath), w, h)
                }
            }

            val input = InputMessageAudio(
                audio = InputAudio(InputFileLocal(temp.absolutePath), thumb, audio.duration, change.title, change.artist),
                caption = content.caption,
            )
            // TDLib answers once the edit is done on Telegram's side; until then the post keeps its old file.
            val timeout = 10 * 60_000L + temp.length() / 50_000 * 1_000
            val r = withTimeoutOrNull(timeout) { telegram.client.editMessageMedia(chatId, messageId, null, input) }
                ?: return "Telegram didn't confirm in time. The post wasn't changed."
            if (r !is TdlResult.Success) return (r as? TdlResult.Failure)?.message ?: "Telegram refused the change"
            library.addMessage(r.result)
            if (!tagged) Log.i(TAG, "tags of $name couldn't be written into the file; title, artist and cover were")
            return null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "write $messageId failed", e)
            return e.message ?: "Couldn't change the song"
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The phone's copy from the backup folder when there is one (no download), else Telegram's file. */
    private suspend fun copySource(chatId: Long, messageId: Long, file: dev.g000sha256.tdl.dto.File, out: File): Boolean {
        val folder = prefs.syncFolder?.let(Uri::parse)
        val pair = if (chatId == prefs.syncChat && folder != null) db.sync().byMessage(chatId, messageId) else null
        if (pair != null && folder != null) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val docId = DocumentsContract.getTreeDocumentId(folder).trimEnd('/') + "/" + pair.path
                    val uri = DocumentsContract.buildDocumentUriUsingTree(folder, docId)
                    context.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { i.copyTo(it) } } != null
                }.getOrDefault(false)
            }
            if (ok && out.length() > 0) return true
        }
        val path = telegram.fetchFile(file, 16, 15 * 60_000L) ?: return false
        withContext(Dispatchers.IO) { File(path).copyTo(out, overwrite = true) }
        return out.length() > 0
    }

    private fun writeFileTags(f: File, c: Change): Boolean = try {
        org.jaudiotagger.tag.TagOptionSingleton.getInstance().isAndroid = true
        java.util.logging.Logger.getLogger("org.jaudiotagger").level = java.util.logging.Level.OFF
        val af = org.jaudiotagger.audio.AudioFileIO.read(f)
        val tag = af.tagOrCreateAndSetDefault
        fun put(key: org.jaudiotagger.tag.FieldKey, v: String) {
            if (v.isBlank()) runCatching { tag.deleteField(key) } else tag.setField(key, v)
        }
        put(org.jaudiotagger.tag.FieldKey.TITLE, c.title)
        put(org.jaudiotagger.tag.FieldKey.ARTIST, c.artist)
        put(org.jaudiotagger.tag.FieldKey.ALBUM, c.album)
        put(org.jaudiotagger.tag.FieldKey.YEAR, c.year)
        put(org.jaudiotagger.tag.FieldKey.GENRE, c.genre)
        if (c.removeCover) tag.deleteArtworkField()
        c.coverPath?.let { p ->
            tag.deleteArtworkField()
            tag.setField(org.jaudiotagger.tag.images.ArtworkFactory.createArtworkFromFile(File(p)))
        }
        af.commit()
        true
    } catch (e: Throwable) {
        Log.w(TAG, "tags not written into ${f.name}", e)
        false
    }

    private fun embedded(f: File): ByteArray? {
        val r = MediaMetadataRetriever()
        return try { r.setDataSource(f.absolutePath); r.embeddedPicture } catch (_: Exception) { null } finally { r.release() }
    }

    private fun scaledJpeg(raw: ByteArray, maxPx: Int): Triple<ByteArray, Int, Int>? {
        val full = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
        val s = minOf(1f, maxPx.toFloat() / maxOf(full.width, full.height))
        val bmp = if (s < 1f) android.graphics.Bitmap.createScaledBitmap(full, (full.width * s).toInt().coerceAtLeast(1), (full.height * s).toInt().coerceAtLeast(1), true) else full
        val bytes = java.io.ByteArrayOutputStream().use { o -> bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, o); o.toByteArray() }
        return Triple(bytes, bmp.width, bmp.height)
    }

    companion object { private const val TAG = "SongWriter" }
}
