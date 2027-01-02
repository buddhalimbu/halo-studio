package app.halostudio.streaming

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * Local MP4 copy of exactly what goes out live. Starts writing once both tracks are known.
 * Writes to a file descriptor (Android 8.0+) or to a file path (any version).
 */
class Mp4Recorder private constructor(private val muxer: MediaMuxer) {
    @android.annotation.TargetApi(26)
    constructor(fd: FileDescriptor) : this(MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4))
    constructor(path: String) : this(MediaMuxer(path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4))

    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var released = false
    private var sawKeyframe = false
    private val lock = Any()

    /** Storage can stop for a moment; on its own thread that never holds up the encoder or the sound. */
    private class Sample(val video: Boolean, val data: ByteBuffer, val info: MediaCodec.BufferInfo)
    private val queue = LinkedBlockingQueue<Sample>()
    private val waiting = AtomicLong()
    private var pictures = 0; private var sounds = 0; private var failed = 0   // the writer thread's
    private val writer = Thread({ write() }, "Mp4Writer").apply { start() }

    private fun write() {
        while (true) {
            val s = runCatching { queue.take() }.getOrNull() ?: continue
            if (s === end) return
            runCatching { muxer.writeSampleData(if (s.video) videoTrack else audioTrack, s.data, s.info) }
                .onSuccess { if (s.video) pictures++ else sounds++ }.onFailure { if (failed++ == 0) Log.w("Mp4Recorder", "write", it) }
            waiting.addAndGet(-s.data.capacity().toLong())
        }
    }

    private fun put(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        // storage that stays behind for many seconds: wait for it, as before, rather than fill the memory
        var tries = 0
        while (waiting.get() > MAX_WAITING && writer.isAlive && tries++ < 400) Thread.sleep(5)
        val copy = ByteBuffer.allocate(info.size)
        copy.put(buf.duplicate()); copy.flip()
        waiting.addAndGet(info.size.toLong())
        queue.put(Sample(video, copy, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }))
    }

    fun addVideoFormat(f: MediaFormat) = synchronized(lock) {
        if (released) return@synchronized
        runCatching { if (videoTrack < 0 && !started) videoTrack = muxer.addTrack(f); maybeStart() }
    }
    fun addAudioFormat(f: MediaFormat) = synchronized(lock) {
        if (released) return@synchronized
        runCatching { if (audioTrack < 0 && !started) audioTrack = muxer.addTrack(f); maybeStart() }
    }

    /** Called once the file can take pictures; they have to begin with a key frame. */
    @Volatile var onReady: (() -> Unit)? = null

    private fun maybeStart() { if (!started && videoTrack >= 0 && audioTrack >= 0) { muxer.start(); started = true; onReady?.invoke() } }

    fun writeVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (!started || released) return@synchronized
        if (!sawKeyframe) { if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0) return@synchronized; sawKeyframe = true }
        runCatching { put(true, buf, info) }
    }

    fun writeAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (started && sawKeyframe && !released) runCatching { put(false, buf, info) }
    }

    fun stop() = synchronized(lock) {
        if (released) return@synchronized
        released = true
        queue.put(end)
        runCatching { writer.join(15_000) }   // everything recorded is written before the file is closed
        Log.i("Mp4Recorder", "$pictures pictures, $sounds sounds, $failed failed; started $started, key frame $sawKeyframe")
        if (started) runCatching { muxer.stop() }
        runCatching { muxer.release() }
        started = false
    }

    private companion object {
        val end = Sample(false, ByteBuffer.allocate(0), MediaCodec.BufferInfo())
        const val MAX_WAITING = 24L * 1024 * 1024
    }
}
