package app.channelplayer.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.channelplayer.data.TrackRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class NowPlaying(
    val mediaId: String? = null,
    val title: String = "",
    val artist: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val queueSize: Int = 0,
    val queueIndex: Int = 0,
    val error: String? = null,
    /** Cover embedded in the audio file, if any. */
    val artworkData: ByteArray? = null,
    /** Cover from the Telegram post, once downloaded. */
    val artworkPath: String? = null,
    val previousTitle: String? = null,
    val nextTitle: String? = null,
)

data class QueueEntry(val index: Int, val mediaId: String, val title: String, val artist: String)

/** The app's connection to [PlaybackService]. */
class PlayerConnection(context: Context) {

    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()

    private val _state = MutableStateFlow(NowPlaying())
    val state: StateFlow<NowPlaying> = _state

    init {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = future.get()
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh()
            })
            refresh()
            pending.forEach { it(c) }
            pending.clear()
        }, ContextCompat.getMainExecutor(context))
    }

    private fun withController(block: (MediaController) -> Unit) {
        controller?.let(block) ?: pending.add(block)
    }

    private fun refresh() {
        val c = controller ?: return
        val md = c.mediaMetadata
        _state.value = NowPlaying(
            mediaId = c.currentMediaItem?.mediaId,
            title = md.title?.toString() ?: "",
            artist = md.artist?.toString() ?: "",
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            shuffle = c.shuffleModeEnabled,
            repeatMode = c.repeatMode,
            hasNext = c.hasNextMediaItem(),
            hasPrevious = c.hasPreviousMediaItem(),
            queueSize = c.mediaItemCount,
            queueIndex = c.currentMediaItemIndex,
            error = c.playerError?.let { it.cause?.message ?: it.message },
            artworkData = md.artworkData,
            artworkPath = md.artworkUri?.takeIf { it.scheme == "file" }?.path,
            previousTitle = c.previousMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { c.label(it) },
            nextTitle = c.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { c.label(it) },
        )
    }

    private fun Player.label(index: Int): String {
        val m = getMediaItemAt(index).mediaMetadata
        val artist = m.artist?.toString()
        return listOfNotNull(m.title?.toString(), artist?.takeIf { it.isNotBlank() && it != "Unknown artist" }).joinToString(" · ")
    }

    /** The queue in the order it will play, starting from the current track. */
    fun queue(): List<QueueEntry> {
        val c = controller ?: return emptyList()
        val timeline = c.currentTimeline
        if (timeline.isEmpty) return emptyList()
        val out = ArrayList<QueueEntry>(c.mediaItemCount)
        var i = c.currentMediaItemIndex
        val repeat = Player.REPEAT_MODE_OFF
        while (i != C.INDEX_UNSET && out.size < c.mediaItemCount) {
            val item = c.getMediaItemAt(i)
            out.add(QueueEntry(i, item.mediaId, item.mediaMetadata.title?.toString() ?: "", item.mediaMetadata.artist?.toString() ?: ""))
            i = timeline.getNextWindowIndex(i, repeat, c.shuffleModeEnabled)
        }
        return out
    }

    fun upcoming(count: Int): List<String> = controller?.let { upcomingKeys(it, count) } ?: emptyList()

    fun jumpTo(index: Int) = withController { it.seekTo(index, 0L); it.play() }
    fun removeAt(index: Int) = withController { it.removeMediaItem(index) }
    fun seekBy(deltaMs: Long) = withController {
        val d = it.duration
        val target = (it.currentPosition + deltaMs).coerceAtLeast(0L)
        it.seekTo(if (d > 0) target.coerceAtMost(d - 1000) else target)
    }

    /** Puts [track] right after the current one. */
    fun playNext(track: TrackRow) = withController {
        if (it.mediaItemCount == 0) {
            play(listOf(track))
        } else {
            val at = if (it.shuffleModeEnabled) it.mediaItemCount else it.currentMediaItemIndex + 1
            it.addMediaItem(at, track.toMediaItem())
        }
    }

    fun addToQueue(track: TrackRow) = withController {
        if (it.mediaItemCount == 0) play(listOf(track)) else it.addMediaItem(track.toMediaItem())
    }

    val position: Long get() = controller?.currentPosition ?: 0L
    val duration: Long get() = controller?.duration?.takeIf { it > 0 } ?: 0L

    /** Plays [tracks] in order, starting at [startIndex]. */
    fun play(tracks: List<TrackRow>, startIndex: Int = 0, shuffle: Boolean = false) = withController { c ->
        c.shuffleModeEnabled = false
        c.setMediaItems(tracks.map { it.toMediaItem() }, startIndex, 0L)
        c.shuffleModeEnabled = shuffle
        c.prepare()
        c.play()
    }

    /**
     * True shuffle: every track in [tracks] has the same chance to come first and the whole list is
     * played without repeats, no matter how old a post is.
     */
    fun shuffleAll(tracks: List<TrackRow>) {
        if (tracks.isEmpty()) return
        play(tracks.shuffled(), 0, shuffle = false)
    }

    fun playPause() = withController { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } }
    fun next() = withController { it.seekToNextMediaItem() }
    fun previous() = withController { it.seekToPrevious() }
    fun seekTo(ms: Long) = withController { it.seekTo(ms) }
    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    companion object {
        fun TrackRow.toMediaItem(): MediaItem = MediaItem.Builder()
            .setMediaId(key)
            .setUri(TelegramDataSource.uriFor(chatId, messageId))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(displayTitle)
                    .setArtist(displayArtist)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setExtras(Bundle().apply {
                        putLong("chatId", chatId)
                        putLong("messageId", messageId)
                    })
                    .build()
            )
            .build()
    }
}
