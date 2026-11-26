package com.prism.launcher.circuits

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.ar.core.Anchor
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.prism.launcher.PrismBaseActivity
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The open EDA design in augmented reality: the 3D circuit, running live, standing on a real
 * surface. Tap a surface to place it (or tap anywhere to put it half a metre ahead); tap again to
 * move it.
 *
 * ARCore tracks the camera; its view and projection matrices drive the same painter the 3D view
 * uses, so the AR circuit is exactly the 3D circuit -- parts, tiers, routes and the moving electrons
 * and photons -- anchored in the room.
 */
class CircuitArActivity : PrismBaseActivity() {

    companion object {
        fun open(context: Context) {
            context.startActivity(Intent(context, CircuitArActivity::class.java).apply {
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }

        /** True while the AR screen is showing; the EDA panel's AR switch follows it. */
        @Volatile var showing = false
            private set

        private const val VERTEX = """
            attribute vec4 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() { gl_Position = a_Position; v_TexCoord = a_TexCoord; }
        """
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 v_TexCoord;
            uniform samplerExternalOES u_Texture;
            void main() { gl_FragColor = texture2D(u_Texture, v_TexCoord); }
        """
        private val QUAD = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    }

    private var session: Session? = null
    private var running = false
    private var installAsked = false
    private lateinit var glView: GLSurfaceView
    private lateinit var overlay: Overlay
    private lateinit var hint: TextView
    private val renderer = Renderer()

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startAr() else message("Augmented reality needs the camera.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        glView = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        overlay = Overlay(this)
        hint = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 1f, Color.BLACK)
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 24)
            text = "Move the phone slowly to find a surface, then tap to place the circuit."
        }
        val close = TextView(this).apply {
            text = "✕  Close AR"
            textSize = 14f
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 1f, Color.BLACK)
            setPadding(32, 48, 32, 32)
            setOnClickListener { finish() }
        }
        root.addView(glView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(hint, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(close, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        setContentView(root)
        overlay.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) renderer.taps += floatArrayOf(e.x, e.y)
            true
        }
    }

    override fun onResume() {
        super.onResume()
        showing = true
        glView.onResume()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startAr()
        else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    override fun onPause() {
        super.onPause()
        showing = false
        glView.onPause()
        if (running) { runCatching { session?.pause() }; running = false }
    }

    override fun onDestroy() {
        showing = false
        session?.close()
        session = null
        super.onDestroy()
    }

    private fun message(text: String) = runOnUiThread { hint.text = text }

    private fun startAr() {
        session?.let { s ->
            if (!running) runCatching { s.resume() }.onSuccess { running = true }.onFailure { message("The camera could not start: ${it.message}") }
            return
        }
        when (ArCoreApk.getInstance().checkAvailability(this)) {
            ArCoreApk.Availability.SUPPORTED_INSTALLED -> createSession()
            ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED, ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD -> {
                if (installAsked) { message("Google Play Services for AR is installing. Come back when it finishes."); return }
                installAsked = true
                runCatching { ArCoreApk.getInstance().requestInstall(this, true) }
                    .onSuccess { if (it == ArCoreApk.InstallStatus.INSTALLED) createSession() }
                    .onFailure { message("ARCore could not be installed: ${it.message}") }
            }
            ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE -> message("This phone cannot run ARCore, so the circuit cannot be placed in the room.")
            else -> hint.postDelayed({ startAr() }, 700)
        }
    }

    private fun createSession() {
        val created = runCatching { Session(this) }.getOrElse { message("AR could not start: ${it.message}"); return }
        runCatching {
            created.configure(Config(created).apply {
                planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                focusMode = Config.FocusMode.AUTO
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            })
        }.onFailure { created.close(); message("ARCore refused the settings: ${it.message}"); return }
        session = created
        renderer.displayRotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display?.rotation ?: 0 else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
        runCatching { created.resume() }.onSuccess { running = true }.onFailure { message("The camera could not start: ${it.message}") }
    }

    // ── Rendering: the camera on the GL thread, the circuit on the overlay ──

    private inner class Renderer : GLSurfaceView.Renderer {
        val taps = ConcurrentLinkedQueue<FloatArray>()
        @Volatile var displayRotation = 0
        @Volatile var anchor: Anchor? = null
        /** projection * view, and the anchor's model matrix, for the overlay. */
        val viewProjection = FloatArray(16)
        val model = FloatArray(16)
        @Volatile var ready = false
        private var program = 0
        private var texture = 0
        private var width = 0
        private var height = 0
        private var geometryDirty = true
        private val quad: FloatBuffer = buffer(QUAD)
        private val quadTex: FloatBuffer = buffer(FloatArray(8))
        private val quadTexArray = FloatArray(8)

        private fun buffer(values: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(values).apply { position(0) }

        override fun onSurfaceCreated(gl: javax.microedition.khronos.opengles.GL10?, config: javax.microedition.khronos.egl.EGLConfig?) {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texture = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            program = link(VERTEX, FRAGMENT)
        }

        override fun onSurfaceChanged(gl: javax.microedition.khronos.opengles.GL10?, w: Int, h: Int) {
            width = w; height = h
            GLES20.glViewport(0, 0, w, h)
            geometryDirty = true
        }

        override fun onDrawFrame(gl: javax.microedition.khronos.opengles.GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val s = session ?: return
            if (!running || width == 0) return
            s.setCameraTextureName(texture)
            if (geometryDirty) { s.setDisplayGeometry(displayRotation, width, height); geometryDirty = false }
            val frame = runCatching { s.update() }.getOrNull() ?: return
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, QUAD, Coordinates2d.TEXTURE_NORMALIZED, quadTexArray)
            quadTex.position(0); quadTex.put(quadTexArray).position(0)
            drawBackground()
            val camera = frame.camera
            if (camera.trackingState != TrackingState.TRACKING) {
                message("Hold still for a moment: the camera is finding its place.")
                ready = false
                return
            }
            taps.poll()?.let { (x, y) ->
                val hit = frame.hitTest(x, y).firstOrNull { h ->
                    val t = h.trackable
                    t is Plane && t.isPoseInPolygon(h.hitPose)
                }
                anchor?.detach()
                anchor = hit?.createAnchor() ?: s.createAnchor(camera.pose.compose(Pose.makeTranslation(0f, -0.1f, -0.5f)))
                message(if (hit != null) "Placed on the surface. Tap elsewhere to move it." else "Placed in front of you. Tap a surface to stand it there.")
            }
            val projection = FloatArray(16)
            val view = FloatArray(16)
            camera.getProjectionMatrix(projection, 0, 0.02f, 30f)
            camera.getViewMatrix(view, 0)
            synchronized(viewProjection) {
                Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)
                anchor?.takeIf { it.trackingState == TrackingState.TRACKING }?.pose?.toMatrix(model, 0)
                ready = anchor != null
            }
            overlay.postInvalidate()
        }

        private fun drawBackground() {
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "u_Texture"), 0)
            val position = GLES20.glGetAttribLocation(program, "a_Position")
            val tex = GLES20.glGetAttribLocation(program, "a_TexCoord")
            quad.position(0)
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, quad)
            quadTex.position(0)
            GLES20.glEnableVertexAttribArray(tex)
            GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 0, quadTex)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(position)
            GLES20.glDisableVertexAttribArray(tex)
        }

        private fun link(vertex: String, fragment: String): Int {
            fun shader(type: Int, source: String): Int = GLES20.glCreateShader(type).also {
                GLES20.glShaderSource(it, source)
                GLES20.glCompileShader(it)
            }
            return GLES20.glCreateProgram().also { p ->
                GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex))
                GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
                GLES20.glLinkProgram(p)
            }
        }
    }

    /** Draws the circuit over the camera, projected with ARCore's matrices at the anchor. */
    private inner class Overlay(context: Context) : View(context) {
        private val started = SystemClock.uptimeMillis()
        private val vp = FloatArray(16)
        private val m = FloatArray(16)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!renderer.ready) return
            val design = CircuitWorkspace.eda ?: return
            synchronized(renderer.viewProjection) {
                System.arraycopy(renderer.viewProjection, 0, vp, 0, 16)
                System.arraycopy(renderer.model, 0, m, 0, 16)
            }
            val seconds = (SystemClock.uptimeMillis() - started) / 1000.0
            val sim = design.session.simulate(seconds)
            val scene = Eda3DScene.build(design, sim)
            // The circuit is about 35 cm across, standing on the anchor.
            val metres = 0.35f / (scene.radius * 2f).coerceAtLeast(1f)
            val w = width.toFloat(); val h = height.toFloat()
            val local = FloatArray(4)
            val world = FloatArray(4)
            val clip = FloatArray(4)
            Eda3DPainter.draw(canvas, design, scene, sim, ((seconds * 0.55) % 1.0).toFloat(), resources.displayMetrics.density) { x, y, z ->
                local[0] = (x - scene.centre[0]) * metres
                local[1] = z * metres * 1.6f
                local[2] = (y - scene.centre[1]) * metres
                local[3] = 1f
                Matrix.multiplyMV(world, 0, m, 0, local, 0)
                Matrix.multiplyMV(clip, 0, vp, 0, world, 0)
                if (clip[3] <= 0.01f) null
                else Projected((clip[0] / clip[3] + 1f) / 2f * w, (1f - clip[1] / clip[3]) / 2f * h, clip[3])
            }
        }
    }
}
