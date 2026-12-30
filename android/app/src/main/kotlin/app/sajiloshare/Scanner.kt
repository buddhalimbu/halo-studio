package app.sajiloshare

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** The back camera, looking for a QR code. Show it at 3:4. */
@SuppressLint("ViewConstructor", "MissingPermission")
class Scanner(context: Context, private val onText: (String) -> Unit, private val onProblem: (String) -> Unit) : TextureView(context), TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("scanner").apply { start() }
    private val work = Handler(thread.looper)
    private var camera: CameraDevice? = null
    private var surface: Surface? = null
    @Volatile private var closed = false

    init { surfaceTextureListener = this }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        val m = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        runCatching {
            val id = m.cameraIdList.firstOrNull { m.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: return problem("No back camera found. Tap Wi-Fi instead.")
            val c = m.getCameraCharacteristics(id)
            val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(SurfaceTexture::class.java)
            val size = sizes.filter { it.width * 3 == it.height * 4 && it.width <= 1440 }.maxByOrNull { it.width } ?: sizes.filter { it.width <= 1920 }.maxByOrNull { it.width } ?: sizes.first()
            st.setDefaultBufferSize(size.width, size.height)
            val s = Surface(st).also { surface = it }
            val focus = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
            m.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (closed) return d.close()
                    camera = d
                    @Suppress("DEPRECATION")
                    runCatching {
                        d.createCaptureSession(listOf(s), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(q: CameraCaptureSession) {
                                runCatching {
                                    q.setRepeatingRequest(d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(s)
                                        if (focus) set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    }.build(), null, work)
                                }
                            }
                            override fun onConfigureFailed(q: CameraCaptureSession) = problem("The camera can't be used right now.")
                        }, work)
                    }.onFailure { problem("The camera can't be used right now.") }
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); problem("Another app is using the camera.") }
                override fun onError(d: CameraDevice, e: Int) { d.close(); problem("The camera can't be used right now.") }
            }, work)
        }.onFailure { problem("The camera can't be used right now.") }
        main.postDelayed(look, 300)
    }

    private fun problem(s: String) { main.post { if (!closed) onProblem(s) } }

    private val look = object : Runnable {
        override fun run() {
            if (closed) return
            val b = runCatching { if (isAvailable) getBitmap(600, 800) else null }.getOrNull() ?: return again()
            work.post {
                val p = IntArray(600 * 800)
                b.getPixels(p, 0, 600, 0, 0, 600, 800); b.recycle()
                val t = runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(600, 800, p))), mapOf(DecodeHintType.TRY_HARDER to true)).text }.getOrNull()
                main.post { if (!closed) { if (t != null) onText(t); again() } }
            }
        }
        private fun again() { main.postDelayed(this, 150) }
    }

    fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(look)
        work.post { runCatching { camera?.close() }; surface?.release(); thread.quitSafely() }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { close(); return true }
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
}
