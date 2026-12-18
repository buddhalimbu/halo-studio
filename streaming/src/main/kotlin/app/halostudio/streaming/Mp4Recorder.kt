package app.halostudio.streaming

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.FileDescriptor
import java.nio.ByteBuffer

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

    fun addVideoFormat(f: MediaFormat) = synchronized(lock) {
        if (released) return@synchronized
        runCatching { if (videoTrack < 0 && !started) videoTrack = muxer.addTrack(f); maybeStart() }
    }
    fun addAudioFormat(f: MediaFormat) = synchronized(lock) {
        if (released) return@synchronized
        runCatching { if (audioTrack < 0 && !started) audioTrack = muxer.addTrack(f); maybeStart() }
    }

    private fun maybeStart() { if (!started && videoTrack >= 0 && audioTrack >= 0) { muxer.start(); started = true } }

    fun writeVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (!started || released) return@synchronized
        if (!sawKeyframe) { if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0) return@synchronized; sawKeyframe = true }
        runCatching { muxer.writeSampleData(videoTrack, buf.duplicate(), info) }
    }

    fun writeAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (started && sawKeyframe && !released) runCatching { muxer.writeSampleData(audioTrack, buf.duplicate(), info) }
    }

    fun stop() = synchronized(lock) {
        if (released) return@synchronized
        released = true
        if (started) runCatching { muxer.stop() }
        runCatching { muxer.release() }
        started = false
    }
}
