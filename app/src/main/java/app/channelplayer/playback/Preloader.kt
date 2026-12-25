package app.channelplayer.playback

import android.util.Log
import app.channelplayer.data.Telegram
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PreloadStatus(val requested: Int = 0, val done: Int = 0) {
    val active: Boolean get() = done < requested
}

/**
 * Downloads whole tracks ahead of time at low priority, so they play instantly and work offline.
 * The track that is playing always has a higher priority than preloads.
 */
class Preloader(private val telegram: Telegram, private val scope: CoroutineScope) {

    private val mutex = Mutex()
    private val requested = LinkedHashSet<String>()
    private val finished = HashSet<String>()

    private val _status = MutableStateFlow(PreloadStatus())
    val status: StateFlow<PreloadStatus> = _status

    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** Items waiting or downloading (key → 0..1), for progress bars in lists, cards and players. */
    val progress: StateFlow<Map<String, Float>> = _progress
    private val fileKeys = java.util.concurrent.ConcurrentHashMap<Int, String>()

    init {
        scope.launch {
            telegram.client.fileUpdates.collect { u ->
                val key = fileKeys[u.file.id] ?: return@collect
                val total = (if (u.file.size > 0) u.file.size else u.file.expectedSize).coerceAtLeast(1)
                val f = (u.file.local.downloadedSize.toFloat() / total).coerceIn(0f, 1f)
                _progress.value = _progress.value + (key to f)
            }
        }
    }

    /** [keys] are "chatId:messageId". Tracks already downloaded or queued are skipped. */
    fun preload(keys: List<String>) {
        scope.launch {
            mutex.withLock {
                // Forget old, finished batches so the counter shows only the current work.
                if (requested.size == finished.size) {
                    requested.clear()
                    finished.clear()
                }
                requested.addAll(keys)
                _progress.value = _progress.value + keys.filter { it !in finished && it !in _progress.value }.associateWith { 0f }
                publish()
            }
            for (key in keys) {
                val already = mutex.withLock { key in finished }
                if (already) continue
                try {
                    val (chatId, messageId) = parseMediaKey(key)
                    val file = telegram.audioFile(chatId, messageId)
                    fileKeys[file.id] = key
                    if (!file.local.isDownloadingCompleted) {
                        // synchronous = true waits until the file is fully downloaded.
                        telegram.client.downloadFile(file.id, PRIORITY, 0, 0, true)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Preload of $key failed", e)
                }
                mutex.withLock {
                    finished.add(key)
                    _progress.value = _progress.value - key
                    fileKeys.entries.removeAll { it.value == key }
                    publish()
                }
            }
        }
    }

    private fun publish() {
        _status.value = PreloadStatus(requested.size, finished.count { it in requested })
    }

    companion object {
        private const val TAG = "Preloader"
        private const val PRIORITY = 1
    }
}

/** Media ids of the next [count] tracks in play order (respects shuffle and repeat). */
fun upcomingKeys(player: androidx.media3.common.Player, count: Int): List<String> {
    val timeline = player.currentTimeline
    if (timeline.isEmpty) return emptyList()
    val keys = ArrayList<String>(count)
    var index = player.currentMediaItemIndex
    val repeat = if (player.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE)
        androidx.media3.common.Player.REPEAT_MODE_OFF else player.repeatMode
    while (keys.size < count) {
        index = timeline.getNextWindowIndex(index, repeat, player.shuffleModeEnabled)
        if (index == androidx.media3.common.C.INDEX_UNSET || index == player.currentMediaItemIndex) break
        keys.add(player.getMediaItemAt(index).mediaId)
    }
    return keys
}
