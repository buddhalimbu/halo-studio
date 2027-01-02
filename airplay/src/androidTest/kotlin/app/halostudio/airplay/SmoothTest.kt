package app.halostudio.airplay

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.halostudio.compositor.Compositor
import app.halostudio.core.FitMode
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.NRect
import app.halostudio.core.Orientation
import app.halostudio.core.OutputFormat
import app.halostudio.core.Resolution
import app.halostudio.core.Scene
import app.halostudio.core.SourceIds
import app.halostudio.streaming.BroadcastEngine
import io.github.jqssun.airplay.renderer.VideoRenderer
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.util.Collections
import java.util.Random

/**
 * Feeds pictures with a number in them, as an iPhone would send them over a Wi-Fi that delivers in bursts,
 * through the real decoder and the real drawing, and looks which numbers come out.
 */
class SmoothTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    private fun clip(fps: Int): List<ByteArray> = DataInputStream(ins.context.assets.open("numbers$fps.bin").buffered()).use { s ->
        val l = ArrayList<ByteArray>()
        while (true) { val n = try { s.readInt() } catch (e: java.io.EOFException) { break }; l += ByteArray(n).also { s.readFully(it) } }
        l
    }

    private fun scene(bars: Boolean) = Scene("t", "t", Orientation.LANDSCAPE, listOf(Layer("g", "g", LayerKind.VIDEO, SourceIds.GAME, NRect.FULL, fit = FitMode.FIT, blurBars = bars)))

    private fun play(src: Int, c: Compositor, soft: Boolean, late: (Int, Random) -> Double) {
        val sink = c.sinkFor(SourceIds.GAME)
        val v = VideoRenderer(ins.targetContext)
        v.onPaced = sink::paced
        v.softwareOnly = soft
        v.selectDecoders(1920, 1080, src, null)
        v.setSurface(sink.surface)
        v.setResolution(640, 304); sink.setContentSize(640, 304)
        v.startSession()
        val rnd = Random(3); val t0 = System.nanoTime() + 100_000_000L; var before = 0L
        clip(src).forEachIndexed { i, d ->
            if (i % (src * 2) == src) Log.i("SMOOTH", "  at $i: arriving %.1f, drawn %s, decoder in %d out %d".format(sink.fps, c.stats.value, v.frameCount, v.shownFrames))
            val at = maxOf(before, t0 + (i * 1e9 / src + late(i, rnd) * 1e6).toLong()); before = at
            while (true) { val w = at - System.nanoTime(); if (w <= 0) break; Thread.sleep(w / 1_000_000, (w % 1_000_000).toInt()) }
            v.feedFrame(d, 5_000_000_000L + (i * 1e9 / src).toLong(), false)
        }
        Thread.sleep(300)
        Log.i("SMOOTH", "decoder ${v.codecName}, lost at the input ${v.droppedFrames}, came out ${v.shownFrames}")
        v.clearSurface(sink.surface); v.release()
    }

    private val calm = { _: Int, r: Random -> r.nextDouble() * 3 }
    private val bursts = { i: Int, r: Random -> (2 - i % 3) * 16.0 + r.nextDouble() * 3 }

    private fun numbers(name: String, src: Int, out: Int, soft: Boolean = true, late: (Int, Random) -> Double): Double {
        val seen = Collections.synchronizedList(ArrayList<Pair<Long, Int>>())
        val t = HandlerThread("reader").apply { start() }
        val r = ImageReader.newInstance(1280, 720, PixelFormat.RGBA_8888, 4)
        r.setOnImageAvailableListener({ x ->
            val i = x.acquireNextImage() ?: return@setOnImageAvailableListener
            val p = i.planes[0]; val b = p.buffer
            var n = 0
            // the 640 x 304 picture stands in the middle, twice as large: 56 px of blur above and below it
            for (k in 0 until 10) if (b.get((56 + 200) * p.rowStride + (k * 64 + 32) * 2 * p.pixelStride).toInt() and 255 > 120) n = n or (1 shl k)
            seen += i.timestamp to n
            i.close()
        }, Handler(t.looper))
        val c = Compositor()
        c.setFormat(OutputFormat(Orientation.LANDSCAPE, Resolution.HD_720, out)); c.scene = scene(false)
        c.setEncoderSurface(r.surface); c.start()
        play(src, c, soft, late)
        val stats = c.stats.value
        c.setEncoderSurface(null); c.stop(); c.release(); r.close(); t.quitSafely()
        val l = seen.toList().drop(out * 3).filter { it.second in 1 until src * 15 - 20 }
        val step = (src / out).coerceAtLeast(1)
        val steps = l.zipWithNext { a, b -> b.second - a.second }
        val bad = steps.count { it != step } * 100.0 / steps.size.coerceAtLeast(1)
        Log.i("SMOOTH", "all ${seen.size}: " + seen.toList().drop(seen.size / 2).take(60).joinToString(" ") { "${it.second}" })
        Log.i("SMOOTH", "%-7s %d -> %d: %d frames, uneven %.1f%%, steps %s, drawing %.1f fps, skipped %d".format(name, src, out, l.size, bad,
            steps.groupingBy { it }.eachCount().toSortedMap(), stats.renderFps, stats.droppedFrames))
        return bad
    }

    @Test fun evenPictures() {
        val a = numbers("calm", 30, 30, late = calm); val b = numbers("bursts", 30, 30, late = bursts); val c = numbers("bursts", 60, 30, late = bursts)
        numbers("virtual", 30, 30, false, calm)
        numbers("bursts", 60, 60, late = bursts)   // only for the log: the virtual phone has no graphics chip
        assertTrue("$a $b $c", a < 12 && b < 12 && c < 12)
    }

    @Test fun recordsToAFile() {
        val f = File(ins.targetContext.filesDir, "smooth.mp4")
        val c = Compositor(); val e = BroadcastEngine()
        c.setFormat(OutputFormat(Orientation.LANDSCAPE, Resolution.HD_720, 30)); c.scene = scene(true)
        val s = e.start(BroadcastEngine.Settings(1280, 720, 30), emptyList(), null, f.absolutePath)
        c.setEncoderSurface(s); c.start()
        val pcm = ShortArray(882); var on = true
        val sound = Thread { while (on) { e.onPcm(pcm, 441, System.nanoTime() / 1000); Thread.sleep(10) } }.apply { start() }
        play(30, c, true, bursts)
        on = false; sound.join()
        c.setEncoderSurface(null); e.stop(); e.release(); c.stop(); c.release()
        Log.i("SMOOTH", "recorded ${f.length()} bytes")
        assertTrue(f.length() > 100_000)
    }
}
