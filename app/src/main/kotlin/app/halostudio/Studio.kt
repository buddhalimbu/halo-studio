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
import app.halostudio.capture.mirror.MirrorReceiver
import app.halostudio.chat.ChatHub
import app.halostudio.chat.ChatOverlay
import app.halostudio.compositor.Compositor
import app.halostudio.core.AutoTurn
import app.halostudio.core.BannerMove
import app.halostudio.core.FacecamFrame
import app.halostudio.core.FaceFormat
import app.halostudio.core.FullFace
import app.halostudio.core.FullLook
import app.halostudio.core.FullShow
import app.halostudio.core.FullStyle
import app.halostudio.core.FitMode
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.NRect
import app.halostudio.core.ClothLine
import app.halostudio.core.GreenCloth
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
        AIRPLAY("iPhone (AirPlay)"), ANDROID("Phone (Wi-Fi)"), USB_PHONE("Phone (USB cable)"), HDMI("HDMI capture card"),
        SCREEN("This phone's screen"), NONE("None");

        /** AirPlay's receiver needs Android 8.0; everything else works on every supported version. */
        val available get() = this != AIRPLAY || Build.VERSION.SDK_INT >= 26
    }

    val compositor = Compositor()
    private val store = SceneStore(File(context.filesDir, "layouts"))
    private val prefs = context.getSharedPreferences("studio", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    // ---- inputs
    // created only when used: below Android 8.0 the AirPlay code isn't loaded at all
    private val airplayLazy = lazy {
        // the iPhone is asked for the same frame rate as the recording, so no frame is doubled or skipped
        AirPlayReceiver(context, deviceName = "Sajilo Live ${Build.MODEL}".take(40), maxFps = _format.value.fps)
    }
    val airplayReceiver by airplayLazy
    val airplay by lazy { AirPlaySource(airplayReceiver) }
    val hdmi = HdmiCaptureSource(context)
    val mirror = MirrorReceiver(context, "Sajilo Live ${Build.MODEL}".take(40))
    val usbPhone = MirrorReceiver(context, "Sajilo Live", cable = true)
    val screen = ScreenCaptureSource(context)
    val facecam = FacecamSource(context)
    val chat = ChatHub(context)

    private val _gameInput = MutableStateFlow(GameInput.NONE)
    val gameInput: StateFlow<GameInput> = _gameInput
    private var boundGame: VideoSource? = null

    fun gameSource(input: GameInput): VideoSource? = when (input) {
        GameInput.AIRPLAY -> if (GameInput.AIRPLAY.available) airplay else null
        GameInput.ANDROID -> mirror
        GameInput.USB_PHONE -> usbPhone
        GameInput.HDMI -> hdmi
        GameInput.SCREEN -> screen
        GameInput.NONE -> null
    }

    val gameStatus: StateFlow<SourceStatus> get() = (gameSource(_gameInput.value) ?: mirror).status

    // ---- audio
    val mixer = AudioMixer()
    private val mic = MicInput()
    private val usbAudio = UsbAudioInput(context)

    // ---- scene and output
    private val _scene = MutableStateFlow(Presets.landscapeGame())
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
    private var lookRestored = false

    /** Starts preview rendering, facecam and the mixer. Call after camera and mic permissions are granted. */
    fun startStudio() {
        if (started) return
        started = true
        compositor.setFormat(_format.value)
        compositor.scene = _scene.value
        Trail.mark("compositor start")
        compositor.start()
        Trail.mark("facecam bind")
        if (_cameraOn.value) facecam.bind(compositor.sinkFor(SourceIds.FACECAM))
        mixer.add(mic)
        if (GameInput.AIRPLAY.available) mixer.add(airplay.audioInput)
        applySpeakerMode()
        mixer.setOutput { pcm, frames, ptsUs -> engine.onPcm(pcm, frames, ptsUs) }
        Trail.mark("mixer start")
        mixer.start()
        restoreImages()
        if (!lookRestored) { lookRestored = true; restoreLook() }
        setScene(_scene.value)   // so the facecam opens the right way up
        applyVoiceDelay(voiceDelayFor(_gameInput.value))
        chat.onNew = { main.post { refreshChatOverlay() } }
        main.removeCallbacks(shapeWatch); main.postDelayed(shapeWatch, 1000)
        watchPosition(true)
        Trail.mark("game input select")
        selectGame(savedGame())
    }

    private fun savedGame(): GameInput {
        val byName = prefs.getString("gameName", null)?.let { n -> GameInput.entries.firstOrNull { it.name == n } }
        val legacy = if (prefs.contains("game")) listOf(GameInput.AIRPLAY, GameInput.HDMI, GameInput.SCREEN, GameInput.NONE)
            .getOrNull(prefs.getInt("game", 0)) else null
        val g = byName ?: legacy ?: if (Build.VERSION.SDK_INT >= 26) GameInput.AIRPLAY else GameInput.ANDROID
        return if (g.available) g else GameInput.ANDROID
    }

    val isStarted get() = started

    fun stopStudio() {
        if (!started) return
        started = false
        hideFull("stop"); compositor.full = null
        stopLive()
        boundGame?.unbind(); boundGame = null
        facecam.unbind()
        chat.stopYouTube(); chat.stopFacebook()
        main.removeCallbacks(shapeWatch); watchPosition(false)
        mixer.stop()
        playBanner()
        compositor.stop()
        Trail.mark(Trail.STOPPED)
    }

    /** True while streaming or recording. */
    val isBroadcasting get() = engine.isRunning

    /**
     * Turns everything off: the stream or recording, camera, mic, iPhone and phone mirroring,
     * screen capture and chat reading. Used by Exit and when the app is swiped away while idle.
     */
    fun shutdown() {
        Trail.mark("shutdown")
        runCatching { stopStudio() }
        runCatching { screen.release() }
        runCatching { chat.release() }
    }

    /** Picks which input feeds the "Game screen" layer. Only one runs at a time. */
    fun selectGame(input: GameInput) {
        val next = gameSource(input)
        if (next === boundGame && _gameInput.value == input) return
        boundGame?.unbind()
        compositor.sinkFor(SourceIds.GAME).clearFrame()
        boundGame = next
        _gameInput.value = input
        prefs.edit().putString("gameName", input.name).apply()
        // capture card sound joins the mix only with the HDMI input, the game phone's only with phone mirroring
        if (input == GameInput.HDMI) mixer.add(usbAudio) else mixer.remove(usbAudio.id)
        if (input == GameInput.ANDROID) mixer.add(mirror.audioInput) else mixer.remove(mirror.audioInput.id)
        if (input == GameInput.USB_PHONE) mixer.add(usbPhone.audioInput) else mixer.remove(usbPhone.audioInput.id)
        if (_speakerMode.value) muteGameSound(true)
        applyVoiceDelay(voiceDelayFor(input))
        Trail.mark("game input: $input bind")
        next?.bind(compositor.sinkFor(SourceIds.GAME))
    }

    fun reconnectGame() { boundGame?.restart() }

    // ------------------------------------------------------------------ scene editing

    fun setScene(scene: Scene) {
        val turn = _facecamTurn.value
        val s = keepLook(if (scene.layers.none { it.sourceId == SourceIds.FACECAM && it.rotation != turn }) scene
                else scene.copy(layers = scene.layers.map { if (it.sourceId == SourceIds.FACECAM) it.copy(rotation = turn) else it }))
        if (s.id != _scene.value.id) shapeSeen = 0f
        _scene.value = s
        compositor.scene = s
        if (s.orientation != _format.value.orientation) setFormat(_format.value.copy(orientation = s.orientation))
        if (s.layer(CHAT_LAYER)?.box != chatBox) refreshChatOverlay()
        playBanner()
    }

    /**
     * The facecam's frame stays on when a ready-made layout is picked or the app is
     * opened again. A layout the user saved keeps the look it was saved with.
     */
    private fun keepLook(s: Scene): Scene {
        val cam = s.layers.firstOrNull { it.sourceId == SourceIds.FACECAM } ?: return s
        if (s.id != _scene.value.id && !s.id.startsWith("saved-") && cam.frame == FacecamFrame()) {
            val f = look
            return if (f == FacecamFrame()) s else s.update(cam.id) { it.copy(frame = f) }
        }
        val now = cam.frame
        if (now != look) {
            look = now
            prefs.edit().putString("look", SceneStore.putFrame(JSONObject(), now).toString()).apply()
        }
        return s
    }

    private var look: FacecamFrame = runCatching {
        SceneStore.frameFrom(JSONObject(prefs.getString("look", null) ?: "{}"))
    }.getOrDefault(FacecamFrame())

    /** The frame from last time, on the layout the app opens with. */
    private fun restoreLook() {
        val f = look
        if (f == FacecamFrame()) return
        _scene.value.layers.firstOrNull { it.sourceId == SourceIds.FACECAM && it.frame == FacecamFrame() }?.let { cam ->
            updateLayer(cam.id) { it.copy(frame = f) }
        }
    }

    // ------------------------------------------------------------------ game shape

    @Volatile private var shapeSeen = 0f

    /**
     * Once a second: when the game picture's real shape changes (a phone connects, rotates, or
     * its black borders are found), layers marked "follow the game's shape" get a box of that shape.
     */
    private val shapeWatch = object : Runnable {
        override fun run() {
            if (!started) return
            main.postDelayed(this, 1000)
            val g = _scene.value.layers.firstOrNull { it.sourceId == SourceIds.GAME && it.kind == LayerKind.VIDEO && it.matchShape } ?: return
            val a = compositor.pictureAspect(SourceIds.GAME, g.autoTrim) ?: return
            if (shapeSeen > 0f && kotlin.math.abs(a - shapeSeen) / shapeSeen < 0.03f) return
            shapeSeen = a
            setScene(Presets.matchShape(_scene.value, g.id, a, _format.value))
        }
    }

    /** Makes the game box the same shape as the game picture now (the Layer tab's button). */
    fun matchGameShape(layerId: String) {
        val l = _scene.value.layer(layerId) ?: return
        val a = compositor.pictureAspect(l.sourceId, l.autoTrim) ?: return
        setScene(Presets.matchShape(_scene.value, layerId, a, _format.value))
    }

    /** True once the game picture's shape is known, so the match button can work. */
    fun gameShapeKnown() = compositor.pictureAspect(SourceIds.GAME, false) != null

    // ------------------------------------------------------------------ voice delay

    /**
     * The game picture from another phone arrives a little after you see it on that phone, while
     * the mic is live. Holding the mic and the facecam back by the same amount puts your voice
     * back on the moment you're reacting to, and keeps your lips matching your words.
     * Saved per game input; starting values are typical delays for each kind of connection.
     */
    private val _voiceDelay = MutableStateFlow(0)
    val voiceDelay: StateFlow<Int> = _voiceDelay

    fun defaultVoiceDelay(input: GameInput) = when (input) {
        GameInput.AIRPLAY -> 200
        GameInput.ANDROID -> 150
        GameInput.USB_PHONE -> 120
        GameInput.HDMI -> 60
        GameInput.SCREEN, GameInput.NONE -> 0
    }

    private fun voiceDelayFor(input: GameInput) = prefs.getInt("voiceDelay_" + input.name, defaultVoiceDelay(input))

    fun setVoiceDelay(ms: Int) {
        val v = ms.coerceIn(0, 500)
        prefs.edit().putInt("voiceDelay_" + _gameInput.value.name, v).apply()
        applyVoiceDelay(v)
    }

    private fun applyVoiceDelay(ms: Int) {
        _voiceDelay.value = ms
        mixer.setDelay("mic", ms)
        compositor.setDelay(SourceIds.FACECAM, ms)
    }

    // ------------------------------------------------------------------ speaker mode and sound check

    private val _speakerMode = MutableStateFlow(prefs.getBoolean("speakerMode", false))
    /**
     * The mic picks up the game phone's speaker: game, teammates and you, with every game. The
     * game sound sent over Wi-Fi is muted meanwhile, so viewers don't hear the game twice.
     */
    val speakerMode: StateFlow<Boolean> = _speakerMode

    fun setSpeakerMode(on: Boolean) {
        if (on == _speakerMode.value) return
        _speakerMode.value = on
        prefs.edit().putBoolean("speakerMode", on).apply()
        mic.room = on
        muteGameSound(on)
    }

    private fun applySpeakerMode() { mic.room = _speakerMode.value; if (_speakerMode.value) muteGameSound(true) }

    private fun muteGameSound(muted: Boolean) =
        mixer.channels.value.filter { it.id != "mic" }.forEach { mixer.setMuted(it.id, muted) }

    /** [ok] null = nothing to check yet. */
    data class SoundCheck(val ok: Boolean?, val text: String)

    private var lastGameLoud = 0L

    /** Is the game's sound really arriving, and if not, why. Asked a few times a second by the Audio tab. */
    fun soundCheck(): SoundCheck? {
        val input = _gameInput.value
        if (input == GameInput.NONE || input == GameInput.SCREEN) return null
        val connected = gameStatus.value.state == app.halostudio.core.ConnectionState.CONNECTED
        if (!connected) { lastGameLoud = 0L; return SoundCheck(null, "Connect the game phone first, then its sound is checked here.") }
        if (_speakerMode.value) return SoundCheck(true, "Speaker mode is on, so the mic brings the game. Check that the Microphone bar moves with the game.")
        val now = System.currentTimeMillis()
        if (mixer.channels.value.any { it.id != "mic" && it.level > 0.002f }) lastGameLoud = now
        val phone = when (input) { GameInput.ANDROID -> mirror; GameInput.USB_PHONE -> usbPhone; else -> null }
        if (phone != null) lastGameLoud = maxOf(lastGameLoud, phone.lastLoudMs)
        if (now - lastGameLoud < 6000) return SoundCheck(true, "Game sound is arriving.")
        return SoundCheck(false, when (phone?.soundNote.orEmpty()) {
            "off" -> "\"Send game sound\" is turned off on the game phone. Turn it on there and send again."
            "old" -> "The game phone has Android 9 or older, which can't share game sound. Use Speaker mode below."
            "permission" -> "The game phone didn't allow the Microphone permission, which Android needs to share game sound. Allow it there and send again."
            "failed" -> "The game phone couldn't share its sound. Stop and send again, or use Speaker mode below."
            else -> "No game sound yet. Start the game and wait a few seconds. If it stays silent, this game blocks sound sharing: use Speaker mode below."
        })
    }

    // ------------------------------------------------------------------ facecam direction

    // 0.7.1 and older kept the last hand-picked turn, which is why the facecam could open turned
    private val _facecamAuto = MutableStateFlow(prefs.getBoolean("facecamAuto", true))
    /** The facecam keeps itself upright, however the phone is held. */
    val facecamAuto: StateFlow<Boolean> = _facecamAuto
    private val _facecamTurn = MutableStateFlow(if (_facecamAuto.value) screenTurn() else prefs.getInt("facecamTurn", 0))
    /** Facecam rotation, clockwise: 0, 90, 180 or 270 degrees. */
    val facecamTurn: StateFlow<Int> = _facecamTurn
    private var autoTurn = AutoTurn(_facecamTurn.value)

    // The sensor itself, because it keeps reporting while the phone stands still; OrientationEventListener only reports changes.
    private val position = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            if (_facecamAuto.value && autoTurn.position(AutoTurn.degrees(e.values[0], e.values[1], e.values[2]), android.os.SystemClock.elapsedRealtime())) turnFacecam(autoTurn.turn)
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, accuracy: Int) {}
    }

    /** How the screen is turned, as a facecam turn: the best guess until the position sensor answers. */
    @Suppress("DEPRECATION")
    private fun screenTurn(): Int = runCatching {
        (4 - (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation) % 4 * 90
    }.getOrDefault(0)

    /** The position sensor runs only while the studio does. Works with the phone's own auto-rotate off, too. */
    private fun watchPosition(on: Boolean) {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
        sensors.unregisterListener(position)
        if (!on || !_facecamAuto.value) return
        autoTurn = AutoTurn(_facecamTurn.value)
        val found = sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
            ?.let { sensors.registerListener(position, it, android.hardware.SensorManager.SENSOR_DELAY_NORMAL, main) } ?: false
        Trail.mark(if (found) "Phone position: on" else "Phone position: no sensor")
        if (!found) turnFacecam(screenTurn())
    }

    private fun turnFacecam(deg: Int) {
        if (_facecamTurn.value == deg) return
        _facecamTurn.value = deg
        Trail.mark("Facecam turn: $deg")
        setScene(_scene.value)
    }

    fun setFacecamAuto(on: Boolean) {
        _facecamAuto.value = on
        prefs.edit().putBoolean("facecamAuto", on).putInt("facecamTurn", _facecamTurn.value).apply()
        if (started) watchPosition(on)
    }

    /** Turns the facecam by hand; it then stays that way until automatic is switched on again. */
    fun setFacecamTurn(deg: Int) {
        val d = ((deg % 360) + 360) % 360
        turnFacecam(d)
        setFacecamAuto(false)
    }

    /** Switching 16:9 / 9:16 picks that shape's first layout so the boxes fit the canvas. */
    fun setOrientation(o: Orientation) {
        if (engine.isRunning || o == _scene.value.orientation) return
        setScene(Presets.defaultFor(o))
    }

    /** Moves the divider between the game (top) and the facecam (bottom) in the stacked layouts. */
    fun setSplit(split: Float) { if (Presets.hasSplit(_scene.value)) setScene(Presets.withSplit(_scene.value, split)) }

    fun updateLayer(id: String, f: (Layer) -> Layer) = setScene(_scene.value.update(id, f))

    fun setFormat(f: OutputFormat) {
        if (engine.isRunning) return  // the encoder size is fixed while live
        val fpsChanged = f.fps != _format.value.fps
        _format.value = f
        compositor.setFormat(f)
        if (fpsChanged && airplayLazy.isInitialized()) {
            airplayReceiver.maxFps = f.fps
            // the iPhone learns the new rate when mirroring starts again
            if (_gameInput.value == GameInput.AIRPLAY) airplayReceiver.restart()
        }
    }

    fun addText(text: String) {
        val id = "text-" + UUID.randomUUID().toString().take(6)
        setScene(_scene.value.add(Layer(id, "Text: $text".take(24), LayerKind.TEXT, id,
            NRect(0.05f, 0.05f, 0.6f, 0.14f), textStyle = TextStyle(text = text, backgroundArgb = 0x99000000.toInt()))))
    }

    // ------------------------------------------------------------------ full facecam

    /** The facecam is big now. [endsAt] in uptime ms, null = until the user taps. */
    data class FullNow(val endsAt: Long?)

    data class FullSettings(val style: FullStyle = FullStyle.SCREEN, val seconds: Int = 30, val onLive: Boolean = false,
                            val untilGame: Boolean = true, val bar: BannerMove = BannerMove.WIPE, val look: FullLook = FullLook())

    private val _fullSettings = MutableStateFlow(FullSettings(
        FullStyle.entries.firstOrNull { it.name == prefs.getString("fullStyle", null) } ?: FullStyle.SCREEN,
        prefs.getInt("fullSeconds", 30).coerceIn(FullFace.seconds), prefs.getBoolean("fullOnLive", false),
        prefs.getBoolean("fullUntilGame", true), BannerMove.entries.firstOrNull { it.name == prefs.getString("fullBar", null) } ?: BannerMove.WIPE,
        FullLook(FaceFormat.entries.firstOrNull { it.name == prefs.getString("fullFormat", null) } ?: FaceFormat.AUTO,
            prefs.getFloat("fullFill", 1f).coerceIn(0f, 1f), prefs.getFloat("fullMove", 0f).coerceIn(-1f, 1f))))
    val fullSettings: StateFlow<FullSettings> = _fullSettings
    private val _full = MutableStateFlow<FullNow?>(null)
    val full: StateFlow<FullNow?> = _full
    private var gameWasWide = false

    fun setFull(f: FullSettings) {
        _fullSettings.value = f
        compositor.fullLook = f.look
        prefs.edit().putString("fullStyle", f.style.name).putInt("fullSeconds", f.seconds).putBoolean("fullOnLive", f.onLive)
            .putBoolean("fullUntilGame", f.untilGame).putString("fullBar", f.bar.name)
            .putString("fullFormat", f.look.format.name).putFloat("fullFill", f.look.fill).putFloat("fullMove", f.look.move).apply()
    }

    // ------------------------------------------------------------------ green cloth

    private val _cloth = MutableStateFlow(GreenCloth(prefs.getBoolean("clothOn", false),
        ClothLine.entries.firstOrNull { it.name == prefs.getString("clothLine", null) } ?: ClothLine.NONE,
        prefs.getFloat("clothMore", 0.5f).coerceIn(0f, 1f), prefs.getFloat("clothSoft", 0.35f).coerceIn(0f, 1f), prefs.getInt("clothColor", GreenCloth.CLOTH))
        .also { compositor.cloth = it })
    /** How the person is cut out of a green cloth. Kept beside the layouts, so none of them changes. */
    val cloth: StateFlow<GreenCloth> = _cloth
    private val _clothNote = MutableStateFlow<String?>(null)
    val clothNote: StateFlow<String?> = _clothNote

    fun setCloth(c: GreenCloth) {
        val first = c.on && !_cloth.value.on
        _cloth.value = c
        compositor.cloth = c
        prefs.edit().putBoolean("clothOn", c.on).putString("clothLine", c.line.name).putFloat("clothMore", c.more).putFloat("clothSoft", c.soft).putInt("clothColor", c.color).apply()
        if (first) { Trail.mark("Green cloth: on"); findCloth() }
        if (!c.on) _clothNote.value = null
    }

    /** Takes the cloth's colour from the camera, so a darker, lighter or blue one works too. */
    fun findCloth() = compositor.findCloth { found ->
        main.post {
            if (_cloth.value.on) {
                if (found != null) setCloth(_cloth.value.copy(color = found))
                _clothNote.value = if (found != null) null else "No green or blue cloth seen. Turn the camera on, put the cloth behind you with light on it, and tap the button again."
                Trail.mark("Green cloth: " + (found?.let { "%06x".format(it and 0xFFFFFF) } ?: "not seen"))
            }
        }
    }

    /** Makes the facecam big for the chosen time. The layout itself is never changed, so it always comes back as it was. */
    fun showFull() {
        if (!started || compositor.full != null || _scene.value.layers.none { it.sourceId == SourceIds.FACECAM }) return
        val f = _fullSettings.value
        gameWasWide = gameWide()
        compositor.fullLook = f.look
        compositor.full = FullShow(f.style, f.bar, android.os.SystemClock.uptimeMillis())
        _full.value = FullNow(android.os.SystemClock.uptimeMillis() + f.seconds * 1000L)
        Trail.mark("Full facecam: ${f.style} for ${f.seconds} s")
        main.removeCallbacks(fullWatch); main.postDelayed(fullWatch, 200)
    }

    fun hideFull(why: String = "button") {
        if (_full.value == null) return
        main.removeCallbacks(fullWatch)
        compositor.full?.close(android.os.SystemClock.uptimeMillis())
        _full.value = null
        Trail.mark("Full facecam: back ($why)")
    }

    fun moreFull(seconds: Int) { _full.value = _full.value?.let { f -> f.copy(endsAt = (f.endsAt ?: return) + seconds * 1000L) } }
    fun keepFull() { _full.value = _full.value?.copy(endsAt = null) }

    private fun gameWide() = _gameInput.value != GameInput.NONE && (compositor.pictureAspect(SourceIds.GAME, true) ?: 0f) > 1.2f

    /** Ends it when the time is over, or when the game phone turns sideways: that's when a game opens. */
    private val fullWatch = object : Runnable {
        override fun run() {
            val now = _full.value ?: return
            val wide = gameWide()
            when {
                now.endsAt != null && android.os.SystemClock.uptimeMillis() >= now.endsAt -> return hideFull("time")
                wide && !gameWasWide && _fullSettings.value.untilGame -> return hideFull("game")
            }
            gameWasWide = wide
            main.postDelayed(this, 200)
        }
    }

    // ------------------------------------------------------------------ moving banner

    private val banner = MovingBanner(context, compositor)
    private val _bannerMoves = MutableStateFlow(banner.exists)
    /** The chosen banner is an MP4 or a moving GIF. */
    val bannerMoves: StateFlow<Boolean> = _bannerMoves
    private val _bannerMoving = MutableStateFlow(prefs.getBoolean("bannerMoving", true))
    /** The switch: off shows its first picture and saves battery. */
    val bannerMoving: StateFlow<Boolean> = _bannerMoving
    private val _bannerNote = MutableStateFlow<String?>(null)
    val bannerNote: StateFlow<String?> = _bannerNote

    fun setBannerMoving(on: Boolean) { _bannerMoving.value = on; prefs.edit().putBoolean("bannerMoving", on).apply(); playBanner() }

    /** Plays only while the studio runs and the banner can be seen. */
    private fun playBanner() = banner.play(started && _bannerMoving.value && _bannerMoves.value &&
        _scene.value.layers.any { it.sourceId == SourceIds.BANNER && it.visible && it.opacity > 0f })

    /** A picture, MP4 or GIF for the banner. */
    fun addBanner(uri: Uri) {
        _bannerNote.value = null
        val type = context.contentResolver.getType(uri).orEmpty()
        if (!type.startsWith("video/") && type != "image/gif") return addImage(uri, true)
        _bannerNote.value = "Opening the banner..."
        Thread {
            val problem = banner.take(uri)
            main.post {
                if (problem != null && type == "image/gif") { _bannerNote.value = null; addImage(uri, true); return@post }   // a GIF with one picture
                _bannerNote.value = problem
                _bannerMoves.value = banner.exists
                if (problem == null) showBanner() else playBanner()
            }
        }.start()
    }

    private fun showBanner() {
        val existing = _scene.value.layers.firstOrNull { it.sourceId == SourceIds.BANNER }
        if (existing == null) {
            val box = if (_scene.value.orientation == Orientation.LANDSCAPE) NRect(40f / 1920f, 30f / 1080f, 680f / 1920f, 190f / 1080f)
                      else NRect(60f / 1080f, 48f / 1920f, 1020f / 1080f, 208f / 1920f)
            setScene(_scene.value.add(Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, box, FitMode.FIT, blurBars = false)))
        } else updateLayer(existing.id) { it.copy(visible = true) }
    }

    /** A picture from the photo picker, as a new layer or as the banner. */
    fun addImage(uri: Uri, asBanner: Boolean) {
        val bmp = decode(uri) ?: return
        if (asBanner) {
            banner.forget(); _bannerMoves.value = false
            compositor.setImage(SourceIds.BANNER, bmp)
            runCatching { File(context.filesDir, "banner.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            showBanner()
            return
        }
        val id = "image-" + UUID.randomUUID().toString().take(6)
        compositor.setImage(id, bmp)
        val aspect = bmp.width.toFloat() / bmp.height
        val f = _format.value
        val h = 0.25f
        val w = (h * aspect * f.height / f.width).coerceAtMost(0.9f)
        setScene(_scene.value.add(Layer(id, "Image", LayerKind.IMAGE, id, NRect(0.05f, 0.05f, 0.05f + w, 0.05f + h), FitMode.FIT, blurBars = false)))
    }

    // ------------------------------------------------------------------ facecam photo and camera

    private val _facecamPhoto = MutableStateFlow(File(context.filesDir, "facecam-photo.png").exists())
    /** True when a photo is set to show in the facecam box while the facecam is hidden or off. */
    val facecamPhoto: StateFlow<Boolean> = _facecamPhoto

    fun setFacecamPhoto(uri: Uri?) {
        val f = File(context.filesDir, "facecam-photo.png")
        if (uri == null) { f.delete(); compositor.setImage(SourceIds.FACECAM_PHOTO, null); _facecamPhoto.value = false; return }
        val bmp = decode(uri) ?: return
        compositor.setImage(SourceIds.FACECAM_PHOTO, bmp)
        runCatching { f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        _facecamPhoto.value = true
    }

    private val _facecamFrame = MutableStateFlow(File(context.filesDir, "facecam-frame.png").exists())
    /** True when the user has chosen a frame picture of their own. */
    val facecamFrame: StateFlow<Boolean> = _facecamFrame

    fun setFacecamFrame(uri: Uri): Boolean {
        val bmp = decode(uri) ?: return false
        compositor.setImage(SourceIds.FACECAM_FRAME, bmp)
        runCatching { File(context.filesDir, "facecam-frame.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        _facecamFrame.value = true
        return true
    }

    private val _cameraOn = MutableStateFlow(true)
    val cameraOn: StateFlow<Boolean> = _cameraOn

    /** Turns the front camera off (the photo shows instead, if one is set) or back on. */
    fun setCameraOn(on: Boolean) {
        if (on == _cameraOn.value) return
        _cameraOn.value = on
        if (!started) return
        if (on) facecam.bind(compositor.sinkFor(SourceIds.FACECAM)) else facecam.unbind()
    }

    // ------------------------------------------------------------------ starting soon / be right back

    enum class Cover(val text: String) { STARTING("Stream starting soon"), BRB("Be right back") }

    private val _cover = MutableStateFlow<Cover?>(null)
    val cover: StateFlow<Cover?> = _cover
    private var gainBeforeCover = 1f

    /**
     * Covers the whole stream with a "Stream starting soon" or "Be right back" card and mutes
     * every sound (mic, game, phone) until it is taken off. null takes it off.
     */
    fun setCover(c: Cover?) {
        val was = _cover.value
        if (was == c) return
        if (was == null && c != null) { gainBeforeCover = mixer.masterGain; mixer.masterGain = 0f }
        if (was != null && c == null) mixer.masterGain = gainBeforeCover
        _cover.value = c
        val without = _scene.value.remove(BRB_LAYER)
        setScene(if (c == null) without else without.add(Layer(BRB_LAYER, c.text, LayerKind.TEXT, BRB_LAYER, NRect.FULL,
            locked = true, textStyle = TextStyle(text = c.text, sizeFraction = 0.08f, backgroundArgb = 0xF0101318.toInt()))))
    }

    // ------------------------------------------------------------------ chat overlay

    private val _chatOverlay = MutableStateFlow(false)
    val chatOverlay: StateFlow<Boolean> = _chatOverlay
    @Volatile private var chatBox: NRect? = null
    private var lastChatDraw = 0L

    /** Shows the viewer chat as a box on the stream. */
    fun setChatOverlay(on: Boolean) {
        _chatOverlay.value = on
        val without = _scene.value.remove(CHAT_LAYER)
        if (!on) { setScene(without); compositor.setImage(SourceIds.CHAT, null); chatBox = null; return }
        val box = if (_scene.value.orientation == Orientation.LANDSCAPE) NRect(0.015f, 0.52f, 0.34f, 0.97f)
                  else NRect(0.04f, 0.58f, 0.80f, 0.86f)
        setScene(without.add(Layer(CHAT_LAYER, "Chat", LayerKind.IMAGE, SourceIds.CHAT, box, FitMode.STRETCH, blurBars = false)))
        refreshChatOverlay()
    }

    private fun refreshChatOverlay() {
        val l = _scene.value.layer(CHAT_LAYER) ?: return
        val now = System.currentTimeMillis()
        if (now - lastChatDraw < 400 && l.box == chatBox) {
            main.removeCallbacks(chatRedraw); main.postDelayed(chatRedraw, 450); return
        }
        lastChatDraw = now
        chatBox = l.box
        val f = _format.value
        val (w, h) = Presets.pixelSize(l.box, f)
        compositor.setImage(SourceIds.CHAT, ChatOverlay.render(chat.messages.value.takeLast(30), w, h))
    }

    private val chatRedraw = Runnable { refreshChatOverlay() }

    fun removeLayer(id: String) = setScene(_scene.value.remove(id))

    fun saveLayout(name: String) {
        val s = _scene.value.copy(id = "saved-" + UUID.randomUUID().toString().take(8), name = name)
        store.save(s)
        _saved.value = store.list()
    }

    fun deleteLayout(id: String) { store.delete(id); _saved.value = store.list() }

    private fun restoreImages() {
        val f = File(context.filesDir, "banner.png")
        if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path)?.let { compositor.setImage(SourceIds.BANNER, it) }
        File(context.filesDir, "facecam-bg.png").delete()   // left over from build 11's background swap
        val p = File(context.filesDir, "facecam-photo.png")
        if (p.exists()) android.graphics.BitmapFactory.decodeFile(p.path)?.let { compositor.setImage(SourceIds.FACECAM_PHOTO, it) }
        val own = File(context.filesDir, "facecam-frame.png")
        if (own.exists()) android.graphics.BitmapFactory.decodeFile(own.path)?.let { compositor.setImage(SourceIds.FACECAM_FRAME, it) }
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
    fun goLive(videoBitrate: Int, record: Boolean, recordOnly: Boolean = false): String? {
        if (engine.isRunning) return null
        val dests = if (recordOnly) emptyList() else _destinations.value.filter { it.enabled }
        if (dests.isEmpty() && !record) return "Turn on at least one platform, or turn on recording"
        dests.firstNotNullOfOrNull { it.problem() }?.let { return it }
        val f = _format.value
        var target: RecordTarget? = null
        return try {
            if (record || recordOnly) target = makeRecordTarget() ?: return "Can't create the recording file on this phone"
            val surface = engine.start(BroadcastEngine.Settings(f.width, f.height, f.fps, videoBitrate), dests,
                target?.pfd?.fileDescriptor, target?.path)
            recordTarget = target
            compositor.setEncoderSurface(surface)
            StudioService.update(context)
            Trail.mark("live started")
            if (_fullSettings.value.onLive) showFull()
            null
        } catch (t: Throwable) {
            Trail.mark("go live failed: $t")
            runCatching { compositor.setEncoderSurface(null) }
            runCatching { engine.stop() }
            target?.pfd?.let { runCatching { it.close() } }
            "This phone's video encoder refused to start (${t.message ?: t.javaClass.simpleName}). Try 720p or a lower bitrate"
        }
    }

    private class RecordTarget(val pfd: android.os.ParcelFileDescriptor?, val path: String?, val where: String)
    private var recordTarget: RecordTarget? = null
    /** Where the last recording went, in words. */
    var lastRecording: String = ""; private set

    /** Movies/Sajilo Live in the gallery on Android 10+; the app's own Movies folder before that. */
    private fun makeRecordTarget(): RecordTarget? = runCatching {
        val name = "SajiloLive_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())}.mp4"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_MOVIES + "/Sajilo Live")
            }
            val uri = context.contentResolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
            RecordTarget(context.contentResolver.openFileDescriptor(uri, "rw"), null, "Gallery > Movies > Sajilo Live")
        } else {
            val dir = File(context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: context.filesDir, "Sajilo Live").apply { mkdirs() }
            val file = File(dir, name)
            if (Build.VERSION.SDK_INT >= 26) RecordTarget(android.os.ParcelFileDescriptor.open(file,
                android.os.ParcelFileDescriptor.MODE_READ_WRITE or android.os.ParcelFileDescriptor.MODE_CREATE), null, file.path)
            else RecordTarget(null, file.path, file.path)
        }
    }.getOrNull()

    fun stopLive() {
        if (!engine.isRunning) return
        runCatching { compositor.setEncoderSurface(null) }
        runCatching { engine.stop() }
        recordTarget?.let { lastRecording = it.where; runCatching { it.pfd?.close() } }
        recordTarget = null
        Trail.mark("live stopped")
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
        const val CHAT_LAYER = "chat"
        const val BRB_LAYER = "brb"
        val resolutions = Resolution.entries
        fun Context.studio() = (applicationContext as HaloApp).studio
    }
}
