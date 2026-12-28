package app.halostudio.compositor

import app.halostudio.core.Trail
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
import app.halostudio.core.FitMode
import app.halostudio.core.FrameSink
import app.halostudio.core.NRect
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.OutputFormat
import app.halostudio.core.Scene
import app.halostudio.core.Shape
import app.halostudio.core.SourceIds
import app.halostudio.core.TextStyle
import app.halostudio.core.Beauty
import app.halostudio.core.FaceFinder
import app.halostudio.core.FaceMap
import app.halostudio.core.FacecamFrame
import app.halostudio.core.FrameStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import kotlin.math.max
import kotlin.math.min

/**
 * Real-time GPU compositor.
 *
 * Every live video source (AirPlay, HDMI capture, camera, screen) renders into its own
 * SurfaceTexture owned here. Each tick the current [Scene] is drawn once per output: into the
 * encoder's input surface at full output resolution, and into the on-screen preview,
 * letterboxed. Both outputs show the same pixels, so the preview is what viewers get.
 */
class Compositor {

    /** [droppedFrames] counts frames skipped because the phone was too busy, since the encoder was attached. */
    data class Stats(val renderFps: Float = 0f, val lateTicks: Int = 0, val droppedFrames: Long = 0)

    // display priority: drawing the stream must not wait behind background work
    private val thread = HandlerThread("Compositor", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var egl: EglCore
    private var oesProgram: LayerProgram? = null
    private var bitmapProgram: LayerProgram? = null

    /** Set when this phone's graphics driver refused the layer shaders; layers are then not drawn. */
    @Volatile var initError: String? = null; private set

    @Volatile var scene: Scene? = null
    @Volatile var format = OutputFormat()
        private set

    private val sinks = ConcurrentHashMap<String, Sink>()
    private val images = ConcurrentHashMap<String, GlImage>()
    private val texts = HashMap<String, Pair<TextKey, GlImage>>()   // GL thread only

    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewW = 0
    private var previewH = 0
    private var running = false
    // frame clock: frame N is due at tickBaseNs + N * period, so frames are evenly spaced and
    // stamped with their due time (constant frame rate), however long each one took to draw
    private var tickBaseNs = 0L
    private var tickIndex = 0L
    private var tickFps = 0
    private var previewEvery = 1
    private var ticks = 0
    private var late = 0
    @Volatile private var dropped = 0L
    private var statsWindowStart = 0L

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats

    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    init {
        runSync {
            egl = EglCore()
            try {
                oesProgram = LayerProgram(external = true)
                bitmapProgram = LayerProgram(external = false)
            } catch (t: Throwable) {
                // keep the app open; the preview stays empty and the reason is kept for the crash/trail report
                initError = t.message ?: t.toString()
                Trail.mark("Compositor: shaders failed: $initError")
                android.util.Log.e("Compositor", "layer shaders failed", t)
                oesProgram?.release(); oesProgram = null; bitmapProgram = null
            }
        }
    }

    // ------------------------------------------------------------------ inputs

    /** The frame sink a video source should render into. Created on first request, kept until [removeSink]. */
    fun sinkFor(sourceId: String): FrameSink = sinks[sourceId] ?: runSync { sinks.getOrPut(sourceId) { Sink() } }

    fun removeSink(sourceId: String) = runSync { sinks.remove(sourceId)?.release() }

    /**
     * Shape (width / height) of what a video source shows right now, with the black borders the
     * sender adds left out when [trimmed]. null until the first frame arrives.
     */
    fun pictureAspect(sourceId: String, trimmed: Boolean): Float? {
        val s = sinks[sourceId] ?: return null
        if (!s.hasFrame || s.contentW <= 0 || s.contentH <= 0) return null
        val t = if (trimmed) s.trim else null
        val pw = s.contentW * (t?.width ?: 1f)
        val ph = s.contentH * (t?.height ?: 1f)
        return if (ph > 0f) pw / ph else null
    }

    /** Picture for IMAGE layers (banner, logo, overlay). null removes it. */
    fun setImage(sourceId: String, bitmap: Bitmap?) {
        handler.post {
            images.remove(sourceId)?.delete()
            if (bitmap != null) images[sourceId] = GlImage.upload(bitmap)
        }
    }

    // ------------------------------------------------------------------ outputs

    fun setFormat(f: OutputFormat) { format = f }

    /** MediaCodec input surface, or null to detach. */
    fun setEncoderSurface(surface: Surface?) = runSync {
        egl.makeCurrent()
        egl.destroy(encoderSurface)
        encoderSurface = surface?.let { egl.windowSurface(it) } ?: EGL14.EGL_NO_SURFACE
        dropped = 0
        // preview at about 20 fps while the encoder runs (every 2nd frame at 30 fps, every 3rd at 60)
        previewEvery = ((format.fps + 19) / 20).coerceAtLeast(1)
    }

    /** SurfaceView surface for the on-screen preview, or null when hidden. */
    fun setPreviewSurface(surface: Surface?, width: Int = 0, height: Int = 0) = runSync {
        egl.makeCurrent()
        egl.destroy(previewSurface)
        previewSurface = EGL14.EGL_NO_SURFACE
        if (surface != null && surface.isValid) {
            previewSurface = egl.windowSurface(surface)
            runCatching { egl.noWait(previewSurface) }
            previewW = if (width > 0) width else egl.query(previewSurface, EGL14.EGL_WIDTH)
            previewH = if (height > 0) height else egl.query(previewSurface, EGL14.EGL_HEIGHT)
        }
    }

    fun start() = handler.post {
        if (running) return@post
        running = true
        tickFps = 0
        statsWindowStart = SystemClock.uptimeMillis()
        handler.post(tick)
    }

    fun stop() = runSync { running = false; handler.removeCallbacks(tick) }

    fun release() {
        runSync {
            running = false
            handler.removeCallbacks(tick)
            sinks.values.forEach { it.release() }; sinks.clear()
            images.values.forEach { it.delete() }; images.clear()
            texts.values.forEach { it.second.delete() }; texts.clear()
            egl.makeCurrent()
            egl.destroy(encoderSurface); egl.destroy(previewSurface)
            oesProgram?.release(); bitmapProgram?.release()
            releaseLook()
            if (probeFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(probeFbo), 0)
            if (probeTex != 0) GLES30.glDeleteTextures(1, intArrayOf(probeTex), 0)
            if (probePbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(probePbo), 0)
            egl.release()
        }
        thread.quitSafely()
    }

    // ------------------------------------------------------------------ render loop

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val fps = format.fps.coerceIn(10, 60)
            val periodNs = 1_000_000_000L / fps
            var nowNs = System.nanoTime()
            if (fps != tickFps) { tickFps = fps; tickBaseNs = nowNs; tickIndex = 0 }
            val dueNs = tickBaseNs + tickIndex * periodNs
            if (nowNs - dueNs > periodNs) {
                // fell more than a frame behind: skip the missed frames instead of bursting them out
                val behind = (nowNs - tickBaseNs) / periodNs
                val skipped = (behind - tickIndex).toInt()
                late += skipped
                if (encoderSurface != EGL14.EGL_NO_SURFACE) dropped += skipped
                tickIndex = behind
            }
            val ptsNs = tickBaseNs + tickIndex * periodNs
            try {
                renderFrame(ptsNs)
            } catch (e: Exception) {
                Log.e(TAG, "render failed", e)
            }
            tickIndex++
            ticks++
            val now = SystemClock.uptimeMillis()
            if (now - statsWindowStart >= 1000) {
                _stats.value = Stats(ticks * 1000f / (now - statsWindowStart), late, dropped)
                ticks = 0; late = 0; statsWindowStart = now
                sinks.values.forEach { it.rollFps(now) }
                probeTrims()
            }
            nowNs = System.nanoTime()
            val waitNs = tickBaseNs + tickIndex * periodNs - nowNs
            // Handler timing is whole milliseconds: wake on time or a little early, never a frame late
            handler.postDelayed(this, (waitNs / 1_000_000L).coerceAtLeast(0L))
        }
    }

    private var frameNo = 0L

    private fun renderFrame(ptsNs: Long) {
        // latch the newest frame of every live source once per tick
        // (even with no output attached, so producers such as MediaCodec never stall)
        egl.makeCurrent()
        sinks.values.forEach { it.latch() }
        updateBeauty()
        updateRings()
        val s = scene ?: return
        val f = format

        if (encoderSurface != EGL14.EGL_NO_SURFACE) {
            egl.makeCurrent(encoderSurface)
            GLES30.glViewport(0, 0, f.width, f.height)
            drawScene(s, f.width, f.height)
            egl.setPresentationTime(encoderSurface, ptsNs)
            egl.swap(encoderSurface)
        }
        frameNo++
        // while recording or live the encoder comes first: the on-screen preview is drawn at a
        // lower rate (about 20 fps) so the phone has time for every frame that viewers see
        val previewDue = encoderSurface == EGL14.EGL_NO_SURFACE || frameNo % previewEvery == 0L
        if (previewSurface != EGL14.EGL_NO_SURFACE && previewDue) {
            egl.makeCurrent(previewSurface)
            GLES30.glViewport(0, 0, previewW, previewH)
            GLES30.glClearColor(0.07f, 0.07f, 0.08f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            val vp = Geometry.fitViewport(f.width, f.height, previewW, previewH)
            GLES30.glViewport(vp[0], vp[1], vp[2], vp[3])
            drawScene(s, f.width, f.height)
            egl.swap(previewSurface)
        }
    }

    private fun drawScene(s: Scene, w: Int, h: Int) {
        val bg = s.background
        GLES30.glClearColor(((bg shr 16) and 0xFF) / 255f, ((bg shr 8) and 0xFF) / 255f, (bg and 0xFF) / 255f, 1f)
        // clear only the viewport area (scissor) so preview letterbox bars stay dark grey
        val vp = IntArray(4); GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, vp, 0)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(vp[0], vp[1], vp[2], vp[3])
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        val scale = min(w, h) / 1080f
        for (layer in s.layers) {
            if (layer.opacity <= 0f) continue
            when (layer.kind) {
                LayerKind.VIDEO -> {
                    val sink = sinks[layer.sourceId]
                    val ringTex = if (sink != null) delayedTexture(layer.sourceId) else 0
                    if (layer.visible && sink != null && sink.hasFrame && ringTex != 0) {
                        // held back (voice delay): an earlier frame from the studio's own buffer
                        drawPicture(layer, bitmapProgram, ringTex, identity, sink.contentW, sink.contentH, w, h, scale, sink.trim,
                            flipY = true)
                        drawLook(layer, sink.contentW, sink.contentH, w, h, scale)
                    } else if (layer.visible && sink != null && sink.hasFrame && layer.sourceId == SourceIds.FACECAM && beautyTexture != 0) {
                        drawPicture(layer, bitmapProgram, beautyTexture, identity, sink.contentW, sink.contentH, w, h, scale, sink.trim,
                            flipY = true)
                        drawLook(layer, sink.contentW, sink.contentH, w, h, scale)
                    } else if (layer.visible && sink != null && sink.hasFrame) {
                        drawPicture(layer, oesProgram, sink.texture, sink.matrix, sink.contentW, sink.contentH, w, h, scale, sink.trim)
                        drawLook(layer, sink.contentW, sink.contentH, w, h, scale)
                    } else if (layer.sourceId == SourceIds.FACECAM) {
                        // facecam hidden or camera off: show the chosen photo in the same box and shape
                        val photo = images[SourceIds.FACECAM_PHOTO] ?: continue
                        val asPhoto = layer.copy(crop = NRect.FULL, zoom = 1f, panX = 0f, panY = 0f, rotation = 0,
                            mirror = false, filter = app.halostudio.core.VideoFilter.NONE, autoTrim = false)
                        drawPicture(asPhoto, bitmapProgram, photo.texture, identity, photo.width, photo.height, w, h, scale, null)
                        drawLook(asPhoto, photo.width, photo.height, w, h, scale)
                    }
                }
                LayerKind.IMAGE -> {
                    if (!layer.visible) continue
                    val img = images[layer.sourceId] ?: continue
                    drawPicture(layer.copy(filter = app.halostudio.core.VideoFilter.NONE, autoTrim = false),
                        bitmapProgram, img.texture, identity, img.width, img.height, w, h, scale, null)
                }
                LayerKind.TEXT -> {
                    if (!layer.visible) continue
                    val style = layer.textStyle ?: continue
                    val img = textImage(layer, style, w, h)
                    val plan = Geometry.plan(layer.copy(fit = FitMode.STRETCH, crop = NRect.FULL,
                        zoom = 1f, rotation = 0, mirror = false), img.width, img.height, w, h)
                    bitmapProgram?.draw(img.texture, identity, plan, 0, w, h,
                        radius(layer, plan, scale), layer.borderWidth * scale, layer.borderColor, layer.opacity)
                }
            }
        }
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /**
     * Draws a video or picture inside its own layer box. FIT keeps the true shape of the picture;
     * the spare space in the box gets a blurred, darker copy (or stays empty), never the rest of
     * the canvas. FILL crops evenly. STRETCH fills the box exactly.
     */
    private fun drawPicture(
        layer: Layer, program: LayerProgram?, texture: Int, matrix: FloatArray, srcW: Int, srcH: Int,
        w: Int, h: Int, scale: Float, trim: NRect?, flipY: Boolean? = null,
    ) {
        val prog = program ?: return
        var l = layer
        if (trim != null && l.autoTrim && l.rotation == 0) l = l.copy(crop = within(trim, l.crop))
        val step = 1f / max(1, min(srcW, srcH)).toFloat()
        val border = l.borderWidth * scale
        val cut = if (l.sourceId == SourceIds.FACECAM && !glowFailed) l.frame.cut(l.shape) else 0
        if (l.fit == FitMode.FIT && l.blurBars && srcW > 0 && srcH > 0) {
            val box = Geometry.plan(l.copy(fit = FitMode.FILL), srcW, srcH, w, h)
            val pic = Geometry.plan(l, srcW, srcH, w, h)
            if (pic.width < box.width - 1f || pic.height < box.height - 1f) {
                prog.draw(texture, matrix, box, l.rotation, w, h, radius(l, box, scale), border, l.borderColor, l.opacity,
                    l.filter, blur = 0.06f, dim = 0.4f, step = step, flipY = flipY ?: program === oesProgram, cut = cut)
                val inner = if (l.shape == Shape.RECTANGLE) 0f else min(radius(l, box, scale), min(pic.width, pic.height) / 2f)
                prog.draw(texture, matrix, pic, l.rotation, w, h, inner, 0f, 0, l.opacity, l.filter, step = step,
                    flipY = flipY ?: program === oesProgram, cut = cut)
                return
            }
        }
        val plan = Geometry.plan(l, srcW, srcH, w, h)
        prog.draw(texture, matrix, plan, l.rotation, w, h, radius(l, plan, scale), border, l.borderColor, l.opacity,
            l.filter, step = step, flipY = flipY ?: program === oesProgram, cut = cut)
    }

    /** [inner] is a crop inside the picture; [outer] the part of the picture that is not black bars. */
    private fun within(outer: NRect, inner: NRect) = NRect(
        outer.left + inner.left * outer.width, outer.top + inner.top * outer.height,
        outer.left + inner.right * outer.width, outer.top + inner.bottom * outer.height)

    // ------------------------------------------------------------------ facecam frame and name tag

    private var frameProgram: FrameProgram? = null
    private var frameFailed = false
    private var glowFrames: GlowFrames? = null
    private var glowFailed = false
    private val tags = HashMap<String, Pair<String, GlImage>>()   // GL thread only

    /** The frame and name tag of a facecam, on top of its picture and exactly as large. */
    private fun drawLook(layer: Layer, srcW: Int, srcH: Int, w: Int, h: Int, scale: Float) {
        val f = layer.frame
        if (f.isNone) return
        val barred = layer.fit == FitMode.FIT && layer.blurBars
        val box = Geometry.plan(if (barred) layer.copy(fit = FitMode.FILL) else layer, srcW, srcH, w, h)
        val round = radius(layer, box, scale)
        if (f.style == FrameStyle.CUSTOM) {
            images[SourceIds.FACECAM_FRAME]?.let {
                bitmapProgram?.draw(it.texture, identity, box.copy(u0 = 0f, v0 = 0f, u1 = 1f, v1 = 1f), 0, w, h, 0f, 0f, 0, layer.opacity)
            }
        } else if (f.style.wide) {
            val p = glowFrames ?: if (glowFailed) null else runCatching { GlowFrames() }.onFailure {
                glowFailed = true
                Trail.mark("Compositor: glowing frames failed: ${it.message}")
            }.getOrNull()?.also { glowFrames = it }
            // the hour divides evenly into every movement, so nothing jumps when it starts again
            runCatching { p?.draw(f, box, round, f.cut(layer.shape), w, h, layer.opacity, (SystemClock.uptimeMillis() % 3_600_000L) / 1000f, beautyLight) }.onFailure {
                glowFailed = true; glowFrames = null
                Trail.mark("Compositor: ${f.style} failed: ${it.message}")
            }
        } else if (f.style != FrameStyle.NONE && !frameFailed) {
            val p = frameProgram ?: runCatching { FrameProgram() }.onFailure {
                frameFailed = true
                Trail.mark("Compositor: frames failed: ${it.message}")
            }.getOrNull()?.also { frameProgram = it }
            p?.draw(f, box, round, w, h, layer.opacity, (SystemClock.uptimeMillis() % 60_000L) / 1000f)
        }
        if (f.showsTag) {
            val side = min(box.width, box.height)
            // whole steps of 2 px, so dragging the facecam doesn't redraw the tag for every pixel
            val th = ((side * 0.15f).coerceIn(18f * scale + 4f, 92f * scale) / 2f).toInt() * 2
            val room = (box.width * 0.92f / 8f).toInt() * 8
            val key = "${f.style} ${f.color} $th $room ${f.tag}"
            var t = tags[layer.id]
            if (t == null || t.first != key) {
                t?.second?.delete()
                val bmp = TagRenderer.render(f, th, room)
                t = key to GlImage.upload(bmp)
                bmp.recycle()
                tags[layer.id] = t
            }
            val img = t.second
            val x = (box.x0 + box.x1 - img.width) / 2f
            // sits on the bottom edge, and never leaves the canvas
            val under = if (f.style == FrameStyle.NEPAL) 48f * f.unit(box.width, box.height) else -img.height * 0.6f   // below the badge
            val y = min(box.y1 + under, h - img.height - 2f * scale)
            bitmapProgram?.draw(img.texture, identity, DrawPlan(x, y, x + img.width, y + img.height, 0f, 0f, 1f, 1f), 0, w, h, 0f, 0f, 0, layer.opacity)
        }
    }

    // ------------------------------------------------------------------ face effects

    /** Finds the face for the face effects; without one they stay off. */
    @Volatile var faceFinder: FaceFinder? = null
    /** Fewer steps for weak or hot phones. */
    @Volatile var beautyLight = false
    /** Set when this phone's graphics driver refused the face effect. */
    @Volatile var beautyError: String? = null; private set
    /** True while a face is being followed. */
    @Volatile var faceSeen = false; private set

    private var beautyProgram: BeautyProgram? = null
    private var beautyTarget: GlUtil.Target? = null
    /** The facecam with its face effects for this tick, or 0 when it is shown as it is. */
    private var beautyTexture = 0
    private var beautyFor: List<Any?>? = null
    private var faceStrength = 0f

    @Volatile private var face: FaceMap? = null
    @Volatile private var faceAt = 0L
    @Volatile private var finding = false
    private var lookTarget: GlUtil.Target? = null
    private var lookPbo = 0
    private var lookPending = 0      // 0 = nothing, otherwise ticks since the copy was asked for
    private var lookNext = 0L
    private var lookBitmap: Bitmap? = null
    private var lookBuffer: ByteBuffer? = null

    private fun updateBeauty() {
        beautyTexture = 0
        val layer = scene?.layers?.firstOrNull { it.sourceId == SourceIds.FACECAM && it.kind == LayerKind.VIDEO && it.visible }
        val b = layer?.beauty ?: Beauty.NONE
        val sink = sinks[SourceIds.FACECAM]
        if (layer == null || b.isNone || beautyError != null || sink == null || !sink.hasFrame || sink.contentW <= 0 || sink.contentH <= 0) {
            if (beautyTarget != null) { beautyTarget?.release(); beautyTarget = null; beautyFor = null }
            face = null; faceSeen = false; faceStrength = 0f
            return
        }
        try {
            look(sink, layer.rotation)
            val now = SystemClock.uptimeMillis()
            val f = face
            val seen = f != null && now - faceAt < 600
            faceSeen = seen
            faceStrength = (faceStrength + if (seen) 0.12f else -0.12f).coerceIn(0f, 1f)
            if (f == null || faceStrength <= 0f) { if (!seen) face = null; return }
            val k = min(1f, 1080f / min(sink.contentW, sink.contentH))
            val w = (sink.contentW * k).toInt() and 1.inv()
            val h = (sink.contentH * k).toInt() and 1.inv()
            var t = beautyTarget
            if (t == null || t.w != w || t.h != h) { t?.release(); t = GlUtil.Target(w, h); beautyTarget = t; beautyFor = null }
            // the camera gives fewer pictures than a 60 fps stream asks for: don't work twice on the same one
            val key = listOf(sink.frameId, f, b, faceStrength, beautyLight, layer.rotation)
            if (key != beautyFor) {
                val p = beautyProgram ?: BeautyProgram().also { beautyProgram = it }
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.fbo)
                GLES30.glViewport(0, 0, w, h)
                GLES30.glDisable(GLES30.GL_BLEND)
                p.draw(sink.texture, sink.matrix, f.stored(layer.rotation, w.toFloat(), h.toFloat()), b, faceStrength, beautyLight, w, h)
                beautyFor = key
            }
            beautyTexture = t.texture
        } catch (e: Throwable) {
            beautyError = e.message ?: e.toString()
            Trail.mark("Compositor: face effects failed: $beautyError")
            Log.e(TAG, "face effects", e)
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /**
     * About 12 times a second (6 in the light setting) copies the facecam into a small upright picture
     * for the face finder. The copy is read a tick later, so the render loop never waits for it.
     */
    private fun look(sink: Sink, turn: Int) {
        val finder = faceFinder ?: return
        val now = SystemClock.uptimeMillis()
        val lt = lookTarget
        if (lookPending > 0 && lt != null) {
            if (++lookPending < 3) return
            lookPending = 0
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, lookPbo)
            val mapped = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, lt.w * lt.h * 4, GLES30.GL_MAP_READ_BIT) as? ByteBuffer
            if (mapped != null) { give(finder, mapped, lt.w, lt.h); GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER) }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            return
        }
        if (finding || now < lookNext) return
        lookNext = now + if (beautyLight) 160 else 80
        val side = turn % 180 != 0
        val pw = if (side) sink.contentH else sink.contentW
        val ph = if (side) sink.contentW else sink.contentH
        val k = 400f / max(pw, ph)
        val w = max(16, (pw * k).toInt() and 3.inv()); val h = max(16, (ph * k).toInt() and 3.inv())
        var t = lt
        if (t == null || t.w != w || t.h != h) {
            t?.release(); t = GlUtil.Target(w, h); lookTarget = t
            if (lookPbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(lookPbo), 0)
            val id = IntArray(1); GLES30.glGenBuffers(1, id, 0); lookPbo = id[0]
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, lookPbo)
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, w * h * 4, null, GLES30.GL_STREAM_READ)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            lookBuffer = null
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.fbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glDisable(GLES30.GL_BLEND)
        // drawn upside down on purpose: rows are read back from the bottom, so the picture comes out upright
        oesProgram?.draw(sink.texture, sink.matrix, DrawPlan(0f, 0f, w.toFloat(), h.toFloat(), 0f, 1f, 1f, 0f), turn, w, h, 0f, 0f, 0, 1f)
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, lookPbo)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            lookPending = 1
        } else {
            val d = lookBuffer ?: ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()).also { lookBuffer = it }
            d.rewind()
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, d)
            give(finder, d, w, h)
        }
    }

    private fun give(finder: FaceFinder, pixels: ByteBuffer, w: Int, h: Int) {
        var bmp = lookBitmap
        if (bmp == null || bmp.width != w || bmp.height != h) { bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); lookBitmap = bmp }
        pixels.rewind()
        bmp.copyPixelsFromBuffer(pixels)
        finding = true
        finder.find(bmp) { f ->
            if (f != null) { face = f.after(face); faceAt = SystemClock.uptimeMillis() }
            finding = false
        }
    }

    private fun releaseLook() {
        frameProgram?.release(); frameProgram = null
        runCatching { glowFrames?.release() }; glowFrames = null; glowFailed = false
        beautyProgram?.release(); beautyProgram = null
        beautyTarget?.release(); beautyTarget = null; beautyTexture = 0
        lookTarget?.release(); lookTarget = null
        if (lookPbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(lookPbo), 0)
        lookPbo = 0
        tags.values.forEach { it.second.delete() }; tags.clear()
    }

    // ------------------------------------------------------------------ voice delay (video side)

    /**
     * Holds a source's picture back by [ms] milliseconds, so the facecam stays in step with the
     * microphone when both wait for the (later) game picture. Frames are kept in a small ring of
     * GPU pictures, at most 30 a second and 720 px on the short side. 0 = live, no memory used.
     */
    fun setDelay(sourceId: String, ms: Int) { delayMs[sourceId] = ms.coerceIn(0, 1000) }

    private val delayMs = ConcurrentHashMap<String, Int>()

    private class Ring {
        var tex = IntArray(0)
        var fbo = 0
        var w = 0; var h = 0
        var head = -1
        var filled = 0
        var count = 0
        var step = 1
        var calls = 0L
    }
    private val rings = HashMap<String, Ring>()   // GL thread only

    private fun releaseRing(r: Ring) {
        if (r.tex.isNotEmpty()) GLES30.glDeleteTextures(r.tex.size, r.tex, 0)
        if (r.fbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(r.fbo), 0)
        r.tex = IntArray(0); r.fbo = 0
    }

    private fun updateRings() {
        val prog = oesProgram ?: return
        for ((id, ms) in delayMs) {
            val sink = sinks[id]
            if (ms <= 0 || sink == null || !sink.hasFrame || sink.contentW <= 0 || sink.contentH <= 0) {
                rings.remove(id)?.let(::releaseRing); continue
            }
            val fps = format.fps.coerceIn(10, 60)
            val step = (fps + 29) / 30
            val captureFps = fps / step
            val frames = ((ms * captureFps + 500) / 1000).coerceIn(1, 30)
            val k = min(1f, 720f / min(sink.contentW, sink.contentH))
            val w = (sink.contentW * k).toInt() and 1.inv()
            val h = (sink.contentH * k).toInt() and 1.inv()
            var r = rings[id]
            if (r == null || r.w != w || r.h != h || r.count != frames + 1 || r.step != step) {
                r?.let(::releaseRing)
                r = Ring().also { rr ->
                    rr.w = w; rr.h = h; rr.count = frames + 1; rr.step = step
                    rr.tex = IntArray(rr.count)
                    GLES30.glGenTextures(rr.count, rr.tex, 0)
                    for (t in rr.tex) {
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
                        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                    }
                    val ids = IntArray(1); GLES30.glGenFramebuffers(1, ids, 0); rr.fbo = ids[0]
                }
                rings[id] = r
            }
            if (r.calls++ % r.step != 0L) continue
            r.head = (r.head + 1) % r.count
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, r.fbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, r.tex[r.head], 0)
            GLES30.glViewport(0, 0, w, h)
            GLES30.glDisable(GLES30.GL_BLEND)
            val whole = DrawPlan(0f, 0f, w.toFloat(), h.toFloat(), 0f, 0f, 1f, 1f)
            if (id == SourceIds.FACECAM && beautyTexture != 0) bitmapProgram?.draw(beautyTexture, identity, whole, 0, w, h, 0f, 0f, 0, 1f, flipY = true)
            else prog.draw(sink.texture, sink.matrix, whole, 0, w, h, 0f, 0f, 0, 1f)
            r.filled = min(r.filled + 1, r.count)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** The held-back picture to show for a source now, or 0 when it is shown live. */
    private fun delayedTexture(sourceId: String): Int {
        val r = rings[sourceId] ?: return 0
        if (r.filled == 0 || r.tex.isEmpty()) return 0
        // until the ring has filled, show the oldest frame so far (the delay builds up smoothly)
        val back = r.filled - 1
        return r.tex[((r.head - back) % r.count + r.count) % r.count]
    }

    // ------------------------------------------------------------------ black-bar finder

    private var probeFbo = 0
    private var probeTex = 0
    private var probePbo = 0
    private var probePending: String? = null
    private var probeTurn = 0

    /**
     * Once a second, for each live source shown with "remove black bars" on, draws its newest
     * frame into a tiny 64 x 64 picture and finds the area that is not black. Mirroring senders
     * often pad their picture with black; that padding is then left out of Fit and Fill.
     */
    private fun probeTrims() {
        val prog = oesProgram ?: return
        val s = scene ?: return
        val wanted = s.layers.filter { it.kind == LayerKind.VIDEO && it.visible && it.autoTrim }.map { it.sourceId }.toSet()
        if (wanted.isEmpty()) return
        try {
            egl.makeCurrent()
            if (probeFbo == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0); probeTex = ids[0]
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, probeTex)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, PROBE, PROBE, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
                GLES30.glGenFramebuffers(1, ids, 0); probeFbo = ids[0]
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, probeFbo)
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, probeTex, 0)
            }
            // Read last second's picture first. It was copied into a pixel buffer a second ago, so
            // the graphics chip finished long ago and reading it never makes the render loop wait.
            if (probePbo == 0) {
                val ids = IntArray(1)
                GLES30.glGenBuffers(1, ids, 0); probePbo = ids[0]
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, probePbo)
                GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, PROBE * PROBE * 4, null, GLES30.GL_STREAM_READ)
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            }
            probePending?.let { id ->
                probePending = null
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, probePbo)
                val mapped = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, PROBE * PROBE * 4, GLES30.GL_MAP_READ_BIT) as? ByteBuffer
                if (mapped != null) {
                    val sink = sinks[id]
                    if (sink != null && sink.hasFrame) learnFrom(mapped.order(ByteOrder.nativeOrder()), sink)
                    GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                }
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            }
            // then copy this second's picture of one source (they take turns) into the pixel buffer
            val list = wanted.filter { sinks[it]?.hasFrame == true }
            if (list.isEmpty()) return
            val id = list[(probeTurn++ % list.size)]
            val sink = sinks[id] ?: return
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, probeFbo)
            GLES30.glViewport(0, 0, PROBE, PROBE)
            GLES30.glDisable(GLES30.GL_BLEND)
            val full = DrawPlan(0f, 0f, PROBE.toFloat(), PROBE.toFloat(), 0f, 0f, 1f, 1f)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            prog.draw(sink.texture, sink.matrix, full, 0, PROBE, PROBE, 0f, 0f, 0, 1f)
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, probePbo)
                GLES30.glReadPixels(0, 0, PROBE, PROBE, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                probePending = id
            } else {
                // Android 6 has no pixel-buffer read in Java: read directly (a short wait, once a second)
                val direct = ByteBuffer.allocateDirect(PROBE * PROBE * 4).order(ByteOrder.nativeOrder())
                GLES30.glReadPixels(0, 0, PROBE, PROBE, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, direct)
                learnFrom(direct, sink)
            }
        } catch (e: Exception) {
            Log.w(TAG, "black-bar probe", e)
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** Finds the part of a 64 x 64 copy of the picture that isn't black and tells the source. */
    private fun learnFrom(buf: ByteBuffer, sink: Sink) {
        var minX = PROBE; var maxX = -1; var minY = PROBE; var maxY = -1
        for (y in 0 until PROBE) for (x in 0 until PROBE) {
            val i = (y * PROBE + x) * 4
            val r = buf.get(i).toInt() and 0xFF
            val g = buf.get(i + 1).toInt() and 0xFF
            val b = buf.get(i + 2).toInt() and 0xFF
            if (max(r, max(g, b)) > 22) {
                val py = PROBE - 1 - y   // GL rows start at the bottom; the picture's top is row 0
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (py < minY) minY = py; if (py > maxY) maxY = py
            }
        }
        if (maxX >= 0) sink.learnContent(minX / PROBE.toFloat(), minY / PROBE.toFloat(),
            (maxX + 1) / PROBE.toFloat(), (maxY + 1) / PROBE.toFloat())
    }

    private fun radius(layer: Layer, plan: DrawPlan, scale: Float) = when (layer.shape) {
        Shape.RECTANGLE -> 0f
        Shape.ROUNDED -> layer.cornerRadius * scale
        Shape.CIRCLE -> min(plan.width, plan.height) / 2f
    }

    private data class TextKey(val style: TextStyle, val w: Int, val h: Int)

    private fun textImage(layer: Layer, style: TextStyle, canvasW: Int, canvasH: Int): GlImage {
        val key = TextKey(style, (layer.box.width * canvasW).toInt(), (layer.box.height * canvasH).toInt())
        texts[layer.id]?.let { (k, img) -> if (k == key) return img else img.delete() }
        val bmp = TextRenderer.render(style, key.w, key.h)
        val img = GlImage.upload(bmp)
        bmp.recycle()
        texts[layer.id] = key to img
        return img
    }

    private fun <T> runSync(block: () -> T): T {
        if (Thread.currentThread() == thread) return block()
        val task = FutureTask(block)
        handler.post(task)
        return task.get()
    }

    // ------------------------------------------------------------------ helpers

    private class GlImage(val texture: Int, val width: Int, val height: Int) {
        fun delete() = GLES30.glDeleteTextures(1, intArrayOf(texture), 0)

        companion object {
            fun upload(bitmap: Bitmap): GlImage {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                // GLUtils uploads premultiplied RGBA, row 0 at t = 0, which matches the shader
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
                return GlImage(ids[0], bitmap.width, bitmap.height)
            }
        }
    }

    /** A live input: GL texture + SurfaceTexture + the Surface a producer writes into. GL thread. */
    private inner class Sink : FrameSink {
        val texture: Int
        private val st: SurfaceTexture
        override val surface: Surface
        val matrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        @Volatile var contentW = 0; private set
        @Volatile var contentH = 0; private set
        @Volatile var hasFrame = false; private set
        /** Goes up with every new picture. */
        var frameId = 0L; private set
        @Volatile private var pending = 0
        @Volatile private var arrived = 0
        @Volatile private var windowStart = SystemClock.uptimeMillis()
        @Volatile override var fps = 0f; private set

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
            st.setOnFrameAvailableListener({ pending++; arrived++ }, handler)
            surface = Surface(st)
        }

        /** Part of the picture that is not black padding, learned by [probeTrims]; null = all of it. */
        @Volatile var trim: NRect? = null; private set
        private var seen: FloatArray? = null

        fun learnContent(l: Float, t: Float, r: Float, b: Float) {
            // only ever grows until the picture changes size, so dark scenes never zoom in
            val s = seen?.let { floatArrayOf(min(it[0], l), min(it[1], t), max(it[2], r), max(it[3], b)) } ?: floatArrayOf(l, t, r, b)
            seen = s
            fun side(v: Float) = if (v < 0.025f) 0f else v.coerceAtMost(0.42f)
            val left = side(s[0]); val top = side(s[1])
            val right = 1f - side(1f - s[2]); val bottom = 1f - side(1f - s[3])
            trim = if (left == 0f && top == 0f && right == 1f && bottom == 1f) null else NRect(left, top, right, bottom)
        }

        override fun setContentSize(width: Int, height: Int, bufferWidth: Int, bufferHeight: Int) {
            if (width != contentW || height != contentH) { trim = null; seen = null }
            contentW = width; contentH = height
            if (bufferWidth > 0 && bufferHeight > 0) st.setDefaultBufferSize(bufferWidth, bufferHeight)
        }

        /** Consumes queued buffers so the texture shows the newest one. */
        fun latch() {
            var n = pending.coerceAtMost(4)
            pending = 0
            while (n-- > 0) {
                try { st.updateTexImage() } catch (e: Exception) { Log.w(TAG, "updateTexImage", e); return }
                st.getTransformMatrix(matrix)
                frameId++
                hasFrame = true
            }
        }

        // keeps the last known size: Fit and Fill then never fall back to stretching while a source reconnects
        override fun clearFrame() { hasFrame = false; trim = null; seen = null }

        fun rollFps(now: Long) {
            fps = arrived * 1000f / (now - windowStart).coerceAtLeast(1)
            arrived = 0; windowStart = now
        }

        fun release() {
            surface.release(); st.release()
            GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
        }
    }

    private companion object {
        const val TAG = "Compositor"
        const val PROBE = 64
    }
}
