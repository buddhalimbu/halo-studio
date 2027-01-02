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
import app.halostudio.core.FramePicker
import app.halostudio.core.FrameSink
import app.halostudio.core.NRect
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.OutputFormat
import app.halostudio.core.Scene
import app.halostudio.core.Shape
import app.halostudio.core.SourceIds
import app.halostudio.core.TextStyle
import app.halostudio.core.BannerMove
import app.halostudio.core.Bar
import app.halostudio.core.FacecamFrame
import app.halostudio.core.FullFace
import app.halostudio.core.FullLook
import app.halostudio.core.GreenCloth
import app.halostudio.core.FullShow
import app.halostudio.core.FrameStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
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
    /** The facecam is big for a while: drawn from [scene], which itself stays as it is. */
    @Volatile var full: FullShow? = null
    /** Its format, fill and place; may change while it is big. */
    @Volatile var fullLook = FullLook()
    /** Cuts the person out of the live camera picture; never part of the scene. */
    @Volatile var cloth: GreenCloth? = null
    private var softIds = emptySet<String>()   // GL thread only
    private var soft = 0f
    private var bar: Bar? = null   // the banner on its way, GL thread only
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

    /** The next picture of a moving GIF banner, drawn into the same texture. Returns after [bitmap] has been read. */
    fun updateImage(sourceId: String, bitmap: Bitmap, wanted: () -> Boolean) = runSync {
        if (!wanted()) return@runSync
        val now = images[sourceId]
        if (now != null && now.width == bitmap.width && now.height == bitmap.height) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, now.texture)
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        } else { images.remove(sourceId)?.delete(); images[sourceId] = GlImage.upload(bitmap) }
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

    /** Stops drawing and gives back the memory that is only needed while it runs. */
    fun stop() = runSync {
        running = false
        handler.removeCallbacks(tick)
        egl.makeCurrent()
        rings.values.forEach(::releaseRing); rings.clear()
        texts.values.forEach { it.second.delete() }; texts.clear()
        releaseLook()
    }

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
        sinks.values.forEach { it.latch(ptsNs) }
        updateRings()
        val own = scene ?: return
        val f = format
        val s = shown(own, f)

        if (encoderSurface != EGL14.EGL_NO_SURFACE) {
            egl.makeCurrent(encoderSurface)
            GLES30.glViewport(0, 0, f.width, f.height)
            drawScene(s, f.width, f.height, intArrayOf(0, 0, f.width, f.height))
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
            drawScene(s, f.width, f.height, vp)
            egl.swap(previewSurface)
        }
    }

    private var view = IntArray(4)   // where the canvas is being drawn: x, y, width, height from the bottom left

    /**
     * Draws only the part of [box] that [pic] leaves free, as up to four strips. The blur there is by far the
     * dearest thing on the canvas, and behind the picture nobody sees it. [over] = how far it reaches under the picture.
     */
    private fun around(box: DrawPlan, pic: DrawPlan, over: Float, w: Int, h: Int, draw: () -> Unit) {
        val kx = view[2] / w.toFloat(); val ky = view[3] / h.toFloat()
        val l = max(0f, box.x0); val t = max(0f, box.y0); val r = min(w.toFloat(), box.x1); val b = min(h.toFloat(), box.y1)
        val il = min(pic.x0 + over, r); val ir = max(pic.x1 - over, l); val top = min(pic.y0 + over, b); val bottom = max(pic.y1 - over, t)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        for (k in 0..3) {
            val x0 = if (k == 1) max(ir, il) else l; val x1 = if (k == 0) il else r
            val y0 = if (k == 3) max(bottom, top) else if (k == 2) t else top; val y1 = if (k == 2) top else if (k == 3) b else bottom
            val sx0 = kotlin.math.floor(view[0] + (if (k >= 2) l else x0) * kx).toInt(); val sx1 = kotlin.math.ceil(view[0] + (if (k >= 2) r else x1) * kx).toInt()
            val sy0 = kotlin.math.floor(view[1] + view[3] - y1 * ky).toInt(); val sy1 = kotlin.math.ceil(view[1] + view[3] - y0 * ky).toInt()
            if (sx1 <= sx0 || sy1 <= sy0 || (if (k >= 2) y1 - y0 else x1 - x0) < 0.5f) continue
            GLES30.glScissor(sx0, sy0, sx1 - sx0, sy1 - sy0)
            draw()
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    /** The user's scene, or the same one with a big facecam. */
    private fun shown(own: Scene, f: OutputFormat): Scene {
        softIds = emptySet(); soft = 0f; bar = null
        val now = SystemClock.uptimeMillis()
        val show = full
        val wide = sinks[SourceIds.FACECAM]?.let { it.wide && it.hasFrame } ?: false
        if (show == null && !wide) return own
        val turned = own.layers.firstOrNull { it.sourceId == SourceIds.FACECAM }?.let { it.rotation % 180 != 0 } ?: false
        val a = pictureAspect(SourceIds.FACECAM, false)?.let { if (turned) 1f / it else it }
            ?: images[SourceIds.FACECAM_PHOTO]?.let { it.width.toFloat() / it.height } ?: 0f
        val usual = if (wide) FullFace.normal(own, a) else own
        if (show == null) return usual
        if (show.closed(now)) { full = null; return usual }
        val v = FullFace.view(usual, show.style, show.amount(now), show.move == BannerMove.TOP, a, f.width.toFloat() / f.height, fullLook, wide, fades = false)
        softIds = v.softIds; soft = v.soft
        return FullFace.bar(v.scene, show.bar(now).also { bar = it })
    }

    private fun drawScene(s: Scene, w: Int, h: Int, vp: IntArray) {
        view = vp
        val bg = s.background
        GLES30.glClearColor(((bg shr 16) and 0xFF) / 255f, ((bg shr 8) and 0xFF) / 255f, (bg and 0xFF) / 255f, 1f)
        // clear only the viewport area (scissor) so preview letterbox bars stay dark grey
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
                            flipY = true, live = true)
                        drawLook(layer, sink.contentW, sink.contentH, w, h, scale, live = true)
                    } else if (layer.visible && sink != null && sink.hasFrame) {
                        drawPicture(layer, oesProgram, sink.texture, sink.matrix, sink.contentW, sink.contentH, w, h, scale, sink.trim, live = true)
                        drawLook(layer, sink.contentW, sink.contentH, w, h, scale, live = true)
                    } else if (layer.sourceId == SourceIds.FACECAM) {
                        // facecam hidden or camera off: show the chosen photo in the same box and shape
                        val photo = images[SourceIds.FACECAM_PHOTO] ?: continue
                        val asPhoto = layer.copy(crop = NRect.FULL, zoom = 1f, panX = 0f, panY = 0f, rotation = 0,
                            mirror = false, autoTrim = false)
                        drawPicture(asPhoto, bitmapProgram, photo.texture, identity, photo.width, photo.height, w, h, scale, null)
                        drawLook(asPhoto, photo.width, photo.height, w, h, scale)
                    }
                }
                LayerKind.IMAGE -> {
                    if (!layer.visible) continue
                    val moving = if (layer.sourceId == SourceIds.BANNER) sinks[SourceIds.BANNER_MOVING] else null
                    if (moving != null && moving.hasFrame) {
                        drawPicture(layer.copy(autoTrim = false),
                            oesProgram, moving.texture, moving.matrix, moving.contentW, moving.contentH, w, h, scale, null)
                        continue
                    }
                    val img = images[layer.sourceId] ?: continue
                    drawPicture(layer.copy(autoTrim = false),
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
        w: Int, h: Int, scale: Float, trim: NRect?, flipY: Boolean? = null, live: Boolean = false,
    ) {
        // light wipe and flip of the banner
        val b = bar?.takeIf { layer.sourceId == SourceIds.BANNER && it.v < 1f }
        val wipe = if (b?.move == BannerMove.WIPE) max(0.001f, FullFace.ease(b.v)) else 0f
        val fold = if (b?.move == BannerMove.FLIP) 1f - FullFace.ease(b.v) else 0f
        val foldTop = (layer.box.top + layer.box.bottom) / 2f <= 0.5f
        val prog = program ?: return
        var l = layer
        if (trim != null && l.autoTrim && l.rotation == 0) l = l.copy(crop = within(trim, l.crop))
        val border = l.borderWidth * scale
        val cut = cloth?.takeIf { live && it.on && l.sourceId == SourceIds.FACECAM }
        if (cut != null) {
            // nothing of the box is left to see: no corners, no border and no blurred bars
            val plan = Geometry.plan(l, srcW, srcH, w, h)
            prog.draw(texture, matrix, plan, l.rotation, w, h, 0f, 0f, 0, l.opacity, flipY = flipY ?: program === oesProgram,
                cloth = cut, linePx = (min(plan.width, plan.height) * 0.014f).coerceIn(4f * scale, 14f * scale))
            return
        }
        // behind a big facecam: the same picture, blurred and darker
        if (soft > 0f && l.id in softIds) {
            val plan = Geometry.plan(if (l.fit == FitMode.FIT && l.blurBars) l.copy(fit = FitMode.FILL) else l, srcW, srcH, w, h)
            if (soft < 1f) prog.draw(texture, matrix, Geometry.plan(l, srcW, srcH, w, h), l.rotation, w, h, radius(l, plan, scale), border, l.borderColor, l.opacity,
                flipY = flipY ?: program === oesProgram)
            prog.draw(texture, matrix, plan, l.rotation, w, h, radius(l, plan, scale), 0f, 0, l.opacity * soft,
                blur = 0.045f, dim = 0.45f, flipY = flipY ?: program === oesProgram)
            return
        }
        if (l.fit == FitMode.FIT && l.blurBars && srcW > 0 && srcH > 0) {
            val box = Geometry.plan(l.copy(fit = FitMode.FILL), srcW, srcH, w, h)
            val pic = Geometry.plan(l, srcW, srcH, w, h)
            if (pic.width < box.width - 1f || pic.height < box.height - 1f) {
                val inner = if (l.shape == Shape.RECTANGLE) 0f else min(radius(l, box, scale), min(pic.width, pic.height) / 2f)
                val bars = {
                    prog.draw(texture, matrix, box, l.rotation, w, h, radius(l, box, scale), border, l.borderColor, l.opacity,
                        blur = 0.06f, dim = 0.4f, flipY = flipY ?: program === oesProgram, wipe = wipe, fold = fold, foldTop = foldTop)
                }
                // a live picture hides what is behind it; a still one may be see-through
                if (live && l.opacity >= 1f && wipe == 0f && fold == 0f) around(box, pic, inner + 1f, w, h, bars) else bars()
                prog.draw(texture, matrix, pic, l.rotation, w, h, inner, 0f, 0, l.opacity,
                    flipY = flipY ?: program === oesProgram, wipe = wipe, fold = fold, foldTop = foldTop)
                return
            }
        }
        val plan = Geometry.plan(l, srcW, srcH, w, h)
        prog.draw(texture, matrix, plan, l.rotation, w, h, radius(l, plan, scale), border, l.borderColor, l.opacity,
            flipY = flipY ?: program === oesProgram, wipe = wipe, fold = fold, foldTop = foldTop)
    }

    /** [inner] is a crop inside the picture; [outer] the part of the picture that is not black bars. */
    private fun within(outer: NRect, inner: NRect) = NRect(
        outer.left + inner.left * outer.width, outer.top + inner.top * outer.height,
        outer.left + inner.right * outer.width, outer.top + inner.bottom * outer.height)

    // ------------------------------------------------------------------ facecam frame and name tag

    private var lineFrames: LineFrames? = null
    private var framesFailed = false
    private val tags = HashMap<String, Pair<String, GlImage>>()   // GL thread only

    /** The frame and name tag of a facecam, on top of its picture and exactly as large. */
    private fun drawLook(layer: Layer, srcW: Int, srcH: Int, w: Int, h: Int, scale: Float, live: Boolean = false) {
        val cut = live && cloth?.on == true && layer.sourceId == SourceIds.FACECAM
        val f = if (cut) layer.frame.copy(style = FrameStyle.NONE) else layer.frame   // a person without a box has no frame; the name tag stays
        if (f.isNone) return
        val barred = layer.fit == FitMode.FIT && layer.blurBars
        val box = Geometry.plan(if (barred) layer.copy(fit = FitMode.FILL) else layer, srcW, srcH, w, h)
        val round = radius(layer, box, scale)
        if (f.style == FrameStyle.CUSTOM) {
            images[SourceIds.FACECAM_FRAME]?.let {
                bitmapProgram?.draw(it.texture, identity, box.copy(u0 = 0f, v0 = 0f, u1 = 1f, v1 = 1f), 0, w, h, 0f, 0f, 0, layer.opacity)
            }
        } else if (f.style.drawn && !framesFailed) {
            runCatching {
                val p = lineFrames ?: LineFrames().also { lineFrames = it }
                // an hour is a whole number of rounds at every speed, so nothing jumps when it starts again
                p.draw(f, box, round, w, h, layer.opacity, (SystemClock.uptimeMillis() % 3_600_000L) / 1000f)
            }.onFailure {
                framesFailed = true
                Trail.mark("Compositor: frames failed: ${it.message}")
                Log.e(TAG, "frames failed", it)
            }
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
            val y = min(box.y1 - img.height * 0.6f, h - img.height - 2f * scale)
            bitmapProgram?.draw(img.texture, identity, DrawPlan(x, y, x + img.width, y + img.height, 0f, 0f, 1f, 1f), 0, w, h, 0f, 0f, 0, layer.opacity)
        }
    }

    private fun releaseLook() {
        runCatching { lineFrames?.release() }; lineFrames = null; framesFailed = false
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
            val k = min(1f, (if (sink.wide) 960f else 720f) / min(sink.contentW, sink.contentH))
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
            prog.draw(sink.texture, sink.matrix, whole, 0, w, h, 0f, 0f, 0, 1f)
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

    /** The small picture that sources are copied into to look at their colours. GL thread. */
    private fun probeTarget() {
        if (probeFbo != 0) return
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

    /** Looks for the cloth in what the camera shows right now; [done] gets its colour, or null. */
    fun findCloth(done: (Int?) -> Unit) {
        handler.post {
            val sink = sinks[SourceIds.FACECAM]
            val prog = oesProgram
            if (sink == null || !sink.hasFrame || prog == null) { done(null); return@post }
            val found = runCatching {
                egl.makeCurrent()
                probeTarget()
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, probeFbo)
                GLES30.glViewport(0, 0, PROBE, PROBE)
                GLES30.glDisable(GLES30.GL_BLEND)
                prog.draw(sink.texture, sink.matrix, DrawPlan(0f, 0f, PROBE.toFloat(), PROBE.toFloat(), 0f, 0f, 1f, 1f), 0, PROBE, PROBE, 0f, 0f, 0, 1f)
                val b = ByteBuffer.allocateDirect(PROBE * PROBE * 4).order(ByteOrder.nativeOrder())
                GLES30.glReadPixels(0, 0, PROBE, PROBE, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
                GreenCloth.find(IntArray(PROBE * PROBE) { i ->
                    (b.get(i * 4).toInt() and 255 shl 16) or (b.get(i * 4 + 1).toInt() and 255 shl 8) or (b.get(i * 4 + 2).toInt() and 255)
                })
            }.onFailure { Log.w(TAG, "cloth", it) }.getOrNull()
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            done(found)
        }
    }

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
            probeTarget()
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
        @Volatile var wide = false; private set
        override fun setWide(wide: Boolean) { this.wide = wide }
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

        /** When the pictures that are on their way are to be shown, oldest first; only from sources that say so. */
        private val dues = ConcurrentLinkedQueue<Long>()
        private val picker = FramePicker()
        private var shownDue = 0L
        override fun paced(dueNs: Long) { dues.add(dueNs) }

        /** Takes the pictures that belong to the frame drawn for [tickNs], so the texture shows the right one. */
        fun latch(tickNs: Long) {
            if (pending > 0 && dues.isNotEmpty()) return latchPaced(tickNs)
            if (shownDue != 0L && pending == 0) { picker.shown(shownDue, tickNs); return }
            var n = pending.coerceAtMost(4)
            pending = 0
            while (n-- > 0) if (!take()) return
            shownDue = 0L
        }

        private fun take(): Boolean {
            try { st.updateTexImage() } catch (e: Exception) { Log.w(TAG, "updateTexImage", e); return false }
            st.getTransformMatrix(matrix)
            frameId++
            hasFrame = true
            return true
        }

        private fun latchPaced(tickNs: Long) {
            while (pending > 0) {
                val due = dues.peek() ?: break
                // never leave so many waiting that the decoder has nothing left to draw into
                if (pending < 4 && !picker.ready(due, tickNs)) break
                pending--
                if (!take()) { dues.poll(); return }
                // the picture says itself when it was due; if one got lost on the way, its time goes too
                val own = st.timestamp
                if (dues.any { it == own }) while (dues.peek() != own) dues.poll()
                shownDue = dues.poll() ?: due
                picker.taken(shownDue)
            }
            while (dues.size > 64) dues.poll()
            if (shownDue != 0L) picker.shown(shownDue, tickNs)
        }

        // keeps the last known size: Fit and Fill then never fall back to stretching while a source reconnects
        override fun clearFrame() { hasFrame = false; trim = null; seen = null; dues.clear(); shownDue = 0L }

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
