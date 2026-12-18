package app.halostudio.capture

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import app.halostudio.core.AudioState
import app.halostudio.core.ConnectionState
import app.halostudio.core.FrameSink
import app.halostudio.core.SourceIds
import app.halostudio.core.SourceStatus
import app.halostudio.core.VideoSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * This phone's own screen (a game running on the same phone) through MediaProjection.
 * [projection] comes from the system "Start recording or casting?" prompt, which the app shows.
 */
class ScreenCaptureSource(private val metrics: () -> DisplayMetrics) : VideoSource {

    override val id = SourceIds.GAME
    override val label = "This phone's screen"
    private val _status = MutableStateFlow(SourceStatus(message = "Tap Start to allow screen capture"))
    override val status: StateFlow<SourceStatus> = _status

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var sink: FrameSink? = null
    private val main = Handler(Looper.getMainLooper())

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            display?.release(); display = null
            sink?.clearFrame()
            projection = null
            _status.value = SourceStatus(ConnectionState.OFF, message = "Screen capture stopped. Tap Reconnect to allow it again")
        }
        override fun onCapturedContentResize(width: Int, height: Int) {
            // the captured app or screen rotated: follow its new shape
            sink?.setContentSize(width, height)
            display?.resize(width, height, metrics().densityDpi)
            _status.value = _status.value.copy(width = width, height = height)
        }
    }

    /** Hands over a fresh projection (from the permission result). */
    fun setProjection(p: MediaProjection) {
        projection?.stop()
        projection = p
        p.registerCallback(projectionCallback, main)
        sink?.let { start(it) }
    }

    val needsPermission get() = projection == null

    override fun bind(sink: FrameSink) {
        this.sink = sink
        if (projection != null) start(sink)
        else _status.value = SourceStatus(ConnectionState.WAITING, message = "Screen capture needs your permission")
    }

    private fun start(sink: FrameSink) {
        val p = projection ?: return
        val m = metrics()
        // capture at most 1080 on the short side; the compositor scales anyway
        val scale = minOf(1f, 1080f / minOf(m.widthPixels, m.heightPixels))
        val w = (m.widthPixels * scale).toInt() and 1.inv()
        val h = (m.heightPixels * scale).toInt() and 1.inv()
        sink.setContentSize(w, h)
        display?.release()
        display = p.createVirtualDisplay("HaloStudioScreen", w, h, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, sink.surface, null, main)
        _status.value = SourceStatus(ConnectionState.CONNECTED, label, w, h, codec = "Screen capture",
            audio = AudioState.NONE, message = "Capturing this phone's screen")
    }

    override fun unbind() {
        display?.release(); display = null
        sink?.clearFrame(); sink = null
        _status.value = SourceStatus()
    }

    override fun release() {
        unbind()
        projection?.unregisterCallback(projectionCallback)
        projection?.stop(); projection = null
    }

    /** Only the projection itself can be restarted by asking the user again; the app does that. */
    override fun restart() { val s = sink ?: return; if (projection != null) start(s) }
}
