package app.halostudio.capture

import android.content.Context
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.halostudio.core.ConnectionState
import app.halostudio.core.FrameSink
import app.halostudio.core.SourceStatus
import app.halostudio.core.VideoSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Front (or back) phone camera via CameraX, rendered straight into the compositor texture. */
class FacecamSource(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    override val id: String,
) : VideoSource {

    override val label = "Facecam"
    private val _status = MutableStateFlow(SourceStatus())
    override val status: StateFlow<SourceStatus> = _status

    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var sink: FrameSink? = null
    var useFront = true; private set
    private var targetRotation = android.view.Surface.ROTATION_0

    override fun bind(sink: FrameSink) {
        this.sink = sink
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            provider = future.get()
            rebind()
        }, ContextCompat.getMainExecutor(context))
    }

    /** Call with the studio phone's display rotation so the face stays upright. */
    fun setTargetRotation(rotation: Int) {
        targetRotation = rotation
        preview?.targetRotation = rotation
    }

    fun switchCamera() { useFront = !useFront; rebind() }

    override fun restart() = rebind()

    private fun rebind() {
        val p = provider ?: return
        val s = sink ?: return
        val main = ContextCompat.getMainExecutor(context)
        p.unbindAll()
        val pv = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(1280, 720),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build())
            .setTargetRotation(targetRotation)
            .build()
        pv.setSurfaceProvider(main) { request ->
            val res = request.resolution
            s.setContentSize(res.width, res.height)
            request.setTransformationInfoListener(main) { info ->
                s.setContentSize(res.width, res.height, info.rotationDegrees)
            }
            request.provideSurface(s.surface, main) { /* surface is owned by the compositor */ }
            _status.value = SourceStatus(ConnectionState.CONNECTED, if (useFront) "Front camera" else "Back camera",
                res.width, res.height, 30f)
        }
        preview = pv
        val selector = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        try {
            p.bindToLifecycle(lifecycleOwner, selector, pv)
            _status.value = _status.value.copy(state = ConnectionState.CONNECTING)
        } catch (e: Exception) {
            _status.value = SourceStatus(ConnectionState.ERROR, message = "Camera unavailable: ${e.message}")
        }
    }

    override fun unbind() {
        provider?.unbindAll()
        preview = null
        sink = null
        _status.value = SourceStatus()
    }
}
