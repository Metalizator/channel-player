package app.channelplayer.ui

import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ScaleGestureDetector
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.SeekBar
import androidx.media3.common.C
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.channelplayer.container
import app.channelplayer.playback.isVideoKey
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Full-screen video player. The video itself plays in the background service, so rotating the
 * phone, leaving the app or coming back never restarts it or moves its position.
 *
 * Gestures:
 * - Tap: show or hide the controls (they never hide on their own). Tap the left / right edge: previous / next video.
 * - Double-tap the middle: play / pause. Double-tap the left / right side: -10 s / +10 s.
 * - Quick swipe left / right anywhere: next / previous video.
 * - After any jump, a "Back to …" button returns to where you were.
 * - Drag sideways (or hold and drag): move through the video. Tap the left/right edge: previous/next video. Hold near the right edge: 2x speed while held.
 * - Drag up/down on the left half: brightness; on the right half: volume.
 * - Swipe down starting near the top: shrink into the small player inside the app.
 * - Pinch out / in: fill the screen / fit the picture.
 *
 * Top bar: minimize, title, download, and ⋮ with lock, speed, sleep timer, A-B loop, rotation, frame step, screenshot.
 * Audio track and subtitle choices are in the controls' settings and CC buttons.
 *
 * Leaving the app does what is set in Settings: picture-in-picture (default), sound only, or pause.
 */
@UnstableApi
class VideoActivity : ComponentActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var rootLayout: FrameLayout
    private var cubeRunning = false
    private var vrView: VrView? = null
    private var vrMode = VrMode.Flat
    private val vrPrefs by lazy { getSharedPreferences("vr_modes", Context.MODE_PRIVATE) }
    private lateinit var hud: TextView
    private lateinit var panel: View
    private lateinit var titleView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var timeView: TextView
    private lateinit var playButton: TextView
    private var seeking = false
    private val autoHide = Runnable { hideControls() }
    private val controlsVisible get() = panel.visibility == View.VISIBLE
    private lateinit var unlockButton: TextView
    private lateinit var countdown: TextView
    private lateinit var topBar: View
    private lateinit var backButton: TextView
    private val hideBack = Runnable { backButton.visibility = View.GONE }
    /** Where the video was before the last jump (item index, position), for "Back to where I was". */
    private var lastSpot: Pair<Int, Long>? = null
    private val hideHud = Runnable { hud.visibility = View.GONE }
    private val handler = Handler(Looper.getMainLooper())

    private var controller: MediaController? = null
    private var aspect = Rational(16, 9)

    // Gesture state
    private enum class Drag { None, Brightness, Volume, Ignored }
    private var drag = Drag.None
    private var scrubbing = false
    private var boosting = false
    private var speedBeforeBoost = 1f
    private var scrubStartX = 0f
    private var scrubStartPos = 0L
    private var scrubTarget = 0L
    private var volumeAcc = 0f
    private var swipeX = 0f
    private var swipeY = 0f
    private var swipeTime = 0L
    private var multiTouch = false

    // Lock, loop and rotation
    private var locked = false
    private var loopA = -1L
    private var loopB = -1L
    private var rotation = 0 // 0 auto, 1 landscape, 2 portrait

    // Auto-play countdown
    private var countdownCancelled = false

    private val prefs get() = application.container.prefs
    private val connection get() = application.container.player
    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                aspect = Rational(videoSize.width, videoSize.height).coerceForPip()
                updatePipParams()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePipParams()
            // Controls stay as they are until you tap the video; pausing brings them up.
            if (!isPlaying) showControls()
            if (::playButton.isInitialized) playButton.text = if (isPlaying) "\u23F8" else "\u25B6"
            refreshTitle()
            if (isPlaying) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = autoVr()

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Another (non-video) item started from elsewhere: nothing to show here.
            if (!isVideoKey(mediaItem?.mediaId)) finish()
            autoVr()
            loopA = -1; loopB = -1
            countdownCancelled = false
            countdown.visibility = View.GONE
        }
    }

    /** Runs a few times a second: A-B loop and the auto-play countdown. */
    private val ticker = object : Runnable {
        override fun run() {
            controller?.let { c ->
                if (loopA >= 0 && loopB > loopA && c.currentPosition >= loopB) c.seekTo(loopA)
                updateCountdown(c)
                updateProgress()
            }
            handler.postDelayed(this, 200)
        }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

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
            // All controls live in our own panel at the bottom (see buildPanel).
            useController = false
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            keepScreenOn = true
        }
        hud = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 24f
            setShadowLayer(8f, 0f, 0f, Color.BLACK)
            setBackgroundColor(0x99000000.toInt())
            setPadding(dp(18), dp(10), dp(18), dp(10))
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        unlockButton = pill("\uD83D\uDD13  Tap to unlock") { setLocked(false) }.apply { visibility = View.GONE }
        countdown = pill("") {
            countdownCancelled = true
            connection.stopAfterCurrent(true)
            it.visibility = View.GONE
            flash("Won't play the next video")
        }.apply { visibility = View.GONE }
        panel = buildPanel()
        topBar = buildTopBar()
        backButton = pill("") { restoreSpot() }.apply { visibility = View.GONE }

        val root = FrameLayout(this).apply {
            rootLayout = this
            addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(hud, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
            addView(backButton, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(16), 0, 0, dp(150)) })
            addView(unlockButton, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(24) })
            addView(countdown, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(16), dp(96)) })
        }
        setContentView(root)
        installGestures()

        connection.miniVideo.value = false
        connection.whenConnected { c ->
            controller = c
            connection.setVideoEnabled(true)
            playerView.player = c
            c.addListener(listener)
            if (c.videoSize.width > 0) listener.onVideoSizeChanged(c.videoSize)
            listener.onIsPlayingChanged(c.isPlaying)
            autoVr()
        }
        handler.post(ticker)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (locked) { flash("Locked. Tap the screen, then the unlock button"); return }
                // Closing the video pauses it; its position is saved so it resumes next time.
                connection.pause()
                finish()
            }
        })
    }

    // ---------- Top bar ----------

    private fun pill(text: String, onClick: (TextView) -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 15f
        setBackgroundColor(0xAA000000.toInt())
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnClickListener { onClick(this) }
    }


    private fun button(label: String, sizeSp: Float = 15f, onClick: (TextView) -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = sizeSp
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { onClick(this) }
    }

    /**
     * The single control panel at the bottom: title, seek bar, playback buttons, and a row of tools
     * you can scroll sideways. Tap the video to show or hide it.
     */
    private fun buildPanel(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xB0000000.toInt())
            setPadding(dp(8), dp(6), dp(8), dp(10))
            visibility = View.GONE
            isClickable = true // taps on the panel don't fall through to the video
        }
        val seekRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        seekBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val d = controller?.duration?.takeIf { it > 0 } ?: return
                        timeView.text = "${formatDuration(d * progress / 1000)} / ${formatDuration(d)}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar) { seeking = true; handler.removeCallbacks(autoHide); rememberSpot() }
                override fun onStopTrackingTouch(sb: SeekBar) {
                    seeking = false
                    val d = controller?.duration?.takeIf { it > 0 } ?: return
                    controller?.seekTo(d * sb.progress / 1000)
                    offerBack()
                    showControls()
                }
            })
        }
        timeView = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; setPadding(dp(4), 0, dp(8), 0) }
        seekRow.addView(seekBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        seekRow.addView(timeView)
        column.addView(seekRow)

        val main = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        main.addView(button("\u23EE", 22f) { goTo(next = false) })
        main.addView(button("\u21BA 10", 18f) { jump(-10_000) })
        playButton = button("\u25B6", 30f) { connection.playPause() }
        main.addView(playButton)
        main.addView(button("10 \u21BB", 18f) { jump(10_000) })
        main.addView(button("\u23ED", 22f) { goTo(next = true) })
        column.addView(main)

        return column
    }

    private var speedLabel = "1.0\u00D7"
    private var sleepLabel = "Off"
    private var loopLabel = "Off"
    private var rotateLabel = "Auto"

    /**
     * The top bar: minimize, the title, a download button, and ⋮ with every other tool.
     * It shows and hides together with the bottom controls.
     */
    private fun buildTopBar(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xB0000000.toInt())
            setPadding(dp(4), dp(18), dp(4), dp(4))
            visibility = View.GONE
            isClickable = true
        }
        row.addView(button("\u2304", 22f) { minimize() })
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
        }
        row.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(button("\u2B07", 20f) { v ->
            android.widget.PopupMenu(this, v).apply {
                menu.add("Save to Gallery").setOnMenuItemClickListener { saveCurrent(app.channelplayer.data.SaveTarget.Gallery); true }
                menu.add("Save to Downloads").setOnMenuItemClickListener { saveCurrent(app.channelplayer.data.SaveTarget.Downloads); true }
                show()
            }
        })
        row.addView(button("\u22EE", 22f) { v -> showToolsMenu(v) })
        lifecycleScope.launch { connection.sleep.collect { sleepLabel = it ?: "Off" } }
        return row
    }

    private fun showToolsMenu(anchor: View) {
        android.widget.PopupMenu(this, anchor).apply {
            fun item(title: String, action: () -> Unit) = menu.add(title).setOnMenuItemClickListener { action(); true }
            item("View as: ${vrMode.label}") { chooseVr() }
            if (vrMode != VrMode.Flat) item("Look around by moving the phone: ${if (vrPrefs.getBoolean("motion", true)) "On" else "Off"}") {
                val on = !vrPrefs.getBoolean("motion", true)
                vrPrefs.edit().putBoolean("motion", on).apply()
                vrView?.setMotion(on)
            }
            item("Show in list") { connection.showInList.value = connection.state.value.mediaId; minimize() }
            item("Lock screen") { setLocked(true) }
            item("Speed: $speedLabel") { chooseSpeed() }
            item("Sleep timer: $sleepLabel") { chooseSleep() }
            item("Loop: $loopLabel") { cycleLoop() }
            item("Rotation: $rotateLabel") { cycleRotation() }
            item("Fit / Fill") { toggleFill() }
            item("Subtitles") { chooseTrack(C.TRACK_TYPE_TEXT, "Subtitles") }
            item("Audio track") { chooseTrack(C.TRACK_TYPE_AUDIO, "Audio track") }
            item("Back 1 frame") { stepFrame(-1) }
            item("Forward 1 frame") { stepFrame(1) }
            item("Screenshot") { screenshot() }
            show()
        }
    }

    // ---------- 360° and 180° ----------

    /** The saved choice for this video, else a guess from markers in the file and its name. */
    private fun autoVr() {
        val c = controller ?: return
        val id = c.currentMediaItem?.mediaId ?: return
        val saved = vrPrefs.getString(id, null)?.let { n -> VrMode.entries.firstOrNull { it.name == n } }
        val mode = saved ?: run {
            val fmt = c.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.takeIf { it.length > 0 }?.getTrackFormat(0)
            val name = (c.mediaMetadata.extras?.getString("fileName").orEmpty() + " " + c.mediaMetadata.title)
            VrMode.guess(name, fmt?.width ?: 0, fmt?.height ?: 0, fmt?.stereoMode ?: -1, fmt?.projectionData != null)
        }
        if (mode != vrMode) applyVr(mode)
    }

    private fun chooseVr() {
        val modes = VrMode.entries
        android.app.AlertDialog.Builder(this)
            .setTitle("View as")
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), modes.indexOf(vrMode)) { d, i ->
                val id = controller?.currentMediaItem?.mediaId
                if (id != null) vrPrefs.edit().putString(id, modes[i].name).apply()
                applyVr(modes[i])
                d.dismiss()
            }
            .show()
    }

    private fun applyVr(mode: VrMode) {
        val c = controller ?: return
        vrMode = mode
        val existing = vrView
        if (mode == VrMode.Flat) {
            if (existing != null) {
                existing.releaseSurface()
                rootLayout.removeView(existing)
                vrView = null
                playerView.player = c
            }
            return
        }
        if (existing != null) { existing.mode = mode; return }
        playerView.player = null
        val v = VrView(this, onSurface = { s -> if (s != null) c.setVideoSurface(s) else c.clearVideoSurface() }, onTap = {
            if (controlsVisible) hideControls() else showControls()
        })
        v.mode = mode
        v.setMotion(vrPrefs.getBoolean("motion", true))
        rootLayout.addView(v, 1, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        v.onResume()
        vrView = v
        flash(mode.label + "\nDrag to look around")
    }

    // ---------- Back to where I was ----------

    private fun rememberSpot() {
        val c = controller ?: return
        lastSpot = c.currentMediaItemIndex to c.currentPosition
    }

    /** After a jump, offers a button that returns to the spot before it. */
    private fun offerBack() {
        val (index, pos) = lastSpot ?: return
        val c = controller ?: return
        val sameItem = index == c.currentMediaItemIndex
        backButton.text = if (sameItem) "\u21A9 Back to ${formatDuration(pos)}" else "\u21A9 Back to the previous video"
        backButton.visibility = View.VISIBLE
        handler.removeCallbacks(hideBack)
        handler.postDelayed(hideBack, 8_000)
    }

    private fun restoreSpot() {
        val (index, pos) = lastSpot ?: return
        val c = controller ?: return
        rememberSpot()
        if (index == c.currentMediaItemIndex) c.seekTo(pos)
        else if (index in 0 until c.mediaItemCount) c.seekTo(index, pos)
        flash(formatDuration(pos))
        offerBack()
    }

    private fun jump(byMs: Long) {
        rememberSpot()
        connection.seekBy(byMs)
        offerBack()
    }

    private fun goTo(next: Boolean) {
        val c = controller ?: return
        if (cubeRunning) return
        rememberSpot()
        if (next && !c.hasNextMediaItem()) { flash("Last video"); return }
        if (!next && !c.hasPreviousMediaItem()) { c.seekTo(0); flash("From the start"); offerBack(); return }
        cubeTurn(next) {
            if (next) c.seekToNextMediaItem() else c.seekToPreviousMediaItem()
            offerBack()
        }
    }

    /**
     * A 3D cube turn between videos: the current frame turns away on one face while the next video's
     * preview turns in on the other, then the real video shows. The video itself can't be turned
     * (it draws on its own surface), so pictures stand in for it during the turn.
     */
    private fun cubeTurn(next: Boolean, switch: () -> Unit) {
        val c = controller ?: return switch()
        cubeRunning = true
        val w = rootLayout.width.toFloat().coerceAtLeast(1f)
        val h = rootLayout.height.toFloat()
        val outFace = android.widget.ImageView(this).apply { setBackgroundColor(Color.BLACK); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }
        val inFace = android.widget.ImageView(this).apply { setBackgroundColor(Color.BLACK); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }
        val lp = { FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) }
        val dist = 12_000 * resources.displayMetrics.density
        for (f in listOf(outFace, inFace)) { f.cameraDistance = dist; f.pivotY = h / 2 }
        val sign = if (next) 1f else -1f
        // The next video's preview picture for the incoming face.
        val target = c.currentMediaItemIndex + if (next) 1 else -1
        val extras = runCatching { c.getMediaItemAt(target).mediaMetadata.extras }.getOrNull()
        val start = {
            rootLayout.addView(inFace, 1, lp())
            rootLayout.addView(outFace, 2, lp())
            inFace.translationX = sign * w; inFace.rotationY = sign * 90f; inFace.pivotX = if (next) 0f else w
            outFace.pivotX = if (next) w else 0f
            val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).setDuration(380)
            anim.interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            anim.addUpdateListener { a ->
                val t = a.animatedValue as Float
                outFace.translationX = -sign * w * t; outFace.rotationY = -sign * 90f * t
                inFace.translationX = sign * w * (1 - t); inFace.rotationY = sign * 90f * (1 - t)
            }
            anim.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    rootLayout.removeView(outFace)
                    // Keep the preview until the new video has had a moment to show its first frame.
                    inFace.animate().alpha(0f).setStartDelay(350).setDuration(200).withEndAction {
                        rootLayout.removeView(inFace); cubeRunning = false
                    }.start()
                }
            })
            switch()
            anim.start()
        }
        lifecycleScope.launch {
            val thumb = extras?.let { e ->
                kotlinx.coroutines.withTimeoutOrNull(400) {
                    application.container.telegram.videoThumbPath(e.getLong("chatId"), e.getLong("messageId"))
                }
            }?.let { p -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { android.graphics.BitmapFactory.decodeFile(p) } }
            inFace.setImageBitmap(thumb)
            val surface = playerView.videoSurfaceView as? SurfaceView
            val size = c.videoSize
            if (surface == null || size.width <= 0 || size.height <= 0) { start(); return@launch }
            val frame = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(surface, frame, { result ->
                    if (result == PixelCopy.SUCCESS) outFace.setImageBitmap(frame)
                    start()
                }, handler)
            } catch (_: Exception) {
                start()
            }
        }
    }

    private fun showControls(autoHide: Boolean = true) {
        if (locked || isInPictureInPictureMode) return
        panel.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
        refreshTitle()
        updateProgress()
        handler.removeCallbacks(this.autoHide)
    }

    private fun hideControls() {
        handler.removeCallbacks(autoHide)
        if (!seeking) { panel.visibility = View.GONE; topBar.visibility = View.GONE }
    }

    private fun refreshTitle() {
        if (::titleView.isInitialized) titleView.text = controller?.mediaMetadata?.title ?: ""
    }

    private fun updateProgress() {
        val c = controller ?: return
        if (seeking || !controlsVisible) return
        val d = c.duration
        if (d > 0) {
            seekBar.progress = (c.currentPosition * 1000 / d).toInt()
            seekBar.secondaryProgress = (c.bufferedPosition * 1000 / d).toInt()
            timeView.text = "${formatDuration(c.currentPosition)} / ${formatDuration(d)}"
        }
        playButton.text = if (c.isPlaying) "\u23F8" else "\u25B6"
    }

    private fun toggleFill() {
        val fill = playerView.resizeMode != AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        playerView.resizeMode = if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        flash(if (fill) "Fill screen" else "Fit to screen")
    }

    private fun chooseTrack(type: Int, title: String) {
        val c = controller ?: return
        val available = c.currentTracks.groups.any { it.type == type }
        if (!available) { flash(if (type == C.TRACK_TYPE_TEXT) "This video has no subtitles" else "Only one audio track"); return }
        androidx.media3.ui.TrackSelectionDialogBuilder(this, title, c, type)
            .setAllowAdaptiveSelections(false)
            .build()
            .show()
    }

    private fun setLocked(on: Boolean) {
        locked = on
        if (on) {
            hideControls()
            flash("Screen locked")
        } else {
            unlockButton.visibility = View.GONE
            showControls()
            flash("Unlocked")
        }
    }

    private val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

    private fun chooseSpeed() {
        val labels = speeds.map { "${it}\u00D7" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Playback speed")
            .setItems(labels) { _, i -> setSpeed(speeds[i]) }
            .show()
    }

    private fun setSpeed(speed: Float) {
        connection.setSpeed(speed)
        speedLabel = "${speed}\u00D7"
    }

    private fun chooseSleep() {
        val options = arrayOf("Off", "At the end of this video", "15 minutes", "30 minutes", "45 minutes", "1 hour", "1.5 hours")
        val minutes = arrayOf<Int?>(null, 0, 15, 30, 45, 60, 90)
        AlertDialog.Builder(this)
            .setTitle("Sleep timer")
            .setItems(options) { _, i ->
                connection.setSleepTimer(minutes[i])
                flash(if (minutes[i] == null) "Sleep timer off" else "Sleep: ${options[i].lowercase()}")
            }
            .show()
    }

    /** First tap marks A, second marks B (loops A to B), third loops the whole video, fourth turns looping off. */
    private fun cycleLoop() {
        val c = controller ?: return
        when {
            loopA < 0 && c.repeatMode != Player.REPEAT_MODE_ONE -> {
                loopA = c.currentPosition
                loopLabel = "A\u2026"
                flash("Loop start: ${formatDuration(loopA)}\nTap Loop again at the end point")
            }
            loopA >= 0 && loopB < 0 -> {
                if (c.currentPosition <= loopA + 500) { flash("Pick an end point after the start"); return }
                loopB = c.currentPosition
                loopLabel = "A\u2013B"
                flash("Looping ${formatDuration(loopA)} \u2013 ${formatDuration(loopB)}")
                c.seekTo(loopA)
            }
            loopB >= 0 -> {
                loopA = -1; loopB = -1
                c.repeatMode = Player.REPEAT_MODE_ONE
                loopLabel = "Whole video"
                flash("Looping the whole video")
            }
            else -> {
                c.repeatMode = Player.REPEAT_MODE_OFF
                loopLabel = "Off"
                flash("Loop off")
            }
        }
    }

    private fun cycleRotation() {
        rotation = (rotation + 1) % 3
        requestedOrientation = when (rotation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        val label = arrayOf("Auto", "Landscape", "Portrait")[rotation]
        rotateLabel = label
        flash("Rotation: $label")
    }

    private fun stepFrame(direction: Int) {
        val c = controller ?: return
        c.pause()
        c.seekTo((c.currentPosition + direction * 33L).coerceAtLeast(0))
    }

    private fun screenshot() {
        val surface = playerView.videoSurfaceView as? SurfaceView
        val size = controller?.videoSize
        if (surface == null || size == null || size.width <= 0) { flash("Nothing to capture yet"); return }
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(surface, bitmap, { result ->
            if (result != PixelCopy.SUCCESS) { flash("Couldn't capture this frame"); return@request }
            val title = controller?.mediaMetadata?.title?.toString() ?: "Video"
            val name = "$title ${formatDuration(controller?.currentPosition ?: 0).replace(':', '.')}"
            lifecycleScope.launch {
                try {
                    val folder = application.container.saver.saveImage(bitmap, name)
                    flash("Screenshot saved to $folder", 1500)
                } catch (e: Exception) {
                    flash("Couldn't save: ${e.message}", 1500)
                }
            }
        }, handler)
    }

    /** Saves the video that's playing to the Gallery or Downloads. It keeps playing meanwhile. */
    private fun saveCurrent(target: app.channelplayer.data.SaveTarget) {
        val item = controller?.currentMediaItem ?: return
        val (chatId, messageId) = app.channelplayer.playback.parseMediaKey(item.mediaId)
        val title = item.mediaMetadata.title?.toString() ?: "Video"
        flash("Saving to ${target.label}\u2026", 1500)
        lifecycleScope.launch {
            try {
                val folder = application.container.saver.save(chatId, messageId, target, title)
                flash("Saved to $folder", 2000)
            } catch (e: Exception) {
                flash("Couldn't save: ${e.message}", 2000)
            }
        }
    }

    private fun minimize() {
        connection.miniVideo.value = true
        finish()
    }

    // ---------- Auto-play countdown ----------

    private fun updateCountdown(c: MediaController) {
        val remaining = c.duration - c.currentPosition
        val show = prefs.autoplayNextVideo && !countdownCancelled && c.isPlaying && c.hasNextMediaItem() &&
            c.repeatMode == Player.REPEAT_MODE_OFF && loopB < 0 && c.duration > 15_000 && remaining in 1..5_000
        if (show) {
            val next = c.getMediaItemAt(c.nextMediaItemIndex).mediaMetadata.title ?: "next video"
            countdown.text = "Next in ${(remaining + 999) / 1000} s: $next   \u2715 Cancel"
            countdown.visibility = View.VISIBLE
        } else if (countdown.visibility == View.VISIBLE && !countdownCancelled) {
            countdown.visibility = View.GONE
        }
    }

    // ---------- Gestures ----------

    private fun flash(text: String, durationMs: Long = 800) {
        hud.removeCallbacks(hideHud)
        hud.text = text
        hud.visibility = View.VISIBLE
        if (durationMs > 0) hud.postDelayed(hideHud, durationMs)
    }

    private fun installGestures() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                drag = Drag.None
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) {
                    unlockButton.visibility = View.VISIBLE
                    handler.postDelayed({ unlockButton.visibility = View.GONE }, 3000)
                } else when {
                    // A single tap on the very left or right edge: previous / next video.
                    e.x < playerView.width * EDGE -> goTo(next = false)
                    e.x > playerView.width * (1 - EDGE) -> goTo(next = true)
                    controlsVisible -> hideControls()
                    else -> showControls()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val third = playerView.width / 3f
                when {
                    // Double-tap the middle: play / pause. The sides jump 10 s.
                    e.x in third..(2 * third) -> {
                        val playing = controller?.isPlaying == true
                        connection.playPause()
                        flash(if (playing) "\u23F8" else "\u25B6")
                    }
                    e.x > 2 * third -> { jump(10_000); flash("+10 s") }
                    else -> { jump(-10_000); flash("\u221210 s") }
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (locked || drag != Drag.None) return
                val c = controller ?: return
                playerView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                hideControls()
                if (e.x > playerView.width * 0.8f) {
                    // Hold near the right edge: play at 2x while the finger stays down.
                    boosting = true
                    speedBeforeBoost = c.playbackParameters.speed
                    c.setPlaybackSpeed(2f)
                    flash("2\u00D7 \u25B6\u25B6", 0)
                } else {
                    startScrub(e.x)
                    flash(formatDuration(scrubStartPos) + "\nDrag left or right", 0)
                }
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (locked || e1 == null) return false
                if (drag == Drag.None) {
                    val dx = abs(e2.x - e1.x)
                    val dy = abs(e2.y - e1.y)
                    if (dx < 12 && dy < 12) return false
                    drag = when {
                        dy > dx * 1.5f && e1.y > playerView.height * 0.2f ->
                            if (e1.x < playerView.width / 2f) Drag.Brightness else Drag.Volume
                        dx > dy * 1.2f -> Drag.Ignored.also { startScrub(e1.x) }
                        else -> Drag.Ignored
                    }
                    volumeAcc = 0f
                    if (scrubbing) { updateScrub(e2.x); return true }
                }
                when (drag) {
                    Drag.Brightness -> changeBrightness(distanceY / playerView.height)
                    Drag.Volume -> changeVolume(distanceY / playerView.height)
                    else -> Unit
                }
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (locked || scrubbing || e1 == null) return false
                if (drag == Drag.Brightness || drag == Drag.Volume) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                // Swipe down from the top part of the screen: shrink into the in-app mini player.
                if (dy > playerView.height * 0.25f && dy > abs(dx) * 1.5f && e1.y < playerView.height * 0.2f && velocityY > 800f) {
                    minimize()
                    return true
                }
                // Sideways swipes are handled on finger-up (see the touch listener), from anywhere on the video.
                return false
            }
        })

        // Pinch out to fill the whole screen (cropping the edges), pinch in to see the whole picture.
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var total = 1f
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                total = 1f
                return !locked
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
                    flash(if (fill) "Fill screen" else "Fit to screen")
                }
            }
        })

        playerView.setOnTouchListener { v, event ->
            if (scrubbing || boosting) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> if (scrubbing) updateScrub(event.x)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (scrubbing) {
                            scrubbing = false
                            controller?.seekTo(scrubTarget)
                            flash(formatDuration(scrubTarget))
                            offerBack()
                        } else {
                            boosting = false
                            controller?.setPlaybackSpeed(speedBeforeBoost)
                            flash("${speedBeforeBoost}\u00D7")
                        }
                    }
                }
                return@setOnTouchListener true
            }
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { swipeX = event.x; swipeY = event.y; swipeTime = event.eventTime; multiTouch = false }
                MotionEvent.ACTION_POINTER_DOWN -> multiTouch = true
            }
            if (!scaleDetector.isInProgress && event.pointerCount == 1) detector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }

    private fun changeBrightness(delta: Float) {
        val lp = window.attributes
        val current = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
        lp.screenBrightness = (current + delta * 1.5f).coerceIn(0.01f, 1f)
        window.attributes = lp
        flash("\u2600 ${(lp.screenBrightness * 100).toInt()}%", 600)
    }

    private fun changeVolume(delta: Float) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        volumeAcc += delta * max * 1.5f
        val steps = volumeAcc.toInt()
        if (steps != 0) {
            volumeAcc -= steps
            val v = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) + steps).coerceIn(0, max)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
        }
        val v = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        flash("\uD83D\uDD0A ${v * 100 / max}%", 600)
    }

    /** Dragging across the whole screen width moves up to 3 minutes (less for short videos). */
    /** Starts moving through the video by dragging sideways (from a hold, or straight away). */
    private fun startScrub(x: Float) {
        val c = controller ?: return
        if (locked || c.duration <= 0) return
        scrubbing = true
        rememberSpot()
        hideControls()
        scrubStartX = x
        scrubStartPos = c.currentPosition
        scrubTarget = scrubStartPos
    }

    private fun updateScrub(x: Float) {
        val c = controller ?: return
        val duration = c.duration.takeIf { it > 0 } ?: return
        val span = minOf(duration, 180_000L)
        val delta = ((x - scrubStartX) / playerView.width * span).toLong()
        scrubTarget = (scrubStartPos + delta).coerceIn(0L, duration - 1000)
        val diff = scrubTarget - scrubStartPos
        val sign = if (diff >= 0) "+" else "\u2212"
        flash("${formatDuration(scrubTarget)} / ${formatDuration(duration)}\n$sign${formatDuration(abs(diff))}", 0)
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
        if (isInPictureInPictureMode) hideControls()
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            // The small window was closed: stop, keeping the position.
            connection.pause()
            finish()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isInPictureInPictureMode || isFinishing || isChangingConfigurations || connection.miniVideo.value) return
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

    override fun onPause() {
        vrView?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        vrView?.onResume()
    }

    override fun onDestroy() {
        vrView?.releaseSurface()
        handler.removeCallbacksAndMessages(null)
        controller?.removeListener(listener)
        playerView.player = null
        super.onDestroy()
    }
}

/** Width of the left and right strips where a single tap goes to the previous / next video. */
private const val EDGE = 0.12f
