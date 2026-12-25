package app.channelplayer.data

import android.content.Context
import android.os.Build
import android.util.Log
import dev.g000sha256.tdl.TdlClient
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.AuthorizationState
import dev.g000sha256.tdl.dto.AuthorizationStateClosed
import dev.g000sha256.tdl.dto.AuthorizationStateClosing
import dev.g000sha256.tdl.dto.AuthorizationStateLoggingOut
import dev.g000sha256.tdl.dto.AuthorizationStateReady
import dev.g000sha256.tdl.dto.AuthorizationStateWaitCode
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPassword
import dev.g000sha256.tdl.dto.AuthorizationStateWaitPhoneNumber
import dev.g000sha256.tdl.dto.AuthorizationStateWaitTdlibParameters
import dev.g000sha256.tdl.dto.Chat
import dev.g000sha256.tdl.dto.ChatListArchive
import dev.g000sha256.tdl.dto.ChatListMain
import dev.g000sha256.tdl.dto.ChatTypeBasicGroup
import dev.g000sha256.tdl.dto.ChatTypeSupergroup
import dev.g000sha256.tdl.dto.File
import dev.g000sha256.tdl.dto.FileTypeAudio
import dev.g000sha256.tdl.dto.FileTypeDocument
import dev.g000sha256.tdl.dto.Message
import dev.g000sha256.tdl.dto.MessageAudio
import dev.g000sha256.tdl.dto.MessageDocument
import dev.g000sha256.tdl.dto.MessageVideo
import dev.g000sha256.tdl.dto.MessagePhoto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.Locale

sealed interface AuthState {
    data object Loading : AuthState
    data object NeedApiCredentials : AuthState
    data object WaitPhone : AuthState
    data class WaitCode(val phone: String) : AuthState
    data class WaitPassword(val hint: String) : AuthState
    data object Ready : AuthState
    data object LoggingOut : AuthState
    data object Closed : AuthState
}

data class ChatSummary(val id: Long, val title: String, val isChannel: Boolean)

/** A chat found from a link. If [needsJoin], adding it joins it first (private invite links). */
data class LinkedChat(val chat: ChatSummary, val needsJoin: Boolean, val memberCount: Int = 0)

data class PostLink(val label: String, val url: String, val external: Boolean = false)
data class PinnedPost(
    val messageId: Long,
    val text: String,
    val links: List<PostLink>,
    val chatId: Long = 0,
    /** song, video, photo, file or post; empty for a text post. */
    val kind: String = "",
    /** The link the post was opened from. */
    val url: String = "",
    /** track, video or photo when the post's media is in the library here. */
    val inLibrary: String = "",
    /** Songs posted right after this post (message ids), e.g. an album's tracks after its cover. */
    val songsAfter: List<Long> = emptyList(),
    /** Where each link sits inside [text] (start, end), so it can be shown as a link in place. */
    val textLinks: List<Triple<Int, Int, PostLink>> = emptyList(),
    /** The link buttons under the post. */
    val buttons: List<PostLink> = emptyList(),
)

class TelegramException(val code: Int, message: String) : IOException(message)

/** Returns the value or throws, waiting and retrying automatically when Telegram asks us to slow down. */
suspend fun <T> tg(call: suspend () -> TdlResult<T>): T {
    var attempts = 0
    while (true) {
        when (val r = call()) {
            is TdlResult.Success -> return r.result
            is TdlResult.Failure -> {
                val wait = Regex("retry after (\\d+)").find(r.message)?.groupValues?.get(1)?.toLongOrNull()
                if (r.code == 429 && wait != null && attempts < 5) {
                    attempts++
                    delay(wait * 1000 + 500)
                } else {
                    throw TelegramException(r.code, r.message)
                }
            }
        }
    }
}

/** Wraps TDLib: sign-in, chats, and access to audio files. */
class Telegram(
    private val context: Context,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    val client: TdlClient = TdlClient.create()

    private val _auth = MutableStateFlow<AuthState>(AuthState.Loading)
    val auth: StateFlow<AuthState> = _auth

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError

    private val paramsMutex = Mutex()
    private var paramsSent = false

    init {
        scope.launch {
            client.authorizationStateUpdates.collect { onState(it.authorizationState) }
        }
        watchNetwork()
        scope.launch {
            client.setLogVerbosityLevel(1)
            (client.getAuthorizationState() as? TdlResult.Success)?.let { onState(it.result) }
        }
    }

    /**
     * Tells TDLib about network changes, as Telegram's own apps do. Without this, after the phone
     * switches networks or the app comes back from the background, TDLib can keep waiting on a dead
     * connection, so photos and songs load forever until the app is restarted.
     */
    private fun watchNetwork() {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        try {
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { nudgeNetwork() }
                override fun onLost(network: android.net.Network) {
                    scope.launch { client.setNetworkType(dev.g000sha256.tdl.dto.NetworkTypeNone()) }
                }
                override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                    val wifi = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    if (wifi != lastWifi) nudgeNetwork()
                }
            })
        } catch (e: Exception) {
            Log.w("Telegram", "network callback failed", e)
        }
        // Coming back to the app: reconnect right away instead of waiting for TDLib to notice.
        scope.launch(kotlinx.coroutines.Dispatchers.Main) {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                private var stoppedAt = 0L
                override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { stoppedAt = System.currentTimeMillis() }
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                    if (stoppedAt > 0 && System.currentTimeMillis() - stoppedAt > 20_000) nudgeNetwork()
                }
            })
        }
    }

    @Volatile private var lastWifi: Boolean? = null

    /** Re-sends the current network type, which makes TDLib drop stale connections and reconnect. */
    fun nudgeNetwork() {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val type = when {
            caps == null -> dev.g000sha256.tdl.dto.NetworkTypeNone()
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ->
                dev.g000sha256.tdl.dto.NetworkTypeWiFi()
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> dev.g000sha256.tdl.dto.NetworkTypeMobile()
            else -> dev.g000sha256.tdl.dto.NetworkTypeOther()
        }
        lastWifi = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        scope.launch { client.setNetworkType(type) }
    }

    private suspend fun onState(state: AuthState0) {
        _auth.value = when (state) {
            is AuthorizationStateWaitTdlibParameters -> {
                if (prefs.hasApiCredentials) {
                    sendParameters()
                    AuthState.Loading
                } else {
                    AuthState.NeedApiCredentials
                }
            }
            is AuthorizationStateWaitPhoneNumber -> AuthState.WaitPhone
            is AuthorizationStateWaitCode -> AuthState.WaitCode(state.codeInfo.phoneNumber)
            is AuthorizationStateWaitPassword -> AuthState.WaitPassword(state.passwordHint)
            is AuthorizationStateReady -> AuthState.Ready
            is AuthorizationStateLoggingOut, is AuthorizationStateClosing -> AuthState.LoggingOut
            is AuthorizationStateClosed -> AuthState.Closed
            else -> {
                _authError.value = "This sign-in step isn't supported yet: ${state::class.simpleName}"
                _auth.value
            }
        }
    }

    private suspend fun sendParameters() {
        paramsMutex.withLock {
            if (paramsSent) return
            paramsSent = true
        }
        val base = context.filesDir
        val result = client.setTdlibParameters(
            useTestDc = false,
            databaseDirectory = java.io.File(base, "tdlib").absolutePath,
            filesDirectory = java.io.File(base, "tdlib_files").absolutePath,
            databaseEncryptionKey = ByteArray(0),
            useFileDatabase = true,
            useChatInfoDatabase = true,
            useMessageDatabase = true,
            useSecretChats = false,
            apiId = prefs.apiId,
            apiHash = prefs.apiHash,
            systemLanguageCode = Locale.getDefault().language.ifBlank { "en" },
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            systemVersion = "Android ${Build.VERSION.RELEASE}",
            applicationVersion = "0.1",
        )
        if (result is TdlResult.Failure) {
            paramsSent = false
            _authError.value = result.message
            Log.e(TAG, "setTdlibParameters failed: ${result.message}")
        }
    }

    fun submitApiCredentials(apiId: Int, apiHash: String) {
        prefs.setCustomKeys(apiId, apiHash)
        _auth.value = AuthState.Loading
        scope.launch { sendParameters() }
    }

    fun submitPhone(phone: String) = authCall { client.setAuthenticationPhoneNumber(phone.trim()) }
    fun submitCode(code: String) = authCall { client.checkAuthenticationCode(code.trim()) }
    fun submitPassword(password: String) = authCall { client.checkAuthenticationPassword(password) }

    private fun authCall(block: suspend () -> TdlResult<*>) {
        _authError.value = null
        scope.launch {
            val r = block()
            if (r is TdlResult.Failure) _authError.value = friendlyError(r.message)
        }
    }

    fun clearAuthError() {
        _authError.value = null
    }

    suspend fun logOut() {
        client.logOut()
    }

    /** All channels and groups the user is in, from both the main list and the archive. */
    suspend fun loadChats(): List<ChatSummary> {
        val ids = LinkedHashSet<Long>()
        for (list in listOf(ChatListMain(), ChatListArchive())) {
            val r = client.getChats(list, 2000)
            if (r is TdlResult.Success) ids.addAll(r.result.chatIds.toList())
        }
        return ids.mapNotNull { id -> (client.getChat(id) as? TdlResult.Success)?.result?.toSummary() }
            .sortedBy { it.title.lowercase() }
    }

    private fun Chat.toSummary(): ChatSummary? = when (val t = type) {
        is ChatTypeSupergroup -> ChatSummary(id, title, t.isChannel)
        is ChatTypeBasicGroup -> ChatSummary(id, title, false)
        else -> null
    }

    /** Finds the audio or video file of a post, fetching the post again so the file reference is always current. */
    suspend fun audioFile(chatId: Long, messageId: Long): File {
        val message = tg { client.getMessage(chatId, messageId) }
        return audioFileOf(message) ?: videoFileOf(message) ?: photoFileOf(message, full = true)
            ?: throw IOException("Post $messageId no longer contains a media file")
    }

    /** Downloads a photo (small for the grid, or full size for the viewer) and returns its local path. */
    /** The chat id of a public channel or group by its @username, or null if it can't be found. */
    suspend fun publicChatId(username: String): Long? =
        (client.searchPublicChat(username) as? TdlResult.Success)?.result?.id

    /**
     * Finds a channel or group from a link or @username so it can be added.
     * Public ones (t.me/name, @name) are found without joining. Private invite links
     * (t.me/+…, t.me/joinchat/…) show the chat's name first; [join] then joins it.
     */
    suspend fun chatByLink(text: String, join: Boolean): LinkedChat {
        val q = text.trim()
        val invite = Regex("""(?:t|telegram)\.me/(?:\+|joinchat/)([A-Za-z0-9_-]+)""").find(q)?.groupValues?.get(1)
            ?: Regex("""tg://join\?invite=([A-Za-z0-9_-]+)""").find(q)?.groupValues?.get(1)
        if (invite != null) {
            val link = "https://t.me/+$invite"
            val info = when (val r = client.checkChatInviteLink(link)) {
                is TdlResult.Success -> r.result
                is TdlResult.Failure -> throw IOException(friendlyLinkError(r.message))
            }
            if (info.chatId != 0L) {
                summaryOf(info.chatId)?.let { return LinkedChat(it, needsJoin = false) }
            }
            val preview = ChatSummary(info.chatId, info.title, info.type is dev.g000sha256.tdl.dto.InviteLinkChatTypeChannel)
            if (!join) return LinkedChat(preview, needsJoin = true, memberCount = info.memberCount)
            val chatId = when (val r = client.joinChatByInviteLink(link)) {
                is TdlResult.Success -> when (val j = r.result) {
                    is dev.g000sha256.tdl.dto.ChatJoinResultSuccess -> j.chatId
                    is dev.g000sha256.tdl.dto.ChatJoinResultRequestSent ->
                        throw IOException("A join request was sent. Add the channel once an admin accepts it.")
                    else -> throw IOException("Telegram didn't let this account join.")
                }
                is TdlResult.Failure -> throw IOException(friendlyLinkError(r.message))
            }
            return LinkedChat(summaryOf(chatId) ?: throw IOException("Joined, but the channel couldn't be opened."), needsJoin = false)
        }
        val name = Regex("""(?:t|telegram)\.me/([A-Za-z0-9_]{4,})""").find(q)?.groupValues?.get(1)
            ?: Regex("""tg://resolve\?domain=([A-Za-z0-9_]+)""").find(q)?.groupValues?.get(1)
            ?: q.removePrefix("@").takeIf { Regex("[A-Za-z0-9_]{4,}").matches(it) }
            ?: throw IOException("That isn't a channel link or @username.")
        val chat = when (val r = client.searchPublicChat(name)) {
            is TdlResult.Success -> r.result
            is TdlResult.Failure -> throw IOException(friendlyLinkError(r.message))
        }
        val summary = chat.toSummary() ?: throw IOException("@$name is a person or a bot, not a channel or group.")
        return LinkedChat(summary, needsJoin = false)
    }

    private suspend fun summaryOf(chatId: Long): ChatSummary? =
        (client.getChat(chatId) as? TdlResult.Success)?.result?.toSummary()

    private fun friendlyLinkError(message: String): String = when {
        message.contains("USERNAME_NOT_OCCUPIED", true) || message.contains("USERNAME_INVALID", true) -> "No channel has that name."
        message.contains("INVITE_HASH_EXPIRED", true) || message.contains("INVITE_HASH_INVALID", true) -> "That invite link has expired or isn't valid."
        message.contains("CHANNELS_TOO_MUCH", true) -> "This account is in too many channels to join another."
        else -> message
    }

    /** The pinned posts of a chat, newest first, with the links in each. */
    suspend fun pinnedPosts(chatId: Long): List<PinnedPost> {
        client.openChat(chatId)
        val r = client.searchChatMessages(
            chatId = chatId, query = "", fromMessageId = 0, offset = 0, limit = 100,
            filter = dev.g000sha256.tdl.dto.SearchMessagesFilterPinned(),
        )
        val messages = when (r) {
            is TdlResult.Success -> r.result.messages.toList()
            is TdlResult.Failure -> throw IOException(r.message)
        }
        return messages.mapNotNull { postOf(it) }
    }

    /**
     * The songs posted right after a post (often an album cover followed by its tracks), up to the
     * next post that isn't a song. Returns their message ids in channel order.
     */
    suspend fun songsAfter(chatId: Long, messageId: Long): List<Long> {
        val r = client.getChatHistory(chatId, fromMessageId = messageId, offset = -60, limit = 61, onlyLocal = false)
        val newer = (r as? TdlResult.Success)?.result?.messages?.filterNotNull()?.filter { it.id > messageId }?.sortedBy { it.id } ?: return emptyList()
        return newer.takeWhile { audioFileOf(it) != null }.map { it.id }
    }

    /** The post a t.me link points to, or null if the link isn't a post this account can see. */
    suspend fun postByLink(url: String): PinnedPost? {
        val info = (client.getMessageLinkInfo(url) as? TdlResult.Success)?.result ?: return null
        val m = info.message ?: return null
        return postOf(m) ?: PinnedPost(m.id, "", emptyList(), m.chatId, "post")
    }

    private fun postOf(m: Message): PinnedPost? {
        val text: dev.g000sha256.tdl.dto.FormattedText = when (val c = m.content) {
            is dev.g000sha256.tdl.dto.MessageText -> c.text
            is MessagePhoto -> c.caption
            is MessageVideo -> c.caption
            is MessageAudio -> c.caption
            is MessageDocument -> c.caption
            else -> return null
        }
        val placed = text.entities.mapNotNull { e ->
            val label = runCatching { text.text.substring(e.offset, e.offset + e.length) }.getOrNull()?.trim() ?: return@mapNotNull null
            val link = when (val t = e.type) {
                is dev.g000sha256.tdl.dto.TextEntityTypeTextUrl -> PostLink(label.ifBlank { t.url }, t.url)
                is dev.g000sha256.tdl.dto.TextEntityTypeUrl -> PostLink(label, if (label.contains("://")) label else "https://$label")
                is dev.g000sha256.tdl.dto.TextEntityTypeMention -> PostLink(label, "https://t.me/" + label.removePrefix("@"))
                else -> null
            } ?: return@mapNotNull null
            Triple(e.offset, e.offset + e.length, link)
        }
        val links = placed.map { it.third }
        // Link buttons under the post (an inline keyboard), shown after the links in the text.
        val buttons = (m.replyMarkup as? dev.g000sha256.tdl.dto.ReplyMarkupInlineKeyboard)?.rows?.flatMap { row ->
            row.mapNotNull { b -> (b.type as? dev.g000sha256.tdl.dto.InlineKeyboardButtonTypeUrl)?.let { PostLink(b.text.ifBlank { it.url }, it.url) } }
        }.orEmpty()
        val kind = when (val c = m.content) {
            is MessageAudio -> "song"
            is MessageVideo -> "video"
            is MessagePhoto -> "photo"
            is MessageDocument -> "file"
            else -> ""
        }
        return PinnedPost(m.id, text.text, links + buttons, m.chatId, kind, textLinks = placed, buttons = buttons)
    }

    suspend fun photoPath(chatId: Long, messageId: Long, full: Boolean): String? {
        val message = (client.getMessage(chatId, messageId) as? TdlResult.Success)?.result ?: return null
        val file = photoFileOf(message, full) ?: return null
        return fetchFile(file, if (full) 24 else 6)
    }

    /**
     * Downloads a whole small file (photo, thumbnail) and returns its local path, or null after [timeoutMs].
     * Unlike a single synchronous request, this keeps nudging TDLib: if the download stalls or fails
     * (dropped connection, an expired file reference, a competing request for the same file), it asks again.
     */
    suspend fun fetchFile(file: File, priority: Int, timeoutMs: Long = 60_000): String? {
        if (file.local.isDownloadingCompleted && file.local.path.isNotBlank() && java.io.File(file.local.path).exists()) return file.local.path
        val id = file.id
        var waited = 0L
        var lastAsk = -10_000L
        var lastSize = -1L
        var stalledSince = 0L
        while (waited < timeoutMs) {
            val f = (client.getFile(id) as? TdlResult.Success)?.result ?: return null
            if (f.local.isDownloadingCompleted && f.local.path.isNotBlank()) return f.local.path
            // A download can stay "active" without moving, for example after the app was in the background
            // and its connection went stale. If nothing arrives for a while, cancel it and start it again.
            if (f.local.downloadedSize != lastSize) { lastSize = f.local.downloadedSize; stalledSince = waited }
            if (f.local.isDownloadingActive && waited - stalledSince >= 6_000 && waited - lastAsk >= 6_000) {
                client.cancelDownloadFile(id, false)
                nudgeNetwork()
                client.downloadFile(id, priority, 0, 0, false)
                lastAsk = waited
                stalledSince = waited
            } else if (!f.local.isDownloadingActive && waited - lastAsk >= 2_000) {
                client.downloadFile(id, priority, 0, 0, false)
                lastAsk = waited
            }
            kotlinx.coroutines.withTimeoutOrNull(1_000) { client.fileUpdates.first { it.file.id == id } }
            waited += 1_000
        }
        return null
    }

    /** Downloads a video's preview picture and returns its local path. */
    suspend fun videoThumbPath(chatId: Long, messageId: Long): String? {
        val message = (client.getMessage(chatId, messageId) as? TdlResult.Success)?.result ?: return null
        val thumb = when (val c = message.content) {
            is MessageVideo -> c.cover?.sizes?.maxByOrNull { it.width }?.photo ?: c.video.thumbnail?.file
            is MessageDocument -> c.document.thumbnail?.file
            else -> null
        } ?: return null
        return fetchFile(thumb, 8, 30_000)
    }

    /** Downloads the post's album cover and returns its local path, or null if there is none. */
    suspend fun coverPath(chatId: Long, messageId: Long): String? {
        val message = (client.getMessage(chatId, messageId) as? TdlResult.Success)?.result ?: return null
        val thumb = when (val c = message.content) {
            is MessageAudio -> c.audio.albumCoverThumbnail?.file ?: c.audio.externalAlbumCovers.firstOrNull()?.file
            is MessageDocument -> c.document.thumbnail?.file
            else -> null
        } ?: return null
        return fetchFile(thumb, 16, 30_000)
    }

    /**
     * Keeps the cache under the user's limit. TDLib removes the files that were used longest ago
     * first. Every kind of file counts (songs, videos, photos, thumbnails); before, only songs and
     * documents did, so videos and photos pushed the cache over the limit. Files used in the last
     * five minutes are never removed.
     */
    suspend fun trimCache() {
        val limitBytes = prefs.cacheLimitMb.value.toLong() * 1024 * 1024
        client.optimizeStorage(
            size = limitBytes,
            ttl = 10 * 365 * 24 * 3600,
            count = 1_000_000,
            immunityDelay = 300,
            fileTypes = arrayOf(),
            chatIds = LongArray(0),
            excludeChatIds = LongArray(0),
            returnDeletedFileStatistics = false,
            chatLimit = 0,
        )
    }

    suspend fun cacheSizeBytes(): Long =
        (client.getStorageStatisticsFast() as? TdlResult.Success)?.result?.filesSize ?: 0L

    private fun friendlyError(message: String): String = when {
        message.contains("PHONE_NUMBER_INVALID") -> "That phone number isn't valid. Include the country code, like +1 555 123 4567."
        message.contains("PHONE_CODE_INVALID") -> "That code is wrong. Check the latest message from Telegram."
        message.contains("PHONE_CODE_EXPIRED") -> "That code has expired. Go back and request a new one."
        message.contains("PASSWORD_HASH_INVALID") -> "Wrong password."
        message.contains("API_ID_INVALID") || message.contains("API_ID_PUBLISHED_FLOOD") ->
            "Telegram rejected the api_id / api_hash. Use 'Reset app' and enter them again."
        else -> message
    }

    companion object {
        private const val TAG = "Telegram"

        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wma", "alac", "aiff", "ape", "mka")

        fun audioFileOf(message: Message): File? = when (val c = message.content) {
            is MessageAudio -> c.audio.audio
            is MessageDocument -> if (isAudioDocument(c.document.mimeType, c.document.fileName)) c.document.document else null
            else -> null
        }

        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp")

        fun isImageDocument(mimeType: String, fileName: String): Boolean =
            mimeType.startsWith("image/") || fileName.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

        /** The photo's file: a small size (about 320 px) for grids, or the largest for viewing. */
        fun photoFileOf(message: Message, full: Boolean): File? = when (val c = message.content) {
            is MessagePhoto -> {
                val sizes = c.photo.sizes.sortedBy { it.width }
                (if (full) sizes.lastOrNull() else sizes.firstOrNull { it.width >= 300 } ?: sizes.lastOrNull())?.photo
            }
            is MessageDocument -> if (isImageDocument(c.document.mimeType, c.document.fileName)) {
                if (full) c.document.document else c.document.thumbnail?.file ?: c.document.document
            } else null
            else -> null
        }

        fun toPhoto(message: Message): PhotoEntity? {
            val c = message.content
            return when (c) {
                is MessagePhoto -> {
                    val big = c.photo.sizes.maxByOrNull { it.width }
                    PhotoEntity(
                        message.chatId, message.id, c.caption.text, big?.width ?: 0, big?.height ?: 0,
                        big?.photo?.let { it.size.takeIf { s -> s > 0 } ?: it.expectedSize } ?: 0,
                        message.date, c.photo.minithumbnail?.data, c.caption.text.lowercase().take(500),
                    )
                }
                is MessageDocument -> {
                    val d = c.document
                    if (!isImageDocument(d.mimeType, d.fileName)) return null
                    PhotoEntity(
                        message.chatId, message.id, c.caption.text.ifBlank { d.fileName }, 0, 0,
                        d.document.size.takeIf { it > 0 } ?: d.document.expectedSize,
                        message.date, d.minithumbnail?.data, (c.caption.text + " " + d.fileName).lowercase().take(500),
                    )
                }
                else -> null
            }
        }

        private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi", "ts")

        fun isVideoDocument(mimeType: String, fileName: String): Boolean =
            mimeType.startsWith("video/") || fileName.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS

        fun videoFileOf(message: Message): File? = when (val c = message.content) {
            is MessageVideo -> c.video.video
            is MessageDocument -> if (isVideoDocument(c.document.mimeType, c.document.fileName)) c.document.document else null
            else -> null
        }

        /** Turns a post into a video entry, or null if it isn't a video. */
        fun toVideo(message: Message): VideoEntity? {
            val c = message.content
            val caption: String
            val v: VideoEntity = when (c) {
                is MessageVideo -> {
                    caption = c.caption.text
                    VideoEntity(
                        chatId = message.chatId, messageId = message.id,
                        title = caption.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(120) ?: "",
                        fileName = c.video.fileName, durationSec = c.video.duration,
                        width = c.video.width, height = c.video.height,
                        sizeBytes = c.video.video.size.takeIf { it > 0 } ?: c.video.video.expectedSize,
                        date = message.date, miniThumb = c.video.minithumbnail?.data, searchKey = "",
                    )
                }
                is MessageDocument -> {
                    val d = c.document
                    if (!isVideoDocument(d.mimeType, d.fileName)) return null
                    caption = c.caption.text
                    VideoEntity(
                        chatId = message.chatId, messageId = message.id,
                        title = caption.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(120) ?: "",
                        fileName = d.fileName, durationSec = 0, width = 0, height = 0,
                        sizeBytes = d.document.size.takeIf { it > 0 } ?: d.document.expectedSize,
                        date = message.date, miniThumb = d.minithumbnail?.data, searchKey = "",
                    )
                }
                else -> return null
            }
            val key = listOf(v.title, v.fileName, caption).joinToString(" ").lowercase().take(500)
            return VideoEntity(
                v.chatId, v.messageId, v.title, v.fileName, v.durationSec, v.width, v.height, v.sizeBytes,
                v.date, v.miniThumb, key,
            )
        }

        fun isAudioDocument(mimeType: String, fileName: String): Boolean =
            mimeType.startsWith("audio/") || fileName.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

        /** Turns a post into a library entry, or null if it isn't audio. */
        fun toTrack(message: Message): TrackEntity? {
            val c = message.content
            val track = when (c) {
                is MessageAudio -> TrackEntity(
                    chatId = message.chatId,
                    messageId = message.id,
                    title = c.audio.title,
                    artist = c.audio.performer,
                    fileName = c.audio.fileName,
                    durationSec = c.audio.duration,
                    sizeBytes = c.audio.audio.size.takeIf { it > 0 } ?: c.audio.audio.expectedSize,
                    mimeType = c.audio.mimeType,
                    date = message.date,
                    caption = c.caption.text,
                    miniThumb = c.audio.albumCoverMinithumbnail?.data,
                    searchKey = "",
                )
                is MessageDocument -> {
                    val d = c.document
                    if (!isAudioDocument(d.mimeType, d.fileName)) return null
                    TrackEntity(
                        chatId = message.chatId,
                        messageId = message.id,
                        title = "",
                        artist = "",
                        fileName = d.fileName,
                        durationSec = 0,
                        sizeBytes = d.document.size.takeIf { it > 0 } ?: d.document.expectedSize,
                        mimeType = d.mimeType,
                        date = message.date,
                        caption = c.caption.text,
                        miniThumb = d.minithumbnail?.data,
                        searchKey = "",
                    )
                }
                else -> return null
            }
            val key = listOf(track.title, track.artist, track.fileName).joinToString(" ").lowercase()
            return TrackEntity(
                track.chatId, track.messageId, track.title, track.artist, track.fileName, track.durationSec,
                track.sizeBytes, track.mimeType, track.date, track.caption, track.miniThumb, key,
            )
        }
    }
}

private typealias AuthState0 = AuthorizationState
