package app.halostudio.streaming

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.FileDescriptor
import java.nio.ByteBuffer

/** Local MP4 copy of exactly what goes out live. Starts writing once both tracks are known. */
class Mp4Recorder(fd: FileDescriptor) {
    private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var sawKeyframe = false
    private val lock = Any()

    fun addVideoFormat(f: MediaFormat) = synchronized(lock) { if (videoTrack < 0 && !started) videoTrack = muxer.addTrack(f); maybeStart() }
    fun addAudioFormat(f: MediaFormat) = synchronized(lock) { if (audioTrack < 0 && !started) audioTrack = muxer.addTrack(f); maybeStart() }

    private fun maybeStart() { if (!started && videoTrack >= 0 && audioTrack >= 0) { muxer.start(); started = true } }

    fun writeVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (!started) return@synchronized
        if (!sawKeyframe) { if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0) return@synchronized; sawKeyframe = true }
        muxer.writeSampleData(videoTrack, buf.duplicate(), info)
    }

    fun writeAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (started && sawKeyframe) muxer.writeSampleData(audioTrack, buf.duplicate(), info)
    }

    fun stop() = synchronized(lock) {
        if (started) runCatching { muxer.stop() }
        muxer.release()
        started = false
    }
}
