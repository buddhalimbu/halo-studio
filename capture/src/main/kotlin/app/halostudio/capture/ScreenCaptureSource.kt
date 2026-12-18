package app.halostudio.capture

import android.content.Context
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
class ScreenCaptureSource(private val context: Context) : VideoSource {

    override val id = SourceIds.GAME
    override val label = "This phone's screen"
    private val _status = MutableStateFlow(SourceStatus(message = "Tap Start to allow screen capture"))
    override val status: StateFlow<SourceStatus> = _status

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var sink: FrameSink? = null
    private val main = Handler(Looper.getMainLooper())
    private val displays = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

    /** Real size of the phone's screen, status and navigation bars included, in its current rotation. */
    @Suppress("DEPRECATION")
    private fun metrics(): DisplayMetrics = DisplayMetrics().also {
        displays.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.getRealMetrics(it)
            ?: it.setTo(context.resources.displayMetrics)
    }

    /** The screen turned: resize the capture so a landscape game is captured landscape, not squeezed. */
    private val rotationListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (id != android.view.Display.DEFAULT_DISPLAY) return
            val d = display ?: return
            val s = sink ?: return
            val (w, h) = captureSize()
            if (w == lastW && h == lastH) return
            lastW = w; lastH = h
            s.setContentSize(w, h)
            runCatching { d.resize(w, h, metrics().densityDpi) }
            _status.value = _status.value.copy(width = w, height = h)
        }
    }
    private var lastW = 0
    private var lastH = 0

    private fun captureSize(): Pair<Int, Int> {
        val m = metrics()
        // capture at most 1080 on the short side; the compositor scales anyway
        val scale = minOf(1f, 1080f / minOf(m.widthPixels, m.heightPixels))
        return ((m.widthPixels * scale).toInt() and 1.inv()) to ((m.heightPixels * scale).toInt() and 1.inv())
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            display?.release(); display = null
            sink?.clearFrame()
            projection = null
            _status.value = SourceStatus(ConnectionState.OFF, message = "Screen capture stopped. Tap Reconnect to allow it again")
        }
        override fun onCapturedContentResize(width: Int, height: Int) {
            // the captured app or screen rotated (Android 14+): follow its new shape at our capture scale
            if (width <= 0 || height <= 0) return
            val k = minOf(1f, 1080f / minOf(width, height))
            val w = (width * k).toInt() and 1.inv()
            val h = (height * k).toInt() and 1.inv()
            lastW = w; lastH = h
            sink?.setContentSize(w, h)
            runCatching { display?.resize(w, h, metrics().densityDpi) }
            _status.value = _status.value.copy(width = w, height = h)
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
        val (w, h) = captureSize()
        lastW = w; lastH = h
        sink.setContentSize(w, h)
        display?.release()
        displays.unregisterDisplayListener(rotationListener)
        displays.registerDisplayListener(rotationListener, main)
        display = p.createVirtualDisplay("HaloStudioScreen", w, h, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, sink.surface, null, main)
        _status.value = SourceStatus(ConnectionState.CONNECTED, label, w, h, codec = "Screen capture",
            audio = AudioState.NONE, message = "Capturing this phone's screen")
    }

    override fun unbind() {
        displays.unregisterDisplayListener(rotationListener)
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
