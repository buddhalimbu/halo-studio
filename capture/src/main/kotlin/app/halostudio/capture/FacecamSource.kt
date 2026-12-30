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
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val weak = context.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice
    /** The camera is asked for 4:3 and hasn't answered yet; if it refuses, 16:9 is used from then on. */
    @Volatile private var trying = false
    @Volatile private var refused = false

    private val camera = Camera2Stream(context, object : Camera2Stream.Listener {
        override fun onOpened(cameraId: String, size: Size, fpsRange: Range<Int>) {
            trying = false
            _status.value = SourceStatus(ConnectionState.CONNECTED, label, size.width, size.height,
                fpsRange.upper.toFloat(), message = "Front camera on")
        }
        override fun onClosed(cameraId: String, reason: String) {
            sink?.clearFrame()
            if (trying && reason != "disconnected" && "in use" !in reason) {
                trying = false; refused = true
                main.post { restart() }
                return
            }
            _status.value = SourceStatus(ConnectionState.ERROR, label, message = "Camera stopped: $reason")
        }
    })

    override fun bind(sink: FrameSink) {
        this.sink = sink
        val usual = camera.choose(CameraCharacteristics.LENS_FACING_FRONT, want, maxFps)
        val tall = if (refused || weak || usual == null) null else camera.taller(usual)
        val choice = tall ?: usual
        trying = tall != null
        if (choice == null) {
            _status.value = SourceStatus(ConnectionState.ERROR, label, message = "No front camera found")
            return
        }
        // Camera2 hands SurfaceTexture consumers a transform that turns the sensor picture upright
        // for the phone's natural (portrait) orientation, so a sideways sensor gives a tall picture.
        val sideways = choice.sensorOrientation % 180 != 0
        val w = if (sideways) choice.size.height else choice.size.width
        val h = if (sideways) choice.size.width else choice.size.height
        app.halostudio.core.Trail.mark("facecam ${choice.size} of ${usual?.size}${if (refused) ", 4:3 refused" else ""}")
        sink.setWide(tall != null)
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
