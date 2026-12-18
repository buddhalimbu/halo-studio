package app.halostudio.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.usb.UsbDevice
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import app.halostudio.core.AudioState
import app.halostudio.core.ConnectionState
import app.halostudio.core.FrameSink
import app.halostudio.core.SourceStatus
import app.halostudio.core.VideoSource
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executor

/**
 * HDMI capture card (or any UVC webcam) on the phone's USB-C port. Wired, so lower and steadier
 * latency than Wi-Fi mirroring.
 *
 * 1. Camera2 external camera, if the phone's vendor enabled Android's USB camera support.
 * 2. Otherwise libuvc through UVCAndroid, which talks to the USB device directly (asks the user
 *    for USB permission the first time).
 */
class HdmiCaptureSource(private val context: Context, override val id: String) : VideoSource {

    override val label = "HDMI capture"
    private val _status = MutableStateFlow(SourceStatus())
    override val status: StateFlow<SourceStatus> = _status

    private val cm = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("HdmiCapture").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private var sink: FrameSink? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var uvc: ICameraHelper? = null
    private var framesThisSecond = 0
    private var secondStart = 0L

    override fun bind(sink: FrameSink) {
        this.sink = sink
        cm.registerAvailabilityCallback(availability, handler)
        handler.post { open() }
    }

    override fun unbind() {
        cm.unregisterAvailabilityCallback(availability)
        handler.post { close() }
        sink = null
        _status.value = SourceStatus()
    }

    override fun restart() { handler.post { close(); open() } }

    private fun open() {
        val s = sink ?: return
        val externalId = runCatching {
            cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_EXTERNAL
            }
        }.getOrNull()
        if (externalId != null) openCamera2(externalId, s) else openUvc(s)
    }

    // ------------------------------------------------------------ Camera2 path

    @SuppressLint("MissingPermission") // CAMERA is requested by the app before sources start
    private fun openCamera2(cameraId: String, s: FrameSink) {
        val ch = cm.getCameraCharacteristics(cameraId)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return openUvc(s)
        val sizes = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        val size = sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
            ?: sizes.filter { it.height <= 1080 }.maxByOrNull { it.width * it.height }
            ?: sizes.firstOrNull() ?: Size(1280, 720)
        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val fps = ranges.filter { it.upper <= 60 }.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })

        s.setContentSize(size.width, size.height)
        _status.value = SourceStatus(ConnectionState.CONNECTING, "USB capture (Android camera)", size.width, size.height)
        cm.openCamera(cameraId, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(cam: CameraDevice) {
                device = cam
                val out = OutputConfiguration(s.surface)
                cam.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(out), executor,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(sess: CameraCaptureSession) {
                            session = sess
                            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(s.surface)
                                fps?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                            }.build()
                            sess.setRepeatingRequest(req, frameCounter, handler)
                            _status.value = _status.value.copy(state = ConnectionState.CONNECTED,
                                audio = if (UsbAudioInput.findDevice(context) != null) AudioState.RECEIVING else AudioState.NONE)
                        }
                        override fun onConfigureFailed(sess: CameraCaptureSession) = fail("Capture card rejected the format.")
                    }))
            }
            override fun onDisconnected(cam: CameraDevice) { cam.close(); device = null; waiting("Capture card unplugged.") }
            override fun onError(cam: CameraDevice, error: Int) { cam.close(); device = null; fail("Capture card error $error. Tap Reconnect.") }
        })
    }

    private val frameCounter = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            framesThisSecond++
            val now = SystemClock.elapsedRealtime()
            if (now - secondStart >= 1000) {
                _status.value = _status.value.copy(fps = framesThisSecond * 1000f / (now - secondStart))
                framesThisSecond = 0; secondStart = now
            }
        }
    }

    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            val ext = runCatching { cm.getCameraCharacteristics(cameraId).get(CameraCharacteristics.LENS_FACING) }.getOrNull()
            if (ext == CameraCharacteristics.LENS_FACING_EXTERNAL && device == null && uvc == null) handler.post { open() }
        }
    }

    // ------------------------------------------------------------ libuvc fallback

    private fun openUvc(s: FrameSink) {
        s.setContentSize(1920, 1080)   // UVCAndroid scales the camera image to the surface size
        _status.value = SourceStatus(ConnectionState.WAITING, "USB capture (UVC)",
            message = "Plug in the HDMI capture card and allow USB access when asked.")
        val helper = CameraHelper()
        uvc = helper
        helper.setStateCallback(object : ICameraHelper.StateCallback {
            override fun onAttach(device: UsbDevice) { helper.selectDevice(device) }
            override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) { helper.openCamera() }
            override fun onCameraOpen(device: UsbDevice) {
                helper.startPreview()
                helper.addSurface(s.surface, false)
                _status.value = _status.value.copy(state = ConnectionState.CONNECTED, device = device.productName ?: "USB capture",
                    width = 1920, height = 1080, message = "",
                    audio = if (UsbAudioInput.findDevice(context) != null) AudioState.RECEIVING else AudioState.NONE)
            }
            override fun onCameraClose(device: UsbDevice) { waiting("Capture stopped.") }
            override fun onDeviceClose(device: UsbDevice) {}
            override fun onDetach(device: UsbDevice) { waiting("Capture card unplugged.") }
            override fun onCancel(device: UsbDevice) { fail("USB access was denied. Tap Reconnect and allow it.") }
        })
    }

    // ------------------------------------------------------------ common

    private fun close() {
        runCatching { session?.close() }; session = null
        runCatching { device?.close() }; device = null
        sink?.let { s -> runCatching { uvc?.removeSurface(s.surface) } }
        runCatching { uvc?.release() }; uvc = null
    }

    private fun waiting(msg: String) { _status.value = _status.value.copy(state = ConnectionState.WAITING, fps = 0f, message = msg) }
    private fun fail(msg: String) { Log.w("HdmiCapture", msg); _status.value = _status.value.copy(state = ConnectionState.ERROR, message = msg) }
}
