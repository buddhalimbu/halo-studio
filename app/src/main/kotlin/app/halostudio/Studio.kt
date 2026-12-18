package app.halostudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.halostudio.airplay.AirPlayReceiver
import app.halostudio.airplay.AirPlaySource
import app.halostudio.audio.AudioMixer
import app.halostudio.audio.MicInput
import app.halostudio.audio.UsbAudioInput
import app.halostudio.capture.FacecamSource
import app.halostudio.capture.HdmiCaptureSource
import app.halostudio.capture.ScreenCaptureSource
import app.halostudio.compositor.Compositor
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.NRect
import app.halostudio.core.Orientation
import app.halostudio.core.OutputFormat
import app.halostudio.core.Presets
import app.halostudio.core.Resolution
import app.halostudio.core.Scene
import app.halostudio.core.SceneStore
import app.halostudio.core.SourceIds
import app.halostudio.core.SourceStatus
import app.halostudio.core.TextStyle
import app.halostudio.core.Trail
import app.halostudio.core.VideoSource
import app.halostudio.streaming.BroadcastEngine
import app.halostudio.streaming.Destination
import app.halostudio.streaming.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Everything the studio owns: the scene, the compositor, the inputs, the audio mixer and the
 * broadcast engine. One instance for the app's lifetime; the UI and the foreground service
 * both talk to it.
 */
class Studio(private val context: Context) {

    enum class GameInput(val label: String) {
        AIRPLAY("iPhone (AirPlay)"), HDMI("HDMI capture card"), SCREEN("This phone's screen"), NONE("None")
    }

    val compositor = Compositor()
    private val store = SceneStore(File(context.filesDir, "layouts"))
    private val prefs = context.getSharedPreferences("studio", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    // ---- inputs
    val airplayReceiver = AirPlayReceiver(context, deviceName = "Halo Studio ${Build.MODEL}".take(40))
    val airplay = AirPlaySource(airplayReceiver)
    val hdmi = HdmiCaptureSource(context)
    val screen = ScreenCaptureSource { context.resources.displayMetrics }
    val facecam = FacecamSource(context)

    private val _gameInput = MutableStateFlow(GameInput.NONE)
    val gameInput: StateFlow<GameInput> = _gameInput
    private var boundGame: VideoSource? = null

    fun gameSource(input: GameInput): VideoSource? = when (input) {
        GameInput.AIRPLAY -> airplay
        GameInput.HDMI -> hdmi
        GameInput.SCREEN -> screen
        GameInput.NONE -> null
    }

    val gameStatus: StateFlow<SourceStatus> get() = (gameSource(_gameInput.value) ?: airplay).status

    // ---- audio
    val mixer = AudioMixer()
    private val mic = MicInput()
    private val usbAudio = UsbAudioInput(context)

    // ---- scene and output
    private val _scene = MutableStateFlow(Presets.landscapeClassic())
    val scene: StateFlow<Scene> = _scene
    private val _format = MutableStateFlow(OutputFormat())
    val format: StateFlow<OutputFormat> = _format
    private val _saved = MutableStateFlow(store.list())
    val savedLayouts: StateFlow<List<Scene>> = _saved

    // ---- broadcast
    val engine = BroadcastEngine()
    private val _destinations = MutableStateFlow(loadDestinations())
    val destinations: StateFlow<List<Destination>> = _destinations

    private var started = false

    /** Starts preview rendering, facecam and the mixer. Call after camera and mic permissions are granted. */
    fun startStudio() {
        if (started) return
        started = true
        compositor.setFormat(_format.value)
        compositor.scene = _scene.value
        Trail.mark("compositor start")
        compositor.start()
        Trail.mark("facecam bind")
        facecam.bind(compositor.sinkFor(SourceIds.FACECAM))
        mixer.add(mic)
        mixer.add(airplay.audioInput)
        mixer.setOutput { pcm, frames, ptsUs -> engine.onPcm(pcm, frames, ptsUs) }
        Trail.mark("mixer start")
        mixer.start()
        restoreBanner()
        Trail.mark("game input select")
        selectGame(GameInput.entries.getOrNull(prefs.getInt("game", GameInput.AIRPLAY.ordinal)) ?: GameInput.AIRPLAY)
    }

    fun stopStudio() {
        if (!started) return
        started = false
        stopLive()
        boundGame?.unbind(); boundGame = null
        facecam.unbind()
        mixer.stop()
        compositor.stop()
    }

    /** Picks which input feeds the "Game screen" layer. Only one runs at a time. */
    fun selectGame(input: GameInput) {
        val next = gameSource(input)
        if (next === boundGame && _gameInput.value == input) return
        boundGame?.unbind()
        compositor.sinkFor(SourceIds.GAME).clearFrame()
        boundGame = next
        _gameInput.value = input
        prefs.edit().putInt("game", input.ordinal).apply()
        // capture card sound joins the mix only with the HDMI input
        if (input == GameInput.HDMI) mixer.add(usbAudio) else mixer.remove(usbAudio.id)
        Trail.mark("game input: $input bind")
        next?.bind(compositor.sinkFor(SourceIds.GAME))
    }

    fun reconnectGame() { boundGame?.restart() }

    // ------------------------------------------------------------------ scene editing

    fun setScene(s: Scene) {
        _scene.value = s
        compositor.scene = s
        if (s.orientation != _format.value.orientation) setFormat(_format.value.copy(orientation = s.orientation))
    }

    fun updateLayer(id: String, f: (Layer) -> Layer) = setScene(_scene.value.update(id, f))

    fun setFormat(f: OutputFormat) {
        if (engine.isRunning) return  // the encoder size is fixed while live
        _format.value = f
        compositor.setFormat(f)
    }

    fun addText(text: String) {
        val id = "text-" + UUID.randomUUID().toString().take(6)
        setScene(_scene.value.add(Layer(id, "Text: $text".take(24), LayerKind.TEXT, id,
            NRect(0.05f, 0.05f, 0.6f, 0.14f), textStyle = TextStyle(text = text, backgroundArgb = 0x99000000.toInt()))))
    }

    /** A picture from the photo picker, as a new layer or as the banner. */
    fun addImage(uri: Uri, asBanner: Boolean) {
        val bmp = decode(uri) ?: return
        if (asBanner) {
            compositor.setImage(SourceIds.BANNER, bmp)
            runCatching { File(context.filesDir, "banner.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            if (_scene.value.layers.none { it.sourceId == SourceIds.BANNER }) {
                setScene(_scene.value.add(Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(0.05f, 0.03f, 0.5f, 0.15f))))
            } else _scene.value.layers.first { it.sourceId == SourceIds.BANNER }.let { l -> updateLayer(l.id) { it.copy(visible = true) } }
            return
        }
        val id = "image-" + UUID.randomUUID().toString().take(6)
        compositor.setImage(id, bmp)
        val aspect = bmp.width.toFloat() / bmp.height
        val f = _format.value
        val h = 0.25f
        val w = (h * aspect * f.height / f.width).coerceAtMost(0.9f)
        setScene(_scene.value.add(Layer(id, "Image", LayerKind.IMAGE, id, NRect(0.05f, 0.05f, 0.05f + w, 0.05f + h))))
    }

    fun removeLayer(id: String) = setScene(_scene.value.remove(id))

    fun saveLayout(name: String) {
        val s = _scene.value.copy(id = "saved-" + UUID.randomUUID().toString().take(8), name = name)
        store.save(s)
        _saved.value = store.list()
    }

    fun deleteLayout(id: String) { store.delete(id); _saved.value = store.list() }

    private fun restoreBanner() {
        val f = File(context.filesDir, "banner.png")
        if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path)?.let { compositor.setImage(SourceIds.BANNER, it) }
    }

    private fun decode(uri: Uri): Bitmap? = if (Build.VERSION.SDK_INT < 28) decodeLegacy(uri) else runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > 1920) d.setTargetSampleSize((longest + 1919) / 1920)
        }
    }.getOrNull()

    /** Android 8 and 8.1 have no ImageDecoder. */
    private fun decodeLegacy(uri: Uri): Bitmap? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / sample > 1920) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull()

    // ------------------------------------------------------------------ going live

    fun setDestinations(list: List<Destination>) {
        _destinations.value = list
        saveDestinations(list)
    }

    /** Returns null when live started, or a sentence saying what to fix. */
    fun goLive(videoBitrate: Int, record: android.os.ParcelFileDescriptor?): String? {
        val dests = _destinations.value.filter { it.enabled }
        if (dests.isEmpty() && record == null) return "Turn on at least one platform, or turn on recording"
        dests.firstNotNullOfOrNull { it.problem() }?.let { return it }
        val f = _format.value
        val surface = engine.start(BroadcastEngine.Settings(f.width, f.height, f.fps, videoBitrate), dests, record?.fileDescriptor)
        recordFd = record
        compositor.setEncoderSurface(surface)
        StudioService.update(context)
        return null
    }

    private var recordFd: android.os.ParcelFileDescriptor? = null

    fun stopLive() {
        if (!engine.isRunning) return
        compositor.setEncoderSurface(null)
        engine.stop()
        recordFd?.close(); recordFd = null
        StudioService.update(context)
    }

    private fun loadDestinations(): List<Destination> {
        val raw = prefs.getString("destinations", null)
        if (raw != null) runCatching {
            val a = JSONArray(raw)
            return (0 until a.length()).map { a.getJSONObject(it) }.map {
                Destination(Platform.valueOf(it.getString("platform")), it.optString("server"), it.optString("key"), it.optBoolean("enabled"))
            }
        }
        return Platform.entries.map { Destination(it, enabled = false) }
    }

    // Stream keys stay in this app's private storage on the phone; they are never sent anywhere
    // except to the platform's own server when going live.
    private fun saveDestinations(list: List<Destination>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("platform", it.platform.name).put("server", it.server).put("key", it.streamKey).put("enabled", it.enabled)) }
        prefs.edit().putString("destinations", a.toString()).apply()
    }

    companion object {
        val resolutions = Resolution.entries
        fun Context.studio() = (applicationContext as HaloApp).studio
    }
}
