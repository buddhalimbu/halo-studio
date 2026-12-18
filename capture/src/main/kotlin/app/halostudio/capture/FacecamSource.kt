package app.halostudio.capture

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.util.Range
import android.util.Size
import app.halostudio.core.ConnectionState
import app.halostudio.core.FrameSink
import app.halostudio.core.SourceIds
import app.halostudio.core.SourceStatus
import app.halostudio.core.VideoSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The phone's front camera as a scene source. */
class FacecamSource(context: Context, private val want: Size = Size(1280, 720), private val maxFps: Int = 30) : VideoSource {

    override val id = SourceIds.FACECAM
    override val label = "Front camera"
    private val _status = MutableStateFlow(SourceStatus())
    override val status: StateFlow<SourceStatus> = _status
    private var sink: FrameSink? = null

    private val camera = Camera2Stream(context, object : Camera2Stream.Listener {
        override fun onOpened(cameraId: String, size: Size, fpsRange: Range<Int>) {
            _status.value = SourceStatus(ConnectionState.CONNECTED, label, size.width, size.height,
                fpsRange.upper.toFloat(), message = "Front camera on")
        }
        override fun onClosed(cameraId: String, reason: String) {
            sink?.clearFrame()
            _status.value = SourceStatus(ConnectionState.ERROR, label, message = "Camera stopped: $reason")
        }
    })

    override fun bind(sink: FrameSink) {
        this.sink = sink
        val choice = camera.choose(CameraCharacteristics.LENS_FACING_FRONT, want, maxFps)
        if (choice == null) {
            _status.value = SourceStatus(ConnectionState.ERROR, label, message = "No front camera found")
            return
        }
        // Camera2 hands SurfaceTexture consumers a transform that turns the sensor picture upright
        // for the phone's natural (portrait) orientation, so a sideways sensor gives a tall picture.
        val sideways = choice.sensorOrientation % 180 != 0
        val w = if (sideways) choice.size.height else choice.size.width
        val h = if (sideways) choice.size.width else choice.size.height
        sink.setContentSize(w, h, choice.size.width, choice.size.height)
        _status.value = SourceStatus(ConnectionState.CONNECTING, label, message = "Opening camera")
        camera.open(choice, sink.surface)
    }

    override fun unbind() {
        camera.close()
        sink?.clearFrame(); sink = null
        _status.value = SourceStatus()
    }

    override fun restart() { val s = sink ?: return; camera.close(); bind(s) }

    override fun release() { unbind(); camera.release() }
}
