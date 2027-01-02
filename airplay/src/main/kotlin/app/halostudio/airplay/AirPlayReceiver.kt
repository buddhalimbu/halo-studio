package app.halostudio.airplay

import app.halostudio.core.Trail
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.Surface
import io.github.jqssun.airplay.bridge.LogListener
import io.github.jqssun.airplay.bridge.NativeBridge
import io.github.jqssun.airplay.bridge.RaopCallbackHandler
import io.github.jqssun.airplay.discovery.MdnsService
import io.github.jqssun.airplay.discovery.NsdServiceManager
import io.github.jqssun.airplay.renderer.AudioRenderer
import io.github.jqssun.airplay.renderer.VideoRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Built-in AirPlay screen mirroring receiver.
 *
 * The phone advertises itself on the Wi-Fi network (mDNS _airplay._tcp and _raop._tcp), so an
 * iPhone on the same network lists it under Control Center > Screen Mirroring. Mirrored
 * H.264/H.265 is decoded by MediaCodec and drawn into [setOutputSurface], which the app points
 * at a compositor sink, so the iPhone screen is an ordinary video layer in the scene. Decoded
 * audio is kept inside the app (capture mode) and read by the mixer through [readAudio].
 *
 * The protocol work is UxPlay (GPL-3.0) via jqssun/android-airplay-server (GPL-3.0); see NOTICE.md.
 */
class AirPlayReceiver(
    context: Context,
    /** Name shown on the iPhone's Screen Mirroring list. */
    @Volatile var deviceName: String = "Halo Studio",
    /** Largest picture the iPhone is asked to send. The iPhone keeps its own aspect ratio inside it. */
    private val maxWidth: Int = 1920,
    private val maxHeight: Int = 1080,
    /** Frame rate the iPhone is asked for; set it to the recording's rate (applies on the next start). */
    @Volatile var maxFps: Int = 60,
    /** Ask the iPhone to show a 4-digit code that must be entered... on this phone's screen. */
    private val requirePin: Boolean = false,
) : RaopCallbackHandler, LogListener {

    enum class Phase { STOPPED, STARTING, ADVERTISING, CONNECTED, MIRRORING, FAILED }

    data class State(
        val phase: Phase = Phase.STOPPED,
        val width: Int = 0,
        val height: Int = 0,
        val codec: String = "",
        val decodeFps: Int = 0,
        val bitrateKbps: Int = 0,
        val audioCodec: String = "",
        val audioFlowing: Boolean = false,
        val pin: String = "",
        val error: String = "",
        val port: Int = 0,
    )

    private val ctx = context.applicationContext
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Called (on a native thread) when the mirrored picture changes size. */
    @Volatile var onVideoSize: ((Int, Int) -> Unit)? = null

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "AirPlayControl") }
    private val handleLock = ReentrantReadWriteLock()
    @Volatile private var handle = 0L
    private var nsd: NsdServiceManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val video = VideoRenderer(ctx)
    private val audio = AudioRenderer()
    private var outputSurface: Surface? = null
    private var connections = 0
    @Volatile private var lastAudioNs = 0L

    // ------------------------------------------------------------------ control

    fun hasLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT < 37 ||
            ctx.checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun start() = worker.execute { startBlocking() }
    fun stop() = worker.execute { stopBlocking(Phase.STOPPED) }
    /** The Reconnect button: drops any session and advertises again. */
    fun restart() = worker.execute { stopBlocking(Phase.STOPPED); startBlocking() }

    fun release() {
        worker.execute { stopBlocking(Phase.STOPPED); video.release() }
        worker.shutdown()
    }

    /** Where decoded frames are drawn. Pass the compositor's sink surface. */
    fun setOutputSurface(surface: Surface?) {
        val old = outputSurface
        outputSurface = surface
        if (surface != null) video.setSurface(surface) else if (old != null) video.clearSurface(old)
    }

    /** Called on the decoder's thread with the moment the next picture is to be shown. */
    var onPaced: ((Long) -> Unit)?
        get() = video.onPaced
        set(v) { video.onPaced = v }

    /** Mixer side: interleaved stereo 44.1 kHz. Returns frames of real audio. */
    fun readAudio(dst: ShortArray, frames: Int): Int = handleLock.read {
        val h = handle
        if (h == 0L) { dst.fill(0, 0, frames * 2); return 0 }
        val n = NativeBridge.nativeServerAudioRead(h, dst, frames)
        if (n > 0) lastAudioNs = System.nanoTime()
        n
    }

    /** Volume the iPhone asked for is applied inside the engine; this is the app-side mirror of it. */
    fun setReceiverGain(gain: Float) = audio.setClientGain(gain)

    /** Refreshes fps, bitrate and audio flags. Call about once a second while the card is visible. */
    fun pollStats() {
        val s = _state.value
        val audioFlowing = System.nanoTime() - lastAudioNs < 1_000_000_000L
        _state.value = s.copy(
            decodeFps = if (s.phase == Phase.MIRRORING) video.fps else 0,
            bitrateKbps = if (s.phase == Phase.MIRRORING) (video.bitrateBps / 1000).toInt() else 0,
            codec = video.codecName.ifEmpty { s.codec },
            audioCodec = audio.codecLabel,
            audioFlowing = audioFlowing,
        )
    }

    private fun startBlocking() {
        if (handle != 0L) return
        if (!hasLocalNetworkPermission()) {
            _state.value = State(Phase.FAILED, error = "Allow nearby devices on the local network so the iPhone can find this phone")
            return
        }
        _state.value = State(Phase.STARTING)
        try {
            wakeLock = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HaloStudio:AirPlay").apply { acquire() }
            Trail.mark("AirPlay: loading native code")
            val nsd = NsdServiceManager(ctx).also { this.nsd = it }
            nsd.acquireMulticastLock()

            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val sr = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
            val burst = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 192
            NativeBridge.nativeSetDefaultStreamValues(sr, burst)

            val keyFile = ctx.filesDir.resolve("airplay.pem").absolutePath
            Trail.mark("AirPlay: native init")
            val h = NativeBridge.nativeInit(this, hardwareAddress(), deviceName, keyFile, true, requirePin)
            if (h == 0L) error("The AirPlay receiver could not start")
            handleLock.write { handle = h }
            audio.attachEngine(h)
            // keep iPhone audio inside the app for the mixer instead of the speaker
            NativeBridge.nativeServerAudioSetCapture(h, true)

            Trail.mark("AirPlay: choosing decoders")
            val h265 = video.selectDecoders(maxWidth, maxHeight, maxFps, null)
            NativeBridge.nativeSetH265Enabled(h, h265)
            NativeBridge.nativeSetCodecs(h, true, true)
            NativeBridge.nativeSetHlsEnabled(h, false)  // screen mirroring only; no "play video on TV" sessions
            NativeBridge.nativeSetLang(h, java.util.Locale.getDefault().toLanguageTag())
            NativeBridge.nativeSetFeature(h, NativeBridge.FT_MIRROR, true)
            NativeBridge.nativeSetFeature(h, NativeBridge.FT_AUDIO, true)
            NativeBridge.nativeSetPlist(h, "maxFPS", maxFps)
            NativeBridge.nativeSetPlist(h, "overscanned", 0)
            video.setResolution(maxWidth, maxHeight)
            NativeBridge.nativeSetDisplaySize(h, maxWidth, maxHeight, maxFps)

            Trail.mark("AirPlay: native start")
            val port = NativeBridge.nativeStart(h, 0)
            if (port < 0) error("The AirPlay receiver could not open a network port")
            val raopTxt = NativeBridge.nativeGetRaopTxtRecords(h) ?: emptyMap()
            val apTxt = NativeBridge.nativeGetAirplayTxtRecords(h) ?: emptyMap()
            val raopName = NativeBridge.nativeGetRaopServiceName(h) ?: deviceName
            val name = NativeBridge.nativeGetServerName(h) ?: deviceName
            nsd.register(listOf(
                MdnsService(raopName, "_raop._tcp", port, raopTxt),
                MdnsService(name, "_airplay._tcp", port, apTxt),
            ))
            Trail.mark("AirPlay: advertising on port $port")
            connections = 0
            _state.value = State(Phase.ADVERTISING, port = port)
        } catch (t: Throwable) {
            Trail.mark("AirPlay: start failed: $t")
            Log.e(TAG, "start failed", t)
            stopBlocking(Phase.FAILED)
            _state.value = _state.value.copy(error = t.message ?: "The AirPlay receiver stopped")
        }
    }

    private fun stopBlocking(phase: Phase) {
        val h = handle
        if (h != 0L) {
            runCatching { NativeBridge.nativeStop(h) }
            video.stopSession()
            audio.detachEngine()
            handleLock.write {
                handle = 0L
                runCatching { NativeBridge.nativeDestroy(h) }
            }
        }
        nsd?.release(); nsd = null
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        connections = 0
        _state.value = State(phase)
    }

    /** A stable, random, locally administered address: Android hides the real Wi-Fi MAC from apps. */
    private fun hardwareAddress(): ByteArray {
        val prefs = ctx.getSharedPreferences("airplay", Context.MODE_PRIVATE)
        prefs.getString("hw", null)?.let { s -> return s.split(':').map { it.toInt(16).toByte() }.toByteArray() }
        val b = ByteArray(6).also { SecureRandom().nextBytes(it) }
        b[0] = ((b[0].toInt() and 0xFC) or 0x02).toByte()
        prefs.edit().putString("hw", b.joinToString(":") { "%02x".format(it) }).apply()
        return b
    }

    // ------------------------------------------------------------------ native callbacks

    private var fastThread: Thread? = null

    override fun onVideoData(data: ByteArray, ntpTimeNs: Long, isH265: Boolean) {
        // the thread that takes the picture off the Wi-Fi must not wait behind background work
        if (fastThread !== Thread.currentThread()) {
            fastThread = Thread.currentThread()
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
        }
        video.feedFrame(data, ntpTimeNs, isH265)
    }

    override fun onVideoSize(srcW: Float, srcH: Float, w: Float, h: Float) {
        val vw = w.toInt(); val vh = h.toInt()
        if (vw <= 0 || vh <= 0) return
        video.setResolution(vw, vh)
        _state.value = _state.value.copy(width = vw, height = vh)
        onVideoSize?.invoke(vw, vh)
    }

    override fun onMirrorRunning(running: Boolean) {
        if (running) {
            video.startSession()
            _state.value = _state.value.copy(phase = Phase.MIRRORING, error = "", pin = "")
        } else {
            video.stopSession()
            _state.value = _state.value.copy(phase = if (connections > 0) Phase.CONNECTED else Phase.ADVERTISING,
                decodeFps = 0, bitrateKbps = 0)
        }
    }

    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) {
        audio.start()
        audio.setFormat(ct, spf)
    }

    override fun onConnectionInit() {
        connections++
        if (_state.value.phase == Phase.ADVERTISING) _state.value = _state.value.copy(phase = Phase.CONNECTED)
    }

    override fun onConnectionDestroy() {
        connections = (connections - 1).coerceAtLeast(0)
        if (connections == 0) {
            audio.stop()
            video.stopSession()
            if (handle != 0L) _state.value = State(Phase.ADVERTISING, port = _state.value.port)
        }
    }

    override fun onConnectionReset(reason: Int) {
        Log.w(TAG, "connection reset: $reason")
        video.stopSession()
        _state.value = _state.value.copy(phase = Phase.ADVERTISING, error = "The iPhone disconnected. Pick this phone again in Screen Mirroring")
    }

    override fun onDisplayPin(pin: String) { _state.value = _state.value.copy(pin = pin) }
    override fun onAudioTeardown() { audio.stop() }
    override fun onClientVolume(db: Float) {
        // iPhone volume: -30..0 dB, -144 = mute. Applied to the game audio channel only.
        val gain = if (db <= -144f) 0f else Math.pow(10.0, db / 20.0).toFloat()
        audio.setClientGain(gain)
    }
    override fun onClientVolumeQuery(): Float = 0f
    override fun onLog(msg: String) { Log.d(TAG, msg) }

    // not used: music metadata, remote control, and "play video on TV" sessions
    override fun onMetadata(data: ByteArray) {}
    override fun onCoverArt(data: ByteArray) {}
    override fun onProgress(start: Long, curr: Long, end: Long) {}
    override fun onDacpId(dacpId: String, activeRemote: String) {}
    override fun onVideoPlay(location: String, startPositionSeconds: Float) {}
    override fun onVideoScrub(positionSeconds: Float) {}
    override fun onVideoRate(rate: Float) {}
    override fun onVideoStop() {}
    override fun onVideoSessionPoll() {}

    companion object {
        private const val TAG = "AirPlayReceiver"
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
