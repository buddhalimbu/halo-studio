package app.halostudio.camera

import android.graphics.Bitmap
import android.util.Log
import app.halostudio.compositor.Compositor
import app.halostudio.core.SourceIds
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional facecam background swap: finds the person in a small copy of the facecam (Google ML
 * Kit selfie segmentation, on the phone, nothing is uploaded) and hands the mask to the
 * compositor, which puts the chosen picture behind them. Off = nothing runs.
 */
class BackgroundCutout(private val compositor: Compositor) {

    private var segmenter: Segmenter? = null
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "PersonCutout") }
    private val busy = AtomicBoolean(false)
    @Volatile private var on = false

    fun setEnabled(enabled: Boolean) {
        if (enabled == on) return
        on = enabled
        if (enabled) {
            if (segmenter == null) segmenter = Segmentation.getClient(
                SelfieSegmenterOptions.Builder()
                    .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
                    .enableRawSizeMask()
                    .build())
            compositor.setCutout(SourceIds.FACECAM) { bmp -> onFrame(bmp) }
        } else {
            compositor.setCutout(null, null)
        }
    }

    /** Called on the compositor's thread; drops the frame if the last one is still being looked at. */
    private fun onFrame(bmp: Bitmap) {
        val seg = segmenter ?: return
        if (!on || !busy.compareAndSet(false, true)) return
        try {
            seg.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener(worker) { m ->
                    if (on) compositor.setMask(m.buffer, m.width, m.height)
                    busy.set(false)
                }
                .addOnFailureListener(worker) { e ->
                    Log.w("BackgroundCutout", "person cutout failed", e)
                    busy.set(false)
                }
        } catch (t: Throwable) {
            Log.w("BackgroundCutout", "person cutout failed", t)
            busy.set(false)
        }
    }

    fun release() {
        setEnabled(false)
        runCatching { segmenter?.close() }
        segmenter = null
        worker.shutdown()
    }
}
