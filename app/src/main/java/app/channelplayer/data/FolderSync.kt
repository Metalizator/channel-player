package app.channelplayer.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.util.Log
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.ChatMemberStatusAdministrator
import dev.g000sha256.tdl.dto.ChatMemberStatusCreator
import dev.g000sha256.tdl.dto.ChatTypeSupergroup
import dev.g000sha256.tdl.dto.InputAudio
import dev.g000sha256.tdl.dto.InputFileLocal
import dev.g000sha256.tdl.dto.InputMessageAudio
import dev.g000sha256.tdl.dto.Message
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * Keeps a phone folder and a channel in step, adding only (nothing is ever deleted on either side).
 *
 * - Music files in the folder that the channel doesn't have are posted to the channel as audio.
 * - Channel tracks the folder doesn't have are downloaded into the folder (only new posts by default).
 * - Files are matched by file name, and every pairing is remembered, so nothing is copied twice.
 * - If the same name exists on both sides, the phone's file is kept as it is.
 */
class FolderSync(
    private val context: Context,
    private val prefs: Prefs,
    private val db: AppDatabase,
    private val telegram: Telegram,
    private val library: LibraryRepository,
) {
    data class Status(val running: Boolean = false, val message: String = "", val stopping: Boolean = false)

    private val _status = MutableStateFlow(Status(message = prefs.syncLastResult))
    val status: StateFlow<Status> = _status
    private val mutex = Mutex()
    private val stopRequested = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Stops after the files being copied right now are done, and keeps sync paused until [resume]. */
    fun pause() {
        prefs.syncPaused = true
        if (_status.value.running) {
            stopRequested.set(true)
            _status.value = _status.value.copy(stopping = true, message = "Pausing after the files in progress finish…")
        } else {
            finish("Paused. Tap Resume to continue.")
        }
    }

    fun resume() {
        prefs.syncPaused = false
    }

    private data class LocalFile(val path: String, val name: String, val uri: Uri, val size: Long)

    private fun say(text: String) {
        if (stopRequested.get()) return
        _status.value = Status(running = true, message = text)
    }

    /** Runs one sync pass. Returns false if it should be retried later (for example no Wi-Fi). */
    suspend fun run(): Boolean = mutex.withLock {
        try {
            val done = runLocked()
            done
        } catch (e: kotlinx.coroutines.CancellationException) {
            finish("Interrupted (for example Wi-Fi dropped). It continues where it stopped on the next run.")
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "sync failed", e)
            finish("Sync stopped: ${e.message}")
            false
        }
    }

    private fun finish(text: String) {
        val stamped = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date()) + " · " + text
        prefs.syncLastResult = stamped
        _status.value = Status(running = false, message = stamped)
    }

    private suspend fun runLocked(): Boolean {
        stopRequested.set(false)
        if (prefs.syncPaused) return true.also { finish("Paused. Tap Resume to continue.") }
        val folder = prefs.syncFolder?.let(Uri::parse) ?: return true.also { finish("Choose a folder first.") }
        val chatId = prefs.syncChat.takeIf { it != 0L } ?: return true.also { finish("Choose a channel first.") }
        if (!hasFolderAccess(folder)) return true.also { finish("The app lost access to the folder. Choose it again in Settings.") }

        say("Waiting for Telegram…")
        withTimeoutOrNull(60_000) { library.waitUntilSignedIn() } ?: return false.also { finish("Not signed in to Telegram.") }

        val channel = db.channels().get(chatId) ?: return true.also { finish("The sync channel isn't in your channel list anymore.") }
        // Music and files must be fully known first, or files already in the channel could be posted again.
        if (channel.phase < 2) return false.also { finish("Waiting for the channel scan to finish before syncing.") }
        val canPost = canPost(chatId)

        say("Looking at the folder…")
        val local = withContext(Dispatchers.IO) { listAudio(folder) }
        val channelTracks = db.tracks().allFor(chatId)
        val pairs = db.sync().forChat(chatId)
        val pairedPaths = pairs.map { it.path }.toHashSet()
        val pairedMessages = pairs.map { it.messageId }.toHashSet()
        val channelByName = channelTracks.groupBy { it.fileName.lowercase() }
        val localNames = local.map { it.name.lowercase() }.toHashSet()

        // Remember files that already exist on both sides, so later renames on one side don't cause copies.
        for (f in local) {
            if (f.path in pairedPaths) continue
            val match = channelByName[f.name.lowercase()]?.firstOrNull() ?: continue
            db.sync().upsert(SyncEntity(f.path, chatId, match.messageId, f.size, 2, System.currentTimeMillis()))
            pairedPaths += f.path
            pairedMessages += match.messageId
        }

        var uploaded = 0
        var downloaded = 0
        var failed = 0

        // Files from an upload that was cut off (app closed or updated) are finished by Telegram itself
        // when it starts again, so don't post them a second time. Old leftovers are cleaned up.
        val inFlight = HashSet<String>()
        File(context.cacheDir, "sync-upload").listFiles()?.forEach { f ->
            if (System.currentTimeMillis() - f.lastModified() < 6 * 3600_000L) inFlight += f.name.lowercase() else f.delete()
        }

        // 1. Phone → channel
        val toUpload = local.filter { it.path !in pairedPaths && it.name.replace('/', '_').lowercase() !in inFlight }
        if (toUpload.isNotEmpty() && !canPost) {
            finish("Can't post to ${channel.title}: you need to be its owner or an admin who can post.")
        } else {
            val next = java.util.concurrent.atomic.AtomicInteger(0)
            val ok = java.util.concurrent.atomic.AtomicInteger(0)
            val bad = java.util.concurrent.atomic.AtomicInteger(0)
            var noNetwork = false
            // Several files at once: most of the time goes to waiting on Telegram, not to the phone.
            coroutineScope {
                repeat(PARALLEL_UPLOADS) {
                    launch {
                        while (!stopRequested.get()) {
                            if (!networkAllowed()) { noNetwork = true; break }
                            val i = next.getAndIncrement()
                            if (i >= toUpload.size) break
                            val f = toUpload[i]
                            say("Uploading: ${ok.get() + bad.get()} of ${toUpload.size} done · ${f.name}")
                            val message = upload(chatId, f)
                            if (message != null) {
                                library.addMessage(message)
                                db.sync().upsert(SyncEntity(f.path, chatId, message.id, f.size, 0, System.currentTimeMillis()))
                                synchronized(pairedMessages) { pairedMessages += message.id }
                                ok.incrementAndGet()
                            } else bad.incrementAndGet()
                        }
                    }
                }
            }
            uploaded = ok.get()
            failed += bad.get()
            if (stopRequested.get()) return true.also { finish(summary(uploaded, downloaded, failed) + " Paused. Tap Resume to continue.") }
            if (noNetwork) return false.also { finish(summary(uploaded, downloaded, failed) + " Waiting for Wi-Fi.") }
        }

        // 2. Channel → phone
        val mode = prefs.syncDownloadMode
        if (mode != 0) {
            val since = prefs.syncSince
            val toDownload = channelTracks
                .filter { it.messageId !in pairedMessages }
                .filter { it.fileName.isBlank() || it.fileName.lowercase() !in localNames }
                .filter { mode == 2 || it.date >= since }
                .sortedBy { it.date }
            for ((i, t) in toDownload.withIndex()) {
                if (stopRequested.get()) return true.also { finish(summary(uploaded, downloaded, failed) + " Paused. Tap Resume to continue.") }
                if (!networkAllowed()) return false.also { finish(summary(uploaded, downloaded, failed) + " Waiting for Wi-Fi.") }
                if (freeBytes() < t.sizeBytes * 2 + 300L * 1024 * 1024) {
                    finish(summary(uploaded, downloaded, failed) + " Stopped: the phone is almost out of space.")
                    return true
                }
                val name = fileNameFor(t)
                say("Downloading ${i + 1} of ${toDownload.size}: $name")
                val path = download(folder, t, name)
                if (path != null) {
                    db.sync().upsert(SyncEntity(path, chatId, t.messageId, t.sizeBytes, 1, System.currentTimeMillis()))
                    localNames += name.lowercase()
                    downloaded++
                } else failed++
            }
        }

        finish(summary(uploaded, downloaded, failed))
        return true
    }

    private fun summary(up: Int, down: Int, failed: Int): String = when {
        up == 0 && down == 0 && failed == 0 -> "Everything is in sync."
        else -> listOfNotNull(
            if (up > 0) "$up uploaded" else null,
            if (down > 0) "$down downloaded" else null,
            if (failed > 0) "$failed failed (will retry)" else null,
        ).joinToString(", ") + "."
    }

    // ---------- Duplicates ----------

    /** Posts in the channel with the same file name and size. The oldest of each group is kept. */
    data class Duplicate(val name: String, val keep: Long, val extra: List<Long>)

    suspend fun findDuplicates(chatId: Long): List<Duplicate> =
        db.tracks().allFor(chatId)
            .filter { it.fileName.isNotBlank() && it.sizeBytes > 0 }
            .groupBy { it.fileName.lowercase() to it.sizeBytes }
            .values
            .filter { it.size > 1 }
            .map { group ->
                val sorted = group.sortedBy { it.messageId }
                Duplicate(sorted.first().fileName, sorted.first().messageId, sorted.drop(1).map { it.messageId })
            }
            .sortedBy { it.name.lowercase() }

    /** Deletes the extra copies from the channel. Returns how many posts were deleted. */
    suspend fun deleteDuplicates(chatId: Long, dups: List<Duplicate>): Int {
        var deleted = 0
        for (d in dups) for (old in d.extra) db.sync().repoint(chatId, old, d.keep)
        for (chunk in dups.flatMap { it.extra }.chunked(100)) {
            val r = telegram.client.deleteMessages(chatId, chunk.toLongArray(), true)
            if (r is TdlResult.Success) {
                db.tracks().delete(chatId, chunk)
                deleted += chunk.size
            }
        }
        return deleted
    }

    // ---------- Phone side ----------

    private fun hasFolderAccess(folder: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == folder && it.isReadPermission && it.isWritePermission }

    /** Lists the music files in the folder and its subfolders. */
    private fun listAudio(tree: Uri): List<LocalFile> {
        val out = ArrayList<LocalFile>()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        fun walk(docId: String, prefix: String, depth: Int) {
            if (depth > 12) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (name.startsWith(".")) continue
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(id, "$prefix$name/", depth + 1)
                    } else if (isMusic(name, mime)) {
                        out += LocalFile("$prefix$name", name, DocumentsContract.buildDocumentUriUsingTree(tree, id), c.getLong(3))
                    }
                }
            }
        }
        walk(rootId, "", 0)
        return out
    }

    private fun isMusic(name: String, mime: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in MUSIC_EXTENSIONS || (mime.startsWith("audio/") && ext !in PLAYLIST_EXTENSIONS)
    }

    private fun freeBytes(): Long = try {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    } catch (_: Exception) {
        Long.MAX_VALUE
    }

    private fun networkAllowed(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return !prefs.syncWifiOnly || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    // ---------- Upload ----------

    /** Posts one file to the channel and waits until Telegram confirms it. Returns the final post, or null. */
    private suspend fun upload(chatId: Long, f: LocalFile): Message? {
        val dir = File(context.cacheDir, "sync-upload").apply { mkdirs() }
        val temp = File(dir, f.name.replace('/', '_'))
        try {
            // TDLib needs a real file path; the folder only gives us a content stream, so copy it first.
            withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(f.uri)?.use { input -> temp.outputStream().use { input.copyTo(it) } }
                    ?: throw java.io.IOException("Can't read ${f.name}")
            }
            val tags = withContext(Dispatchers.IO) { readTags(temp) }
            val content = InputMessageAudio(
                audio = InputAudio(InputFileLocal(temp.absolutePath), null, tags.durationSec, tags.title, tags.artist),
                caption = null,
            )
            return coroutineScope {
                // Start listening before sending, so a quick confirmation isn't missed.
                var tempId = 0L
                val outcome = async(start = CoroutineStart.UNDISPATCHED) {
                    merge(
                        telegram.client.messageSendSucceededUpdates.map { it.oldMessageId to it.message },
                        telegram.client.messageSendFailedUpdates.map { it.oldMessageId to null },
                    ).filter { it.first == tempId }.first().second
                }
                val sent = telegram.client.sendMessage(chatId = chatId, inputMessageContent = content)
                if (sent !is TdlResult.Success) {
                    outcome.cancel()
                    Log.w(TAG, "send failed: $sent")
                    return@coroutineScope null
                }
                tempId = sent.result.id
                // Allow plenty of time for big files on slow Wi-Fi.
                val timeout = 10 * 60_000L + f.size / 50_000 * 1_000
                withTimeoutOrNull(timeout) { outcome.await() }.also { if (it == null) outcome.cancel() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "upload ${f.name} failed", e)
            return null
        } finally {
            temp.delete()
        }
    }

    private data class Tags(val title: String, val artist: String, val durationSec: Int)

    private fun readTags(file: File): Tags {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            Tags(
                title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty(),
                artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                durationSec = ((r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000).toInt(),
            )
        } catch (_: Exception) {
            Tags("", "", 0)
        } finally {
            r.release()
        }
    }

    /** Only the owner or admins with posting rights can post in a channel; in groups, members can too. */
    private suspend fun canPost(chatId: Long): Boolean {
        val chat = (telegram.client.getChat(chatId) as? TdlResult.Success)?.result ?: return false
        val type = chat.type as? ChatTypeSupergroup ?: return true
        val group = (telegram.client.getSupergroup(type.supergroupId) as? TdlResult.Success)?.result ?: return false
        return when (val s = group.status) {
            is ChatMemberStatusCreator -> true
            is ChatMemberStatusAdministrator -> !group.isChannel || s.rights.canPostMessages
            else -> !group.isChannel && chat.permissions.canSendAudios
        }
    }

    // ---------- Download ----------

    private fun fileNameFor(t: TrackEntity): String {
        if (t.fileName.isNotBlank()) return t.fileName.replace('/', '_')
        val ext = when {
            t.mimeType.contains("mp4") || t.mimeType.contains("m4a") -> "m4a"
            t.mimeType.contains("ogg") -> "ogg"
            t.mimeType.contains("flac") -> "flac"
            else -> "mp3"
        }
        val base = listOf(t.artist, t.title).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { "Track ${t.messageId shr 20}" }
        return "$base.$ext".replace(Regex("[\\\\/:*?\"<>|]"), "_")
    }

    /** Downloads one track and writes it into the folder. Returns its path inside the folder, or null. */
    private suspend fun download(tree: Uri, t: TrackEntity, name: String): String? {
        return try {
            val file = telegram.audioFile(t.chatId, t.messageId)
            val path = telegram.fetchFile(file, 4, timeoutMs = 60 * 60_000L) ?: return null
            withContext(Dispatchers.IO) {
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val mime = t.mimeType.ifBlank { "audio/mpeg" }
                val target = DocumentsContract.createDocument(context.contentResolver, parent, mime, name) ?: return@withContext null
                context.contentResolver.openOutputStream(target)?.use { out -> File(path).inputStream().use { it.copyTo(out) } }
                // The folder may have renamed it (for example "song (1).mp3"), so read back the real name.
                context.contentResolver.query(target, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: name
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "download ${t.fileName} failed", e)
            null
        }
    }

    companion object {
        private const val TAG = "FolderSync"
        private const val PARALLEL_UPLOADS = 3
        val MUSIC_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wma", "alac", "aiff", "aif", "ape", "mka")
        val PLAYLIST_EXTENSIONS = setOf("m3u", "m3u8", "pls")
    }
}
