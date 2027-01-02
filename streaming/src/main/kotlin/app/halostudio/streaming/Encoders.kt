package app.halostudio.streaming

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.view.Surface
import java.nio.ByteBuffer

/** Receives encoded output. Called on the encoder's drain thread. */
interface EncodedSink {
    fun onFormat(format: MediaFormat)
    fun onSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo)
}

/**
 * H.264 encoder fed through a Surface: the compositor renders the finished scene into
 * [inputSurface] with presentation times, and nothing touches the CPU.
 */
class VideoEncoder(
    val width: Int, val height: Int, val fps: Int,
    @Volatile var bitrate: Int,
    private val sink: EncodedSink,
    private val keyframeSeconds: Int = 2,
) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    lateinit var inputSurface: Surface; private set
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyframeSeconds)  // YouTube and Facebook want 2 s
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41)
            // The studio draws every frame itself on an even beat. The encoder only repeats a frame
            // after a real stall (a quarter of a second), never because one frame came a little late:
            // that used to add copied frames and make motion jump.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 250_000L)
            setInteger(MediaFormat.KEY_PRIORITY, 0)   // real-time encoding
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        // CBR is what streaming servers expect; not every encoder has it, so fall back to VBR and then to baseline
        val attempts = listOf(
            format.apply { setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) },
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyframeSeconds)
            },
        )
        var lastError: Exception? = null
        for (f in attempts) {
            try { codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); lastError = null; break }
            catch (e: Exception) { lastError = e; codec.reset() }
        }
        lastError?.let { throw it }
        inputSurface = codec.createInputSurface()
        codec.start()
        running = true
        thread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            drain(codec, sink) { running }
        }, "VideoEncoder").also { it.start() }
    }

    /** Live bitrate change, used when the connection is congested. */
    fun updateBitrate(bps: Int) {
        bitrate = bps
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) }) }
    }

    fun requestKeyFrame() {
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    /** Safe to call more than once. Waits for the drain thread so nothing touches the codec after release. */
    fun stop() {
        if (!running && thread == null) return
        running = false
        runCatching { codec.signalEndOfInputStream() }
        runCatching { thread?.join(2000) }
        thread = null
        runCatching { codec.stop() }
        runCatching { codec.release() }
        if (::inputSurface.isInitialized) runCatching { inputSurface.release() }
    }
}

/** AAC-LC encoder fed with PCM from the audio mixer. */
class AudioEncoder(
    private val sampleRate: Int, private val channels: Int, private val bitrate: Int,
    private val sink: EncodedSink,
) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val info = MediaCodec.BufferInfo()
    @Volatile private var running = false

    fun start() {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        running = true
    }

    private val lock = Any()

    /** Called on the mixer thread with interleaved int16 PCM. Ignored once [stop] has run. */
    fun encode(pcm: ShortArray, frames: Int, ptsUs: Long) = synchronized(lock) {
        if (!running) return@synchronized
        try {
            val bytesPerFrame = channels * 2
            var offsetFrames = 0
            var waits = 0
            while (offsetFrames < frames && running) {
                val idx = codec.dequeueInputBuffer(10_000)
                if (idx < 0) { drainOnce(); if (++waits > 20) return@synchronized; continue }   // encoder stuck: drop this block
                val buf = codec.getInputBuffer(idx) ?: return@synchronized
                buf.clear()
                val n = minOf(frames - offsetFrames, buf.remaining() / bytesPerFrame)
                buf.asShortBuffer().put(pcm, offsetFrames * channels, n * channels)
                val pts = ptsUs + offsetFrames * 1_000_000L / sampleRate
                codec.queueInputBuffer(idx, 0, n * bytesPerFrame, pts, 0)
                offsetFrames += n
            }
            drainOnce()
        } catch (e: Exception) {
            // the codec was stopped or failed; never take the audio thread (and the app) down with it
            android.util.Log.w("AudioEncoder", "encode", e)
        }
    }

    private fun drainOnce() {
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> sink.onFormat(codec.outputFormat)
                idx >= 0 -> {
                    val out = codec.getOutputBuffer(idx)
                    if (out != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        out.position(info.offset); out.limit(info.offset + info.size)
                        sink.onSample(out, info)
                    }
                    codec.releaseOutputBuffer(idx, false)
                }
                else -> return
            }
        }
    }

    fun stop() = synchronized(lock) {
        if (!running) return@synchronized
        running = false
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }
}

private fun drain(codec: MediaCodec, sink: EncodedSink, alive: () -> Boolean) {
    val info = MediaCodec.BufferInfo()
    try {
        while (alive()) {
            val idx = codec.dequeueOutputBuffer(info, 10_000)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> sink.onFormat(codec.outputFormat)
                idx >= 0 -> {
                    val out = codec.getOutputBuffer(idx)
                    // codec config (SPS/PPS) arrives through the output format; skip the in-band copy
                    if (out != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        out.position(info.offset); out.limit(info.offset + info.size)
                        sink.onSample(out, info)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    } catch (e: Exception) {
        // stopping releases the codec under us; this thread must end quietly, not crash the app
        android.util.Log.w("VideoEncoder", "drain ended", e)
    }
}
