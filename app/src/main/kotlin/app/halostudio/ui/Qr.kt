package app.halostudio.ui

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import app.halostudio.capture.Camera2Stream
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object Qr {
    /** Dark squares on white, with the quiet edge that scanners need. */
    fun picture(text: String, side: Int = 560): Bitmap? = runCatching {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, side, side,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 3))
        val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF101318.toInt() else 0xFFFFFFFF.toInt() }
        Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
    }.getOrNull()

    fun read(pixels: IntArray, w: Int, h: Int): String? = runCatching {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels))), mapOf(DecodeHintType.TRY_HARDER to true)).text
    }.getOrNull()
}

/** The back camera, looking for a QR code. [onText] is called for every code it reads; [onProblem] when the camera can't be used. */
@Composable
fun QrScanner(modifier: Modifier = Modifier, onText: (String) -> Unit, onProblem: (String) -> Unit) {
    val holder = remember { arrayOfNulls<Any>(3) }   // the view, the camera and its surface
    AndroidView(modifier = modifier.fillMaxWidth().aspectRatio(3f / 4f), factory = { context ->
        TextureView(context).also { v ->
            holder[0] = v
            v.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    runCatching {
                        val cam = Camera2Stream(context, object : Camera2Stream.Listener {
                            override fun onOpened(cameraId: String, size: Size, fpsRange: Range<Int>) {}
                            override fun onClosed(cameraId: String, reason: String) { v.post { onProblem("Camera: $reason") } }
                        })
                        holder[1] = cam
                        val c = cam.choose(CameraCharacteristics.LENS_FACING_BACK, Size(1280, 960), 30)
                        if (c == null) { onProblem("No back camera found. Type the address instead"); return }
                        st.setDefaultBufferSize(c.size.width, c.size.height)
                        val s = Surface(st).also { holder[2] = it }
                        cam.open(c, s)
                    }.onFailure { onProblem("Camera: ${it.message}") }
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { (holder[1] as? Camera2Stream)?.close(); return true }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
    })
    LaunchedEffect(Unit) {
        while (true) {
            delay(250)
            val v = holder[0] as? TextureView ?: continue
            if (!v.isAvailable) continue
            val bmp = runCatching { v.getBitmap(600, 800) }.getOrNull() ?: continue
            val text = withContext(Dispatchers.Default) {
                val px = IntArray(bmp.width * bmp.height)
                bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                Qr.read(px, bmp.width, bmp.height).also { bmp.recycle() }
            }
            if (text != null) onText(text)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            (holder[1] as? Camera2Stream)?.release()
            (holder[2] as? Surface)?.release()
        }
    }
}
