package app.channelplayer.ui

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

    val tracks: StateFlow<List<TrackRow>> = combine(query.debounce(150), channelFilter, playlist) { q, ch, pl -> Triple(q, ch, pl) }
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
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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
    val channels = library.channelsFlow.combine(c.prefs.aliases) { list, names ->
        list.map { ch -> names[ch.chatId]?.let { ch.copy(title = it) } ?: ch }.sortedBy { it.title.lowercase() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun channelName(ch: app.channelplayer.data.ChannelEntity): String = ch.title
    val trackCount = library.trackCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val scanError = library.scanError

    private val _chats = MutableStateFlow<List<ChatSummary>?>(null)
    val chats: StateFlow<List<ChatSummary>?> = _chats

    private val _cacheBytes = MutableStateFlow(0L)
    val cacheBytes: StateFlow<Long> = _cacheBytes

    val preloadStatus = c.preloader.status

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

    fun addChannel(chat: ChatSummary) = viewModelScope.launch { library.addChannel(chat) }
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
    }

    /** Shuffles exactly what the Music list shows: a playlist, a search, a channel, or everything. */
    fun shuffleVisible(shown: List<TrackRow>) = viewModelScope.launch {
        val pl = playlist.value
        val list = when {
            pl != null -> shown
            else -> c.db.tracks().searchOnce(query.value.trim().lowercase(), channelFilter.value)
        }
        if (list.isEmpty()) return@launch
        player.shuffleAll(list)
        if (pl != null) toast.value = "Shuffling ${list.size} songs from $pl"
    }

    fun playFrom(list: List<TrackRow>, index: Int) = player.play(list, index)

    suspend fun miniThumb(row: TrackRow): ByteArray? = c.db.tracks().miniThumb(row.chatId, row.messageId)
    suspend fun miniThumb(chatId: Long, messageId: Long): ByteArray? = c.db.tracks().miniThumb(chatId, messageId)
    suspend fun coverPath(chatId: Long, messageId: Long): String? =
        telegram.coverPath(chatId, messageId) ?: c.sync.localCoverPath(chatId, messageId)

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
