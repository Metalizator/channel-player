package app.channelplayer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.WindowManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

/** How a video is shown: flat, or wrapped around you (360 or 180), optionally 3D. */
enum class VrMode(val label: String, val hfov: Float, val vfov: Float, val stereo: Int) {
    Flat("Flat (normal)", 0f, 0f, 0),
    V360("360°", 360f, 180f, 0),
    V360TB("360° 3D top-bottom", 360f, 180f, 1),
    V360SBS("360° 3D side-by-side", 360f, 180f, 2),
    V180("180°", 180f, 180f, 0),
    V180SBS("180° 3D side-by-side", 180f, 180f, 2),
    V180TB("180° 3D top-bottom", 180f, 180f, 1);

    companion object {
        /**
         * A guess from the file: 360/180 markers inside it (stereo mode / projection), else words
         * in the name like "360", "180", "VR180", "SBS", "TB", "LR". Plain videos stay flat.
         */
        fun guess(name: String, width: Int, height: Int, stereoMode: Int, hasProjection: Boolean): VrMode {
            val n = name.lowercase()
            val says180 = Regex("(^|[^0-9])180([^0-9]|$)|vr180").containsMatchIn(n)
            val says360 = Regex("(^|[^0-9])360([^0-9]|$)|equirect|insta360|gopro max").containsMatchIn(n)
            val sbs = Regex("\\b(sbs|lr|side.?by.?side|3dh)\\b|_lr|_sbs").containsMatchIn(n) || stereoMode == 2
            val tb = Regex("\\b(tb|ou|top.?bottom|over.?under|3dv)\\b|_tb|_ou").containsMatchIn(n) || stereoMode == 1
            if (!says180 && !says360 && !hasProjection && stereoMode <= 0) return Flat
            val ratio = if (height > 0) width.toFloat() / height else 2f
            return when {
                says180 -> when { sbs || (ratio > 1.8f && !tb) -> V180SBS; tb -> V180TB; else -> V180 }
                else -> when { tb || (ratio in 0.9f..1.1f) -> V360TB; sbs -> V360SBS; else -> V360 }
            }
        }
    }
}

/**
 * Shows a video around the viewer: drag to look around, pinch to zoom, and moving the phone
 * turns the view. The video is drawn on the inside of a sphere (or half sphere for 180°);
 * for 3D videos the left / top picture is used.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class VrView(context: Context, private val onSurface: (Surface?) -> Unit, private val onTap: () -> Unit) : GLSurfaceView(context), SensorEventListener {
    private val renderer = R()
    private val main = Handler(Looper.getMainLooper())
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    @Volatile private var yaw = 0f
    @Volatile private var pitch = 0f
    @Volatile private var fov = 80f
    private val sensorMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    @Volatile private var useSensor = rotationSensor != null

    var mode: VrMode = VrMode.V360
        set(value) { field = value; queueEvent { renderer.rebuild = true } }

    init {
        setEGLContextClientVersion(2)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val perPx = fov / height.coerceAtLeast(1)
            yaw += dx * perPx
            pitch = (pitch + dy * perPx).coerceIn(-85f, 85f)
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { yaw = 0f; pitch = 0f; fov = 80f; return true }
    })
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { fov = (fov / d.scaleFactor).coerceIn(35f, 110f); return true }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scale.onTouchEvent(event)
        if (!scale.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    /** Turns looking around by moving the phone on or off. */
    fun setMotion(on: Boolean) {
        useSensor = on && rotationSensor != null
        if (!useSensor) Matrix.setIdentityM(sensorMatrix, 0)
    }

    override fun onResume() {
        super.onResume()
        rotationSensor?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onPause() {
        sensors.unregisterListener(this)
        super.onPause()
    }

    private val raw = FloatArray(16)
    private val remapped = FloatArray(16)

    override fun onSensorChanged(event: SensorEvent) {
        if (!useSensor) return
        SensorManager.getRotationMatrixFromVector(raw, event.values)
        @Suppress("DEPRECATION")
        val rot = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
        val (x, y) = when (rot) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(raw, x, y, remapped)
        // Phone held upright looks at the horizon: turn the world so "forward" is the phone's back.
        val fix = FloatArray(16)
        Matrix.setRotateM(fix, 0, 90f, 1f, 0f, 0f)
        synchronized(sensorMatrix) { Matrix.multiplyMM(sensorMatrix, 0, remapped, 0, fix, 0) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private inner class R : Renderer, SurfaceTexture.OnFrameAvailableListener {
        private var program = 0
        private var tex = 0
        private var st: SurfaceTexture? = null
        private var surface: Surface? = null
        private var verts: FloatBuffer? = null
        private var uvs: FloatBuffer? = null
        private var count = 0
        @Volatile var rebuild = true
        @Volatile private var frame = false
        private val texM = FloatArray(16)
        private val proj = FloatArray(16)
        private val view = FloatArray(16)
        private val mvp = FloatArray(16)
        private val tmp = FloatArray(16)
        private var aspect = 1f

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            program = link(
                """
                attribute vec4 aPos; attribute vec2 aUv; uniform mat4 uMvp; uniform mat4 uTex; varying vec2 vUv;
                void main() { gl_Position = uMvp * aPos; vUv = (uTex * vec4(aUv, 0.0, 1.0)).xy; }
                """.trimIndent(),
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float; varying vec2 vUv; uniform samplerExternalOES uS;
                void main() { gl_FragColor = texture2D(uS, vUv); }
                """.trimIndent(),
            )
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            tex = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val t = SurfaceTexture(tex).also { it.setOnFrameAvailableListener(this) }
            st = t
            val s = Surface(t)
            surface = s
            main.post { onSurface(s) }
            Matrix.setIdentityM(texM, 0)
        }

        override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) { frame = true }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            aspect = width.toFloat() / height.coerceAtLeast(1)
        }

        override fun onDrawFrame(gl: GL10?) {
            if (rebuild) { build(mode); rebuild = false }
            if (frame) { frame = false; st?.updateTexImage(); st?.getTransformMatrix(texM) }
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val v = verts ?: return
            Matrix.perspectiveM(proj, 0, fov, aspect, 0.1f, 100f)
            Matrix.setIdentityM(view, 0)
            Matrix.rotateM(view, 0, pitch, 1f, 0f, 0f)
            Matrix.rotateM(view, 0, yaw, 0f, 1f, 0f)
            if (useSensor) synchronized(sensorMatrix) { Matrix.multiplyMM(tmp, 0, view, 0, sensorMatrix, 0) } else System.arraycopy(view, 0, tmp, 0, 16)
            Matrix.multiplyMM(mvp, 0, proj, 0, tmp, 0)
            GLES20.glUseProgram(program)
            val aPos = GLES20.glGetAttribLocation(program, "aPos")
            val aUv = GLES20.glGetAttribLocation(program, "aUv")
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTex"), 1, false, texM, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uS"), 0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, v)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, uvs)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count)
        }

        /** A sphere (or part of one) seen from inside, with texture coordinates for the chosen layout. */
        private fun build(m: VrMode) {
            val hfov = if (m.hfov > 0) m.hfov else 360f
            val vfov = if (m.vfov > 0) m.vfov else 180f
            val rows = 48; val cols = 96
            val p = ArrayList<Float>(); val t = ArrayList<Float>()
            fun vtx(r: Int, c: Int) {
                val lat = Math.toRadians((-vfov / 2 + vfov * r / rows).toDouble())
                val lon = Math.toRadians((-hfov / 2 + hfov * c / cols).toDouble())
                p += (10 * cos(lat) * sin(lon)).toFloat(); p += (10 * sin(lat)).toFloat(); p += (-10 * cos(lat) * cos(lon)).toFloat()
                var u = c.toFloat() / cols
                var v = 1f - r.toFloat() / rows
                when (m.stereo) { 1 -> v *= 0.5f; 2 -> u *= 0.5f }
                t += u; t += v
            }
            for (r in 0 until rows) for (c in 0 until cols) {
                vtx(r, c); vtx(r + 1, c); vtx(r, c + 1)
                vtx(r, c + 1); vtx(r + 1, c); vtx(r + 1, c + 1)
            }
            count = p.size / 3
            verts = buf(p.toFloatArray()); uvs = buf(t.toFloatArray())
        }

        private fun buf(a: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

        private fun link(vs: String, fs: String): Int {
            fun sh(type: Int, src: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
            return GLES20.glCreateProgram().also {
                GLES20.glAttachShader(it, sh(GLES20.GL_VERTEX_SHADER, vs))
                GLES20.glAttachShader(it, sh(GLES20.GL_FRAGMENT_SHADER, fs))
                GLES20.glLinkProgram(it)
            }
        }

        fun release() {
            val s = surface
            main.post { onSurface(null) }
            s?.release(); st?.release()
            surface = null; st = null
        }
    }

    /** Gives the video surface back before the view goes away. */
    fun releaseSurface() { queueEvent { renderer.release() } }
}
