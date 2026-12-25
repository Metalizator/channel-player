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
import androidx.media3.session.SessionCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.channelplayer.data.TrackRow
import app.channelplayer.data.VideoRow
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
) {
    val isVideo: Boolean get() = isVideoKey(mediaId)
}

/** Media ids are "chatId:messageId" for tracks and "v:chatId:messageId" for videos. */
fun parseMediaKey(id: String): Pair<Long, Long> {
    val parts = id.removePrefix("v:").split(':')
    return parts[0].toLong() to parts[1].toLong()
}

fun isVideoKey(id: String?): Boolean = id?.startsWith("v:") == true

data class QueueEntry(val index: Int, val mediaId: String, val title: String, val artist: String)

/** The app's connection to [PlaybackService]. */
class PlayerConnection(context: Context) {
    private val appContext = context.applicationContext

    var controller: MediaController? = null
        private set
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

    /** Runs [block] with the controller as soon as it is connected. */
    fun whenConnected(block: (MediaController) -> Unit) = withController(block)

    /** Plays a video, resuming where the user stopped unless that was at the very end. */
    fun playVideo(video: VideoRow, audioOnly: Boolean = false) = playVideos(listOf(video), 0, audioOnly)

    /**
     * Plays [videos] as a queue starting at [index], so swiping in the player moves to the next or
     * previous one. Each video continues where it was stopped.
     */
    fun playVideos(videos: List<VideoRow>, index: Int, audioOnly: Boolean = false) = withController { c ->
        val video = videos[index]
        val durationMs = video.durationSec * 1000L
        val resumeAt = video.positionMs.takeIf { it > 5_000 && (durationMs == 0L || it < durationMs - 15_000) } ?: 0L
        setVideoEnabled(!audioOnly)
        c.shuffleModeEnabled = false
        c.setMediaItems(videos.map { it.toMediaItem() }, index, resumeAt)
        c.prepare()
        c.play()
    }

    /**
     * Plays a file another app opened or shared with this one (for example a song from Telegram's
     * "Open with" or "Share"). It gets a made-up key with chat 0, so nothing tries to find it in a channel.
     */
    fun playExternal(uri: android.net.Uri, title: String, isVideo: Boolean, stableKey: String = uri.toString()) = withController { c ->
        // The same file shared again gets the same key (name and size), so its position is remembered.
        val fakeId = -(kotlin.math.abs(stableKey.hashCode().toLong()) + 1)
        val item = MediaItem.Builder()
            .setMediaId((if (isVideo) "v:" else "") + "0:$fakeId")
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .apply { if (isVideo) setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO) }
                    .setExtras(Bundle().apply { putBoolean("external", true) })
                    .build()
            )
            .build()
        setVideoEnabled(isVideo)
        c.shuffleModeEnabled = false
        c.setMediaItems(listOf(item), 0, 0)
        c.prepare()
        c.play()
    }

    /** Turning video off while it plays in the background saves battery. */
    fun setVideoEnabled(enabled: Boolean) = withController { c ->
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
            .build()
    }

    fun pause() = withController { it.pause() }

    /** Takes everything from these channels out of the queue (hidden mode). */
    fun removeChats(chatIds: Set<Long>) = withController { c ->
        if (chatIds.isEmpty()) return@withController
        for (i in c.mediaItemCount - 1 downTo 0) {
            val chat = c.getMediaItemAt(i).mediaMetadata.extras?.getLong("chatId") ?: continue
            if (chat in chatIds) c.removeMediaItem(i)
        }
        if (c.mediaItemCount == 0) c.stop()
    }

    fun addVideosToQueue(videos: List<VideoRow>) = withController { c -> c.addMediaItems(videos.map { it.toMediaItem() }) }

    /** Stops playback and empties the queue, which also removes the notification. */
    fun close() = withController { it.stop(); it.clearMediaItems() }

    /** Shows the song's cover chosen in the app (or no cover) in the notification and Now Playing. */
    fun refreshArtwork() = withController { c ->
        val item = c.currentMediaItem ?: return@withController
        val big = app.channelplayer.data.CustomCovers.bigPath(appContext, item.mediaId)
        val md = item.mediaMetadata.buildUpon()
        if (big != null) {
            val f = java.io.File(big)
            md.setArtworkData(f.readBytes(), MediaMetadata.PICTURE_TYPE_FRONT_COVER).setArtworkUri(android.net.Uri.fromFile(f))
        } else {
            md.setArtworkData(null, null).setArtworkUri(null)
        }
        c.replaceMediaItem(c.currentMediaItemIndex, item.buildUpon().setMediaMetadata(md.build()).build())
    }

    /** Pause when the current item ends instead of moving on (or cancel that). */
    fun stopAfterCurrent(on: Boolean) = withController {
        it.sendCustomCommand(
            SessionCommand(PlaybackService.CMD_STOP_AFTER_CURRENT, Bundle.EMPTY),
            Bundle().apply { putBoolean("on", on) },
        )
    }

    fun setSpeed(speed: Float) = withController { it.setPlaybackSpeed(speed) }
    val speed: Float get() = controller?.playbackParameters?.speed ?: 1f

    // Sleep timer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sleepJob: Job? = null
    private val _sleep = MutableStateFlow<String?>(null)
    /** A short description of the active sleep timer, or null when it's off. */
    val sleep: StateFlow<String?> = _sleep

    /** [minutes] > 0 pauses after that long, 0 pauses at the end of the current item, null turns it off. */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        sleepJob = null
        stopAfterCurrent(false)
        when {
            minutes == null -> _sleep.value = null
            minutes == 0 -> {
                stopAfterCurrent(true)
                _sleep.value = "End of this one"
                sleepJob = scope.launch {
                    // Clear the label once playback has stopped at the end.
                    while (true) {
                        delay(1000)
                        val c = controller ?: continue
                        if (!c.playWhenReady) break
                    }
                    _sleep.value = null
                }
            }
            else -> {
                val end = System.currentTimeMillis() + minutes * 60_000L
                sleepJob = scope.launch {
                    while (true) {
                        val left = end - System.currentTimeMillis()
                        if (left <= 0) break
                        _sleep.value = "${(left + 59_999) / 60_000} min left"
                        delay(minOf(left, 15_000L))
                    }
                    controller?.pause()
                    _sleep.value = null
                }
            }
        }
    }

    /** True while the video should show in the small window inside the app. */
    /** Set by "Show in list" in the video player; the Videos list scrolls to this item. */
    val showInList = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val miniVideo = MutableStateFlow(false)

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
        fun VideoRow.toMediaItem(): MediaItem = MediaItem.Builder()
            .setMediaId("v:$key")
            .setUri(TelegramDataSource.uriFor(chatId, messageId))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(displayTitle)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
                    .setExtras(Bundle().apply {
                        putLong("chatId", chatId)
                        putLong("messageId", messageId)
                        putBoolean("isVideo", true)
                        putString("fileName", fileName)
                    })
                    .build()
            )
            .build()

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
