package app.channelplayer.data

import android.util.Log
import dev.g000sha256.tdl.dto.SearchMessagesFilter
import dev.g000sha256.tdl.dto.SearchMessagesFilterAudio
import dev.g000sha256.tdl.dto.SearchMessagesFilterDocument
import dev.g000sha256.tdl.dto.SearchMessagesFilterVideo
import dev.g000sha256.tdl.dto.SearchMessagesFilterPhoto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Builds the local index of every audio post in the chosen channels.
 *
 * Telegram's own player only shuffles what it has loaded, which is the newest posts. Here, each
 * channel's whole history is walked once, from the newest post back to the very first, and every
 * audio file is saved in the local database. After that, new posts are added as they arrive, and
 * anything posted while the app was closed is picked up at the next start.
 */
class LibraryRepository(
    private val telegram: Telegram,
    private val db: AppDatabase,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    private val tracks = db.tracks()
    private val channels = db.channels()
    private val videos = db.videos()
    private val photos = db.photos()
    private val client get() = telegram.client

    val channelsFlow = channels.observeAll()
    val trackCount = tracks.countAll()

    private val _scanError = MutableStateFlow<String?>(null)
    val scanError: StateFlow<String?> = _scanError

    /** Runs after each scan pass, used to refresh the automatic backup. */
    var onScanFinished: (suspend () -> Unit)? = null

    private val scanMutex = Mutex()
    private var scanJob: Job? = null
    private var started = false

    /** Called once the user is signed in. */
    fun start() {
        if (started) return
        started = true
        listenForLiveChanges()
        scope.launch {
            telegram.trimCache()
        }
        requestScan()
    }

    fun requestScan() {
        if (scanJob?.isActive == true) return
        scanJob = scope.launch {
            scanAll()
            onScanFinished?.invoke()
        }
    }

    suspend fun addChannel(chat: ChatSummary) {
        if (channels.get(chat.id) == null) {
            channels.upsert(ChannelEntity(chatId = chat.id, title = chat.title, isChannel = chat.isChannel))
        }
        requestScan()
    }

    suspend fun removeChannel(chatId: Long) {
        channels.delete(chatId)
        tracks.deleteChat(chatId)
        videos.deleteChat(chatId)
        photos.deleteChat(chatId)
    }

    /** Forgets what was indexed for a channel and scans it again from scratch. */
    suspend fun rescan(chatId: Long) {
        val ch = channels.get(chatId) ?: return
        tracks.deleteChat(chatId)
        channels.upsert(ch.copy(phase = 0, cursor = 0, processed = 0, phaseTotal = 0, newestSeenId = 0, trackCount = 0))
        requestScan()
    }

    private suspend fun scanAll() = scanMutex.withLock {
        _scanError.value = null
        // Keep going until every channel is complete (channels can be added while scanning).
        while (true) {
            val pending = channels.all().filter { !it.scanComplete }
            if (pending.isEmpty()) break
            for (ch in pending) {
                try {
                    fullScan(ch)
                } catch (e: Exception) {
                    Log.w(TAG, "Scan of ${ch.title} failed", e)
                    _scanError.value = "Couldn't scan ${ch.title}: ${e.message}. Will retry."
                    delay(15_000)
                }
            }
        }
        // Pick up anything posted while the app was closed.
        for (ch in channels.all()) {
            try {
                catchUp(ch)
            } catch (e: Exception) {
                Log.w(TAG, "Catch-up of ${ch.title} failed", e)
            }
        }
    }

    private fun filterFor(phase: Int): SearchMessagesFilter = when (phase) {
        0 -> SearchMessagesFilterAudio()
        1 -> SearchMessagesFilterDocument()
        2 -> SearchMessagesFilterVideo()
        else -> SearchMessagesFilterPhoto()
    }

    /** Saves the audio and video posts among [messages]. */
    /** Adds one finished post (for example one that folder sync just uploaded) to the library. */
    suspend fun addMessage(m: dev.g000sha256.tdl.dto.Message) {
        val ch = channels.get(m.chatId) ?: return
        store(listOf(m))
        channels.upsert(ch.copy(newestSeenId = maxOf(ch.newestSeenId, m.id), trackCount = tracks.countFor(m.chatId)))
    }

    private suspend fun store(messages: List<dev.g000sha256.tdl.dto.Message>) {
        val t = messages.mapNotNull { Telegram.toTrack(it) }
        if (t.isNotEmpty()) tracks.upsertAll(t)
        // Insert-or-ignore keeps the saved watch position of videos we already know.
        val v = messages.mapNotNull { Telegram.toVideo(it) }
        if (v.isNotEmpty()) videos.insertNew(v)
        val p = messages.mapNotNull { Telegram.toPhoto(it) }
        if (p.isNotEmpty()) photos.upsertAll(p)
    }

    /** Walks the history of one channel from where it last stopped. Progress is saved after every page. */
    private suspend fun fullScan(start: ChannelEntity) {
        var ch = start
        // Opening the chat makes TDLib send live updates for it.
        client.openChat(ch.chatId)
        while (!ch.scanComplete) {
            val page = tg {
                client.searchChatMessages(
                    chatId = ch.chatId,
                    query = "",
                    fromMessageId = ch.cursor,
                    offset = 0,
                    limit = PAGE_SIZE,
                    filter = filterFor(ch.phase),
                )
            }
            store(page.messages.toList())

            val newest = page.messages.maxOfOrNull { it.id } ?: 0L
            val done = page.nextFromMessageId == 0L || page.messages.isEmpty()
            ch = if (done) {
                ch.copy(phase = ch.phase + 1, cursor = 0, processed = 0, phaseTotal = 0)
            } else {
                ch.copy(
                    cursor = page.nextFromMessageId,
                    processed = ch.processed + page.messages.size,
                    phaseTotal = maxOf(page.totalCount, ch.processed + page.messages.size),
                )
            }
            ch = ch.copy(
                newestSeenId = maxOf(ch.newestSeenId, newest),
                trackCount = tracks.countFor(ch.chatId),
            )
            // The user may have removed the channel while we were scanning.
            if (channels.get(ch.chatId) == null) return
            channels.upsert(ch)
        }
    }

    /** Indexes posts newer than the last one we saw. */
    private suspend fun catchUp(ch: ChannelEntity) {
        client.openChat(ch.chatId)
        var newest = ch.newestSeenId
        for (phase in 0 until ChannelEntity.LAST_PHASE) {
            var from = 0L
            pages@ while (true) {
                val page = tg {
                    client.searchChatMessages(
                        chatId = ch.chatId, query = "", fromMessageId = from, offset = 0,
                        limit = PAGE_SIZE, filter = filterFor(phase),
                    )
                }
                val fresh = page.messages.filter { it.id > ch.newestSeenId }
                store(fresh)
                newest = maxOf(newest, page.messages.maxOfOrNull { it.id } ?: 0L)
                if (fresh.size < page.messages.size || page.nextFromMessageId == 0L) break@pages
                from = page.nextFromMessageId
            }
        }
        channels.get(ch.chatId)?.let {
            channels.upsert(it.copy(newestSeenId = newest, trackCount = tracks.countFor(ch.chatId)))
        }
    }

    private fun listenForLiveChanges() {
        scope.launch {
            client.newMessageUpdates.collect { update ->
                val m = update.message
                // A post still being sent has a temporary id; it is stored once sending succeeds.
                if (m.sendingState != null) return@collect
                val ch = channels.get(m.chatId) ?: return@collect
                if (Telegram.toTrack(m) == null && Telegram.toVideo(m) == null && Telegram.toPhoto(m) == null) return@collect
                store(listOf(m))
                channels.upsert(ch.copy(newestSeenId = maxOf(ch.newestSeenId, m.id), trackCount = tracks.countFor(m.chatId)))
            }
        }
        scope.launch {
            client.messageSendSucceededUpdates.collect { update -> addMessage(update.message) }
        }
        scope.launch {
            client.deleteMessagesUpdates.collect { update ->
                if (!update.isPermanent || update.fromCache) return@collect
                val ch = channels.get(update.chatId) ?: return@collect
                tracks.delete(update.chatId, update.messageIds.toList())
                videos.delete(update.chatId, update.messageIds.toList())
                photos.delete(update.chatId, update.messageIds.toList())
                channels.upsert(ch.copy(trackCount = tracks.countFor(update.chatId)))
            }
        }
    }

    /** What a fresh walk of a channel found: every music post id, and the newest id when the walk started. */
    class LiveIds(val ids: Set<Long>, val newestAtStart: Long)

    /**
     * Asks Telegram for every music post in a channel right now, 100 per request (about 160 requests for
     * 8000 songs). Telegram doesn't report posts deleted while the app was closed, so this is how they are found.
     * Returns null if the walk couldn't finish, so nothing is treated as deleted on a partial answer.
     */
    suspend fun liveTrackIds(chatId: Long, progress: (Int) -> Unit, shouldStop: () -> Boolean): LiveIds? {
        val ids = HashSet<Long>()
        var newestAtStart = 0L
        try {
            client.openChat(chatId)
            for (phase in 0..1) {
                var from = 0L
                while (true) {
                    if (shouldStop()) return null
                    val page = tg {
                        client.searchChatMessages(
                            chatId = chatId, query = "", fromMessageId = from, offset = 0,
                            limit = PAGE_SIZE, filter = filterFor(phase),
                        )
                    }
                    if (from == 0L) newestAtStart = maxOf(newestAtStart, page.messages.maxOfOrNull { it.id } ?: 0L)
                    page.messages.forEach { ids += it.id }
                    progress(ids.size)
                    if (page.nextFromMessageId == 0L || page.messages.isEmpty()) break
                    from = page.nextFromMessageId
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Re-check of $chatId failed", e)
            return null
        }
        return LiveIds(ids, newestAtStart)
    }

    /** Forgets tracks whose posts no longer exist. */
    suspend fun removeTracks(chatId: Long, ids: Collection<Long>) {
        if (ids.isEmpty()) return
        for (chunk in ids.chunked(500)) tracks.delete(chatId, chunk)
        channels.get(chatId)?.let { channels.upsert(it.copy(trackCount = tracks.countFor(chatId))) }
    }

    suspend fun waitUntilSignedIn() {
        telegram.auth.filter { it == AuthState.Ready }.first()
    }

    companion object {
        private const val TAG = "Library"
        private const val PAGE_SIZE = 100
    }
}
