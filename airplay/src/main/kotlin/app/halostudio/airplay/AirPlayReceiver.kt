package app.halostudio.airplay

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.halostudio.core.AudioInput
import app.halostudio.core.AudioState
import app.halostudio.core.ConnectionState
import app.halostudio.core.FrameSink
import app.halostudio.core.SourceStatus
import app.halostudio.core.VideoSource
import io.github.jqssun.airplay.bridge.LogListener
import io.github.jqssun.airplay.bridge.NativeBridge
import io.github.jqssun.airplay.bridge.RaopCallbackHandler
import io.github.jqssun.airplay.discovery.MdnsService
import io.github.jqssun.airplay.discovery.NsdServiceManager
import io.github.jqssun.airplay.renderer.AudioRenderer
import io.github.jqssun.airplay.renderer.VideoRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * Makes this phone appear in an iPhone's Control Centre > Screen Mirroring list and turns the
 * mirrored screen into a normal video source for the compositor.
 *
 * Video: UxPlay (native) receives and decrypts H.264/H.265 -> VideoRenderer decodes with
 * MediaCodec -> frames land in the compositor's texture for this source. Nothing is shown in a
 * separate window.
 * Audio: AAC-ELD is decoded natively and held in a jitter buffer; [audioInput] lets the studio
 * mixer pull it (the speaker is never used).
 */
class AirPlayReceiver(
    private val context: Context,
    override val id: String,
    /** Name shown on the iPhone, e.g. "Halo Studio". */
    private var receiverName: String = "Halo Studio",
) : VideoSource, RaopCallbackHandler, LogListener {

    override val label = "iPhone (AirPlay)"

    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("airplay", Context.MODE_PRIVATE)
    private val videoRenderer = VideoRenderer(context)
    private val audioRenderer = AudioRenderer()
    private var nsd: NsdServiceManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var handle = 0L
    private var sink: FrameSink? = null
    private var connections = 0

    private val _status = MutableStateFlow(SourceStatus())
    override val status: StateFlow<SourceStatus> = _status

    /** iPhone game sound for the mixer. */
    val audioInput: AudioInput = object : AudioInput {
        override val id = "airplay-audio"
        override val label = "iPhone sound"
        override fun start() = true
        override fun read(dst: ShortArray, frames: Int): Int {
            val h = handle
            if (h == 0L) { java.util.Arrays.fill(dst, 0, frames * 2, 0); return 0 }
            return NativeBridge.nativeServerAudioRead(h, dst, frames)
        }
        override fun stop() = Unit
    }

    // ------------------------------------------------------------------ VideoSource

    override fun bind(sink: FrameSink) {
        this.sink = sink
        videoRenderer.setSurface(sink.surface)
        startServer()
    }

    override fun unbind() {
        stopServer()
        sink?.let { videoRenderer.clearSurface(it.surface) }
        sink = null
    }

    /** Reconnect button: tears the receiver down and advertises it again. */
    override fun restart() {
        val s = sink ?: return
        stopServer()
        main.postDelayed({ if (sink === s) startServer() }, 500)
    }

    fun rename(name: String) { receiverName = name; restart() }

    // ------------------------------------------------------------------ server lifecycle

    private fun startServer() {
        if (handle != 0L) return
        if (!hasLocalNetwork()) {
            setStatus { copy(state = ConnectionState.ERROR, message = "Allow 'Nearby devices / local network' for Halo Studio, then tap Reconnect.") }
            return
        }
        wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "halostudio:airplay").apply { acquire() }
        nsd = NsdServiceManager(context).apply { acquireMulticastLock() }

        val keyFile = context.filesDir.resolve("airplay.pem").absolutePath
        handle = NativeBridge.nativeInit(this, hwAddr(), receiverName, keyFile, /*nohold*/ true, /*requirePin*/ false)
        if (handle == 0L) { fail("AirPlay receiver failed to start (native init)."); return }

        audioRenderer.attachEngine(handle)
        NativeBridge.nativeServerAudioSetCapture(handle, true)   // iPhone sound -> mixer, not speaker

        val maxFps = 60
        val (w, h) = 1920 to 1080   // advertised display: iPhone scales its screen into this, keeping aspect
        val h265 = videoRenderer.selectDecoders(w, h, maxFps, null)
        NativeBridge.nativeSetH265Enabled(handle, h265)
        NativeBridge.nativeSetCodecs(handle, /*alac*/ true, /*aac*/ true)
        NativeBridge.nativeSetHlsEnabled(handle, false)          // mirroring only, no "AirPlay video" URLs
        NativeBridge.nativeSetFeature(handle, NativeBridge.FT_MIRROR, true)
        NativeBridge.nativeSetFeature(handle, NativeBridge.FT_AUDIO, false)
        NativeBridge.nativeSetPlist(handle, "maxFPS", maxFps)
        NativeBridge.nativeSetPlist(handle, "overscanned", 0)
        videoRenderer.keyAllowFrameDrop = true
        videoRenderer.setResolution(w, h)
        sink?.setContentSize(w, h)
        NativeBridge.nativeSetDisplaySize(handle, w, h, maxFps)

        val port = NativeBridge.nativeStart(handle, 7000)
        if (port < 0) { fail("Port 7000 is busy. Close other AirPlay receiver apps and tap Reconnect."); return }

        val airplayTxt = NativeBridge.nativeGetAirplayTxtRecords(handle) ?: emptyMap()
        val name = NativeBridge.nativeGetServerName(handle) ?: receiverName
        nsd?.register(listOf(MdnsService(name, "_airplay._tcp", port, airplayTxt)))

        setStatus { SourceStatus(state = ConnectionState.WAITING, device = "", audio = AudioState.NONE,
            message = "On the iPhone: Control Centre > Screen Mirroring > $name") }
        main.post(statsTick)
    }

    private fun stopServer() {
        main.removeCallbacks(statsTick)
        if (handle != 0L) {
            NativeBridge.nativeStop(handle)
            audioRenderer.detachEngine()
            videoRenderer.stopSession()
            NativeBridge.nativeDestroy(handle)
            handle = 0L
        }
        nsd?.release(); nsd = null
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        connections = 0
        setStatus { SourceStatus(state = ConnectionState.OFF) }
    }

    fun release() { stopServer(); videoRenderer.release() }

    private fun fail(msg: String) {
        Log.e(TAG, msg)
        stopServer()
        setStatus { copy(state = ConnectionState.ERROR, message = msg) }
    }

    private val statsTick = object : Runnable {
        override fun run() {
            if (_status.value.state == ConnectionState.CONNECTED) {
                setStatus { copy(fps = videoRenderer.fps.toFloat(), codec = videoRenderer.codecName,
                    bitrateKbps = (videoRenderer.bitrateBps / 1000).toInt()) }
            }
            main.postDelayed(this, 1000)
        }
    }

    // ------------------------------------------------------------------ native callbacks (any thread)

    override fun onVideoData(data: ByteArray, ntpTimeNs: Long, isH265: Boolean) =
        videoRenderer.feedFrame(data, ntpTimeNs, isH265)

    override fun onVideoSize(srcW: Float, srcH: Float, w: Float, h: Float) {
        if (w <= 0 || h <= 0) return
        val vw = w.toInt(); val vh = h.toInt()
        sink?.let { s ->
            s.setContentSize(vw, vh)
            videoRenderer.setResolution(vw, vh)
            videoRenderer.setSurface(s.surface)   // re-bind so the blit uses the new size
        }
        setStatus { copy(state = ConnectionState.CONNECTED, width = vw, height = vh, message = "") }
    }

    override fun onMirrorRunning(running: Boolean) {
        if (running) {
            videoRenderer.startSession()
            setStatus { copy(state = ConnectionState.CONNECTED, message = "") }
        } else {
            videoRenderer.stopSession()
            setStatus { copy(state = ConnectionState.WAITING, fps = 0f, width = 0, height = 0, audio = AudioState.NONE,
                message = "Mirroring stopped. Start Screen Mirroring on the iPhone again.") }
        }
    }

    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) {
        audioRenderer.start()
        audioRenderer.setFormat(ct, spf)
        setStatus { copy(audio = AudioState.RECEIVING) }
    }

    override fun onAudioTeardown() { setStatus { copy(audio = AudioState.WAITING) } }

    override fun onConnectionInit() {
        connections++
        setStatus { copy(state = ConnectionState.CONNECTING, message = "iPhone connecting…") }
    }

    override fun onConnectionDestroy() {
        connections = (connections - 1).coerceAtLeast(0)
        if (connections == 0) {
            audioRenderer.stop()
            setStatus { copy(state = ConnectionState.WAITING, fps = 0f, width = 0, height = 0, audio = AudioState.NONE,
                message = "iPhone disconnected. Waiting for Screen Mirroring…") }
        }
    }

    override fun onConnectionReset(reason: Int) {
        setStatus { copy(state = ConnectionState.ERROR, message = "Connection lost (code $reason). Tap Reconnect, then mirror again.") }
    }

    override fun onClientVolume(db: Float) {
        val gain = if (db <= -144f) 0f else Math.pow(10.0, (db.coerceIn(-30f, 0f) / 20f).toDouble()).toFloat()
        audioRenderer.setClientGain(gain)
        setStatus { copy(audio = if (gain == 0f) AudioState.MUTED else if (audio == AudioState.MUTED) AudioState.RECEIVING else audio) }
    }

    override fun onClientVolumeQuery(): Float = 0f
    override fun onDisplayPin(pin: String) { setStatus { copy(message = "Enter PIN $pin on the iPhone") } }
    override fun onDacpId(dacpId: String, activeRemote: String) {
        // DACP id is the sender's name hint when available
        setStatus { copy(device = "iPhone") }
    }
    override fun onLog(msg: String) { Log.d(TAG, msg) }
    override fun onMetadata(data: ByteArray) = Unit
    override fun onCoverArt(data: ByteArray) = Unit
    override fun onProgress(start: Long, curr: Long, end: Long) = Unit
    override fun onVideoPlay(location: String, startPositionSeconds: Float) = Unit
    override fun onVideoScrub(positionSeconds: Float) = Unit
    override fun onVideoRate(rate: Float) = Unit
    override fun onVideoStop() = Unit
    override fun onVideoSessionPoll() = Unit

    // ------------------------------------------------------------------ helpers

    private inline fun setStatus(crossinline f: SourceStatus.() -> SourceStatus) {
        _status.value = _status.value.f()
    }

    private fun hasLocalNetwork() = Build.VERSION.SDK_INT < 37 ||
        ContextCompat.checkSelfPermission(context, "android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED

    /** Stable device id the iPhone uses to remember pairing. */
    private fun hwAddr(): ByteArray {
        runCatching {
            for (i in NetworkInterface.getNetworkInterfaces()) {
                if (i.name.startsWith("wlan")) i.hardwareAddress?.takeIf { it.size == 6 && it.any { b -> b != 0.toByte() } }?.let { return it }
            }
        }
        prefs.getString("mac", null)?.split(":")?.map { it.toInt(16).toByte() }?.toByteArray()?.let { return it }
        val mac = ByteArray(6).also { SecureRandom().nextBytes(it) }
        mac[0] = ((mac[0].toInt() and 0xF0) or 0x0A).toByte()     // locally administered
        prefs.edit().putString("mac", mac.joinToString(":") { "%02x".format(it) }).apply()
        return mac
    }

    companion object { private const val TAG = "AirPlayReceiver" }
}
