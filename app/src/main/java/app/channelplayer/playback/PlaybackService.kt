package app.channelplayer.playback

import android.app.PendingIntent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.channelplayer.container
import app.channelplayer.data.PositionEntity
import app.channelplayer.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.net.Uri
import java.io.File

/**
 * Plays in the background. Media3 shows the media notification with play/pause/skip, and handles
 * the lock screen, Bluetooth and headset buttons.
 */
@UnstableApi
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private var tracksSinceTrim = 0
    private var positionSaver: Job? = null

    /**
     * Remembers where playback stopped: for every video, and for audio longer than 10 minutes
     * (mixes, podcasts). Short songs always start from the beginning.
     */
    private fun saveVideoPosition(item: MediaItem?, positionMs: Long, durationMs: Long) {
        val extras = item?.mediaMetadata?.extras ?: return
        val chatId = extras.getLong("chatId")
        val messageId = extras.getLong("messageId")
        val known = durationMs != C.TIME_UNSET && durationMs > 0
        // Finishing starts it from the beginning next time.
        val pos = if (known && positionMs > durationMs - 15_000) 0L else positionMs
        val container = application.container
        if (extras.getBoolean("external")) {
            // A file opened from another app: remember where it stopped, by its key.
            container.scope.launch {
                if (pos < 5_000) container.db.positions().clear(item.mediaId)
                else container.db.positions().save(PositionEntity(item.mediaId, pos, System.currentTimeMillis()))
            }
        } else if (extras.getBoolean("isVideo")) {
            container.scope.launch { container.db.videos().savePosition(chatId, messageId, pos) }
        } else if (known && durationMs >= LONG_AUDIO_MS || durationMs == C.TIME_UNSET && pos == 0L) {
            container.scope.launch {
                if (pos == 0L) container.db.positions().clear(item.mediaId)
                else container.db.positions().save(PositionEntity(item.mediaId, pos, System.currentTimeMillis()))
            }
        }
    }

    private var statsJob: Job? = null
    private var statsKey: String? = null
    private var statsMs = 0L
    private var statsCounted = false

    /** Listening stats: every 10 s of playback adds to the item; 30 s in counts as one play. */
    private fun startStatsTicker(player: ExoPlayer) {
        val container = application.container
        statsJob = container.scope.launch(Dispatchers.Main) {
            while (true) {
                kotlinx.coroutines.delay(10_000)
                if (!player.isPlaying) continue
                val item = player.currentMediaItem ?: continue
                val extras = item.mediaMetadata.extras ?: continue
                if (extras.getBoolean("external")) continue
                if (item.mediaId != statsKey) { statsKey = item.mediaId; statsMs = 0; statsCounted = false }
                statsMs += 10_000
                val play = if (!statsCounted && statsMs >= 30_000) { statsCounted = true; 1 } else 0
                val md = item.mediaMetadata
                val id = item.mediaId
                val chatId = extras.getLong("chatId")
                val isVideo = extras.getBoolean("isVideo")
                launch(Dispatchers.IO) {
                    if (container.prefs.statsSince == 0L) container.prefs.statsSince = System.currentTimeMillis()
                    container.db.stats().add(id, chatId, md.title?.toString().orEmpty(), md.artist?.toString().orEmpty(), isVideo, 10_000, play)
                }
            }
        }
    }

    /** Continues a video or long track where the user stopped last time. */
    private fun resumeSavedPosition(player: ExoPlayer, item: MediaItem) {
        val extras = item.mediaMetadata.extras ?: return
        val chatId = extras.getLong("chatId")
        val messageId = extras.getLong("messageId")
        val container = application.container
        container.scope.launch {
            val saved = if (extras.getBoolean("isVideo") && !extras.getBoolean("external")) container.db.videos().position(chatId, messageId)
            else container.db.positions().get(item.mediaId)
            if (saved == null || saved < 5_000) return@launch
            withContext(Dispatchers.Main) {
                if (player.currentMediaItem?.mediaId == item.mediaId && player.currentPosition < 3_000) {
                    player.seekTo(saved)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val container = application.container
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(TelegramDataSource.Factory(container.telegram, this)))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        startStatsTicker(player)
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && stopAfterCurrent) {
                    stopAfterCurrent = false
                    applyPauseAtEnd(player)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) saveVideoPosition(player.currentMediaItem, player.currentPosition, player.duration)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                // The video that was playing before a skip or auto-advance keeps its position.
                if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex || oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId) {
                    val finished = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                    saveVideoPosition(oldPosition.mediaItem, if (finished) 0L else oldPosition.positionMs, C.TIME_UNSET)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // Keep the streaming cache under the size limit as tracks get played.
                if (++tracksSinceTrim >= 5) {
                    tracksSinceTrim = 0
                    container.scope.launch { container.telegram.trimCache() }
                }
                applyPauseAtEnd(player)
                if (mediaItem != null) {
                    attachTelegramCover(player, mediaItem)
                    preloadUpcoming(player)
                    if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                        reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                    ) {
                        resumeSavedPosition(player, mediaItem)
                    }
                }
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Save the position of a playing video every few seconds, so nothing is lost if the app is killed.
        positionSaver = container.scope.launch(Dispatchers.Main) {
            while (true) {
                delay(5_000)
                if (player.isPlaying) saveVideoPosition(player.currentMediaItem, player.currentPosition, player.duration)
            }
        }

        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(SessionCallback(player))
            .build()
    }

    /** Pause at the end of the current item when asked to, or after a video if auto-play is off. */
    private fun applyPauseAtEnd(player: ExoPlayer) {
        val isVideo = isVideoKey(player.currentMediaItem?.mediaId)
        player.pauseAtEndOfMediaItems = stopAfterCurrent || (isVideo && !application.container.prefs.autoplayNextVideo)
    }

    private var stopAfterCurrent = false

    // Headphone button: 1 press = play/pause, 2 = next (or +10 s in a video), 3 = previous (or -10 s).
    private var presses = 0
    private val pressHandler = Handler(Looper.getMainLooper())

    private inner class SessionCallback(private val player: ExoPlayer) : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(SessionCommand(CMD_STOP_AFTER_CURRENT, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == CMD_STOP_AFTER_CURRENT) {
                stopAfterCurrent = args.getBoolean("on", true)
                applyPauseAtEnd(player)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            @Suppress("DEPRECATION")
            val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
            if (event.keyCode != KeyEvent.KEYCODE_HEADSETHOOK && event.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return false
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
            presses++
            pressHandler.removeCallbacksAndMessages(null)
            pressHandler.postDelayed({
                val video = isVideoKey(player.currentMediaItem?.mediaId)
                when (presses) {
                    1 -> if (player.isPlaying) player.pause() else { if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() }
                    2 -> if (video) player.seekTo(player.currentPosition + 10_000) else player.seekToNextMediaItem()
                    else -> if (video) player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)) else player.seekToPrevious()
                }
                presses = 0
            }, 450)
            return true
        }
    }

    /**
     * Adds the post's cover from Telegram to the track, so the notification and lock screen show it.
     * A cover embedded in the audio file itself is picked up by the player automatically.
     */
    private fun attachTelegramCover(player: ExoPlayer, item: MediaItem) {
        val container = application.container
        // A cover the user chose in the app wins over the post's cover and the one inside the file.
        val custom = app.channelplayer.data.CustomCovers.bigPath(application, item.mediaId)
        if (custom != null) {
            if (item.mediaMetadata.artworkUri?.path == custom) return
            container.scope.launch {
                val bytes = withContext(Dispatchers.IO) { runCatching { File(custom).readBytes() }.getOrNull() } ?: return@launch
                withContext(Dispatchers.Main) {
                    val current = player.currentMediaItem ?: return@withContext
                    if (current.mediaId != item.mediaId) return@withContext
                    val md = current.mediaMetadata.buildUpon()
                        .setArtworkData(bytes, androidx.media3.common.MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        .setArtworkUri(Uri.fromFile(File(custom)))
                        .build()
                    player.replaceMediaItem(player.currentMediaItemIndex, current.buildUpon().setMediaMetadata(md).build())
                }
            }
            return
        }
        if (item.mediaMetadata.artworkUri != null) return
        val extras = item.mediaMetadata.extras ?: return
        val chatId = extras.getLong("chatId")
        val messageId = extras.getLong("messageId")
        container.scope.launch {
            val isVideo = extras.getBoolean("isVideo")
            val path = (if (isVideo) container.telegram.videoThumbPath(chatId, messageId) else container.telegram.coverPath(chatId, messageId))
                ?: return@launch
            withContext(Dispatchers.Main) {
                val index = player.currentMediaItemIndex
                val current = player.currentMediaItem ?: return@withContext
                if (current.mediaId != item.mediaId) return@withContext
                val updated = current.buildUpon()
                    .setMediaMetadata(
                        current.mediaMetadata.buildUpon().setArtworkUri(Uri.fromFile(File(path))).build()
                    )
                    .build()
                player.replaceMediaItem(index, updated)
            }
        }
    }

    /** Downloads the next few tracks in the background, as set in Settings. */
    private fun preloadUpcoming(player: ExoPlayer) {
        val container = application.container
        val count = container.prefs.preloadCount.value
        if (count <= 0) return
        container.preloader.preload(upcomingKeys(player, count))
    }

    companion object {
        const val CMD_STOP_AFTER_CURRENT = "stop_after_current"
        private const val LONG_AUDIO_MS = 10 * 60_000L
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        positionSaver?.cancel()
        statsJob?.cancel()
        session?.player?.let { saveVideoPosition(it.currentMediaItem, it.currentPosition, it.duration) }
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
