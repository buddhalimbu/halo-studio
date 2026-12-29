package app.halostudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.graphics.PorterDuff
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import app.halostudio.compositor.Compositor
import app.halostudio.core.SourceIds
import app.halostudio.core.Trail
import java.io.File
import java.util.concurrent.Executors

/**
 * Plays the user's MP4 or GIF banner in a loop, without sound. The banner's first picture is also kept as
 * banner.png, the same file a still banner uses: that one shows while the movement is off or can't play.
 */
class MovingBanner(private val context: Context, private val compositor: Compositor) {
    private val video = File(context.filesDir, "banner.mp4")
    private val gif = File(context.filesDir, "banner.gif")
    private val still = File(context.filesDir, "banner.png")
    /** One after another, so a new banner never starts before the old one has let go of the decoder. */
    private val work = Executors.newSingleThreadExecutor { Thread(it, "MovingBanner") }
    @Volatile private var round = 0
    @Volatile private var playing = false
    /** A new file is being put in place. */
    @Volatile private var taking = false

    /** The chosen banner can move. */
    val exists get() = video.exists() || gif.exists()

    /** Main thread. Doing it twice changes nothing. */
    fun play(on: Boolean) {
        if (on == playing || taking) return
        playing = on
        val mine = ++round
        if (on) work.execute { run(mine) } else work.execute { if (mine == round) showStill() }
    }

    /** A still banner was picked: nothing may draw over it any more. */
    fun forget() { playing = false; round++; video.delete(); gif.delete() }

    /** Copies the picked file. Any thread but the main one. Returns null when it's fine, or what is wrong. */
    fun take(uri: Uri): String? {
        val part = File(context.filesDir, "banner.part")
        taking = true
        try {
            var size = 0L
            (context.contentResolver.openInputStream(uri) ?: return "This file can't be opened.").use { i ->
                part.outputStream().use { o ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        val n = i.read(b); if (n < 0) break
                        size += n
                        if (size > MAX_BYTES) return "This banner is too big. Use one below 100 MB."
                        o.write(b, 0, n)
                    }
                }
            }
            val moves = isGif(part)
            val first = (if (moves) gifMovie(part)?.let { picture(it).apply { drawGif(it, this, 0) } } else firstPicture(part))
                ?: return "This phone can't play this banner. Try an MP4 or a GIF."
            playing = false; round++
            work.submit {}.get()   // the old one has stopped
            video.delete(); gif.delete()
            still.outputStream().use { first.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!part.renameTo(if (moves) gif else video)) return "There isn't enough free space on this phone."
            compositor.setImage(SourceIds.BANNER, first)
            return null
        } catch (t: Throwable) {
            Log.w(TAG, "can't take the banner", t)
            return "This file can't be opened."
        } finally { part.delete(); taking = false }
    }

    private fun showStill() { if (still.exists()) BitmapFactory.decodeFile(still.path)?.let { compositor.setImage(SourceIds.BANNER, it) } }

    private fun run(mine: Int) {
        var tries = 0
        while (mine == round) {
            try {
                if (gif.exists()) playGif(mine) else if (video.exists()) playVideo(mine) else return
                return
            } catch (t: Throwable) {
                Log.w(TAG, "banner stopped", t)
                // another app or a phone call may have taken the decoder; the still picture shows meanwhile
                if (++tries >= 5) { Trail.mark("Moving banner: can't play: ${t.message}"); return }
                for (i in 0 until 10 * tries) if (mine == round) Thread.sleep(100)
            } finally { compositor.removeSink(SourceIds.BANNER_MOVING) }
        }
    }

    // ------------------------------------------------------------------ GIF

    private fun playGif(mine: Int) {
        val movie = gifMovie(gif) ?: return
        val b = picture(movie)
        val start = System.nanoTime()
        var first = true
        while (mine == round) {
            val t = ((System.nanoTime() - start) / 1_000_000L % movie.duration()).toInt()
            if (drawGif(movie, b, t, first)) { compositor.updateImage(SourceIds.BANNER, b) { mine == round }; first = false }
            Thread.sleep(12)
        }
    }

    private fun picture(m: Movie): Bitmap {
        val k = minOf(1f, 1920f / maxOf(m.width(), m.height()))
        return Bitmap.createBitmap((m.width() * k).toInt().coerceAtLeast(1), (m.height() * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    }

    /** Returns false when the picture is still the same one. */
    private fun drawGif(m: Movie, b: Bitmap, time: Int, always: Boolean = true): Boolean {
        if (!m.setTime(time) && !always) return false
        val c = Canvas(b)
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        c.scale(b.width.toFloat() / m.width(), b.height.toFloat() / m.height())
        m.draw(c, 0f, 0f)
        return true
    }

    // ------------------------------------------------------------------ MP4

    private class Track(val format: MediaFormat, val index: Int, val firstUs: Long, val roundUs: Long)

    /** Finds the picture track and how long one round takes. */
    private fun open(x: MediaExtractor): Track? {
        x.setDataSource(video.path)
        val i = (0 until x.trackCount).firstOrNull { x.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return null
        x.selectTrack(i)
        var first = Long.MAX_VALUE; var last = Long.MIN_VALUE; var n = 0
        while (x.sampleTime >= 0) { first = minOf(first, x.sampleTime); last = maxOf(last, x.sampleTime); n++; if (!x.advance()) break }
        if (n < 2) return null
        x.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        return Track(x.getTrackFormat(i), i, first, last - first + (last - first) / (n - 1))
    }

    private fun playVideo(mine: Int) {
        val x = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val t = open(x) ?: return
            val f = t.format
            fun num(key: String, or: Int) = if (f.containsKey(key)) f.getInteger(key) else or
            val w = num(MediaFormat.KEY_WIDTH, 0); val h = num(MediaFormat.KEY_HEIGHT, 0)
            val sideways = num("rotation-degrees", 0) % 180 != 0
            val sink = compositor.sinkFor(SourceIds.BANNER_MOVING)
            sink.setContentSize(if (sideways) h else w, if (sideways) w else h, w, h)
            val c = decoder(f, sink.surface).also { codec = it }
            val info = MediaCodec.BufferInfo()
            var added = 0L      // whole rounds already played
            var clock = 0L      // when the very first picture was due
            while (mine == round) {
                // The end of the file is followed by its start without telling the decoder, so there is no gap.
                val i = c.dequeueInputBuffer(0)
                if (i >= 0) {
                    var n = x.readSampleData(c.getInputBuffer(i)!!, 0)
                    if (n < 0) { added += t.roundUs; x.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC); n = x.readSampleData(c.getInputBuffer(i)!!, 0) }
                    if (n < 0) error("empty")
                    c.queueInputBuffer(i, 0, n, x.sampleTime - t.firstUs + added, 0)
                    x.advance()
                }
                val o = c.dequeueOutputBuffer(info, 5_000)
                if (o < 0) continue
                val now = System.nanoTime()
                if (clock == 0L) clock = now - info.presentationTimeUs * 1000
                var due = clock + info.presentationTimeUs * 1000
                // The phone was asleep or very busy: go on from here instead of rushing.
                if (now - due > 400_000_000L) { clock += now - due; due = now }
                while (mine == round) {
                    val wait = (due - System.nanoTime()) / 1_000_000L
                    if (wait <= 0) break
                    Thread.sleep(minOf(wait, 50))
                }
                c.releaseOutputBuffer(o, mine == round && System.nanoTime() - due < 40_000_000L)
            }
        } finally {
            runCatching { codec?.stop() }; runCatching { codec?.release() }; x.release()
        }
    }

    /** The phone's own decoder, or else any other one that takes this video. */
    private fun decoder(f: MediaFormat, surface: android.view.Surface): MediaCodec {
        val mime = f.getString(MediaFormat.KEY_MIME)!!
        fun start(make: () -> MediaCodec): MediaCodec {
            val c = make()
            try { c.configure(f, surface, null, 0); c.start(); return c } catch (t: Throwable) { c.release(); throw t }
        }
        try { return start { MediaCodec.createDecoderByType(mime) } } catch (first: Exception) {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }
                .forEach { i -> runCatching { start { MediaCodec.createByCodecName(i.name) } }.onSuccess { return it } }
            throw first
        }
    }

    private fun firstPicture(f: File): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { b ->
                val k = 1920f / maxOf(b.width, b.height)
                if (k >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
            }
        } catch (t: Throwable) { null } finally { runCatching { r.release() } }
    }

    private companion object {
        const val TAG = "MovingBanner"
        const val MAX_BYTES = 100L * 1024 * 1024
        fun isGif(f: File) = f.inputStream().use { i -> val b = ByteArray(4); i.read(b) == 4 && String(b, Charsets.ISO_8859_1) == "GIF8" }
        /** null when it isn't a GIF that moves. */
        fun gifMovie(f: File): Movie? { val b = f.readBytes(); return Movie.decodeByteArray(b, 0, b.size)?.takeIf { it.width() > 0 && it.height() > 0 && it.duration() > 0 } }
    }
}
