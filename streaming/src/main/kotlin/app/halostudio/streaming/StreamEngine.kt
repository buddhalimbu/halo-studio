package app.halostudio.streaming

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import app.halostudio.core.OutputFormat
import com.pedro.common.ConnectChecker
import com.pedro.rtmp.rtmp.RtmpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer

enum class LiveState { IDLE, CONNECTING, LIVE, RECONNECTING, FAILED, RECORDING_ONLY }

data class LiveStats(
    val state: LiveState = LiveState.IDLE,
    val startedAtMs: Long = 0,
    val bitrateKbps: Int = 0,
    val targetKbps: Int = 0,
    val droppedFrames: Long = 0,
    val recording: Boolean = false,
    val message: String = "",
)

data class LiveConfig(
    /** Full ingest URL incl. key, e.g. rtmps://a.rtmps.youtube.com/live2/xxxx-xxxx */
    val url: String?,
    val format: OutputFormat,
    val videoBitrate: Int,
    val audioBitrate: Int = 160_000,
    val recordLocally: Boolean = false,
    val adaptiveBitrate: Boolean = true,
)

/**
 * Owns the encoders, the RTMP/RTMPS connection and the optional local MP4. One encode feeds both,
 * so recording costs no extra encoding work.
 */
class StreamEngine(private val context: Context) : EncodedSink, ConnectChecker {

    private val main = Handler(Looper.getMainLooper())
    private val rtmp = RtmpClient(this)
    private var video: VideoEncoder? = null
    private var audio: AudioEncoder? = null
    private var config: LiveConfig? = null
    private var recorder: Recorder? = null
    private var retryDelayMs = 1000L

    private val _stats = MutableStateFlow(LiveStats())
    val stats: StateFlow<LiveStats> = _stats

    /** Starts encoding and connecting. Returns the Surface the compositor must render into. */
    fun start(cfg: LiveConfig): Surface {
        check(video == null) { "already live" }
        config = cfg
        val f = cfg.format
        val v = VideoEncoder(f.width, f.height, f.fps, cfg.videoBitrate, this)
        video = v
        audio = AudioEncoder(cfg.audioBitrate, this)
        if (cfg.recordLocally) recorder = Recorder(context)
        rtmp.setVideoResolution(f.width, f.height)
        rtmp.setFps(f.fps)
        rtmp.setAudioInfo(app.halostudio.core.AudioFormat.SAMPLE_RATE, true)
        rtmp.setReTries(1000)          // we decide when to give up via the backoff below
        rtmp.setCheckServerAlive(true)
        _stats.value = LiveStats(state = if (cfg.url != null) LiveState.CONNECTING else LiveState.RECORDING_ONLY,
            startedAtMs = SystemClock.elapsedRealtime(), targetKbps = cfg.videoBitrate / 1000, recording = cfg.recordLocally)
        cfg.url?.let { rtmp.connect(it) }
        return v.inputSurface
    }

    /** Mixed PCM from the audio mixer. */
    fun pushAudio(pcm: ShortArray, ptsUs: Long) { audio?.push(pcm, ptsUs) }

    /** Reconnect button. */
    fun reconnect() {
        val url = config?.url ?: return
        main.post {
            rtmp.disconnect()
            _stats.value = _stats.value.copy(state = LiveState.CONNECTING, message = "")
            rtmp.connect(url)
        }
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        runCatching { rtmp.disconnect() }
        video?.release(); video = null
        audio?.release(); audio = null
        if (recorder?.finish() == true) _stats.value = _stats.value.copy(message = "Recording saved to Movies/Halo Studio")
        recorder = null
        config = null
        _stats.value = _stats.value.copy(state = LiveState.IDLE, bitrateKbps = 0, recording = false)
    }

    // ------------------------------------------------------------ encoder output

    override fun onFormat(isVideo: Boolean, format: MediaFormat) {
        if (isVideo) {
            val sps = format.getByteBuffer("csd-0")
            val pps = format.getByteBuffer("csd-1")
            if (sps != null) rtmp.setVideoInfo(sps, pps, null)
        }
        recorder?.addTrack(isVideo, format)
    }

    override fun onPacket(isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        recorder?.write(isVideo, buffer, info)
        if (rtmp.isStreaming) {
            if (isVideo) rtmp.sendVideo(buffer, info) else rtmp.sendAudio(buffer, info)
        }
    }

    // ------------------------------------------------------------ RTMP callbacks (any thread)

    override fun onConnectionStarted(url: String) = Unit

    override fun onConnectionSuccess() {
        retryDelayMs = 1000
        video?.requestKeyFrame()   // viewers need a keyframe straight away
        _stats.value = _stats.value.copy(state = LiveState.LIVE, message = "")
    }

    override fun onConnectionFailed(reason: String) {
        Log.w(TAG, "connection failed: $reason")
        val url = config?.url ?: return
        if (reason.contains("Endpoint malformed", true)) {
            _stats.value = _stats.value.copy(state = LiveState.FAILED, message = "The stream URL is not valid.")
            return
        }
        if (retryDelayMs > 30_000) {
            _stats.value = _stats.value.copy(state = LiveState.FAILED, message = "Can't reach the server: $reason. Check the key and your connection, then tap Reconnect.")
            return
        }
        _stats.value = _stats.value.copy(state = LiveState.RECONNECTING, message = "Reconnecting in ${retryDelayMs / 1000} s ($reason)")
        // keep encoding (and recording) while we wait; RootEncoder drops what can't be sent
        main.postDelayed({ if (config != null) rtmp.reConnect(0, url) }, retryDelayMs)
        retryDelayMs *= 2
    }

    override fun onDisconnect() {
        if (config != null && _stats.value.state == LiveState.LIVE) onConnectionFailed("disconnected")
    }

    override fun onAuthError() { _stats.value = _stats.value.copy(state = LiveState.FAILED, message = "Server refused the stream key.") }
    override fun onAuthSuccess() = Unit

    override fun onNewBitrate(bitrate: Long) {
        val v = video ?: return
        val cfg = config ?: return
        var dropped = 0L
        runCatching { dropped = rtmp.droppedVideoFrames }
        // adaptive bitrate: back off when the send queue is congested, recover slowly
        if (cfg.adaptiveBitrate) {
            val congested = runCatching { rtmp.hasCongestion(20f) }.getOrDefault(false)
            val target = if (congested) (v.bitrate * 0.8).toInt().coerceAtLeast(cfg.videoBitrate / 4)
                         else (v.bitrate * 1.05).toInt().coerceAtMost(cfg.videoBitrate)
            if (target != v.bitrate) v.setBitrate(target)
        }
        _stats.value = _stats.value.copy(bitrateKbps = (bitrate / 1000).toInt(), targetKbps = v.bitrate / 1000, droppedFrames = dropped)
    }

    companion object { private const val TAG = "StreamEngine" }
}

/** MP4 in Movies/Halo Studio via MediaStore. Starts once both track formats are known. */
private class Recorder(private val context: Context) {
    private val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "Halo_${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Halo Studio")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    })
    private val pfd: ParcelFileDescriptor? = uri?.let { context.contentResolver.openFileDescriptor(it, "rw") }
    private val muxer = pfd?.let { MediaMuxer(it.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) }
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var firstPts = -1L
    private var sawKeyFrame = false

    @Synchronized fun addTrack(isVideo: Boolean, format: MediaFormat) {
        val m = muxer ?: return
        if (started) return
        if (isVideo && videoTrack < 0) videoTrack = m.addTrack(format)
        if (!isVideo && audioTrack < 0) audioTrack = m.addTrack(format)
        if (videoTrack >= 0 && audioTrack >= 0) { m.start(); started = true }
    }

    @Synchronized fun write(isVideo: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val m = muxer ?: return
        if (!started) return
        if (isVideo && !sawKeyFrame) { if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0) return; sawKeyFrame = true }
        if (!sawKeyFrame) return
        if (firstPts < 0) firstPts = info.presentationTimeUs
        val copy = MediaCodec.BufferInfo().apply { set(info.offset, info.size, (info.presentationTimeUs - firstPts).coerceAtLeast(0), info.flags) }
        val dup = buf.duplicate()
        runCatching { m.writeSampleData(if (isVideo) videoTrack else audioTrack, dup, copy) }
    }

    @Synchronized fun finish(): Boolean {
        val ok = runCatching { if (started) m().stop(); muxer?.release() }.isSuccess && started
        pfd?.close()
        uri?.let {
            if (ok) context.contentResolver.update(it, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            else context.contentResolver.delete(it, null, null)
        }
        return ok
    }

    private fun m() = muxer!!
}
