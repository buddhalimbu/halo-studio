package app.halostudio

import android.graphics.Bitmap
import app.halostudio.core.FaceFinder
import app.halostudio.core.FaceMap
import app.halostudio.core.Trail
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.File
import java.util.concurrent.Executors

/** Finds the face on the phone itself; pictures are never stored or sent. Made only when a face effect is turned on. */
class MlKitFaceFinder(
    /** Looked at instead of the camera; only the automatic check on the virtual phone (it has no face) sets this. */
    private val check: Bitmap? = null,
    /** Exists from the first look until it has gone well, so a crash in the face library can be noticed at the next start. */
    private val trying: File,
) : FaceFinder {
    private var told = false
    @Volatile private var proven = false

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "FaceFinder").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private val detector: FaceDetector? by lazy {
        runCatching {
            FaceDetection.getClient(FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
                .setMinFaceSize(0.15f)
                .setExecutor(worker)
                .build())
        }.onFailure { Trail.mark("Face finder failed: $it") }.getOrNull()
    }

    override fun find(picture: Bitmap, done: (FaceMap?) -> Unit) {
        val picture = check ?: picture
        try {
            worker.execute {
                val d = detector
                if (d == null) { done(null); return@execute }
                try {
                    if (!proven) runCatching { trying.createNewFile() }
                    d.process(InputImage.fromBitmap(picture, 0)).addOnCompleteListener(worker) { t ->
                        if (!proven) { proven = true; trying.delete() }
                        val f = if (t.isSuccessful) runCatching { map(t.result.firstOrNull(), picture) }.getOrNull() else null
                        if (!told && (f != null || !t.isSuccessful)) { told = true; Trail.mark("Face finder: " + (if (f != null) "found a face" else "failed: ${t.exception}")) }
                        done(f)
                    }
                } catch (e: Exception) { done(null) }
            }
        } catch (e: Exception) { done(null) }
    }

    private fun map(face: Face?, p: Bitmap): FaceMap? {
        fun points(vararg types: Int): FloatArray {
            val all = types.flatMap { face?.getContour(it)?.points.orEmpty() }
            return FloatArray(all.size * 2) { i -> if (i % 2 == 0) all[i / 2].x else all[i / 2].y }
        }
        if (face == null) return null
        return FaceMap.from(p.width, p.height, points(FaceContour.FACE), points(FaceContour.LEFT_EYE), points(FaceContour.RIGHT_EYE),
            points(FaceContour.UPPER_LIP_TOP, FaceContour.LOWER_LIP_BOTTOM), points(FaceContour.UPPER_LIP_BOTTOM, FaceContour.LOWER_LIP_TOP)) { x, y ->
            p.getPixel(x.toInt().coerceIn(0, p.width - 1), y.toInt().coerceIn(0, p.height - 1))
        }
    }
}
