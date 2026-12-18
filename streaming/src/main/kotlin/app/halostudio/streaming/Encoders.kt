package app.halostudio.streaming

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import app.halostudio.core.AudioFormat as Fmt
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

/** Receives encoded output. Buffers are only valid during the call. */
interface EncodedSink {
    fun onFormat(isVideo: Boolean, format: MediaFormat)
    fun onPacket(isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo)
}

/** Hardware H.264 encoder fed by the compositor through an input Surface. */
class VideoEncoder(
    val width: Int, val height: Int, val fps: Int, bitrate: Int,
    private val sink: EncodedSink,
) {
    private val thread = HandlerThread("VideoEncoder").apply { start() }
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val inputSurface: Surface
    @Volatile var bitrate = bitrate; private set

    init {
        val caps = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)   // YouTube/Facebook want a keyframe every 2 s
            val modes = caps.encoderCapabilities
            if (modes != null && modes.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            if (caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                setInteger(MediaFormat.KEY_LEVEL, if (width * height > 1280 * 720 || fps > 30)
                    MediaCodecInfo.CodecProfileLevel.AVCLevel42 else MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            }
            setInteger(MediaFormat.KEY_PRIORITY, 0)   // realtime
        }
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, index: Int) = Unit
            override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val buf = runCatching { c.getOutputBuffer(index) }.getOrNull()
                if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    sink.onPacket(true, buf, info)
                }
                runCatching { c.releaseOutputBuffer(index, false) }
            }
            override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) = sink.onFormat(true, format)
            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { Log.e("VideoEncoder", "codec error", e) }
        }, Handler(thread.looper))
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // some encoders reject profile/level hints: retry plain
            format.removeKey(MediaFormat.KEY_PROFILE); format.removeKey(MediaFormat.KEY_LEVEL)
            codec.reset()
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        inputSurface = codec.createInputSurface()
        codec.start()
    }

    fun requestKeyFrame() = runCatching {
        codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    fun setBitrate(bps: Int) {
        bitrate = bps
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) }) }
    }

    fun release() {
        runCatching { codec.signalEndOfInputStream() }
        runCatching { codec.stop() }
        codec.release()
        inputSurface.release()
        thread.quitSafely()
    }

    companion object {
        /** True if this phone's encoder can do the size at the frame rate (hides impossible options). */
        fun supports(width: Int, height: Int, fps: Int): Boolean =
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && info.isHardwareAccelerated && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } &&
                    runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                        ?.areSizeAndRateSupported(width, height, fps.toDouble()) == true }.getOrDefault(false)
            }
    }
}

/** AAC-LC encoder for the mixed PCM. */
class AudioEncoder(bitrate: Int = 160_000, private val sink: EncodedSink) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val queue = ArrayBlockingQueue<Pair<ShortArray, Long>>(50)
    private val thread = HandlerThread("AudioEncoder").apply { start() }
    private val handler = Handler(thread.looper)
    private val freeInputs = ArrayDeque<Int>()

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, Fmt.SAMPLE_RATE, Fmt.CHANNELS).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Fmt.BLOCK_FRAMES * 4 * 4)
        }
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, index: Int) { freeInputs.addLast(index); feed() }
            override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val buf = runCatching { c.getOutputBuffer(index) }.getOrNull()
                if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    sink.onPacket(false, buf, info)
                }
                runCatching { c.releaseOutputBuffer(index, false) }
            }
            override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) = sink.onFormat(false, format)
            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { Log.e("AudioEncoder", "codec error", e) }
        }, handler)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    /** Called from the mixer thread. */
    fun push(pcm: ShortArray, ptsUs: Long) {
        if (!queue.offer(pcm to ptsUs)) { queue.poll(); queue.offer(pcm to ptsUs) }
        handler.post { feed() }
    }

    private fun feed() {
        while (freeInputs.isNotEmpty() && queue.isNotEmpty()) {
            val (pcm, pts) = queue.poll() ?: return
            val index = freeInputs.removeFirst()
            val buf = codec.getInputBuffer(index) ?: continue
            buf.clear()
            buf.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(pcm)
            runCatching { codec.queueInputBuffer(index, 0, pcm.size * 2, pts, 0) }
        }
    }

    fun release() {
        runCatching { codec.stop() }
        codec.release()
        thread.quitSafely()
    }
}
