package app.channelplayer.playback

import android.app.PendingIntent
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
import app.channelplayer.ui.MainActivity
import kotlinx.coroutines.Dispatchers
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

    override fun onCreate() {
        super.onCreate()
        val container = application.container
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(TelegramDataSource.Factory(container.telegram)))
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

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // Keep the streaming cache under the size limit as tracks get played.
                if (++tracksSinceTrim >= 5) {
                    tracksSinceTrim = 0
                    container.scope.launch { container.telegram.trimCache() }
                }
                if (mediaItem != null) {
                    attachTelegramCover(player, mediaItem)
                    preloadUpcoming(player)
                }
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .build()
    }

    /**
     * Adds the post's cover from Telegram to the track, so the notification and lock screen show it.
     * A cover embedded in the audio file itself is picked up by the player automatically.
     */
    private fun attachTelegramCover(player: ExoPlayer, item: MediaItem) {
        if (item.mediaMetadata.artworkUri != null) return
        val container = application.container
        val extras = item.mediaMetadata.extras ?: return
        val chatId = extras.getLong("chatId")
        val messageId = extras.getLong("messageId")
        container.scope.launch {
            val path = container.telegram.coverPath(chatId, messageId) ?: return@launch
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

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
