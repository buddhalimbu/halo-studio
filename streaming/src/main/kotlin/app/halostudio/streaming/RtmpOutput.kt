package app.halostudio.streaming

import android.media.MediaCodec
import com.pedro.common.AudioCodec
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.rtmp.rtmp.RtmpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer

/** One live destination over RTMP or RTMPS (RootEncoder, Apache-2.0). */
class RtmpOutput(val destination: Destination) : ConnectChecker {

    enum class Phase { IDLE, CONNECTING, LIVE, RETRYING, FAILED, STOPPED }

    data class Status(val phase: Phase = Phase.IDLE, val message: String = "", val kbps: Int = 0)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status
    private val client = RtmpClient(this).apply {
        setVideoCodec(VideoCodec.H264)
        setAudioCodec(AudioCodec.AAC)
        setReTries(RETRIES)
        setLogs(false)
    }
    @Volatile private var stopping = false
    @Volatile var ready = false; private set
    /** Called when the server accepts the stream, so the engine can send a keyframe straight away. */
    @Volatile var onLive: (() -> Unit)? = null

    fun configure(width: Int, height: Int, fps: Int, sampleRate: Int, stereo: Boolean) {
        client.setVideoResolution(width, height)
        client.setFps(fps)
        client.setAudioInfo(sampleRate, stereo)
    }

    /** SPS and PPS from the encoder's output format (with or without start codes). */
    fun setVideoInfo(sps: ByteBuffer, pps: ByteBuffer) = client.setVideoInfo(sps, pps, null)

    fun connect() {
        stopping = false
        _status.value = Status(Phase.CONNECTING, "Connecting to ${destination.platform.label}")
        client.connect(destination.url)
    }

    fun sendVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) { if (ready) client.sendVideo(buf, info) }
    fun sendAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) { if (ready) client.sendAudio(buf, info) }
    fun congested() = ready && client.hasCongestion()

    fun disconnect() {
        stopping = true
        ready = false
        onLive = null
        runCatching { client.disconnect() }
        _status.value = Status(Phase.STOPPED, "Stopped")
    }

    override fun onConnectionStarted(url: String) {}
    override fun onConnectionSuccess() {
        ready = true
        _status.value = Status(Phase.LIVE, "Live on ${destination.platform.label}")
        onLive?.invoke()
    }
    override fun onConnectionFailed(reason: String) {
        ready = false
        if (!stopping && client.shouldRetry(reason)) {
            _status.value = Status(Phase.RETRYING, "Connection lost, trying again")
            client.reConnect(RETRY_DELAY_MS)
        } else if (!stopping) {
            _status.value = Status(Phase.FAILED, "${destination.platform.label} refused the stream: $reason")
        }
    }
    override fun onNewBitrate(bitrate: Long) { _status.value = _status.value.copy(kbps = (bitrate / 1000).toInt()) }
    override fun onDisconnect() { ready = false; if (stopping) _status.value = Status(Phase.STOPPED, "Stopped") }
    override fun onAuthError() { ready = false; _status.value = Status(Phase.FAILED, "${destination.platform.label} rejected the stream key") }
    override fun onAuthSuccess() {}

    companion object {
        const val RETRIES = 10
        const val RETRY_DELAY_MS = 3000L
    }
}
