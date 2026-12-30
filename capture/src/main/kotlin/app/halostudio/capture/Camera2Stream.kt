package app.halostudio.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor

/**
 * Opens one Camera2 camera and streams it into a Surface. Used for the front facecam and for
 * external (USB/UVC) cameras that the phone exposes through Camera2, which is how most
 * HDMI-to-USB capture cards show up on Android 14+ devices that support external cameras.
 */
class Camera2Stream(context: Context, private val listener: Listener) {

    interface Listener {
        fun onOpened(cameraId: String, size: Size, fpsRange: Range<Int>)
        fun onClosed(cameraId: String, reason: String)
    }

    data class Choice(val cameraId: String, val size: Size, val fps: Range<Int>, val sensorOrientation: Int)

    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("Camera2Stream").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null

    /** Picks the camera and a size close to [want] (by area, preferring the same aspect) with the highest fps up to [maxFps]. */
    fun choose(lensFacing: Int, want: Size, maxFps: Int): Choice? {
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == lensFacing
        } ?: return null
        val ch = manager.getCameraCharacteristics(id)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val sizes = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        if (sizes.isEmpty()) return null
        val wantAspect = want.width.toFloat() / want.height
        val size = sizes
            .filter { it.width <= want.width && it.height <= want.height }
            .ifEmpty { sizes }
            .maxWith(compareBy<Size>({ -kotlin.math.abs(it.width.toFloat() / it.height - wantAspect).let { d -> if (d < 0.02f) 0f else d } },
                { it.width * it.height }))
        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
        // prefer a fixed range (30-30, 60-60): steadier frame pacing for streaming
        val fps = ranges.filter { it.upper <= maxFps }
            .maxWithOrNull(compareBy<Range<Int>>({ it.upper }, { it.lower }))
            ?: Range(30, 30)
        return Choice(id, size, fps, ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0)
    }

    /**
     * The same camera in 4:3, as wide as [c] and as fast. null where that wouldn't show more than [c]
     * (a sensor that isn't 4:3), or the camera can't do it.
     */
    fun taller(c: Choice): Choice? = runCatching {
        if (c.size.width * 9 != c.size.height * 16) return null
        val ch = manager.getCameraCharacteristics(c.cameraId)
        val sensor = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        if (sensor.width().toFloat() / sensor.height() > 1.36f) return null
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val size = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            .filter { it.width * 3 == it.height * 4 && it.width >= c.size.width && it.width <= 1920 &&
                map.getOutputMinFrameDuration(SurfaceTexture::class.java, it) <= 1_020_000_000L / c.fps.upper }
            .minByOrNull { it.width } ?: return null
        c.copy(size = size)
    }.getOrNull()

    fun externalCameraIds(): List<String> = manager.cameraIdList.filter {
        manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_EXTERNAL
    }

    @SuppressLint("MissingPermission") // the app requests CAMERA before starting any camera source
    fun open(choice: Choice, target: Surface) {
        close()
        try {
            val callback = object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    device = camera
                    startSession(camera, choice, target)
                }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close(); if (device === camera) device = null
                    listener.onClosed(choice.cameraId, "disconnected")
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close(); if (device === camera) device = null
                    listener.onClosed(choice.cameraId, errorText(error))
                }
            }
            if (Build.VERSION.SDK_INT >= 28) manager.openCamera(choice.cameraId, executor, callback)
            else manager.openCamera(choice.cameraId, callback, handler)
        } catch (e: Exception) {
            Log.w(TAG, "openCamera failed", e)
            listener.onClosed(choice.cameraId, e.message ?: "could not open camera")
        }
    }

    private fun startSession(camera: CameraDevice, choice: Choice, target: Surface) {
        val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    try {
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            addTarget(target)
                            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, choice.fps)
                            set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                            // some phones turn and crop the picture by themselves when the screen turns; the studio does that
                            if (Build.VERSION.SDK_INT >= 31 && manager.getCameraCharacteristics(choice.cameraId)
                                    .get(CameraCharacteristics.SCALER_AVAILABLE_ROTATE_AND_CROP_MODES)?.contains(CaptureRequest.SCALER_ROTATE_AND_CROP_NONE) == true)
                                set(CaptureRequest.SCALER_ROTATE_AND_CROP, CaptureRequest.SCALER_ROTATE_AND_CROP_NONE)
                        }.build()
                        s.setRepeatingRequest(req, null, handler)
                        listener.onOpened(choice.cameraId, choice.size, choice.fps)
                    } catch (e: Exception) {
                        listener.onClosed(choice.cameraId, e.message ?: "could not start camera")
                    }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    listener.onClosed(choice.cameraId, "camera refused the stream configuration")
                }
            }
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                camera.createCaptureSession(SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(target)), executor, callback))
            } else {
                @Suppress("DEPRECATION")
                camera.createCaptureSession(listOf(target), callback, handler)
            }
        } catch (e: Exception) {
            listener.onClosed(choice.cameraId, e.message ?: "could not configure camera")
        }
    }

    fun close() {
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        session = null; device = null
    }

    fun release() { close(); thread.quitSafely() }

    fun registerAvailability(cb: CameraManager.AvailabilityCallback) =
        if (Build.VERSION.SDK_INT >= 28) manager.registerAvailabilityCallback(executor, cb)
        else manager.registerAvailabilityCallback(cb, handler)
    fun unregisterAvailability(cb: CameraManager.AvailabilityCallback) = manager.unregisterAvailabilityCallback(cb)

    private fun errorText(e: Int) = when (e) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "camera is in use by another app"
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "too many cameras open"
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "camera disabled by device policy"
        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "camera device error"
        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "camera service error"
        else -> "camera error $e"
    }

    private companion object { const val TAG = "Camera2Stream" }
}
