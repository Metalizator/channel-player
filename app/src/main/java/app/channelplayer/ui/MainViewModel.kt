package app.channelplayer.ui

import app.channelplayer.data.CustomCovers
import app.channelplayer.data.SongWriter
import app.channelplayer.data.TagEdits

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.channelplayer.container
import app.channelplayer.data.AuthState
import app.channelplayer.data.ChatSummary
import app.channelplayer.data.TrackRow
import app.channelplayer.data.SaveTarget
import app.channelplayer.data.VideoRow
import app.channelplayer.data.UpdateState
import app.channelplayer.data.AvailableUpdate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.FlowPreview
import android.content.Intent
import android.net.Uri
import kotlin.system.exitProcess

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val c = app.container
    val telegram = c.telegram
    val library = c.library
    val player get() = c.player
    val prefs = c.prefs

    /** Channels hidden right now (empty when hidden mode is off). */
    val hiddenNow: StateFlow<Set<Long>> = combine(c.prefs.hiding, c.prefs.hiddenChats) { on, ids -> if (on) ids else emptySet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, if (c.prefs.hiding.value) c.prefs.hiddenChats.value else emptySet())

    val auth = telegram.auth
    val authError = telegram.authError

    /**
     * If the search text is a link to a Telegram post (t.me/c/123/45, t.me/name/45, tg://…),
     * returns that post's chat id and TDLib message id, so the search shows exactly that post.
     */
    private suspend fun linkKey(text: String): Pair<Long, Long>? {
        val q = text.trim()
        if (!q.contains("t.me/") && !q.contains("telegram.me/") && !q.startsWith("tg://")) return null
        var chat: String? = null
        var post: Long? = null
        var isPrivate = false
        Regex("""(?:t|telegram)\.me/(c/)?([A-Za-z0-9_]+)/(?:\d+/)?(\d+)""").find(q)?.let {
            isPrivate = it.groupValues[1].isNotEmpty(); chat = it.groupValues[2]; post = it.groupValues[3].toLongOrNull()
        }
        if (q.startsWith("tg://")) {
            val uri = Uri.parse(q)
            post = uri.getQueryParameter("post")?.toLongOrNull()
            uri.getQueryParameter("channel")?.let { chat = it; isPrivate = true }
            uri.getQueryParameter("domain")?.let { chat = it; isPrivate = false }
        }
        val name = chat ?: return null
        val serverId = post ?: return null
        val chatId = if (isPrivate) "-100$name".toLongOrNull() ?: return null
        else telegram.publicChatId(name) ?: return null
        return chatId to (serverId shl 20)
    }

    val query = MutableStateFlow("")
    /** 0 = all channels, otherwise only this chat. */
    val channelFilter = MutableStateFlow(0L)

    /** The playlist shown in Music instead of the whole library, or null. */
    val playlist = MutableStateFlow<String?>(null)
    val playlists: StateFlow<List<app.channelplayer.data.PlaylistEntity>> = c.db.playlists().all()
        .combine(c.prefs.pinnedPlaylists) { list, pinned -> list.sortedByDescending { it.name in pinned } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val baseTracks: StateFlow<List<TrackRow>> = combine(query.debounce(150), channelFilter, playlist) { q, ch, pl -> Triple(q, ch, pl) }
        .flatMapLatest { (q, ch, pl) ->
            val link = linkKey(q)
            when {
                link != null -> c.db.tracks().byKey(link.first, link.second)
                pl != null -> c.db.playlists().all()
                    .map { all -> all.firstOrNull { it.name == pl } }
                    .distinctUntilChanged()
                    .map { p -> playlistTracks(p, q.trim().lowercase()) }
                else -> c.db.tracks().search(q.trim().lowercase(), ch)
            }
        }
        .combine(hiddenNow) { list, h -> if (h.isEmpty()) list else list.filter { it.chatId !in h } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Album, genre and year for each track key, from the files' own tags (known for synced songs). */
    val tagsByKey: StateFlow<Map<String, app.channelplayer.data.TagEntity>> = c.db.tags().all()
        .map { list -> list.associateBy { "${it.chatId}:${it.messageId}" } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Music's filters (empty = any) and sort order. */
    data class MusicFilter(
        val artist: String = "", val album: String = "", val genre: String = "", val year: String = "",
        val sort: String = "added",
    ) {
        val active: Boolean get() = artist.isNotEmpty() || album.isNotEmpty() || genre.isNotEmpty() || year.isNotEmpty()
        fun get(by: String) = when (by) { "artist" -> artist; "album" -> album; "genre" -> genre; else -> year }
        fun with(by: String, v: String) = when (by) { "artist" -> copy(artist = v); "album" -> copy(album = v); "genre" -> copy(genre = v); else -> copy(year = v) }
    }
    val musicFilter = MutableStateFlow(MusicFilter())

    fun tagValue(t: TrackRow, by: String, tags: Map<String, app.channelplayer.data.TagEntity>): String = when (by) {
        "artist" -> t.artist
        "album" -> tags[t.key]?.album.orEmpty()
        "genre" -> tags[t.key]?.genre.orEmpty()
        "year" -> tags[t.key]?.year.orEmpty()
        else -> ""
    }.ifBlank { "Unknown" }

    private fun matches(t: TrackRow, f: MusicFilter, tags: Map<String, app.channelplayer.data.TagEntity>, except: String?) =
        listOf("artist", "album", "genre", "year").all { by -> by == except || f.get(by).isEmpty() || tagValue(t, by, tags) == f.get(by) }

    /** The values of one tag among the songs the other filters leave, with counts, for the filter picker. */
    fun filterValues(by: String): List<Pair<String, Int>> {
        val tags = tagsByKey.value
        val f = musicFilter.value
        return withEdits(baseTracks.value).filter { matches(it, f, tags, by) }.groupingBy { tagValue(it, by, tags) }.eachCount().entries
            .sortedWith(compareBy({ it.key == "Unknown" }, { it.key.lowercase() }))
            .map { it.key to it.value }
    }

    /** What Music shows: the search / channel / playlist result, narrowed by the filters and sorted. */
    /** Rows with the title and artist the user set in the app. */
    fun withEdits(list: List<TrackRow>, edits: Map<String, TagEdits.Names> = TagEdits.all.value): List<TrackRow> =
        if (edits.isEmpty()) list else list.map { t -> edits[t.key]?.let { e -> t.copy(title = e.title, artist = e.artist) } ?: t }

    val tracks: StateFlow<List<TrackRow>> = combine(baseTracks, tagsByKey, musicFilter, TagEdits.all) { raw, tags, f, edits ->
        val list = withEdits(raw, edits)
        val shown = if (f.active) list.filter { matches(it, f, tags, null) } else list
        fun tag(t: TrackRow, by: String) = when (by) { "album" -> tags[t.key]?.album; "genre" -> tags[t.key]?.genre; else -> tags[t.key]?.year }.orEmpty()
        when (f.sort) {
            "title" -> shown.sortedBy { it.displayTitle.lowercase() }
            "artist" -> shown.sortedWith(compareBy({ it.artist.isBlank() }, { it.artist.lowercase() }, { tag(it, "album").lowercase() }, { it.displayTitle.lowercase() }))
            "album" -> shown.sortedWith(compareBy({ tag(it, "album").isBlank() }, { tag(it, "album").lowercase() }, { it.displayTitle.lowercase() }))
            "year" -> shown.sortedWith(compareBy({ tag(it, "year").isBlank() }, { tag(it, "year") }, { tag(it, "album").lowercase() }))
            "genre" -> shown.sortedWith(compareBy({ tag(it, "genre").isBlank() }, { tag(it, "genre").lowercase() }, { it.artist.lowercase() }))
            else -> shown
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** The playlist's tracks in playlist order, optionally narrowed by the search text. */
    private suspend fun playlistTracks(p: app.channelplayer.data.PlaylistEntity?, q: String): List<TrackRow> {
        if (p == null || p.keys.isBlank()) return emptyList()
        val keys = p.keys.split('\n')
        val rows = keys.distinct().chunked(500).flatMap { c.db.tracks().byKeys(it) }.associateBy { it.key }
        return keys.mapNotNull { rows[it] }.distinctBy { it.key }.filter {
            q.isBlank() || "${it.title} ${it.artist} ${it.fileName}".lowercase().contains(q)
        }
    }

    val videoQuery = MutableStateFlow("")
    val videoPlaylist = MutableStateFlow<String?>(null)
    val videos: StateFlow<List<VideoRow>> = combine(videoQuery.debounce(150), channelFilter, videoPlaylist) { q, ch, pl -> Triple(q, ch, pl) }
        .flatMapLatest { (q, ch, pl) ->
            linkKey(q)?.let { (chat, msg) -> c.db.videos().byKey(chat, msg) }
                ?: pl?.let { name ->
                    c.db.mediaPlaylists().all("video").map { all -> all.firstOrNull { it.name == name } }.distinctUntilChanged().map { p ->
                        inOrder(p?.keys, { c.db.videos().byKeys(it) }, { it.key }).filter { q.isBlank() || "${it.title} ${it.fileName}".lowercase().contains(q.trim().lowercase()) }
                    }
                }
                ?: c.db.videos().search(q.trim().lowercase(), ch)
        }
        .combine(hiddenNow) { list, h -> if (h.isEmpty()) list else list.filter { it.chatId !in h } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val photoQuery = MutableStateFlow("")
    val photoPlaylist = MutableStateFlow<String?>(null)
    val photos: StateFlow<List<app.channelplayer.data.PhotoRow>> = combine(photoQuery.debounce(150), channelFilter, photoPlaylist) { q, ch, pl -> Triple(q, ch, pl) }
        .flatMapLatest { (q, ch, pl) ->
            linkKey(q)?.let { (chat, msg) -> c.db.photos().byKey(chat, msg) }
                ?: pl?.let { name ->
                    c.db.mediaPlaylists().all("photo").map { all -> all.firstOrNull { it.name == name } }.distinctUntilChanged().map { p ->
                        inOrder(p?.keys, { c.db.photos().byKeys(it) }, { it.key }).filter { q.isBlank() || it.caption.lowercase().contains(q.trim().lowercase()) }
                    }
                }
                ?: c.db.photos().search(q.trim().lowercase(), ch)
        }

        .combine(hiddenNow) { list, h -> if (h.isEmpty()) list else list.filter { it.chatId !in h } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Rows for a playlist's keys, in playlist order. */
    private suspend fun <T> inOrder(keys: String?, load: suspend (List<String>) -> List<T>, keyOf: (T) -> String): List<T> {
        if (keys.isNullOrBlank()) return emptyList()
        val list = keys.split('\n').filter { it.isNotBlank() }
        val rows = list.distinct().chunked(500).flatMap { load(it) }.associateBy(keyOf)
        return list.mapNotNull { rows[it] }.distinctBy(keyOf)
    }
    val photoCounts: StateFlow<Map<Long, Int>> = c.db.photos().countsByChat()
        .map { list -> list.associate { it.chatId to it.count } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    suspend fun photoMiniThumb(chatId: Long, messageId: Long): ByteArray? = c.db.photos().miniThumb(chatId, messageId)
    suspend fun photoPath(chatId: Long, messageId: Long, full: Boolean): String? = telegram.photoPath(chatId, messageId, full)

    fun savePhoto(p: app.channelplayer.data.PhotoRow) =
        save(p.chatId, p.messageId, SaveTarget.Pictures, "Photo ${p.chatId.toString().takeLast(4)}-${p.messageId shr 20}")

    /** Opens Android's share sheet for a photo, video or track. */
    fun share(context: android.content.Context, chatId: Long, messageId: Long, name: String, mime: String) = viewModelScope.launch {
        try {
            val uri = c.saver.shareUri(chatId, messageId, name)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                .setType(mime)
                .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(android.content.Intent.createChooser(send, "Share"))
        } catch (e: Exception) {
            toast.value = "Couldn't share: ${e.message}"
        }
    }

    /** Opens the original post in Telegram. */
    fun openInTelegram(context: android.content.Context, chatId: Long, messageId: Long) {
        // Channel chat ids are -100<id>; server message ids are TDLib ids shifted right by 20 bits.
        val channel = chatId.toString().removePrefix("-100")
        val uri = android.net.Uri.parse("https://t.me/c/$channel/${messageId shr 20}")
        try {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            toast.value = "Telegram isn't installed"
        }
    }

    val videoCounts: StateFlow<Map<Long, Int>> = c.db.videos().countsByChat()
        .map { list -> list.associate { it.chatId to it.count } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val continueWatching = c.db.videos().continueWatching()
        .combine(hiddenNow) { list, h -> if (h.isEmpty()) list else list.filter { it.chatId !in h } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Opens the full-screen player; resumes the video if it's already the one playing. */
    fun openVideo(context: android.content.Context, v: VideoRow, list: List<VideoRow> = listOf(v)) {
        if (player.state.value.mediaId != "v:${v.key}") {
            val index = list.indexOfFirst { it.key == v.key }
            if (index >= 0) player.playVideos(list, index) else player.playVideo(v)
        }
        context.startActivity(android.content.Intent(context, VideoActivity::class.java))
    }

    fun playVideoAudioOnly(v: VideoRow) {
        player.playVideo(v, audioOnly = true)
        toast.value = "Playing the sound of ${v.displayTitle}"
    }

    /** Saves a copy to shared storage. For Music, a file name like "Artist - Title.mp3" is used. */
    fun save(chatId: Long, messageId: Long, target: SaveTarget, name: String) = viewModelScope.launch {
        toast.value = "Saving to ${target.label}…"
        try {
            val folder = c.saver.save(chatId, messageId, target, name)
            toast.value = "Saved to $folder"
        } catch (e: Exception) {
            toast.value = "Couldn't save: ${e.message}"
        }
    }

    fun saveTrack(t: TrackRow) {
        val ext = t.fileName.substringAfterLast('.', "mp3")
        val name = if (t.title.isNotBlank()) listOf(t.artist, t.title).filter { it.isNotBlank() }.joinToString(" - ") + ".$ext"
        else t.fileName
        save(t.chatId, t.messageId, SaveTarget.Music, name)
    }

    fun saveVideo(v: VideoRow, target: SaveTarget) {
        val name = v.fileName.ifBlank { v.displayTitle + ".mp4" }
        save(v.chatId, v.messageId, target, if (name.contains('.')) name else "$name.mp4")
    }

    val needsStoragePermission get() = c.saver.needsLegacyPermission

    fun preloadVideo(v: VideoRow) {
        c.preloader.preload(listOf(v.key))
        toast.value = "Downloading ${v.displayTitle}"
    }

    suspend fun videoMiniThumb(chatId: Long, messageId: Long): ByteArray? = c.db.videos().miniThumb(chatId, messageId)
    suspend fun videoThumbPath(chatId: Long, messageId: Long): String? = telegram.videoThumbPath(chatId, messageId)

    var videoLeaveMode: String
        get() = prefs.videoLeaveMode
        set(value) { prefs.videoLeaveMode = value }

    /** Your channels, using the name you chose with "Show name as…" where there is one, sorted by that name. */
    val channels = combine(library.channelsFlow, c.prefs.aliases, hiddenNow) { list, names, h ->
        list.filter { it.chatId !in h }.map { ch -> names[ch.chatId]?.let { ch.copy(title = it) } ?: ch }.sortedBy { it.title.lowercase() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Every channel, hidden ones included, for the hidden-mode settings. */
    val allChannels = combine(library.channelsFlow, c.prefs.aliases) { list, names ->
        list.map { ch -> names[ch.chatId]?.let { ch.copy(title = it) } ?: ch }.sortedBy { it.title.lowercase() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun channelName(ch: app.channelplayer.data.ChannelEntity): String = ch.title
    val trackCount = combine(library.trackCount, channels, hiddenNow) { n, list, h -> if (h.isEmpty()) n else list.sumOf { it.trackCount } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val scanError = library.scanError

    private val _chats = MutableStateFlow<List<ChatSummary>?>(null)
    val chats: StateFlow<List<ChatSummary>?> = _chats

    private val _cacheBytes = MutableStateFlow(0L)
    val cacheBytes: StateFlow<Long> = _cacheBytes

    val preloadStatus = c.preloader.status
    val preloadProgress = c.preloader.progress

    /** One-line messages for the user, such as backup results. */
    val toast = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            auth.collect {
                if (it == AuthState.Ready) {
                    library.start()
                    c.updates.check()
                }
            }
        }
        // A backup location from before a reinstall can't be written any more.
        prefs.autoBackupUri?.let { saved ->
            val ok = app.contentResolver.persistedUriPermissions.any { it.uri.toString() == saved && it.isWritePermission }
            if (!ok) prefs.autoBackupUri = null
        }
    }

    val updateState = c.updates.state
    val updateChannelId get() = c.updates.channelId
    val currentBuild get() = c.updates.currentBuild

    fun checkForUpdates() = viewModelScope.launch {
        when (val r = c.updates.check()) {
            is UpdateState.UpToDate -> toast.value = "You have the latest version"
            is UpdateState.NotConfigured -> toast.value = "No updates channel is set up in this build"
            is UpdateState.Failed -> toast.value = r.message
            else -> Unit
        }
    }

    fun installUpdate(u: AvailableUpdate) = viewModelScope.launch { c.updates.install(u) }

    fun copyToClipboard(label: String, text: String) {
        val cm = getApplication<Application>().getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        toast.value = "Copied $text"
    }

    fun preloadUpcoming(count: Int) {
        c.preloader.preload(player.upcoming(count))
        toast.value = "Preloading the next $count tracks"
    }

    fun preload(track: TrackRow) {
        c.preloader.preload(listOf(track.key))
        toast.value = "Downloading ${track.displayTitle}"
    }

    fun setPreloadCount(n: Int) = prefs.setPreloadCount(n)

    fun exportBackup(uri: Uri, keepUpdated: Boolean) = viewModelScope.launch {
        try {
            val r = c.backup.export(uri)
            if (keepUpdated) {
                val app = getApplication<Application>()
                app.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                prefs.autoBackupUri = uri.toString()
                prefs.lastAutoBackup = System.currentTimeMillis()
            }
            toast.value = "Backup saved: ${r.channels} channels, ${r.tracks} tracks" +
                if (keepUpdated) ". It will be kept up to date." else ""
        } catch (e: Exception) {
            toast.value = "Backup failed: ${e.message}"
        }
    }

    fun stopAutoBackup() {
        prefs.autoBackupUri = null
        toast.value = "Automatic backup turned off"
    }

    fun importBackup(uri: Uri) = viewModelScope.launch {
        try {
            val r = c.backup.import(uri)
            toast.value = "Restored ${r.channels} channels and ${r.tracks} tracks"
            if (auth.value == AuthState.Ready) library.requestScan()
        } catch (e: Exception) {
            toast.value = "Restore failed: ${e.message}"
        }
    }

    /** Switches to different API keys. Requires signing in again, the library is kept. */
    fun useCustomKeys(id: Int, hash: String) = viewModelScope.launch {
        prefs.setCustomKeys(id, hash)
        if (auth.value != AuthState.NeedApiCredentials) {
            telegram.client.close()
            auth.first { it == AuthState.Closed }
        }
        val app = getApplication<Application>()
        java.io.File(app.filesDir, "tdlib").deleteRecursively()
        restart()
    }

    fun loadChats() {
        viewModelScope.launch { _chats.value = telegram.loadChats() }
    }

    fun addChannel(chat: ChatSummary) = viewModelScope.launch {
        library.addChannel(chat)
        if (prefs.hiddenPin != null) askHide.value = chat.id to chat.title
    }

    // ---------- Hidden mode ----------

    /** A channel that was just added: ask whether it should be hidden too. */
    val askHide = MutableStateFlow<Pair<Long, String>?>(null)

    private fun hash(salt: String, secret: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest("$salt:$secret".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun makeHash(secret: String): String {
        val salt = java.util.UUID.randomUUID().toString().replace("-", "")
        return "$salt:${hash(salt, secret)}"
    }

    private fun matches(stored: String?, secret: String): Boolean {
        val (salt, h) = stored?.split(':', limit = 2)?.takeIf { it.size == 2 } ?: return false
        return hash(salt, secret) == h
    }

    val hasHiddenPin get() = prefs.hiddenPin != null
    fun checkHiddenPin(pin: String) = matches(prefs.hiddenPin, pin)

    /** Sets the PIN. Returns a recovery code to show once when the account has no Telegram password, else null. */
    suspend fun setHiddenPin(pin: String): String? {
        prefs.hiddenPin = makeHash(pin)
        return if (hasTelegramPassword()) { prefs.hiddenRecovery = null; null } else {
            val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val rnd = java.security.SecureRandom()
            val code = (1..12).map { chars[rnd.nextInt(chars.length)] }.chunked(4).joinToString("-") { it.joinToString("") }
            prefs.hiddenRecovery = makeHash(code.replace("-", ""))
            code
        }
    }

    suspend fun hasTelegramPassword(): Boolean =
        (telegram.client.getPasswordState() as? dev.g000sha256.tdl.TdlResult.Success)?.result?.hasPassword == true

    /** Checks the Telegram two-step password with Telegram itself. The password isn't stored or logged. */
    suspend fun checkTelegramPassword(password: String): Boolean =
        telegram.client.getRecoveryEmailAddress(password) is dev.g000sha256.tdl.TdlResult.Success

    fun checkRecoveryCode(code: String) = matches(prefs.hiddenRecovery, code.uppercase().filter { it.isLetterOrDigit() })

    fun setHiddenChannels(ids: Set<Long>) {
        prefs.setHiddenChats(ids)
        if (prefs.hiding.value) applyHiding()
    }

    /** Hides the chosen channels now. */
    fun startHiding() {
        if (prefs.hiddenChats.value.isEmpty()) { toast.value = "Choose channels to hide in Settings first"; return }
        prefs.setHiding(true)
        applyHiding()
        toast.value = "Hidden mode on"
    }

    private fun applyHiding() {
        val ids = prefs.hiddenChats.value
        if (channelFilter.value in ids) channelFilter.value = 0L
        player.removeChats(ids)
        clearSelection()
    }

    /** Shows hidden channels again, after the PIN was checked. */
    fun stopHiding() {
        prefs.setHiding(false)
        toast.value = "Hidden channels are shown"
    }

    fun answerAskHide(hide: Boolean) {
        val (id, _) = askHide.value ?: return
        askHide.value = null
        if (hide) setHiddenChannels(prefs.hiddenChats.value + id)
    }

    // ---------- Changelog and stats ----------

    suspend fun changelog(): List<AvailableUpdate> = runCatching { c.updates.history() }.getOrDefault(emptyList())

    data class Stats(
        val since: Long, val totalMs: Long, val songsMs: Long, val videosMs: Long,
        val topArtist: String?, val topArtistMs: Long,
        val topSong: app.channelplayer.data.PlayStatEntity?, val topVideo: app.channelplayer.data.PlayStatEntity?,
        val distinct: Int,
    )

    suspend fun stats(): Stats {
        val h = hiddenNow.value
        val all = c.db.stats().all().filter { it.chatId !in h }
        val songs = all.filter { !it.isVideo }
        val artist = songs.filter { it.artist.isNotBlank() && it.artist != "Unknown artist" }
            .groupBy { it.artist }.mapValues { e -> e.value.sumOf { it.ms } }.maxByOrNull { it.value }
        return Stats(
            since = prefs.statsSince,
            totalMs = all.sumOf { it.ms },
            songsMs = songs.sumOf { it.ms },
            videosMs = all.filter { it.isVideo }.sumOf { it.ms },
            topArtist = artist?.key, topArtistMs = artist?.value ?: 0,
            topSong = songs.maxByOrNull { it.plays * 1_000_000L + it.ms / 1000 }?.takeIf { it.plays > 0 },
            topVideo = all.filter { it.isVideo }.maxByOrNull { it.plays * 1_000_000L + it.ms / 1000 }?.takeIf { it.plays > 0 },
            distinct = all.count { it.plays > 0 },
        )
    }
    /** Result of looking up a channel link: the chat found, or an error to show. */
    val linkedChat = MutableStateFlow<app.channelplayer.data.LinkedChat?>(null)
    val linkError = MutableStateFlow<String?>(null)
    val linkBusy = MutableStateFlow(false)

    /** Looks up a link or @username; [join] joins a private channel and adds it. */
    fun findByLink(text: String, join: Boolean = false) = viewModelScope.launch {
        linkBusy.value = true
        linkError.value = null
        try {
            val found = telegram.chatByLink(text, join)
            if (join || !found.needsJoin) linkedChat.value = found.copy(needsJoin = false) else linkedChat.value = found
        } catch (e: Exception) {
            linkedChat.value = null
            linkError.value = e.message ?: "Couldn't find that channel."
        } finally {
            linkBusy.value = false
        }
    }

    /** Set to a chat id to show that chat's pinned posts. */
    val pinnedFor = MutableStateFlow<Long?>(null)
    val pinned = MutableStateFlow<List<app.channelplayer.data.PinnedPost>?>(null)
    val pinnedError = MutableStateFlow<String?>(null)

    fun loadPinned(chatId: Long) = viewModelScope.launch {
        pinned.value = null
        pinnedError.value = null
        try {
            pinned.value = telegram.pinnedPosts(chatId)
        } catch (e: Exception) {
            pinned.value = emptyList()
            pinnedError.value = e.message
        }
    }

    /** The section a link opened in: 0 Music, 3 Videos, 4 Photos. MainScreen switches to it. */
    val openTab = MutableStateFlow<Int?>(null)

    /** Posts opened from pinned-post links, newest last. The pinned dialog shows the last one, with Back. */
    val postStack = MutableStateFlow<List<app.channelplayer.data.PinnedPost>>(emptyList())
    val linkLoading = MutableStateFlow(false)

    /**
     * Follows a link from a pinned post inside the app: a song or video in your library plays,
     * a photo opens in Photos, and any other post (text menus, posts from channels not added) opens
     * here as a post with its own links. Only links that aren't Telegram posts go to Telegram or the browser.
     */
    fun openLink(context: android.content.Context, url: String) = viewModelScope.launch {
        linkLoading.value = true
        try {
            val post = if (url.contains("t.me/") || url.contains("telegram.me/") || url.startsWith("tg://")) telegram.postByLink(url) else null
            if (post != null) {
                val chat = post.chatId
                val msg = post.messageId
                val inLibrary = when {
                    c.db.tracks().byKey(chat, msg).first().isNotEmpty() -> "track"
                    c.db.videos().byKey(chat, msg).first().isNotEmpty() -> "video"
                    c.db.photos().byKey(chat, msg).first().isNotEmpty() -> "photo"
                    else -> ""
                }
                val songs = if (post.kind != "song") runCatching { telegram.songsAfter(chat, msg) }.getOrDefault(emptyList()) else emptyList()
                val opened = post.copy(url = url, inLibrary = inLibrary, songsAfter = songs)
                // A bare song, video or photo opens straight away; one with links or songs after it shows as a post.
                if (inLibrary.isNotEmpty() && post.links.isEmpty() && songs.isEmpty()) { openPostMedia(opened); return@launch }
                postStack.value = postStack.value + opened.copy(links = post.links + listOfNotNull(
                    if (post.kind.isNotEmpty() && inLibrary.isEmpty()) app.channelplayer.data.PostLink("Open in Telegram", url, external = true) else null,
                ))
                return@launch
            }
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                toast.value = "No app can open this link"
            }
        } finally {
            linkLoading.value = false
        }
    }

    // ---------- Saving other channels to the phone ----------

    val phoneCopies = c.prefs.phoneCopies
    val phoneHintOff = c.prefs.phoneHintOff

    /** Number of songs and their total size in a channel, for the Save to phone dialog. */
    suspend fun channelSongStats(chatId: Long): Pair<Int, Long> {
        val list = c.db.tracks().allFor(chatId)
        return list.size to list.sumOf { it.sizeBytes }
    }

    /**
     * Starts saving a channel's songs to the phone, in its own folder inside [parent] (picked once).
     * Returns an error to show, or null when it started.
     */
    suspend fun startPhoneCopy(chatId: Long, allSongs: Boolean, parent: Uri): String? {
        val title = channels.value.firstOrNull { it.chatId == chatId }?.title ?: "Channel"
        val folder = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { c.sync.phoneFolderFor(parent, title) }
        val id = folder.getOrElse { return it.message ?: "Couldn't use that folder." }
        prefs.phoneParent = parent.toString()
        prefs.setPhoneCopy(app.channelplayer.data.Prefs.PhoneCopy(chatId, id, allSongs, (System.currentTimeMillis() / 1000).toInt()), chatId)
        app.channelplayer.sync.SyncWorker.schedule(getApplication(), prefs)
        app.channelplayer.sync.SyncWorker.syncNow(getApplication(), prefs)
        toast.value = "Saving $title to the phone"
        return null
    }

    fun stopPhoneCopy(chatId: Long) = viewModelScope.launch {
        prefs.setPhoneCopy(null, chatId)
        c.db.phoneCopies().clear(chatId)
        app.channelplayer.sync.SyncWorker.schedule(getApplication(), prefs)
        toast.value = "Stopped saving this channel to the phone. Songs already saved stay there."
    }

    /** Library rows for these posts of one chat, in the given order (posts not in the library are left out). */
    suspend fun tracksFor(chatId: Long, messageIds: List<Long>): List<TrackRow> {
        val keys = messageIds.map { "$chatId:$it" }
        val rows = keys.chunked(500).flatMap { c.db.tracks().byKeys(it) }.associateBy { it.key }
        return keys.mapNotNull { rows[it] }
    }

    /** Plays a linked song or video, or shows a linked photo in Photos. */
    fun openPostMedia(post: app.channelplayer.data.PinnedPost) = viewModelScope.launch {
        val chat = post.chatId
        val msg = post.messageId
        when (post.inLibrary) {
            "track" -> c.db.tracks().byKey(chat, msg).first().firstOrNull()?.let { player.play(listOf(it)); toast.value = "Playing ${it.title}" }
            "video" -> c.db.videos().byKey(chat, msg).first().firstOrNull()?.let { player.playVideo(it); toast.value = "Playing video" }
            "photo" -> {
                channelFilter.value = 0
                photoQuery.value = post.url
                pinnedFor.value = null
                postStack.value = emptyList()
                openTab.value = 4
            }
        }
    }

    /** Plays a song or video that another app opened or shared with this one. */
    fun openExternal(context: android.content.Context, uri: Uri, typeHint: String) {
        val type = typeHint.ifBlank { context.contentResolver.getType(uri).orEmpty() }
        var size = -1L
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { if (!c.isNull(1)) size = c.getLong(1); c.getString(0) } else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "Shared file"
        val key = if (size > 0) "$name|$size" else uri.toString()
        val title = name.substringBeforeLast('.').ifBlank { name }
        when {
            type.startsWith("video/") -> {
                player.playExternal(uri, title, isVideo = true, stableKey = key)
                context.startActivity(Intent(context, VideoActivity::class.java))
            }
            type.startsWith("audio/") || type == "application/ogg" || type.isBlank() -> {
                player.playExternal(uri, title, isVideo = false, stableKey = key)
                toast.value = "Playing $title"
            }
            else -> toast.value = "This app plays songs and videos only"
        }
    }

    /** Opens a link in Telegram itself (used by the post's "Open in Telegram" button). */
    fun openExternal(context: android.content.Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            toast.value = "No app can open this link"
        }
    }

    fun removeChannel(chatId: Long) = viewModelScope.launch {
        if (channelFilter.value == chatId) channelFilter.value = 0
        library.removeChannel(chatId)
    }
    fun rescan(chatId: Long) = viewModelScope.launch { library.rescan(chatId) }

    fun shuffleAll(chatId: Long = 0) = viewModelScope.launch {
        player.shuffleAll(c.db.tracks().searchOnce("", chatId))
    }

    /** Shuffles what's currently listed (respects search and channel filter). */
    // ---------- Folder sync ----------

    val syncStatus = c.sync.status
    val playlistMessage = c.playlists.message

    fun setSyncFolder(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            getApplication<Application>().contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: Exception) {
            toast.value = "Couldn't keep access to that folder: ${e.message}"
            return
        }
        prefs.syncFolder = uri.toString()
        syncSettingsChanged.value++
    }

    fun setSyncChat(chatId: Long) { prefs.syncChat = chatId; syncSettingsChanged.value++ }

    fun setSyncEnabled(on: Boolean) {
        if (on && prefs.syncSince == 0L) prefs.syncSince = System.currentTimeMillis() / 1000
        prefs.syncEnabled = on
        app.channelplayer.sync.SyncWorker.schedule(getApplication(), prefs)
        if (on) app.channelplayer.sync.SyncWorker.syncNow(getApplication(), prefs)
        syncSettingsChanged.value++
    }

    fun setSyncWifiOnly(on: Boolean) {
        prefs.syncWifiOnly = on
        app.channelplayer.sync.SyncWorker.schedule(getApplication(), prefs)
        syncSettingsChanged.value++
    }

    fun setSyncDownloadMode(mode: Int) { prefs.syncDownloadMode = mode; syncSettingsChanged.value++ }

    /** Turning a deletion direction on starts from what exists now, so earlier deletions are left alone. */
    fun setSyncDeletePosts(on: Boolean) {
        if (on && !prefs.syncDeletePosts) prefs.syncDeletePostsBaseline = true
        prefs.syncDeletePosts = on
        if (!on) { prefs.syncHeldPosts = 0; prefs.syncApprovePosts = false }
        syncSettingsChanged.value++
    }

    fun setSyncDeleteFiles(on: Boolean) {
        if (on && !prefs.syncDeleteFiles) prefs.syncDeleteFilesBaseline = true
        prefs.syncDeleteFiles = on
        if (!on) { prefs.syncHeldFiles = 0; prefs.syncApproveFiles = false }
        syncSettingsChanged.value++
    }

    fun approveHeldPosts() {
        prefs.syncApprovePosts = true
        prefs.syncHeldPosts = 0
        syncNow()
        syncSettingsChanged.value++
    }

    fun approveHeldFiles() {
        prefs.syncApproveFiles = true
        prefs.syncHeldFiles = 0
        syncNow()
        syncSettingsChanged.value++
    }

    fun pauseSync() { c.sync.pause(); syncSettingsChanged.value++ }

    fun resumeSync() {
        c.sync.resume()
        syncSettingsChanged.value++
        syncNow()
    }

    val duplicates = MutableStateFlow<List<app.channelplayer.data.FolderSync.Duplicate>?>(null)

    fun findDuplicates() = viewModelScope.launch {
        val chat = prefs.syncChat
        if (chat == 0L) { toast.value = "Choose the sync channel first"; return@launch }
        duplicates.value = c.sync.findDuplicates(chat)
    }

    val missing = MutableStateFlow<app.channelplayer.data.FolderSync.MissingReport?>(null)
    val missingBusy = MutableStateFlow(false)
    fun findMissing() = viewModelScope.launch {
        val chat = prefs.syncChat
        if (chat == 0L || prefs.syncFolder == null) { toast.value = "Choose the folder and channel first"; return@launch }
        missingBusy.value = true
        try {
            missing.value = c.sync.missingReport(chat)
        } catch (e: Exception) {
            toast.value = "Couldn't read the folder: ${e.message}"
        } finally {
            missingBusy.value = false
        }
    }

    fun deleteDuplicates() = viewModelScope.launch {
        val list = duplicates.value ?: return@launch
        duplicates.value = null
        val n = c.sync.deleteDuplicates(prefs.syncChat, list)
        toast.value = "Deleted $n duplicate posts"
    }

    /** Stops playback and closes the app completely. (Folder sync has its own Pause.) */
    fun exitApp(activity: android.app.Activity) {
        try {
            player.controller?.run { stop(); clearMediaItems() }
        } catch (_: Exception) {}
        activity.stopService(Intent(activity, app.channelplayer.playback.PlaybackService::class.java))
        activity.finishAndRemoveTask()
    }

    fun syncNow() {
        if (prefs.syncPaused) { c.sync.resume(); syncSettingsChanged.value++ }
        if (prefs.syncSince == 0L) prefs.syncSince = System.currentTimeMillis() / 1000
        app.channelplayer.sync.SyncWorker.syncNow(getApplication(), prefs)
        toast.value = if (prefs.syncWifiOnly) "Sync will start when the phone is on Wi-Fi" else "Sync started"
    }

    /** Bumped when a sync setting changes, so the settings screen redraws. */
    val syncSettingsChanged = MutableStateFlow(0)

    /** The sync channel's songs with album, genre and year where known. */
    val syncLibrary: StateFlow<List<app.channelplayer.data.TaggedTrack>> = syncSettingsChanged
        .map { prefs.syncChat }
        .distinctUntilChanged()
        .flatMapLatest { chat -> c.db.tags().library(chat) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun syncFolderName(): String? = prefs.syncFolder?.let { Uri.parse(it) }?.let { uri ->
        Uri.decode(uri.lastPathSegment ?: return@let null).substringAfter(':').ifBlank { "Internal storage" }
    }

    // ---------- Playlists ----------

    fun refreshPlaylists() = viewModelScope.launch { toast.value = c.playlists.refresh() }

    /** The item waiting for the "Add to playlist" dialog as (kind, key), or null when it's closed. Kind is music, video or photo. */
    val addToPlaylistKey = MutableStateFlow<Pair<String, String>?>(null)

    /** The open playlist of a section, or null for everything. */
    fun selectedPlaylist(kind: String): MutableStateFlow<String?> = when (kind) {
        "video" -> videoPlaylist
        "photo" -> photoPlaylist
        else -> playlist
    }

    private fun pinKey(kind: String, name: String) = if (kind == "music") name else "$kind:$name"

    /** A section's playlists as (name, item count), pinned ones first. */
    fun playlistsOf(kind: String): StateFlow<List<Pair<String, Int>>> = when (kind) {
        "video" -> videoPlaylists
        "photo" -> photoPlaylists
        else -> musicPlaylists
    }
    private val musicPlaylists = playlists.map { list -> list.map { it.name to it.matched } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private fun mediaLists(kind: String) = c.db.mediaPlaylists().all(kind)
        .combine(c.prefs.pinnedPlaylists) { list, pinned -> list.sortedByDescending { "$kind:${it.name}" in pinned }.map { it.name to it.count } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val videoPlaylists by lazy { mediaLists("video") }
    private val photoPlaylists by lazy { mediaLists("photo") }

    fun isPinned(kind: String, name: String, pins: Set<String>) = pinKey(kind, name) in pins

    fun addToPlaylist(kind: String, name: String, key: String) = viewModelScope.launch {
        val n = name.trim()
        if (n.isEmpty()) return@launch
        // Several selected items come as one string, one key per line.
        if ('\n' in key) {
            val keys = key.split('\n').filter { it.isNotBlank() }
            var added = 0
            if (kind == "music") { for (k in keys) if (c.playlists.addTrack(n, k)) added++ } else {
                val dao = c.db.mediaPlaylists()
                val old = dao.get(kind, n)?.keys?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
                val new = keys.filter { it !in old }
                added = new.size
                dao.upsert(app.channelplayer.data.MediaPlaylistEntity(kind, n, (old + new).joinToString("\n"), System.currentTimeMillis()))
            }
            toast.value = "Added $added to $n"
            return@launch
        }
        val added = if (kind == "music") c.playlists.addTrack(n, key) else {
            val dao = c.db.mediaPlaylists()
            val p = dao.get(kind, n)
            val keys = p?.keys?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
            if (key in keys) false else { dao.upsert(app.channelplayer.data.MediaPlaylistEntity(kind, n, (keys + key).joinToString("\n"), System.currentTimeMillis())); true }
        }
        toast.value = if (added) "Added to $n" else "Already in $n"
    }

    fun removeFromPlaylist(kind: String, name: String, key: String) = viewModelScope.launch {
        if (kind == "music") c.playlists.removeTrack(name, key) else {
            val dao = c.db.mediaPlaylists()
            val p = dao.get(kind, name) ?: return@launch
            dao.upsert(p.copy(keys = p.keys.split('\n').filter { it.isNotBlank() && it != key }.joinToString("\n"), updated = System.currentTimeMillis()))
        }
        toast.value = "Removed from $name"
    }

    fun createPlaylist(kind: String, name: String) = viewModelScope.launch {
        val n = name.trim()
        if (n.isEmpty()) return@launch
        if (kind == "music") c.playlists.create(n)
        else if (c.db.mediaPlaylists().get(kind, n) == null) c.db.mediaPlaylists().upsert(app.channelplayer.data.MediaPlaylistEntity(kind, n, "", System.currentTimeMillis()))
        selectedPlaylist(kind).value = n
    }

    val pinnedPlaylists = c.prefs.pinnedPlaylists

    fun togglePin(kind: String, name: String) {
        val k = pinKey(kind, name)
        val now = c.prefs.pinnedPlaylists.value
        c.prefs.setPinnedPlaylists(if (k in now) now - k else now + k)
    }

    fun renamePlaylist(kind: String, old: String, new: String) = viewModelScope.launch {
        val n = new.trim()
        if (n.isEmpty() || n == old) return@launch
        val ok = if (kind == "music") c.playlists.rename(old, n) else {
            val dao = c.db.mediaPlaylists()
            val p = dao.get(kind, old)
            if (p == null || dao.get(kind, n) != null) false
            else { dao.delete(kind, old); dao.upsert(p.copy(name = n, updated = System.currentTimeMillis())); true }
        }
        if (ok) {
            if (selectedPlaylist(kind).value == old) selectedPlaylist(kind).value = n
            val pins = c.prefs.pinnedPlaylists.value
            if (pinKey(kind, old) in pins) c.prefs.setPinnedPlaylists(pins - pinKey(kind, old) + pinKey(kind, n))
        } else toast.value = "There's already a playlist called $n"
    }

    fun deletePlaylist(kind: String, name: String) = viewModelScope.launch {
        if (kind == "music") c.playlists.delete(name) else c.db.mediaPlaylists().delete(kind, name)
        c.prefs.setPinnedPlaylists(c.prefs.pinnedPlaylists.value - pinKey(kind, name))
        if (selectedPlaylist(kind).value == name) selectedPlaylist(kind).value = null
        toast.value = "Deleted $name"
    }

    init {
        // Exported playlist files can change outside the app; read them again each time the app opens.
        viewModelScope.launch { c.playlists.refreshQuietly() }
        TagEdits.load(getApplication())
    }

    /** Shuffles exactly what the Music list shows: a playlist, a search, a channel, or everything. */
    fun shuffleVisible(shown: List<TrackRow>) = viewModelScope.launch {
        val pl = playlist.value
        val list = when {
            pl != null || musicFilter.value.active -> shown
            else -> c.db.tracks().searchOnce(query.value.trim().lowercase(), channelFilter.value)
        }
        if (list.isEmpty()) return@launch
        player.shuffleAll(list)
        if (pl != null) toast.value = "Shuffling ${list.size} songs from $pl"
    }

    fun playFrom(list: List<TrackRow>, index: Int) = player.play(list, index)

    // ---------- Selecting several songs, videos or photos ----------

    /** What's selected: the kind ("music", "video" or "photo") and the keys. Null when not selecting. */
    val selection = MutableStateFlow<Pair<String, Set<String>>?>(null)

    fun toggleSelect(kind: String, key: String) {
        val cur = selection.value
        val set = if (cur?.first == kind) cur.second else emptySet()
        val next = if (key in set) set - key else set + key
        selection.value = if (next.isEmpty()) null else kind to next
    }

    fun selectAll(kind: String) {
        val keys = when (kind) {
            "music" -> tracks.value.map { it.key }
            "video" -> videos.value.map { it.key }
            else -> photos.value.map { it.key }
        }.toSet()
        selection.value = if (keys.isEmpty()) null else kind to keys
    }

    fun clearSelection() { selection.value = null }

    /** Range: selects everything between the first and the last selected item, as shown on screen. */
    fun selectRange() {
        val (kind, set) = selection.value ?: return
        val keys = when (kind) {
            "music" -> tracks.value.map { it.key }
            "video" -> videos.value.map { it.key }
            else -> photos.value.map { it.key }
        }
        val idx = keys.indices.filter { keys[it] in set }
        if (idx.size < 2) return
        selection.value = kind to (set + keys.subList(idx.first(), idx.last() + 1))
    }

    /** Selects the shown songs with the same album, artist, genre or year as [t]. */
    fun selectLike(t: TrackRow, by: String) {
        val tags = tagsByKey.value
        val v = tagValue(t, by, tags)
        val keys = tracks.value.filter { tagValue(it, by, tags) == v }.map { it.key }.toSet()
        selection.value = "music" to keys
        toast.value = "Selected ${keys.size} songs"
    }

    fun selectedTracks(): List<TrackRow> { val s = selection.value?.second ?: return emptyList(); return tracks.value.filter { it.key in s } }
    fun selectedVideos(): List<VideoRow> { val s = selection.value?.second ?: return emptyList(); return videos.value.filter { it.key in s } }
    fun selectedPhotos(): List<app.channelplayer.data.PhotoRow> { val s = selection.value?.second ?: return emptyList(); return photos.value.filter { it.key in s } }

    fun preloadMany(keys: List<String>) {
        c.preloader.preload(keys)
        toast.value = "Downloading ${keys.size} into the app"
    }

    /** Set to open the full-screen player (after tapping a song). */
    val openNowPlaying = MutableStateFlow(false)

    /** True when the song is already fully on the phone (in the app's cache). */
    suspend fun isDownloaded(key: String): Boolean = runCatching {
        val (chatId, messageId) = app.channelplayer.playback.parseMediaKey(key)
        if (chatId == 0L) true else telegram.audioFile(chatId, messageId).local.isDownloadingCompleted
    }.getOrDefault(false)

    suspend fun miniThumb(row: TrackRow): ByteArray? = miniThumb(row.chatId, row.messageId)
    suspend fun miniThumb(chatId: Long, messageId: Long): ByteArray? {
        val key = "$chatId:$messageId"
        val ctx = getApplication<Application>()
        return withContext(Dispatchers.IO) {
            if (CustomCovers.isRemoved(ctx, key)) null
            else CustomCovers.smallBytes(ctx, key) ?: c.db.tracks().miniThumb(chatId, messageId)?.takeIf { it.isNotEmpty() }
        }
    }
    suspend fun coverPath(chatId: Long, messageId: Long): String? {
        val key = "$chatId:$messageId"
        val ctx = getApplication<Application>()
        if (CustomCovers.isRemoved(ctx, key)) return null
        return CustomCovers.bigPath(ctx, key) ?: telegram.coverPath(chatId, messageId) ?: c.sync.localCoverPath(chatId, messageId)
    }

    // ---------- Album covers chosen in the app (never written to files or posts) ----------

    val coverVersion = CustomCovers.version
    /** The songs whose "Change cover" dialog is open (one, or several selected), with the first one's artist and title. */
    data class CoverTarget(val keys: List<String>, val artist: String, val title: String)
    val coverFor = MutableStateFlow<CoverTarget?>(null)
    /** The songs whose "Edit tags" dialog is open. */
    val editTagsFor = MutableStateFlow<List<String>?>(null)

    fun isCoverRemoved(key: String) = CustomCovers.isRemoved(getApplication(), key)
    fun hasCustomCover(key: String) = CustomCovers.isCustom(getApplication(), key)

    suspend fun searchCovers(term: String): Result<List<CustomCovers.Found>> = runCatching { CustomCovers.search(term) }

    /** The other songs of this song's album in the same channel (by the album tag), including it. */
    suspend fun albumKeys(key: String): List<String> {
        val (chatId, messageId) = app.channelplayer.playback.parseMediaKey(key)
        val album = c.db.tags().get(chatId, messageId)?.album.orEmpty()
        if (album.isBlank()) return listOf(key)
        return (c.db.tags().keysOfAlbum(chatId, album) + key).distinct()
    }

    suspend fun tagOf(key: String): app.channelplayer.data.TagEntity? {
        val (chatId, messageId) = app.channelplayer.playback.parseMediaKey(key)
        return c.db.tags().get(chatId, messageId)
    }

    fun setCoverFromUrl(keys: List<String>, url: String, toTelegram: Boolean) = viewModelScope.launch {
        val ctx = getApplication<Application>()
        val first = keys.firstOrNull() ?: return@launch
        if (!CustomCovers.setFromUrl(ctx, first, url)) { toast.value = "Couldn't download that cover"; return@launch }
        copyCover(first, keys.drop(1))
        afterCoverChange(keys, toTelegram)
    }

    fun setCoverFromPhone(keys: List<String>, uri: android.net.Uri, toTelegram: Boolean) = viewModelScope.launch {
        val ctx = getApplication<Application>()
        val first = keys.firstOrNull() ?: return@launch
        if (!CustomCovers.setFromUri(ctx, first, uri)) { toast.value = "Couldn't read that picture"; return@launch }
        copyCover(first, keys.drop(1))
        afterCoverChange(keys, toTelegram)
    }

    private suspend fun copyCover(from: String, to: List<String>) {
        val ctx = getApplication<Application>()
        val path = CustomCovers.bigPath(ctx, from) ?: return
        val bytes = withContext(Dispatchers.IO) { java.io.File(path).readBytes() }
        for (k in to) CustomCovers.set(ctx, k, bytes)
    }

    private fun afterCoverChange(keys: List<String>, toTelegram: Boolean) {
        toast.value = if (keys.size > 1) "Cover changed for ${keys.size} songs" else "Cover changed"
        keys.forEach { refreshPlayingCover(it) }
        if (toTelegram) queueTelegramWrites(keys)
    }

    fun removeCover(keys: List<String>, toTelegram: Boolean) = viewModelScope.launch {
        keys.forEach { CustomCovers.remove(getApplication(), it); refreshPlayingCover(it) }
        toast.value = "Cover removed"
        if (toTelegram) queueTelegramWrites(keys)
    }

    fun resetCover(keys: List<String>) = viewModelScope.launch {
        keys.forEach { CustomCovers.reset(getApplication(), it); refreshPlayingCover(it) }
        toast.value = "Back to the song's own cover"
    }

    // ---------- Tags edited in the app, and written into the songs in Telegram ----------

    data class SongTags(
        val key: String, val fileName: String,
        val title: String, val artist: String, val album: String, val year: String, val genre: String,
    )

    /** The current tags of these songs, as the app shows them. */
    suspend fun songTags(keys: List<String>): List<SongTags> {
        val rows = withEdits(keys.chunked(500).flatMap { c.db.tracks().byKeys(it) }).associateBy { it.key }
        val tags = tagsByKey.value
        return keys.mapNotNull { k ->
            val r = rows[k] ?: return@mapNotNull null
            val g = tags[k] ?: tagOf(k)
            SongTags(k, r.fileName, r.title.ifBlank { r.displayTitle }, r.artist, g?.album.orEmpty(), g?.year.orEmpty(), g?.genre.orEmpty())
        }
    }

    fun suggestTags(t: SongTags): SongTags {
        val s = TagEdits.suggest(TagEdits.Tags(t.title, t.artist, t.album, t.year, t.genre), t.fileName)
        return t.copy(title = s.title, artist = s.artist, album = s.album, year = s.year, genre = s.genre)
    }

    /** Saves reviewed tags: in the app at once, and into the songs in Telegram when asked. */
    fun saveTags(changed: List<SongTags>, toTelegram: Boolean) = viewModelScope.launch {
        if (changed.isEmpty()) return@launch
        val ctx = getApplication<Application>()
        TagEdits.set(ctx, changed.associate { it.key to TagEdits.Names(it.title, it.artist) })
        for (t in changed) {
            val (chatId, messageId) = app.channelplayer.playback.parseMediaKey(t.key)
            c.db.tags().upsert(app.channelplayer.data.TagEntity(chatId, messageId, t.album.trim(), t.genre.trim(), t.year.trim()))
        }
        toast.value = if (changed.size == 1) "Tags saved" else "Tags saved for ${changed.size} songs"
        if (toTelegram) queueTelegramWrites(changed.map { it.key })
    }

    data class WriteState(
        val running: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val current: String = "",
        val appOnly: Int = 0,
        val failed: List<String> = emptyList(),
    )
    val writeState = MutableStateFlow(WriteState())
    private val writeQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private var writeJob: kotlinx.coroutines.Job? = null

    /** Queues songs to be put back into their Telegram posts with the app's tags and cover, one at a time. */
    fun queueTelegramWrites(keys: List<String>) {
        val fresh = keys.filter { k -> !app.channelplayer.playback.isVideoKey(k) && k !in writeQueue }
        if (fresh.isEmpty()) return
        writeQueue.addAll(fresh)
        val st = writeState.value
        writeState.value = if (st.running) st.copy(total = st.total + fresh.size) else WriteState(running = true, total = fresh.size)
        if (writeJob?.isActive == true) return
        writeJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            while (true) {
                val key = writeQueue.poll() ?: break
                val tags = songTags(listOf(key)).firstOrNull()
                writeState.value = writeState.value.copy(current = tags?.let { "${it.artist} – ${it.title}" } ?: "")
                val (chatId, messageId) = app.channelplayer.playback.parseMediaKey(key)
                if (tags == null) { writeState.value = writeState.value.copy(done = writeState.value.done + 1); continue }
                val why = c.songWriter.whyNot(chatId, messageId)
                if (why != null) {
                    writeState.value = writeState.value.copy(done = writeState.value.done + 1, appOnly = writeState.value.appOnly + 1)
                    continue
                }
                val change = SongWriter.Change(
                    tags.title, tags.artist, tags.album, tags.year, tags.genre,
                    coverPath = CustomCovers.bigPath(ctx, key),
                    removeCover = CustomCovers.isRemoved(ctx, key),
                )
                val err = c.songWriter.write(chatId, messageId, change)
                writeState.value = writeState.value.copy(
                    done = writeState.value.done + 1,
                    failed = if (err != null) writeState.value.failed + "${tags.title}: $err" else writeState.value.failed,
                )
            }
            val st2 = writeState.value
            writeState.value = st2.copy(running = false, current = "")
            toast.value = buildString {
                append("Saved ${st2.done - st2.appOnly - st2.failed.size} songs into Telegram")
                if (st2.appOnly > 0) append(", ${st2.appOnly} kept in the app only (can't edit those posts)")
                if (st2.failed.isNotEmpty()) append(", ${st2.failed.size} failed")
            }
        }
    }

    fun stopTelegramWrites() {
        writeQueue.clear()
        writeJob?.cancel()
        writeState.value = writeState.value.copy(running = false, current = "")
    }

    fun dismissWriteState() { writeState.value = WriteState() }

    private fun refreshPlayingCover(key: String) {
        if (player.state.value.mediaId == key) player.refreshArtwork()
    }

    /** Looking up missing covers online, for the songs shown in Music. Nothing is applied until reviewed. */
    data class CoverFind(
        val running: Boolean = false,
        val checked: Int = 0,
        val total: Int = 0,
        val found: List<Pair<TrackRow, CustomCovers.Found>> = emptyList(),
        val error: String? = null,
    )
    val coverFind = MutableStateFlow(CoverFind())
    private var coverJob: kotlinx.coroutines.Job? = null

    /** How many of the shown songs have no cover at all. */
    suspend fun missingCoverRows(): List<TrackRow> {
        val ctx = getApplication<Application>()
        val missing = withContext(Dispatchers.IO) { c.db.tracks().keysWithoutCover().toHashSet() }
        return tracks.value.filter { it.key in missing && !CustomCovers.isCustom(ctx, it.key) && (it.artist.isNotBlank() || it.fileName.contains(" - ")) }
    }

    fun findMissingCovers() {
        if (coverJob?.isActive == true) return
        coverJob = viewModelScope.launch {
            val todo = missingCoverRows()
            coverFind.value = CoverFind(running = true, total = todo.size)
            for ((i, t) in todo.withIndex()) {
                val match = try {
                    CustomCovers.bestMatch(t.artist, t.title, tagsByKey.value[t.key]?.album.orEmpty(), t.fileName)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    coverFind.value = coverFind.value.copy(error = "Couldn't reach the cover search. Check the internet connection.")
                    delay(15_000)
                    null
                }
                coverFind.value = coverFind.value.copy(
                    checked = i + 1,
                    found = if (match != null) (coverFind.value.found + (t to match)).sortedBy { it.second.sure } else coverFind.value.found,
                    error = if (match != null) null else coverFind.value.error,
                )
            }
            coverFind.value = coverFind.value.copy(running = false)
        }
    }

    fun stopFindingCovers() {
        coverJob?.cancel()
        coverFind.value = coverFind.value.copy(running = false)
    }

    /** Applies the reviewed covers and removes them from the list. */
    fun applyFoundCovers(keys: Set<String>, toTelegram: Boolean) = viewModelScope.launch {
        val chosen = coverFind.value.found.filter { it.first.key in keys }
        val done = ArrayList<String>()
        for ((t, f) in chosen) if (CustomCovers.setFromUrl(getApplication(), t.key, f.bigUrl)) done += t.key
        coverFind.value = coverFind.value.copy(found = coverFind.value.found.filter { it.first.key !in keys })
        toast.value = "Added ${done.size} covers"
        if (toTelegram) queueTelegramWrites(done)
    }

    fun dropFoundCovers() { coverFind.value = coverFind.value.copy(found = emptyList()) }

    fun refreshCacheSize() = viewModelScope.launch {
        _cacheBytes.value = telegram.cacheSizeBytes()
        // If the cache is over the limit, trim it now and show the new size.
        if (_cacheBytes.value > prefs.cacheLimitMb.value.toLong() * 1024 * 1024) {
            telegram.trimCache()
            _cacheBytes.value = telegram.cacheSizeBytes()
        }
    }

    fun setCacheLimit(mb: Int) {
        prefs.setCacheLimitMb(mb)
        viewModelScope.launch {
            telegram.trimCache()
            _cacheBytes.value = telegram.cacheSizeBytes()
        }
    }

    /** Signs out of Telegram, forgets the library, keeps the API keys, and restarts the app. */
    fun logOut() = viewModelScope.launch {
        telegram.logOut()
        auth.first { it == AuthState.Closed }
        val app = getApplication<Application>()
        c.db.close()
        app.deleteDatabase("library.db")
        restart()
    }

    /** Wipes everything (API keys, session, library) and restarts the app. */
    fun resetApp() {
        val app = getApplication<Application>()
        c.prefs.clear()
        app.filesDir.listFiles()?.forEach { it.deleteRecursively() }
        c.db.close()
        app.deleteDatabase("library.db")
        restart()
    }

    private fun restart() {
        val app = getApplication<Application>()
        val intent = app.packageManager.getLaunchIntentForPackage(app.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        app.startActivity(intent)
        exitProcess(0)
    }
}
