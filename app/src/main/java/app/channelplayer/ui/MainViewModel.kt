package app.channelplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.channelplayer.container
import app.channelplayer.data.AuthState
import app.channelplayer.data.ChatSummary
import app.channelplayer.data.TrackRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.FlowPreview
import android.content.Intent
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

    val query = MutableStateFlow("")
    /** 0 = all channels, otherwise only this chat. */
    val channelFilter = MutableStateFlow(0L)

    val tracks: StateFlow<List<TrackRow>> = combine(query.debounce(150), channelFilter) { q, ch -> q to ch }
        .flatMapLatest { (q, ch) -> c.db.tracks().search(q.trim().lowercase(), ch) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val channels = library.channelsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val trackCount = library.trackCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val scanError = library.scanError

    private val _chats = MutableStateFlow<List<ChatSummary>?>(null)
    val chats: StateFlow<List<ChatSummary>?> = _chats

    private val _cacheBytes = MutableStateFlow(0L)
    val cacheBytes: StateFlow<Long> = _cacheBytes

    init {
        viewModelScope.launch {
            auth.collect { if (it == AuthState.Ready) library.start() }
        }
    }

    fun loadChats() {
        viewModelScope.launch { _chats.value = telegram.loadChats() }
    }

    fun addChannel(chat: ChatSummary) = viewModelScope.launch { library.addChannel(chat) }
    fun removeChannel(chatId: Long) = viewModelScope.launch {
        if (channelFilter.value == chatId) channelFilter.value = 0
        library.removeChannel(chatId)
    }
    fun rescan(chatId: Long) = viewModelScope.launch { library.rescan(chatId) }

    fun shuffleAll(chatId: Long = 0) = viewModelScope.launch {
        player.shuffleAll(c.db.tracks().searchOnce("", chatId))
    }

    /** Shuffles what's currently listed (respects search and channel filter). */
    fun shuffleVisible() = viewModelScope.launch {
        player.shuffleAll(c.db.tracks().searchOnce(query.value.trim().lowercase(), channelFilter.value))
    }

    fun playFrom(list: List<TrackRow>, index: Int) = player.play(list, index)

    suspend fun miniThumb(row: TrackRow): ByteArray? = c.db.tracks().miniThumb(row.chatId, row.messageId)
    suspend fun coverPath(chatId: Long, messageId: Long): String? = telegram.coverPath(chatId, messageId)

    fun refreshCacheSize() = viewModelScope.launch { _cacheBytes.value = telegram.cacheSizeBytes() }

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
