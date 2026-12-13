package app.channelplayer.ui

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.channelplayer.container
import app.channelplayer.playback.isVideoKey

/**
 * Full-screen video player. The video itself plays in the background service, so rotating the
 * phone, leaving the app or coming back never restarts it or moves its position.
 *
 * The screen follows the phone's sensor in all four directions, even with rotation lock on.
 * Pinch out to fill the screen, pinch in to fit; double-tap a side to jump 10 seconds.
 *
 * Leaving the app (Home, switching apps) does what is set in Settings:
 * picture-in-picture (default), keep playing the sound only, or pause.
 */
@UnstableApi
class VideoActivity : ComponentActivity() {

    private lateinit var playerView: PlayerView
    private var controller: MediaController? = null
    private var aspect = Rational(16, 9)

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                aspect = Rational(videoSize.width, videoSize.height).coerceForPip()
                updatePipParams()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePipParams()
            if (isPlaying) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            // Another (non-video) item started from elsewhere: nothing to show here.
            if (!isVideoKey(mediaItem?.mediaId)) finish()
        }
    }

    private val prefs get() = application.container.prefs
    private val connection get() = application.container.player

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        playerView = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShowNextButton(false)
            setShowPreviousButton(false)
            setShowFastForwardButton(true)
            setShowRewindButton(true)
            controllerShowTimeoutMs = 3000
            keepScreenOn = true
        }
        setContentView(playerView)
        installGestures()

        connection.whenConnected { c ->
            controller = c
            connection.setVideoEnabled(true)
            playerView.player = c
            c.addListener(listener)
            if (c.videoSize.width > 0) listener.onVideoSizeChanged(c.videoSize)
            listener.onIsPlayingChanged(c.isPlaying)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Closing the video pauses it; its position is saved so it resumes next time.
                connection.pause()
                finish()
            }
        })
    }

    /** Double-tap the left or right side to jump 10 seconds; single tap shows or hides the controls. */
    private fun installGestures() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (playerView.isControllerFullyVisible) playerView.hideController() else playerView.showController()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val forward = e.x > playerView.width / 2f
                connection.seekBy(if (forward) 10_000 else -10_000)
                Toast.makeText(this@VideoActivity, if (forward) "+10 s" else "−10 s", Toast.LENGTH_SHORT).show()
                return true
            }
        })
        // Pinch out to fill the whole screen (cropping the edges), pinch in to see the whole picture.
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var total = 1f
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                total = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                total *= detector.scaleFactor
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                val fill = when {
                    total > 1.1f -> true
                    total < 0.9f -> false
                    else -> return
                }
                val mode = if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                if (playerView.resizeMode != mode) {
                    playerView.resizeMode = mode
                    Toast.makeText(this@VideoActivity, if (fill) "Fill screen" else "Fit to screen", Toast.LENGTH_SHORT).show()
                }
            }
        })
        playerView.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress && event.pointerCount == 1) detector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }

    private fun Rational.coerceForPip(): Rational {
        // Android only allows picture-in-picture ratios between 1:2.39 and 2.39:1.
        val r = toFloat()
        return when {
            r > 2.39f -> Rational(239, 100)
            r < 1 / 2.39f -> Rational(100, 239)
            else -> this
        }
    }

    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(aspect)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(prefs.videoLeaveMode == "pip" && controller?.isPlaying == true)
            b.setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    private fun updatePipParams() {
        try {
            setPictureInPictureParams(pipParams())
        } catch (_: IllegalStateException) {
            // Picture-in-picture is turned off for this app in system settings.
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && prefs.videoLeaveMode == "pip" && controller?.isPlaying == true) {
            try {
                enterPictureInPictureMode(pipParams())
            } catch (_: IllegalStateException) {
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        playerView.useController = !isInPictureInPictureMode
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            // The small window was closed: stop, keeping the position.
            connection.pause()
            finish()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isInPictureInPictureMode || isFinishing || isChangingConfigurations) return
        when (prefs.videoLeaveMode) {
            "pause" -> connection.pause()
            // "audio", or "pip" when the system didn't allow it: keep playing the sound only.
            else -> connection.setVideoEnabled(false)
        }
    }

    override fun onStart() {
        super.onStart()
        if (controller != null) connection.setVideoEnabled(true)
    }

    override fun onDestroy() {
        controller?.removeListener(listener)
        playerView.player = null
        super.onDestroy()
    }
}
