package app.halostudio.airplay

import android.os.Handler
import android.os.Looper
import app.halostudio.core.AudioInput
import app.halostudio.core.AudioState
import app.halostudio.core.ConnectionState
import app.halostudio.core.FrameSink
import app.halostudio.core.SourceIds
import app.halostudio.core.SourceStatus
import app.halostudio.core.VideoSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The iPhone screen as a scene layer. Bind it to the compositor's GAME sink. */
class AirPlaySource(private val receiver: AirPlayReceiver) : VideoSource {

    override val id = SourceIds.GAME
    override val label = "iPhone (AirPlay)"
    private val _status = MutableStateFlow(SourceStatus(message = "AirPlay is off"))
    override val status: StateFlow<SourceStatus> = _status
    @Volatile private var sink: FrameSink? = null
    private val main = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { receiver.pollStats(); publish(); main.postDelayed(this, 1000) }
    }

    /** The mixer channel carrying the iPhone's game sound. */
    val audioInput: AudioInput = object : AudioInput {
        override val id = "airplay_audio"
        override val label = "iPhone game audio"
        override fun start() = true
        override fun read(dst: ShortArray, frames: Int) = receiver.readAudio(dst, frames)
        override fun stop() {}
    }

    init {
        receiver.onVideoSize = { w, h ->
            // buffers and the upright picture are the same size here; then re-attach so the blit viewport follows
            sink?.setContentSize(w, h)
            receiver.refreshOutputSurface()
        }
    }

    override fun bind(sink: FrameSink) {
        this.sink = sink
        receiver.state.value.takeIf { it.width > 0 }?.let { sink.setContentSize(it.width, it.height) }
        receiver.setOutputSurface(sink.surface)
        receiver.start()
        main.removeCallbacks(ticker); main.post(ticker)
    }

    override fun unbind() {
        main.removeCallbacks(ticker)
        receiver.setOutputSurface(null)
        receiver.stop()
        sink?.clearFrame()
        sink = null
        _status.value = SourceStatus(message = "AirPlay is off")
    }

    override fun restart() {
        sink?.clearFrame()
        receiver.restart()
    }

    override fun release() { unbind(); receiver.release() }

    private fun publish() {
        val s = receiver.state.value
        val name = receiver.deviceName
        val state = when (s.phase) {
            AirPlayReceiver.Phase.STOPPED -> ConnectionState.OFF
            AirPlayReceiver.Phase.STARTING -> ConnectionState.CONNECTING
            AirPlayReceiver.Phase.ADVERTISING -> ConnectionState.WAITING
            AirPlayReceiver.Phase.CONNECTED -> ConnectionState.CONNECTING
            AirPlayReceiver.Phase.MIRRORING -> ConnectionState.CONNECTED
            AirPlayReceiver.Phase.FAILED -> ConnectionState.ERROR
        }
        val audio = when {
            s.phase != AirPlayReceiver.Phase.MIRRORING -> AudioState.NONE
            s.audioFlowing -> AudioState.RECEIVING
            else -> AudioState.WAITING
        }
        val message = when {
            s.pin.isNotEmpty() -> "Enter ${s.pin} on the iPhone"
            s.error.isNotEmpty() -> s.error
            s.phase == AirPlayReceiver.Phase.ADVERTISING ->
                "On the iPhone open Control Center > Screen Mirroring and pick \"$name\". Both phones must be on the same Wi-Fi"
            s.phase == AirPlayReceiver.Phase.CONNECTED -> "iPhone connected, waiting for the screen"
            s.phase == AirPlayReceiver.Phase.MIRRORING -> "Mirroring" + (if (s.audioCodec.isNotEmpty()) ", sound ${s.audioCodec}" else "")
            s.phase == AirPlayReceiver.Phase.STARTING -> "Starting AirPlay"
            else -> "AirPlay is off"
        }
        _status.value = SourceStatus(
            state = state,
            device = if (state == ConnectionState.CONNECTED) "iPhone" else name,
            width = s.width, height = s.height,
            // fps that actually reach the compositor; falls back to the decoder's count
            fps = sink?.fps?.takeIf { it > 0f } ?: s.decodeFps.toFloat(),
            codec = s.codec, bitrateKbps = s.bitrateKbps, audio = audio, message = message,
        )
    }
}
