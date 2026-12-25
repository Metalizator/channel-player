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
 * Keeps a phone folder and a channel in step. By default it only adds; deleting can be turned on per direction.
 *
 * - Music files in the folder that the channel doesn't have are posted to the channel as audio.
 * - Channel tracks the folder doesn't have are downloaded into the folder (only new posts by default).
 * - Files are matched by file name, and every pairing is remembered, so nothing is copied twice.
 * - If the same name exists on both sides, the phone's file is kept as it is.
 * - Optional, off by default: a song deleted from the folder has its post deleted ([Prefs.syncDeletePosts]), and a
 *   post deleted in the channel has its file deleted ([Prefs.syncDeleteFiles]). Only paired files are touched,
 *   deletions from before the option was turned on are left alone, and a large batch waits for your OK.
 */
class FolderSync(
    private val context: Context,
    private val prefs: Prefs,
    private val db: AppDatabase,
    private val telegram: Telegram,
    private val library: LibraryRepository,
) {
    /** [speed] is bytes per second over the last few seconds while files are moving. */
    data class Status(val running: Boolean = false, val message: String = "", val stopping: Boolean = false, val speed: Long = 0)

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
        _status.value = Status(running = true, message = text, speed = speed)
    }

    // ---------- Speed ----------

    /** TDLib file ids that this sync is moving right now. */
    private val ourFiles = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val movedBytes = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var speed = 0L

    private fun startSpeedMeter(): kotlinx.coroutines.Job = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
        launch {
            telegram.client.fileUpdates.collect { u ->
                val f = u.file
                val last = ourFiles[f.id] ?: return@collect
                val now = maxOf(f.remote.uploadedSize, f.local.downloadedSize)
                if (now > last) { movedBytes.addAndGet(now - last); ourFiles[f.id] = now }
            }
        }
        var smoothed = 0.0
        while (true) {
            kotlinx.coroutines.delay(1_000)
            val b = movedBytes.getAndSet(0)
            smoothed = if (smoothed == 0.0) b.toDouble() else smoothed * 0.6 + b * 0.4
            speed = smoothed.toLong()
            val s = _status.value
            if (s.running) _status.value = s.copy(speed = speed)
        }
    }

    /** Runs one sync pass. Returns false if it should be retried later (for example no Wi-Fi). */
    suspend fun run(manual: Boolean = false): Boolean = mutex.withLock {
        try {
            val done = runLocked(manual)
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

    // Counted per run and added to the summary.
    private var removedPosts = 0
    private var removedFiles = 0
    private val notes = ArrayList<String>()

    private suspend fun runLocked(manual: Boolean): Boolean {
        val meter = startSpeedMeter()
        try {
            // The backup folder sync runs when set up (automatically only if auto sync is on);
            // channels saved to the phone are copied after it.
            val hasMain = prefs.syncFolder != null && prefs.syncChat != 0L && (manual || prefs.syncEnabled)
            val main = if (hasMain) runSteps(manual) else true
            if (stopRequested.get() || prefs.syncPaused) return main
            val copies = runPhoneCopies()
            return main && copies
        } finally {
            meter.cancel()
            ourFiles.clear()
            speed = 0
        }
    }

    private suspend fun runSteps(manual: Boolean): Boolean {
        stopRequested.set(false)
        removedPosts = 0
        removedFiles = 0
        notes.clear()
        if (prefs.syncPaused) return true.also { finish("Paused. Tap Resume to continue.") }
        val folder = prefs.syncFolder?.let(Uri::parse) ?: return true.also { finish("Choose a folder first.") }
        val chatId = prefs.syncChat.takeIf { it != 0L } ?: return true.also { finish("Choose a channel first.") }
        if (!hasFolderAccess(folder)) return true.also { finish("The app lost access to the folder. Choose it again in Sync → Sync settings.") }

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

        // 0. Songs deleted from the folder → delete their posts (opt-in).
        if (prefs.syncDeletePosts && networkAllowed()) {
            deletePostsOfRemovedFiles(chatId, local)
            pairedPaths.clear(); pairedMessages.clear()
            db.sync().forChat(chatId).forEach { pairedPaths += it.path; pairedMessages += it.messageId }
        }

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

        // 2a. Posts deleted in the channel → delete their files (opt-in).
        if (prefs.syncDeleteFiles) {
            if (!deleteFilesOfRemovedPosts(chatId, local, manual)) {
                return true.also { finish(summary(uploaded, downloaded, failed) + " Paused. Tap Resume to continue.") }
            }
        }
        val channelTracksNow = if (prefs.syncDeleteFiles) db.tracks().allFor(chatId) else channelTracks

        // 2. Channel → phone
        val mode = prefs.syncDownloadMode
        if (mode != 0) {
            val since = prefs.syncSince
            val toDownload = channelTracksNow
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

        val localNow = withContext(Dispatchers.IO) { listAudio(folder) }
        readMissingTags(folder, chatId, localNow)
        readMissingCovers(chatId, localNow)
        if (stopRequested.get()) return true.also { finish(summary(uploaded, downloaded, failed) + " Paused. Tap Resume to continue.") }

        finish(summary(uploaded, downloaded, failed))
        return true
    }

    private fun summary(up: Int, down: Int, failed: Int): String {
        val counts = if (up == 0 && down == 0 && failed == 0 && removedPosts == 0 && removedFiles == 0) {
            "Everything is in sync."
        } else {
            listOfNotNull(
                if (up > 0) "$up uploaded" else null,
                if (down > 0) "$down downloaded" else null,
                if (removedPosts > 0) "$removedPosts deleted from the channel" else null,
                if (removedFiles > 0) "$removedFiles deleted from the phone" else null,
                if (failed > 0) "$failed failed (will retry)" else null,
            ).joinToString(", ") + "."
        }
        return (listOf(counts) + notes).joinToString(" ")
    }

    // ---------- Deletion sync ----------

    /** More than this many deletions in one go is held until you confirm, in case a folder or channel vanished. */
    private fun bigBatch(paired: Int): Int = maxOf(20, paired / 10)

    /**
     * Files that were paired with a post but are no longer in the folder: their posts are deleted.
     * A file that only moved to another subfolder is still paired through its new path, so it doesn't count.
     */
    private suspend fun deletePostsOfRemovedFiles(chatId: Long, local: List<LocalFile>) {
        val localPaths = local.mapTo(HashSet()) { it.path }
        val pairs = db.sync().forChat(chatId)
        val trackIds = db.tracks().idsFor(chatId).toHashSet()
        val stillPaired = pairs.filter { it.path in localPaths }.mapTo(HashSet()) { it.messageId }
        // A file you brought back counts as synced again.
        pairs.filter { it.gone && it.path in localPaths && it.messageId in trackIds }.map { it.path }
            .chunked(500).forEach { db.sync().setGone(it, false) }
        val missing = pairs.filter { it.path !in localPaths }
        // Rows for files that moved, or whose post is gone too, only need forgetting.
        val stale = missing.filter { it.messageId in stillPaired || (!it.gone && it.messageId !in trackIds) }
        stale.map { it.path }.chunked(500).forEach { db.sync().delete(it) }
        val removed = missing.filter { !it.gone && it.messageId !in stillPaired && it.messageId in trackIds }
        prefs.syncHeldPosts = 0

        if (prefs.syncDeletePostsBaseline) {
            // Just turned on: what was deleted before stays in the channel.
            removed.map { it.path }.chunked(500).forEach { db.sync().setGone(it, true) }
            prefs.syncDeletePostsBaseline = false
            return
        }
        if (removed.isEmpty()) { prefs.syncApprovePosts = false; return }
        if (local.isEmpty()) {
            notes += "The folder looks empty, so no posts were deleted."
            return
        }
        if (removed.size > bigBatch(pairs.size) && !prefs.syncApprovePosts) {
            prefs.syncHeldPosts = removed.size
            notes += "${removed.size} songs are gone from the folder. Confirm in Sync → Sync settings before their posts are deleted."
            return
        }
        prefs.syncApprovePosts = false

        // Exact copies of the same song (same name and size) go too, or they would be downloaded back.
        val tracks = db.tracks().allFor(chatId)
        val byId = tracks.associateBy { it.messageId }
        val removedKeys = removed.mapNotNull { byId[it.messageId] }.map { it.fileName.lowercase() to it.sizeBytes }.toHashSet()
        val copies = tracks.filter {
            it.messageId !in stillPaired && it.fileName.isNotBlank() && (it.fileName.lowercase() to it.sizeBytes) in removedKeys
        }.map { it.messageId }
        val ids = (removed.map { it.messageId } + copies).distinct()
        say("Deleting ${ids.size} posts of songs removed from the folder…")

        var refused = 0
        for (chunk in ids.chunked(100)) {
            when (val r = telegram.client.deleteMessages(chatId, chunk.toLongArray(), true)) {
                is TdlResult.Success -> {
                    library.removeTracks(chatId, chunk)
                    val set = chunk.toHashSet()
                    db.sync().delete(removed.filter { it.messageId in set }.map { it.path })
                    removedPosts += chunk.size
                }
                is TdlResult.Failure -> {
                    Log.w(TAG, "delete posts failed: ${r.code} ${r.message}")
                    refused += chunk.size
                }
            }
        }
        if (refused > 0) notes += "Couldn't delete $refused posts: you need to be the channel's owner or an admin who can delete posts. Will retry."
    }

    /**
     * Posts that were paired with a file but no longer exist in the channel: their files are deleted.
     * Deletions seen live are already gone from the library; the whole channel is also re-checked about
     * twice a day (and on Sync now) for posts deleted while the app was closed.
     * Returns false if pause was pressed during the check.
     */
    private suspend fun deleteFilesOfRemovedPosts(chatId: Long, local: List<LocalFile>, manual: Boolean): Boolean {
        val baseline = prefs.syncDeleteFilesBaseline
        val sinceCheck = System.currentTimeMillis() - prefs.syncLastChannelCheck
        val due = baseline || sinceCheck > CHANNEL_CHECK_EVERY || (manual && sinceCheck > MANUAL_CHECK_GAP)
        var checked = false
        if (due && networkAllowed()) {
            say("Checking the channel for deleted posts…")
            val live = library.liveTrackIds(
                chatId,
                progress = { n -> say("Checking the channel for deleted posts… $n found") },
                shouldStop = { stopRequested.get() },
            )
            if (stopRequested.get()) return false
            val known = db.tracks().idsFor(chatId)
            when {
                live == null -> notes += "Couldn't check the channel for deleted posts. Will try again later."
                // A walk that finds far fewer posts than we know is more likely a Telegram hiccup than a mass deletion.
                known.size >= 50 && live.ids.size < known.size / 2 ->
                    notes += "The channel check found only ${live.ids.size} of ${known.size} songs, so nothing was deleted. Will check again later."
                else -> {
                    library.removeTracks(chatId, known.filter { it !in live.ids && it <= live.newestAtStart })
                    prefs.syncLastChannelCheck = System.currentTimeMillis()
                    checked = true
                }
            }
        }
        // Turning this on only counts posts deleted from now on, which needs one finished check first.
        if (baseline && !checked) return true

        val localByPath = local.associateBy { it.path }
        val trackIds = db.tracks().idsFor(chatId).toHashSet()
        val pairs = db.sync().forChat(chatId)
        val removed = pairs.filter { !it.gone && it.messageId !in trackIds && it.path in localByPath }
        prefs.syncHeldFiles = 0

        if (baseline) {
            removed.map { it.path }.chunked(500).forEach { db.sync().setGone(it, true) }
            prefs.syncDeleteFilesBaseline = false
            return true
        }
        if (removed.isEmpty()) { prefs.syncApproveFiles = false; return true }
        if (removed.size > bigBatch(pairs.size) && !prefs.syncApproveFiles) {
            prefs.syncHeldFiles = removed.size
            notes += "${removed.size} posts are gone from the channel. Confirm in Sync → Sync settings before their songs are deleted from the phone."
            return true
        }
        prefs.syncApproveFiles = false

        var kept = 0
        for ((i, p) in removed.withIndex()) {
            val f = localByPath.getValue(p.path)
            say("Deleting ${i + 1} of ${removed.size} from the phone: ${f.name}")
            // The phone wins: a file that changed since it was synced is kept, and posted again as a new song.
            if (f.size != p.sizeBytes && p.sizeBytes > 0) {
                db.sync().delete(listOf(p.path))
                kept++
                continue
            }
            val ok = withContext(Dispatchers.IO) {
                try {
                    DocumentsContract.deleteDocument(context.contentResolver, f.uri)
                } catch (e: Exception) {
                    Log.w(TAG, "delete ${f.path} failed", e)
                    false
                }
            }
            if (ok) {
                db.sync().delete(listOf(p.path))
                removedFiles++
            }
        }
        if (kept > 0) notes += "$kept changed songs were kept on the phone and will be posted again."
        return true
    }

    // ---------- Duplicates ----------

    /** Posts in the channel with the same file name and size. The oldest of each group is kept. */
    data class Duplicate(val name: String, val keep: Long, val extra: List<Long>)

    /** Why songs in the folder aren't (or aren't separately) in the channel. Each list holds file paths. */
    data class MissingReport(
        val notUploaded: List<String>,
        val hidden: List<String>,
        val otherFormats: List<String>,
        val cueSheets: List<String>,
        val sharedPosts: List<String>,
        val folderSongs: Int,
        val channelSongs: Int,
    )

    /** Compares the folder with the channel and explains every song that isn't a post of its own. */
    suspend fun missingReport(chatId: Long): MissingReport? = withContext(Dispatchers.IO) {
        val tree = prefs.syncFolder?.let(Uri::parse) ?: return@withContext null
        val notUploaded = ArrayList<String>()
        val hidden = ArrayList<String>()
        val other = ArrayList<String>()
        val cue = ArrayList<String>()
        val pairs = db.sync().forChat(chatId).filter { !it.gone }
        val paired = pairs.associateBy { it.path }
        val music = ArrayList<String>()
        fun walk(docId: String, prefix: String, inHidden: Boolean, depth: Int) {
            if (depth > 12) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    val path = "$prefix$name"
                    val isHidden = inHidden || name.startsWith(".")
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) { walk(id, "$path/", isHidden, depth + 1); continue }
                    val ext = name.substringAfterLast('.', "").lowercase()
                    when {
                        isMusic(name, mime) && isHidden -> hidden += path
                        isMusic(name, mime) -> { music += path; if (path !in paired) notUploaded += path }
                        ext == "cue" -> cue += path
                        ext in PLAYLIST_EXTENSIONS || ext in IGNORED_EXTENSIONS || name.startsWith(".") || mime.startsWith("image/") -> {}
                        else -> other += path
                    }
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), "", false, 0)
        val present = music.toHashSet()
        val shared = pairs.filter { it.path in present }.groupBy { it.messageId }.values.filter { it.size > 1 }
            .flatMap { group -> group.drop(1).map { it.path } }
        MissingReport(notUploaded.sorted(), hidden.sorted(), other.sorted(), cue.sorted(), shared.sorted(), music.size + hidden.size, db.tracks().allFor(chatId).size)
    }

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
            // Telegram shows the album cover only if it's sent with the song: up to 320 px, JPEG.
            val cover = withContext(Dispatchers.IO) {
                coverJpeg({ it.setDataSource(temp.absolutePath) }, 320)?.let { bytes ->
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@let null
                    val file = File(dir, temp.name + ".cover.jpg").apply { writeBytes(bytes) }
                    dev.g000sha256.tdl.dto.InputThumbnail(InputFileLocal(file.absolutePath), bmp.width, bmp.height)
                }
            }
            val content = InputMessageAudio(
                audio = InputAudio(InputFileLocal(temp.absolutePath), cover, tags.durationSec, tags.title, tags.artist),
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
                (sent.result.content as? dev.g000sha256.tdl.dto.MessageAudio)?.audio?.audio?.id?.let { ourFiles[it] = 0L }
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
            File(dir, temp.name + ".cover.jpg").delete()
        }
    }

    private data class Tags(
        val title: String, val artist: String, val durationSec: Int,
        val album: String = "", val genre: String = "", val year: String = "",
    )

    private fun readTags(file: File): Tags = readTags { it.setDataSource(file.absolutePath) }

    private fun readTags(uri: Uri): Tags = readTags { it.setDataSource(context, uri) }

    private fun readTags(open: (MediaMetadataRetriever) -> Unit): Tags {
        val r = MediaMetadataRetriever()
        return try {
            open(r)
            Tags(
                title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty(),
                artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                durationSec = ((r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000).toInt(),
                album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().trim(),
                genre = cleanGenre(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE).orEmpty()),
                year = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR) ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
                    ?.let { Regex("(19|20)\\d\\d").find(it)?.value }.orEmpty(),
            )
        } catch (_: Exception) {
            Tags("", "", 0)
        } finally {
            r.release()
        }
    }

    /** ID3 genres can be stored as "(17)" or "17"; turn the common ones into names. */
    private fun cleanGenre(g: String): String {
        val t = g.trim()
        val n = Regex("^\\(?(\\d{1,3})\\)?$").find(t)?.groupValues?.get(1)?.toIntOrNull() ?: return t
        return ID3_GENRES.getOrNull(n) ?: t
    }

    /** Reads album, genre and year from the phone's copies of synced songs that don't have them yet. */
    private suspend fun readMissingTags(tree: Uri, chatId: Long, local: List<LocalFile>) {
        val tagged = db.tags().taggedIds(chatId).toHashSet()
        val byPath = local.associateBy { it.path }
        val todo = db.sync().forChat(chatId).filter { it.messageId !in tagged && it.path in byPath }
        for ((i, pair) in todo.withIndex()) {
            if (stopRequested.get()) return
            if (i % 25 == 0) say("Reading album and genre tags: $i of ${todo.size}")
            val f = byPath[pair.path] ?: continue
            val t = withContext(Dispatchers.IO) { readTags(f.uri) }
            db.tags().upsert(TagEntity(chatId, pair.messageId, t.album, t.genre, t.year))
        }
    }

    /**
     * Songs whose post has no cover get the cover embedded in the phone's copy, so lists show album art.
     * Songs without any embedded art are marked with an empty thumbnail so they aren't read again.
     */
    private suspend fun readMissingCovers(chatId: Long, local: List<LocalFile>) {
        val missing = db.tracks().withoutThumb(chatId).toHashSet()
        if (missing.isEmpty()) return
        val byPath = local.associateBy { it.path }
        val todo = db.sync().forChat(chatId).filter { it.messageId in missing && it.path in byPath }
        for ((i, pair) in todo.withIndex()) {
            if (stopRequested.get()) return
            if (i % 25 == 0) say("Reading album covers: $i of ${todo.size}")
            val f = byPath[pair.path] ?: continue
            val bytes = withContext(Dispatchers.IO) { coverJpeg({ it.setDataSource(context, f.uri) }, 160) }
            db.tracks().setMiniThumb(chatId, pair.messageId, bytes ?: ByteArray(0))
        }
    }

    /** A large cover for Now Playing, read from the phone's copy of a synced song. */
    suspend fun localCoverPath(chatId: Long, messageId: Long): String? = withContext(Dispatchers.IO) {
        val out = File(context.cacheDir, "covers/$chatId-$messageId.jpg")
        if (out.exists()) return@withContext out.absolutePath
        val folder = prefs.syncFolder?.let(Uri::parse) ?: return@withContext null
        val pair = db.sync().byMessage(chatId, messageId) ?: return@withContext null
        val uri = runCatching {
            val docId = DocumentsContract.getTreeDocumentId(folder).trimEnd('/') + "/" + pair.path
            DocumentsContract.buildDocumentUriUsingTree(folder, docId)
        }.getOrNull() ?: return@withContext null
        val bytes = coverJpeg({ it.setDataSource(context, uri) }, 640) ?: return@withContext null
        out.parentFile?.mkdirs()
        out.writeBytes(bytes)
        out.absolutePath
    }

    /** The picture embedded in an audio file, scaled to at most [maxPx] and saved as JPEG, or null. */
    private fun coverJpeg(open: (MediaMetadataRetriever) -> Unit, maxPx: Int): ByteArray? {
        val r = MediaMetadataRetriever()
        val raw = (try { open(r); r.embeddedPicture } catch (_: Exception) { null } finally { r.release() }) ?: return null
        return try {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
            val full = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val scale = minOf(1f, maxPx.toFloat() / maxOf(full.width, full.height))
            val bmp = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true) else full
            java.io.ByteArrayOutputStream().use { o -> bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, o); o.toByteArray() }
        } catch (_: Throwable) {
            null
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

    // ---------- Other channels saved to the phone (one way: channel → phone) ----------

    /** Copies the songs of every channel saved to the phone into its own folder. Never posts or deletes anything. */
    private suspend fun runPhoneCopies(): Boolean {
        stopRequested.set(false)
        val copies = prefs.phoneCopies.value.values.toList()
        if (copies.isEmpty()) return true
        val parent = prefs.phoneParent?.let(Uri::parse) ?: return true
        if (!hasFolderAccess(parent)) {
            finish("The app lost access to the folder for channels saved to the phone. Turn Save to phone off and on again.")
            return true
        }
        withTimeoutOrNull(60_000) { library.waitUntilSignedIn() } ?: return false
        var copied = 0
        var failed = 0
        fun summary() = "Saved $copied songs from other channels to the phone" + (if (failed > 0) " ($failed failed, tried again next time)" else "") + "."
        for (cp in copies) {
            val done = db.phoneCopies().done(cp.chatId).toHashSet()
            val folderUri = DocumentsContract.buildDocumentUriUsingTree(parent, cp.folderId)
            val names = withContext(Dispatchers.IO) { childNames(parent, cp.folderId) }
            val title = db.channels().get(cp.chatId)?.title ?: "a channel"
            val todo = db.tracks().allFor(cp.chatId)
                .filter { it.messageId !in done && (cp.allSongs || it.date >= cp.since) }
                .sortedBy { it.date }
            for ((i, t) in todo.withIndex()) {
                if (stopRequested.get()) return true.also { finish(summary() + " Paused. Tap Resume to continue.") }
                if (!networkAllowed()) return false.also { finish(summary() + " Waiting for Wi-Fi.") }
                if (freeBytes() < t.sizeBytes * 2 + 300L * 1024 * 1024) return true.also { finish(summary() + " Stopped: the phone is almost out of space.") }
                val name = fileNameFor(t)
                if (name.lowercase() in names) {
                    db.phoneCopies().upsert(PhoneCopyEntity(cp.chatId, t.messageId, name, System.currentTimeMillis()))
                    continue
                }
                say("Saving $title to the phone: ${i + 1} of ${todo.size}")
                val got = download(parent, t, name, folderUri)
                if (got != null) {
                    db.phoneCopies().upsert(PhoneCopyEntity(cp.chatId, t.messageId, got, System.currentTimeMillis()))
                    names += got.lowercase()
                    copied++
                } else failed++
            }
        }
        if (copied > 0 || failed > 0) finish(summary())
        return true
    }

    private fun childNames(tree: Uri, docId: String): HashSet<String> {
        val out = HashSet<String>()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) c.getString(0)?.let { out += it.lowercase() }
        }
        return out
    }

    /**
     * Makes (or finds) the folder for a channel saved to the phone, inside the picked parent folder.
     * Returns its document id, or an error to show.
     */
    fun phoneFolderFor(parent: Uri, channelTitle: String): Result<String> = runCatching {
        val parentId = DocumentsContract.getTreeDocumentId(parent)
        val backupId = prefs.syncFolder?.let { runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(it)) }.getOrNull() }
        if (backupId != null && (parentId == backupId || parentId.startsWith("$backupId/"))) {
            throw IllegalArgumentException("That folder is your backup folder or inside it, so its songs would be posted to your backup channel. Pick a folder outside it.")
        }
        val name = channelTitle.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "Channel" }
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, parentId)
        val existing = context.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
            null, null, null,
        )?.use { c ->
            var found: String? = null
            while (c.moveToNext()) if (c.getString(1) == name && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) found = c.getString(0)
            found
        }
        val id = existing ?: run {
            val dir = DocumentsContract.createDocument(
                context.contentResolver,
                DocumentsContract.buildDocumentUriUsingTree(parent, parentId),
                DocumentsContract.Document.MIME_TYPE_DIR,
                name,
            ) ?: throw IllegalStateException("Couldn't create the folder $name.")
            DocumentsContract.getDocumentId(dir)
        }
        if (backupId != null && (id == backupId || id.startsWith("$backupId/") || backupId.startsWith("$id/"))) {
            throw IllegalArgumentException("The folder $name overlaps your backup folder. Pick another place.")
        }
        if (prefs.phoneCopies.value.values.any { it.folderId == id }) throw IllegalArgumentException("Another channel already uses the folder $name.")
        id
    }

    /** Downloads one track and writes it into the folder. Returns its path inside the folder, or null. */
    private suspend fun download(tree: Uri, t: TrackEntity, name: String, parentDoc: Uri? = null): String? {
        return try {
            val file = telegram.audioFile(t.chatId, t.messageId)
            ourFiles[file.id] = file.local.downloadedSize
            val path = telegram.fetchFile(file, 4, timeoutMs = 60 * 60_000L) ?: return null
            withContext(Dispatchers.IO) {
                val parent = parentDoc ?: DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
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
        private const val CHANNEL_CHECK_EVERY = 12 * 3600_000L
        private const val MANUAL_CHECK_GAP = 10 * 60_000L
        val MUSIC_EXTENSIONS = setOf(
            "mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wma", "alac", "aiff", "aif", "aifc", "ape", "mka",
            "wv", "dsf", "dff", "mpc", "tta", "m4b", "mp2", "ac3", "amr", "caf",
        )
        private val IGNORED_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "txt", "nfo", "log", "nomedia", "ini", "db", "sfv", "md5", "accurip", "url")
        val PLAYLIST_EXTENSIONS = setOf("m3u", "m3u8", "pls")
        private val ID3_GENRES = listOf(
            "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal", "New Age",
            "Oldies", "Other", "Pop", "R&B", "Rap", "Reggae", "Rock", "Techno", "Industrial", "Alternative", "Ska",
            "Death Metal", "Pranks", "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz+Funk", "Fusion",
            "Trance", "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise", "Alternative Rock",
            "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic",
            "Darkwave", "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy",
            "Cult", "Gangsta", "Top 40", "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret", "New Wave",
            "Psychedelic", "Rave", "Showtunes", "Trailer", "Lo-Fi", "Tribal", "Acid Punk", "Acid Jazz", "Polka", "Retro",
            "Musical", "Rock & Roll", "Hard Rock",
        )
    }
}
