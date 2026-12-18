package app.halostudio.capture

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbDevice
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Size
import app.halostudio.core.AudioState
import app.halostudio.core.ConnectionState
import app.halostudio.core.FrameSink
import app.halostudio.core.SourceIds
import app.halostudio.core.SourceStatus
import app.halostudio.core.VideoSource
import com.herohan.uvcapp.CameraException
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.serenegiant.usb.UVCCamera
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * HDMI capture input: an HDMI-to-USB (UVC) capture card plugged into the phone's USB-C port,
 * with a console, a PC or a phone's HDMI adapter feeding it. Wired, so latency and frame
 * pacing are steadier than wireless mirroring.
 *
 * Two backends, tried in order:
 *  1. Camera2 external camera (LENS_FACING_EXTERNAL). Android's own UVC support; no USB
 *     permission prompt, hot-plug through CameraManager. Present on many Android 14+ phones.
 *  2. UVCAndroid (libuvc over the USB host API) when the phone has no external-camera support.
 *     Android asks the user once for permission to use the USB device.
 *
 * Capture card audio is not read here: a UVC card's audio is a separate USB audio device; see
 * the audio module (UsbAudioInput) for that.
 */
class HdmiCaptureSource(
    private val context: Context,
    private val want: Size = Size(1920, 1080),
    private val maxFps: Int = 60,
) : VideoSource {

    enum class Backend { NONE, CAMERA2_EXTERNAL, UVC }

    override val id = SourceIds.GAME
    override val label = "HDMI capture"
    private val _status = MutableStateFlow(SourceStatus(message = "Plug in a USB HDMI capture card"))
    override val status: StateFlow<SourceStatus> = _status
    @Volatile var backend = Backend.NONE; private set

    private val main = Handler(Looper.getMainLooper())
    private var sink: FrameSink? = null

    // ---------------------------------------------------------------- Camera2 external

    private val camera2 = Camera2Stream(context, object : Camera2Stream.Listener {
        override fun onOpened(cameraId: String, size: Size, fpsRange: Range<Int>) { main.post {
            _status.value = SourceStatus(ConnectionState.CONNECTED, "USB capture (camera $cameraId)", size.width, size.height,
                fpsRange.upper.toFloat(), codec = "UVC via Android camera", audio = AudioState.UNSUPPORTED,
                message = "Receiving HDMI picture")
        } }
        override fun onClosed(cameraId: String, reason: String) { main.post {
            sink?.clearFrame()
            _status.value = SourceStatus(ConnectionState.WAITING, message = "Capture card $reason. Waiting for it to come back")
        } }
    })

    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            // a card was plugged in (or released by another app): connect if we're idle
            if (sink != null && _status.value.state != ConnectionState.CONNECTED && cameraId in camera2.externalCameraIds()) {
                main.post { sink?.let { start(it) } }
            }
        }
    }

    // ---------------------------------------------------------------- UVC fallback

    private var uvc: ICameraHelper? = null

    private val uvcCallback = object : ICameraHelper.StateCallback {
        override fun onAttach(device: UsbDevice) {
            if (isVideoDevice(device)) {
                _status.value = _status.value.copy(state = ConnectionState.CONNECTING, device = name(device),
                    message = "Asking Android for permission to use the capture card")
                uvc?.selectDevice(device)   // shows the USB permission dialog the first time
            }
        }
        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            val helper = uvc ?: return
            val sizes = runCatching { helper.supportedSizeList }.getOrNull().orEmpty()
            // prefer MJPEG (what 1080p60 cards send over USB 2/3), closest to the wanted size, then highest fps
            val best = sizes.filter { it.width <= want.width && it.height <= want.height }.ifEmpty { sizes }
                .maxWithOrNull(compareBy({ it.width * it.height }, { if (it.type == UVCCamera.UVC_VS_FRAME_MJPEG) 1 else 0 },
                    { it.fpsList?.filter { f -> f <= maxFps }?.maxOrNull() ?: it.fps }))
            if (best != null) {
                best.fps = best.fpsList?.filter { it <= maxFps }?.maxOrNull() ?: best.fps
                helper.openCamera(best)
            } else helper.openCamera()
        }
        override fun onCameraOpen(device: UsbDevice) {
            val helper = uvc ?: return
            val s = sink ?: return
            val size = helper.previewSize
            if (size != null) s.setContentSize(size.width, size.height)
            helper.startPreview()
            helper.addSurface(s.surface, false)
            backend = Backend.UVC
            _status.value = SourceStatus(ConnectionState.CONNECTED, name(device), size?.width ?: 0, size?.height ?: 0,
                (size?.fps ?: 0).toFloat(), codec = if (size?.type == UVCCamera.UVC_VS_FRAME_MJPEG) "UVC MJPEG" else "UVC YUV",
                audio = AudioState.UNSUPPORTED, message = "Receiving HDMI picture")
        }
        override fun onCameraClose(device: UsbDevice) {
            sink?.let { runCatching { uvc?.removeSurface(it.surface) } }
            sink?.clearFrame()
        }
        override fun onDeviceClose(device: UsbDevice) {}
        override fun onDetach(device: UsbDevice) {
            sink?.clearFrame()
            _status.value = SourceStatus(ConnectionState.WAITING, message = "Capture card unplugged. Plug it back in to continue")
        }
        override fun onCancel(device: UsbDevice) {
            _status.value = SourceStatus(ConnectionState.ERROR, name(device),
                message = "USB permission was declined. Tap Reconnect to ask again")
        }
        override fun onError(device: UsbDevice, e: CameraException) {
            Log.w(TAG, "UVC error", e)
            sink?.clearFrame()
            _status.value = SourceStatus(ConnectionState.ERROR, name(device), message = "Capture card error: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- VideoSource

    override fun bind(sink: FrameSink) {
        this.sink = sink
        camera2.registerAvailability(availability)
        start(sink)
    }

    private fun start(sink: FrameSink) {
        val choice = camera2.choose(CameraCharacteristics.LENS_FACING_EXTERNAL, want, maxFps)
        if (choice != null) {
            backend = Backend.CAMERA2_EXTERNAL
            releaseUvc()
            sink.setContentSize(choice.size.width, choice.size.height)
            _status.value = SourceStatus(ConnectionState.CONNECTING, "USB capture (camera ${choice.cameraId})",
                message = "Opening capture card")
            camera2.open(choice, sink.surface)
            return
        }
        // No external camera through Camera2: use libuvc directly. It reports attach events,
        // including for a card that is already plugged in.
        if (uvc == null) {
            uvc = CameraHelper().apply { setStateCallback(uvcCallback) }
        }
        _status.value = SourceStatus(ConnectionState.WAITING,
            message = "Plug in a USB HDMI capture card (USB-C, UVC). Then start your console or HDMI device")
    }

    override fun unbind() {
        camera2.unregisterAvailability(availability)
        camera2.close()
        releaseUvc()
        sink?.clearFrame(); sink = null
        backend = Backend.NONE
        _status.value = SourceStatus()
    }

    override fun restart() {
        val s = sink ?: return
        camera2.close(); releaseUvc()
        s.clearFrame()
        start(s)
    }

    override fun release() { unbind(); camera2.release() }

    private fun releaseUvc() {
        val h = uvc ?: return
        sink?.let { runCatching { h.removeSurface(it.surface) } }
        runCatching { h.stopPreview() }
        runCatching { h.closeCamera() }
        runCatching { h.release() }
        uvc = null
    }

    private fun isVideoDevice(d: UsbDevice) = (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == USB_CLASS_VIDEO }

    private fun name(d: UsbDevice) = listOfNotNull(d.manufacturerName, d.productName).joinToString(" ").ifBlank { "USB capture card" }

    private companion object {
        const val TAG = "HdmiCaptureSource"
        const val USB_CLASS_VIDEO = 14
    }
}
