package app.halostudio.compositor

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import app.halostudio.core.FrameSink
import app.halostudio.core.LayerKind
import app.halostudio.core.OutputFormat
import app.halostudio.core.Scene
import app.halostudio.core.Shape
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Real-time GPU compositor. Every video source renders into its own SurfaceTexture; each tick the
 * scene is drawn once per output: the encoder surface at full output resolution, and the on-screen
 * preview scaled to fit. Both show exactly the same pixels.
 */
class Compositor {

    data class Stats(val renderFps: Float = 0f, val droppedTicks: Int = 0)

    private val thread = HandlerThread("Compositor").apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var egl: EglCore
    private lateinit var oesProgram: LayerProgram
    private lateinit var bitmapProgram: LayerProgram

    @Volatile var scene: Scene? = null
    @Volatile var format = OutputFormat()
        private set

    private val sinks = ConcurrentHashMap<String, Sink>()
    private val images = ConcurrentHashMap<String, Image>()

    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var running = false
    private var nextTickNs = 0L
    private var frames = 0
    private var fpsWindowStart = 0L

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats

    init {
        runSync {
            egl = EglCore()
            oesProgram = LayerProgram(external = true)
            bitmapProgram = LayerProgram(external = false)
        }
    }

    // ---------------------------------------------------------------- sources

    /** Returns the frame sink a video source should render into. Created on first request. */
    fun sinkFor(sourceId: String): FrameSink = sinks[sourceId] ?: runSync { sinks.getOrPut(sourceId) { Sink(sourceId) } }

    /** Image, banner, logo or rendered text for IMAGE layers. Pass null to remove. */
    fun setImage(sourceId: String, bitmap: Bitmap?) = handler.post {
        images.remove(sourceId)?.let { GLES30.glDeleteTextures(1, intArrayOf(it.texture), 0) }
        if (bitmap == null) return@post
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        // GLUtils uploads premultiplied ARGB for bitmaps with alpha (PNG transparency works)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        images[sourceId] = Image(ids[0], bitmap.width, bitmap.height)
    }

    // ---------------------------------------------------------------- outputs

    fun setFormat(f: OutputFormat) { format = f }

    /** MediaCodec input surface, or null to detach. */
    fun setEncoderSurface(surface: Surface?) = runSync {
        egl.makeCurrent()
        egl.destroy(encoderSurface)
        encoderSurface = surface?.let { egl.windowSurface(it) } ?: EGL14.EGL_NO_SURFACE
    }

    /** SurfaceView surface for the on-screen preview, or null when hidden. */
    fun setPreviewSurface(surface: Surface?) = runSync {
        egl.makeCurrent()
        egl.destroy(previewSurface)
        previewSurface = EGL14.EGL_NO_SURFACE
        if (surface != null && surface.isValid) {
            previewSurface = egl.windowSurface(surface)
            egl.makeCurrent(previewSurface)
            EGL14.eglSwapInterval(egl.display, 0) // never let display vsync throttle the encoder
            egl.makeCurrent()
        }
    }

    fun start() = handler.post {
        if (running) return@post
        running = true
        nextTickNs = System.nanoTime()
        fpsWindowStart = nextTickNs
        handler.post(tick)
    }

    fun stop() = handler.post { running = false; handler.removeCallbacks(tick) }

    fun release() {
        stop()
        runSync {
            egl.makeCurrent()
            egl.destroy(encoderSurface); egl.destroy(previewSurface)
            sinks.values.forEach { it.release() }; sinks.clear()
            images.values.forEach { GLES30.glDeleteTextures(1, intArrayOf(it.texture), 0) }; images.clear()
            egl.release()
        }
        thread.quitSafely()
    }

    // ---------------------------------------------------------------- render loop

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val frameNs = 1_000_000_000L / format.fps.coerceIn(1, 120)
            try { renderFrame() } catch (t: Throwable) { Log.e(TAG, "render failed", t) }
            nextTickNs += frameNs
            val now = System.nanoTime()
            if (nextTickNs < now - frameNs) {           // fell behind: skip ahead, don't burst
                val behind = ((now - nextTickNs) / frameNs).toInt()
                nextTickNs += behind * frameNs
                _stats.value = _stats.value.copy(droppedTicks = _stats.value.droppedTicks + behind)
            }
            val delayMs = ((nextTickNs - now) / 1_000_000L).coerceAtLeast(0)
            handler.postAtTime(this, SystemClock.uptimeMillis() + delayMs)
        }
    }

    private fun renderFrame() {
        egl.makeCurrent()
        sinks.values.forEach { it.latch() }
        val scene = scene ?: return
        val f = format
        val now = System.nanoTime()

        if (encoderSurface != EGL14.EGL_NO_SURFACE) {
            egl.makeCurrent(encoderSurface)
            drawScene(scene, f.width, f.height, 0, 0, f.width, f.height)
            egl.setPresentationTime(encoderSurface, now)
            egl.swap(encoderSurface)
        }
        if (previewSurface != EGL14.EGL_NO_SURFACE) {
            egl.makeCurrent(previewSurface)
            val (sw, sh) = egl.size(previewSurface)
            val scale = min(sw.toFloat() / f.width, sh.toFloat() / f.height)
            val vw = (f.width * scale).toInt(); val vh = (f.height * scale).toInt()
            GLES30.glViewport(0, 0, sw, sh)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            drawScene(scene, f.width, f.height, (sw - vw) / 2, (sh - vh) / 2, vw, vh)
            egl.swap(previewSurface)
        }

        frames++
        if (now - fpsWindowStart >= 1_000_000_000L) {
            _stats.value = _stats.value.copy(renderFps = frames * 1e9f / (now - fpsWindowStart))
            frames = 0; fpsWindowStart = now
        }
    }

    private fun drawScene(scene: Scene, w: Int, h: Int, vx: Int, vy: Int, vw: Int, vh: Int) {
        GLES30.glViewport(vx, vy, vw, vh)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(vx, vy, vw, vh)
        val bg = scene.background
        GLES30.glClearColor(((bg shr 16) and 0xFF) / 255f, ((bg shr 8) and 0xFF) / 255f, (bg and 0xFF) / 255f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        val unit = min(w, h) / 1080f
        for (layer in scene.layers) {
            if (!layer.visible || layer.opacity <= 0f) continue
            when (layer.kind) {
                LayerKind.VIDEO -> {
                    val sink = sinks[layer.sourceId] ?: continue
                    if (!sink.hasFrame) continue
                    val plan = Geometry.plan(layer, sink.contentW, sink.contentH, w, h)
                    oesProgram.draw(sink.texture, sink.texMatrix, plan, w, h, sink.rotation / 90,
                        radius(layer.shape, layer.cornerRadius * unit, plan), layer.borderWidth * unit, layer.borderColor, layer.opacity)
                }
                LayerKind.IMAGE -> {
                    val img = images[layer.sourceId] ?: continue
                    val plan = Geometry.plan(layer, img.w, img.h, w, h)
                    bitmapProgram.draw(img.texture, IDENTITY, plan, w, h, 0,
                        radius(layer.shape, layer.cornerRadius * unit, plan), layer.borderWidth * unit, layer.borderColor, layer.opacity)
                }
            }
        }
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun radius(shape: Shape, r: Float, p: DrawPlan) = when (shape) {
        Shape.RECTANGLE -> 0f
        Shape.ROUNDED -> r
        Shape.CIRCLE -> 0.5f * min(p.x1 - p.x0, p.y1 - p.y0)
    }

    private fun <T> runSync(block: () -> T): T {
        if (Thread.currentThread() == thread) return block()
        var result: Result<T>? = null
        val latch = CountDownLatch(1)
        handler.post { result = runCatching(block); latch.countDown() }
        latch.await()
        return result!!.getOrThrow()
    }

    // ---------------------------------------------------------------- per-source texture

    private inner class Sink(val id: String) : FrameSink {
        val texture: Int
        val st: SurfaceTexture
        override val surface: Surface
        val texMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        private val pending = AtomicBoolean(false)
        @Volatile var contentW = 0; private set
        @Volatile var contentH = 0; private set
        var hasFrame = false; private set

        init {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            texture = ids[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            st = SurfaceTexture(texture)
            st.setOnFrameAvailableListener({ pending.set(true) }, handler)
            surface = Surface(st)
        }

        @Volatile var rotation = 0; private set

        override fun setContentSize(width: Int, height: Int, rotationDegrees: Int) {
            if (width <= 0 || height <= 0) return
            rotation = ((rotationDegrees % 360) + 360) % 360 / 90 * 90
            val sideways = rotation == 90 || rotation == 270
            contentW = if (sideways) height else width
            contentH = if (sideways) width else height
            st.setDefaultBufferSize(width, height)
        }

        /** Called on the GL thread each tick: take the newest frame if one arrived. */
        fun latch() {
            if (!pending.getAndSet(false)) return
            try {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
                hasFrame = true
            } catch (e: Exception) {
                Log.w(TAG, "updateTexImage($id) failed", e)
            }
        }

        fun release() { surface.release(); st.release(); GLES30.glDeleteTextures(1, intArrayOf(texture), 0) }
    }

    private class Image(val texture: Int, val w: Int, val h: Int)

    companion object {
        private const val TAG = "Compositor"
        private val IDENTITY = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    }
}
