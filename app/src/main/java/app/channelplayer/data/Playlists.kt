package app.channelplayer.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Brings in playlists, matched to tracks in your channels by file name (or artist and title):
 * - straight from Poweramp, which lets other apps read its playlists once you allow it there, and
 * - from M3U / M3U8 files in the synced folder.
 */
class Playlists(
    private val context: Context,
    private val prefs: Prefs,
    private val db: AppDatabase,
) {
    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message

    /**
     * Asks Poweramp to let this app read its playlists. Poweramp only answers while it is running, so this
     * first wakes it with a direct message to its API receiver, then asks again from the visible screen.
     */
    suspend fun askPowerampPermission(activity: Context): Boolean {
        var reached = false
        try {
            context.sendBroadcast(
                Intent(ACTION_ASK_FOR_DATA_PERMISSION)
                    .setComponent(ComponentName(POWERAMP, POWERAMP_API_RECEIVER))
                    .putExtra("pak", context.packageName),
            )
            reached = true
        } catch (e: Exception) {
            Log.w(TAG, "broadcast to Poweramp failed", e)
        }
        kotlinx.coroutines.delay(1_500)
        if (hasPowerampAccess()) return true
        try {
            activity.startActivity(
                Intent(ACTION_ASK_FOR_DATA_PERMISSION)
                    .setComponent(ComponentName(POWERAMP, POWERAMP_API_ACTIVITY))
                    .putExtra("pak", context.packageName),
            )
            reached = true
        } catch (e: Exception) {
            Log.w(TAG, "starting Poweramp API activity failed", e)
        }
        return reached
    }

    /** True once Poweramp lets us read its data. */
    fun hasPowerampAccess(): Boolean = try {
        context.contentResolver.query(Uri.parse("content://$POWERAMP_AUTHORITY/playlists"), null, null, null, null)
            ?.use { true } ?: false
    } catch (_: Exception) {
        false
    }

    fun powerampInstalled(): Boolean = try {
        context.packageManager.getPackageInfo(POWERAMP, 0); true
    } catch (_: Exception) {
        false
    }

    /** Re-reads all playlists and stores the result. Returns a short summary for the screen. */
    suspend fun refresh(): String = withContext(Dispatchers.IO) {
        val index = Index(db.tracks().names(), db.sync().all())
        val found = ArrayList<PlaylistEntity>()
        val notes = ArrayList<String>()

        val fromPoweramp = readPoweramp()
        when {
            fromPoweramp == null && powerampInstalled() -> notes += "Poweramp hasn't allowed access yet"
            fromPoweramp != null -> found += fromPoweramp.map { (name, entries) -> index.toPlaylist(cleanName(name), "poweramp", entries) }
        }
        val fromFiles = readM3uFiles()
        // A Poweramp playlist wins over an exported file with the same name.
        found += fromFiles.filter { (name, _) -> found.none { it.name == cleanName(name) } }.map { (name, entries) -> index.toPlaylist(cleanName(name), "m3u", entries) }

        // Playlists you edited in the app are the app's own now; an import never overwrites them.
        val claimed = prefs.claimedPlaylists
        val own = db.playlists().appNames().toSet()
        found.removeAll { it.name in claimed || it.name in own }
        db.playlists().upsertAll(found)
        if (fromPoweramp != null) db.playlists().deleteMissing("poweramp", found.filter { it.source == "poweramp" }.map { it.name } + "\u0000")
        db.playlists().deleteMissing("m3u", found.filter { it.source == "m3u" }.map { it.name } + "\u0000")

        val text = if (found.isEmpty()) "No playlists found" + (if (notes.isEmpty()) "." else " (${notes.joinToString()}).")
        else "${found.size} playlists, ${found.sumOf { it.matched }} of ${found.sumOf { it.total }} songs found in your channels." +
            (if (notes.isEmpty()) "" else " ${notes.joinToString()}.")
        _message.value = text
        text
    }

    suspend fun refreshQuietly() {
        try { refresh() } catch (e: Exception) { Log.w(TAG, "playlist refresh failed", e) }
    }

    // ---------- Editing in the app ----------

    /** Turns an imported playlist into the app's own, so re-imports leave your changes alone. */
    private suspend fun own(p: PlaylistEntity): PlaylistEntity {
        if (p.source != "app") prefs.claimedPlaylists = prefs.claimedPlaylists + p.name
        return p.copy(source = "app")
    }

    /** Adds a track; creates the playlist if it doesn't exist. Returns false if it was already there. */
    suspend fun addTrack(name: String, key: String): Boolean {
        val p = db.playlists().get(name)
        if (p == null) {
            db.playlists().upsert(PlaylistEntity(name, "app", key, 1, 1, System.currentTimeMillis()))
            return true
        }
        val keys = p.keys.split('\n').filter { it.isNotBlank() }
        if (key in keys) return false
        db.playlists().upsert(own(p).copy(keys = (keys + key).joinToString("\n"), total = p.total + 1, matched = p.matched + 1, updated = System.currentTimeMillis()))
        return true
    }

    suspend fun removeTrack(name: String, key: String) {
        val p = db.playlists().get(name) ?: return
        val keys = p.keys.split('\n').filter { it.isNotBlank() && it != key }
        db.playlists().upsert(own(p).copy(keys = keys.joinToString("\n"), total = maxOf(p.total - 1, keys.size), matched = keys.size, updated = System.currentTimeMillis()))
    }

    suspend fun create(name: String) {
        if (db.playlists().get(name) == null) db.playlists().upsert(PlaylistEntity(name, "app", "", 0, 0, System.currentTimeMillis()))
    }

    /** Returns false if another playlist already has the new name. */
    suspend fun rename(old: String, new: String): Boolean {
        if (old == new) return true
        if (db.playlists().get(new) != null) return false
        val p = db.playlists().get(old) ?: return false
        val owned = own(p)
        db.playlists().delete(old)
        db.playlists().upsert(owned.copy(name = new, updated = System.currentTimeMillis()))
        return true
    }

    suspend fun delete(name: String) {
        val p = db.playlists().get(name) ?: return
        own(p)
        db.playlists().delete(name)
    }

    /** Drops what exporters add to file names, like "Gym (imported 2024-05-01)" or "Gym_imported". */
    private fun cleanName(name: String): String =
        name.replace(Regex("(?i)[\\s_\\-]*[(\\[]?\\s*imported\\b.*$"), "").trim().ifBlank { name }

    // ---------- Poweramp ----------

    /** Playlist name → entries, or null if Poweramp isn't there or hasn't allowed access. */
    private fun readPoweramp(): List<Pair<String, List<Entry>>>? {
        val root = Uri.parse("content://$POWERAMP_AUTHORITY/playlists")
        return try {
            val lists = ArrayList<Pair<Long, String>>()
            context.contentResolver.query(root, null, null, null, null)?.use { c ->
                val id = c.getColumnIndex("_id")
                val name = c.getColumnIndex("playlist")
                if (id < 0 || name < 0) return null
                while (c.moveToNext()) lists += c.getLong(id) to (c.getString(name) ?: continue)
            } ?: return null
            lists.map { (id, name) ->
                val entries = ArrayList<Entry>()
                context.contentResolver.query(root.buildUpon().appendEncodedPath("$id/files").build(), null, null, null, null)?.use { c ->
                    val fileName = firstColumn(c, "file_name", "name")
                    val title = firstColumn(c, "title_tag", "title")
                    val artist = firstColumn(c, "artist", "artist_tag")
                    while (c.moveToNext()) {
                        val file = if (fileName >= 0) c.getString(fileName).orEmpty() else ""
                        entries += Entry(
                            file.substringAfterLast('/'),
                            if (title >= 0) c.getString(title).orEmpty() else "",
                            if (artist >= 0) c.getString(artist).orEmpty() else "",
                        )
                    }
                }
                name to entries
            }
        } catch (e: SecurityException) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "reading Poweramp failed", e)
            null
        }
    }

    private fun firstColumn(c: android.database.Cursor, vararg names: String): Int {
        for (n in names) { val i = c.getColumnIndex(n); if (i >= 0) return i }
        return -1
    }

    // ---------- M3U files ----------

    private fun readM3uFiles(): List<Pair<String, List<Entry>>> {
        val tree = prefs.syncFolder?.let(Uri::parse) ?: return emptyList()
        val out = ArrayList<Pair<String, List<Entry>>>()
        try {
            fun walk(docId: String, depth: Int) {
                if (depth > 6) return
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
                val cols = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                )
                context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) walk(id, depth + 1)
                        else if (name.substringAfterLast('.').lowercase() in setOf("m3u", "m3u8")) {
                            val text = context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))
                                ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: continue
                            out += name.substringBeforeLast('.') to parseM3u(text)
                        }
                    }
                }
            }
            walk(DocumentsContract.getTreeDocumentId(tree), 0)
        } catch (e: Exception) {
            Log.w(TAG, "reading M3U files failed", e)
        }
        return out
    }

    private fun parseM3u(text: String): List<Entry> {
        val out = ArrayList<Entry>()
        var title = ""
        var artist = ""
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                // #EXTINF:215,Artist - Title
                val info = line.substringAfter(',', "")
                artist = info.substringBefore(" - ", "").trim()
                title = info.substringAfter(" - ", info).trim()
                continue
            }
            if (line.startsWith("#")) continue
            val file = Uri.decode(line).replace('\\', '/').substringAfterLast('/')
            out += Entry(file, title, artist)
            title = ""; artist = ""
        }
        return out
    }

    // ---------- Matching ----------

    data class Entry(val fileName: String, val title: String, val artist: String)

    private class Index(tracks: List<TrackName>, synced: List<SyncEntity>) {
        private val byFile = HashMap<String, String>()
        private val byTags = HashMap<String, String>()
        private val byName = HashMap<String, String>()

        init {
            for (t in tracks) {
                if (t.fileName.isNotBlank()) {
                    byFile.putIfAbsent(t.fileName.lowercase(), t.key)
                    byName.putIfAbsent(clean(t.fileName.substringBeforeLast('.')), t.key)
                }
                if (t.title.isNotBlank()) {
                    byTags.putIfAbsent(norm(t.artist) + "|" + norm(t.title), t.key)
                    byName.putIfAbsent(clean(listOf(t.artist, t.title).filter { it.isNotBlank() }.joinToString(" - ")), t.key)
                    byName.putIfAbsent(clean(t.title), t.key)
                }
            }
            // Files that sync paired with a post (even under another name in the channel).
            for (s in synced) byFile[s.path.substringAfterLast('/').lowercase()] = "${s.chatId}:${s.messageId}"
        }

        fun find(e: Entry): String? {
            byFile[e.fileName.lowercase()]?.let { return it }
            if (e.title.isNotBlank()) {
                byTags[norm(e.artist) + "|" + norm(e.title)]?.let { return it }
                byName[clean(listOf(e.artist, e.title).filter { it.isNotBlank() }.joinToString(" - "))]?.let { return it }
                byName[clean(e.title)]?.let { return it }
            }
            val base = e.fileName.substringBeforeLast('.')
            byName[clean(base)]?.let { return it }
            // "Artist - Title.mp3" whose channel copy has only the title.
            if (base.contains(" - ")) byName[clean(base.substringAfter(" - "))]?.let { return it }
            return null
        }

        fun toPlaylist(name: String, source: String, entries: List<Entry>): PlaylistEntity {
            val keys = ArrayList<String>()
            val missing = ArrayList<String>()
            for (e in entries) {
                val k = find(e)
                if (k != null) keys += k
                else missing += e.fileName.ifBlank { listOf(e.artist, e.title).filter { it.isNotBlank() }.joinToString(" - ") }
            }
            return PlaylistEntity(name, source, keys.joinToString("\n"), entries.size, keys.size, System.currentTimeMillis(), missing.joinToString("\n"))
        }

        private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        /** Like [norm], and also drops a leading track number ("01 ", "1. ", "03 - ") and "(official video)"-style extras. */
        private fun clean(s: String) = norm(
            s.replace(Regex("^\\s*\\d{1,3}\\s*[-._)]?\\s+"), "")
                .replace(Regex("[(\\[][^)\\]]*[)\\]]"), " "),
        )
    }

    companion object {
        private const val TAG = "Playlists"
        const val POWERAMP = "com.maxmpz.audioplayer"
        private const val POWERAMP_AUTHORITY = "com.maxmpz.audioplayer.data"
        private const val POWERAMP_API_ACTIVITY = "com.maxmpz.audioplayer.PowerampAPIActivity"
        private const val POWERAMP_API_RECEIVER = "com.maxmpz.audioplayer.player.PowerampAPIReceiver"
        private const val ACTION_ASK_FOR_DATA_PERMISSION = "com.maxmpz.audioplayer.ACTION_ASK_FOR_DATA_PERMISSION"
    }
}
