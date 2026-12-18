package app.halostudio.app.session

import android.content.Context
import android.graphics.Bitmap
import android.view.Surface
import androidx.lifecycle.LifecycleOwner
import app.halostudio.airplay.AirPlayReceiver
import app.halostudio.audio.AudioMixer
import app.halostudio.audio.MicInput
import app.halostudio.capture.FacecamSource
import app.halostudio.capture.HdmiCaptureSource
import app.halostudio.capture.UsbAudioInput
import app.halostudio.compositor.Compositor
import app.halostudio.core.FitMode
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.NRect
import app.halostudio.core.OutputFormat
import app.halostudio.core.Presets
import app.halostudio.core.Scene
import app.halostudio.core.SourceIds
import app.halostudio.core.SourceStatus
import app.halostudio.core.VideoSource
import app.halostudio.streaming.LiveConfig
import app.halostudio.streaming.LiveState
import app.halostudio.streaming.StreamEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

enum class GameInput(val label: String) { AIRPLAY("iPhone · AirPlay"), HDMI("HDMI capture card") }

/**
 * Everything that runs while the studio is open: compositor, sources, mixer, encoder.
 * Owned by [app.halostudio.app.StudioService] so it keeps running with the screen off.
 */
class StudioSession(private val context: Context, lifecycleOwner: LifecycleOwner) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val compositor = Compositor()
    val engine = StreamEngine(context)

    val airplay = AirPlayReceiver(context, id = "airplay", receiverName = "Halo Studio")
    val hdmi = HdmiCaptureSource(context, id = "hdmi")
    val facecam = FacecamSource(context, lifecycleOwner, id = SourceIds.FACECAM)
    private val usbAudio = UsbAudioInput(context)
    val mixer = AudioMixer { pcm, pts -> engine.pushAudio(pcm, pts) }

    val scene = MutableStateFlow(Presets.landscapeClassic())
    val selectedLayer = MutableStateFlow<String?>("game")
    val gameInput = MutableStateFlow(GameInput.AIRPLAY)
    val format = MutableStateFlow(OutputFormat())

    val gameStatus: StateFlow<SourceStatus> get() = gameSource().status
    private var boundGame: VideoSource? = null
    private var textCount = 0

    init {
        compositor.setImage(SourceIds.BANNER, TextBanner.render("LIVE NOW", "Tap Banner > Choose image"))
        facecam.bind(compositor.sinkFor(facecam.id))
        mixer.add(MicInput())
        selectGameInput(GameInput.AIRPLAY)
        mixer.start()

        // keep the compositor's scene in step with the editor, mapping the logical "game" source
        combine(scene, gameInput, format) { s, g, f -> Triple(s, g, f) }
            .onEach { (s, g, f) ->
                val sourceId = if (g == GameInput.AIRPLAY) airplay.id else hdmi.id
                compositor.scene = s.copy(layers = s.layers.map { if (it.sourceId == SourceIds.GAME) it.copy(sourceId = sourceId) else it })
                compositor.setFormat(f.copy(orientation = s.orientation))
            }.launchIn(scope)
        compositor.start()
    }

    fun gameSource(): VideoSource = if (gameInput.value == GameInput.AIRPLAY) airplay else hdmi

    fun selectGameInput(input: GameInput) {
        boundGame?.unbind()
        mixer.remove(airplay.audioInput.id); mixer.remove(usbAudio.id)
        gameInput.value = input
        val src = gameSource()
        src.bind(compositor.sinkFor(src.id))
        boundGame = src
        mixer.add(if (input == GameInput.AIRPLAY) airplay.audioInput else usbAudio)
    }

    // ------------------------------------------------------------ editor

    fun applyPreset(s: Scene) { scene.value = s; selectedLayer.value = s.layers.firstOrNull()?.id }
    fun updateLayer(id: String, f: (Layer) -> Layer) { scene.value = scene.value.update(id, f) }

    fun setBanner(bitmap: Bitmap) {
        compositor.setImage(SourceIds.BANNER, bitmap)
        updateLayer("banner") { it.copy(visible = true) }
    }

    fun addText(text: String) {
        val id = "text-${++textCount}"
        compositor.setImage(id, TextBanner.render(text, null, transparent = true))
        scene.value = scene.value.copy(layers = scene.value.layers + Layer(id, "Text: $text", LayerKind.IMAGE, id,
            NRect(0.05f, 0.05f, 0.55f, 0.15f), FitMode.FIT))
        selectedLayer.value = id
    }

    fun removeLayer(id: String) {
        scene.value = scene.value.copy(layers = scene.value.layers.filterNot { it.id == id })
        if (id.startsWith("text-")) compositor.setImage(id, null)
        if (selectedLayer.value == id) selectedLayer.value = null
    }

    fun setPreviewSurface(surface: Surface?) = compositor.setPreviewSurface(surface)

    // ------------------------------------------------------------ live

    fun goLive(url: String?, bitrateKbps: Int, record: Boolean) {
        if (engine.stats.value.state != LiveState.IDLE) return
        val f = format.value.copy(orientation = scene.value.orientation)
        val surface = engine.start(LiveConfig(url = url?.takeIf { it.isNotBlank() }, format = f,
            videoBitrate = bitrateKbps * 1000, recordLocally = record))
        compositor.setEncoderSurface(surface)
    }

    fun endLive() {
        compositor.setEncoderSurface(null)
        engine.stop()
    }

    fun release() {
        endLive()
        mixer.stop()
        boundGame?.unbind()
        facecam.unbind()
        airplay.release()
        compositor.release()
        scope.cancel()
    }

    companion object {
        /** The running session, or null when the studio service is stopped. */
        val current = MutableStateFlow<StudioSession?>(null)
    }
}
