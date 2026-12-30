package app.halostudio.capture.mirror

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer

/**
 * The game phone's side of phone-to-phone mirroring: captures the screen (and, on Android 10+,
 * the game's sound), encodes it and sends it to a Halo Studio phone on the same Wi-Fi.
 * Follows rotation, and reconnects by itself if the Wi-Fi drops for a moment.
 */
class MirrorSender(
    context: Context,
    private val projection: MediaProjection,
    private val host: String,
    private val port: Int,
    private val name: String,
    private val settings: Settings,
) {
    data class Settings(val level: SendLevel = SendLevel.NORMAL, val sound: Boolean = true)

    /** What happens to the game's sound; [code] is what the studio phone is told. */
    enum class Sound(val code: String) {
        ON("on"), SILENT("silent"), OFF("off"), OLD_ANDROID("old"), NO_PERMISSION("permission"), FAILED("failed")
    }

    enum class Phase { CONNECTING, SENDING, RETRYING, STOPPED, FAILED }
    data class State(val phase: Phase = Phase.CONNECTING, val message: String = "", val width: Int = 0, val height: Int = 0,
                     val sound: Sound = Sound.OFF, val quality: SendLevel = SendLevel.NORMAL, val lowered: String = "")

    private val _state = MutableStateFlow(State(message = "Connecting to $host"))
    val state: StateFlow<State> = _state

    private val ctx = context.applicationContext
    private val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val thread = HandlerThread("MirrorSender").apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var running = true
    @Volatile private var out: DataOutputStream? = null
    private var socket: Socket? = null
    private val overCable = host == CABLE
    private val writeLock = if (overCable) UsbCable.writeLock else Any()

    private var display: VirtualDisplay? = null
    @Volatile private var encoder: MediaCodec? = null
    private var encoderSurface: Surface? = null
    private var drainThread: Thread? = null
    private var curW = 0
    private var curH = 0
    private val tuner = SendTuner(settings.level)
    /** Time the picture spent waiting for the network, since the last look. */
    private val waitedNs = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var lastLoudMs = 0L
    private var record: AudioRecord? = null
    private var audioThread: Thread? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { handler.post { finish(Phase.STOPPED, "Screen sharing was stopped on this phone") } }
        override fun onCapturedContentResize(width: Int, height: Int) { handler.post { followTurn() } }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            followTurn()
        }
    }

    /** Starts again in the screen's new shape when it was turned; true if it was. */
    private fun followTurn(): Boolean {
        if (!running || display == null) return false
        val (w, h) = size()
        if (w == askedW && h == askedH) return false
        startEncoder(w, h)
        return true
    }

    /** A game can turn the screen while this phone is too busy to tell the app, so it also looks by itself. */
    private val watchTurn = object : Runnable {
        override fun run() { if (running) { followTurn(); handler.postDelayed(this, 400) } }
    }

    fun start() {
        projection.registerCallback(projectionCallback, handler)
        dm.registerDisplayListener(displayListener, handler)
        handler.post { connect() }
        handler.postDelayed(everySecond, 1000)
        handler.postDelayed(watchTurn, 1000)
    }

    /** Heat, Wi-Fi and sound are looked at once a second. */
    private val everySecond = object : Runnable {
        override fun run() {
            if (!running) return
            handler.postDelayed(this, 1000)
            val late = waitedNs.getAndSet(0) / 1_000_000_000f
            val before = tuner.level
            if (_state.value.phase == Phase.SENDING && encoder != null && tuner.second(late.coerceIn(0f, 1f), hot())) {
                Log.i(TAG, "quality ${tuner.level} at ${tuner.bitrate}: ${tuner.reason}")
                if (tuner.level != before) runCatching { val (w, h) = size(); startEncoder(w, h) }.onFailure { Log.w(TAG, "quality change", it) }
                else runCatching { encoder?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, tuner.bitrate) }) }
                _state.value = _state.value.copy(quality = tuner.level, lowered = tuner.reason)
            }
            if (overCable) sendInfo()   // tells the studio that this phone is still there
            if (record != null) sound(if (System.currentTimeMillis() - lastLoudMs < 8000) Sound.ON else Sound.SILENT)
        }
    }

    /** True when the phone says it is getting too hot to keep up. */
    private fun hot(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        } else {
            val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) >= 440   // tenths of a degree
        }
    }.getOrDefault(false)

    private fun sound(s: Sound) {
        if (_state.value.sound == s) return
        _state.value = _state.value.copy(sound = s)
        sendInfo()
    }

    private fun sendInfo() {
        val info = "sound=${_state.value.sound.code}".toByteArray(Charsets.UTF_8)
        // a cable whose other end stopped listening holds a write until it listens again; that must not hold this thread
        val q = infoQueue
        if (q == null) send(MirrorProtocol.INFO, 0, 0, info) else runCatching { q.execute { send(MirrorProtocol.INFO, 0, 0, info) } }
    }
    private val infoQueue = if (!overCable) null else java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "MirrorInfo").apply { isDaemon = true } }

    fun stop() = handler.post { finish(Phase.STOPPED, "Stopped") }

    // ------------------------------------------------------------------ network

    private fun connect() {
        if (!running) return
        try {
            if (overCable) {
                _state.value = _state.value.copy(phase = Phase.CONNECTING, message = "Connecting through the USB cable. Pick \"Phone (USB cable)\" on the streaming phone")
                UsbCable.attach(ctx, onCable)
                return
            }
            _state.value = _state.value.copy(phase = Phase.CONNECTING, message = "Connecting to $host")
            val s = Socket()
            s.tcpNoDelay = true
            s.sendBufferSize = 1 shl 18   // small, so a slow network shows at once instead of adding delay
            s.connect(InetSocketAddress(host, port), 5000)
            socket = s
            begin(DataOutputStream(BufferedOutputStream(s.getOutputStream(), 1 shl 16)))
        } catch (e: Exception) {
            Log.w(TAG, "connect", e)
            retry(if (overCable) "USB cable: ${e.message}" else "Can't reach the studio phone: ${e.message}")
        }
    }

    /** The studio is ready on the other end of the cable (again), or the cable was pulled out. */
    private val onCable: (java.io.OutputStream?) -> Unit = { o ->
        handler.post {
            if (!running) return@post
            if (o == null) { out = null; retry("The USB cable was disconnected"); return@post }
            try {
                out = null
                synchronized(writeLock) { o.write(UsbCable.MARK) }
                begin(DataOutputStream(BufferedOutputStream(o, UsbCable.CHUNK)))
            } catch (e: Exception) {
                Log.w(TAG, "cable", e)
                retry("USB cable: ${e.message}")
            }
        }
    }

    private fun begin(o: DataOutputStream) {
        synchronized(writeLock) {
            MirrorProtocol.writeHeader(o)
            MirrorProtocol.write(o, MirrorProtocol.HELLO, 0, 0, name.toByteArray(Charsets.UTF_8))
            o.flush()
        }
        out = o
        if (display == null) {
            val (w, h) = size()
            startEncoder(w, h)
            startSound()
        } else {
            // reconnected: ask for a keyframe so the studio can start decoding at once
            encoder?.let { e -> resendConfig(e); keyframe(e) }
        }
        _state.value = _state.value.copy(phase = Phase.SENDING, message = "Sending to the studio", quality = tuner.level)
        sendInfo()
    }

    private fun retry(why: String) {
        if (!running) return
        out = null
        runCatching { socket?.close() }; socket = null
        _state.value = _state.value.copy(phase = Phase.RETRYING, message = "$why. Trying again")
        handler.postDelayed({ connect() }, 2000)
    }

    private fun send(type: Int, flags: Int, pts: Long, data: ByteArray, off: Int = 0, len: Int = data.size) {
        val o = out ?: return
        try {
            val t = System.nanoTime()
            synchronized(writeLock) {
                if (out !== o) return   // a new connection started while this packet waited
                MirrorProtocol.write(o, type, flags, pts, data, off, len)
                o.flush()
            }
            if (type == MirrorProtocol.FRAME) waitedNs.addAndGet(System.nanoTime() - t)
        } catch (e: Exception) {
            if (out === o) handler.post { if (out === o) retry("Connection lost") }
        }
    }

    // ------------------------------------------------------------------ video

    /** Screen size now, scaled so the short side is at most the chosen quality; even numbers. */
    private fun size(): Pair<Int, Int> {
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") dm.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        val scale = minOf(1f, tuner.level.shortSide.toFloat() / minOf(m.widthPixels, m.heightPixels))
        return ((m.widthPixels * scale).toInt() and 1.inv()) to ((m.heightPixels * scale).toInt() and 1.inv())
    }

    private var askedW = 0
    private var askedH = 0
    private var nudge = 0

    /** Shortly after every turn: catches a turn that came in between, and makes Android fit the screen into the picture again. */
    private val settle = Runnable {
        val d = display
        if (running && d != null) {
            if (!followTurn()) {
                val m = DisplayMetrics()
                @Suppress("DEPRECATION") dm.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
                nudge = 1 - nudge   // the density doesn't change the picture, but a new value makes Android measure again
                runCatching { d.resize(curW, curH, m.densityDpi + nudge) }
            }
        }
    }

    private fun startEncoder(w: Int, h: Int) {
        askedW = w; askedH = h
        val old = encoder
        val oldSurface = encoderSurface
        val oldDrain = drainThread
        curW = w; curH = h
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, tuner.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, tuner.level.fps)
            // a 90 or 120 Hz screen would otherwise make the encoder work two to four times as hard
            setFloat("max-fps-to-encoder", tuner.level.fps.toFloat())
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / tuner.level.fps)
        }
        val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            e.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (x: Exception) {
            // some encoders refuse very large sizes: fall back to 720p
            e.reset()
            val s = 720f / minOf(w, h)
            curW = (w * s).toInt() and 1.inv(); curH = (h * s).toInt() and 1.inv()
            e.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, curW, curH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, minOf(tuner.bitrate, 5_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        val surface = e.createInputSurface()
        e.start()
        encoder = e; encoderSurface = surface
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") dm.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        val d = display
        if (d == null) {
            display = projection.createVirtualDisplay("HaloSend", curW, curH, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler)
        } else {
            // A projection can make only one virtual display (Android 14+): reuse it for the new shape.
            // The new surface has to come first: resizing makes Android measure the surface that is attached, and with
            // the old, upright one a game that turned sideways ended up small in a corner.
            d.surface = surface
            d.resize(curW, curH, m.densityDpi)
        }
        handler.removeCallbacks(settle)
        for (ms in longArrayOf(400, 1500)) handler.postDelayed(settle, ms)
        drainThread = Thread({ drain(e) }, "MirrorEncoder").also { it.start() }
        _state.value = _state.value.copy(width = curW, height = curH)
        if (old != null) {
            runCatching { old.signalEndOfInputStream() }
            runCatching { oldDrain?.join(500) }
            runCatching { old.stop() }; runCatching { old.release() }
            runCatching { oldSurface?.release() }
        }
    }

    private var sps: ByteArray? = null
    private var pps: ByteArray? = null

    private fun drain(e: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var buf = ByteArray(256 * 1024)
        try {
            while (running && encoder === e) {
                val idx = e.dequeueOutputBuffer(info, 20_000)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = e.outputFormat
                    sps = f.getByteBuffer("csd-0")?.let { bytesOf(it) }
                    pps = f.getByteBuffer("csd-1")?.let { bytesOf(it) }
                    resendConfig(e)
                } else if (idx >= 0) {
                    val ob = e.getOutputBuffer(idx)
                    if (ob != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        if (buf.size < info.size) buf = ByteArray(info.size * 2)
                        ob.position(info.offset); ob.get(buf, 0, info.size)
                        val key = if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) MirrorProtocol.FLAG_KEY else 0
                        send(MirrorProtocol.FRAME, key, info.presentationTimeUs, buf, 0, info.size)
                    }
                    e.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } catch (x: Exception) {
            Log.i(TAG, "encoder ended: $x")
        }
    }

    private fun resendConfig(e: MediaCodec) {
        val s = sps ?: return
        val p = pps ?: return
        if (encoder !== e) return
        val b = ByteBuffer.allocate(12 + s.size + p.size)
        b.putInt(curW); b.putInt(curH); b.putInt(s.size); b.put(s); b.put(p)
        send(MirrorProtocol.CONFIG, 0, 0, b.array())
    }

    private fun keyframe(e: MediaCodec) =
        runCatching { e.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }

    private fun bytesOf(b: ByteBuffer): ByteArray { val d = b.duplicate(); d.position(0); return ByteArray(d.remaining()).also { d.get(it) } }

    // ------------------------------------------------------------------ sound

    @SuppressLint("MissingPermission")
    private fun startSound() {
        if (!settings.sound) return sound(Sound.OFF)
        if (Build.VERSION.SDK_INT < 29) return sound(Sound.OLD_ANDROID)
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return sound(Sound.NO_PERMISSION)
        try {
            val r = captureRecord() ?: return sound(Sound.FAILED)
            r.startRecording()
            record = r
            lastLoudMs = System.currentTimeMillis()
            sound(Sound.ON)
            audioThread = Thread({
                val block = ShortArray(441 * 2)
                val bytes = ByteArray(block.size * 2)
                while (running && record === r) {
                    val n = r.read(block, 0, block.size)
                    if (n <= 0) continue
                    if (block.any { it > 60 || it < -60 }) lastLoudMs = System.currentTimeMillis()
                    for (i in 0 until n) { bytes[2 * i] = block[i].toInt().toByte(); bytes[2 * i + 1] = (block[i].toInt() shr 8).toByte() }
                    send(MirrorProtocol.AUDIO, 0, System.nanoTime() / 1000, bytes, 0, n * 2)
                }
            }, "MirrorSound").also { it.start() }
        } catch (e: Exception) {
            Log.w(TAG, "game sound capture", e)
            sound(Sound.FAILED)
        }
    }

    @TargetApi(29)
    @SuppressLint("MissingPermission")
    private fun captureRecord(): AudioRecord? {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(44_100)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val min = AudioRecord.getMinBufferSize(44_100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, 441 * 4 * 8))
            .setAudioPlaybackCaptureConfig(cfg).build()
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return null }
        return r
    }

    // ------------------------------------------------------------------ end

    private fun finish(phase: Phase, message: String) {
        if (!running) return
        running = false
        handler.removeCallbacksAndMessages(null)
        val bye = Thread({
            runCatching { out?.let { o -> synchronized(writeLock) { MirrorProtocol.write(o, MirrorProtocol.BYE, 0, 0, ByteArray(0)); o.flush() } } }
        }, "MirrorBye").apply { isDaemon = true; start() }
        runCatching { bye.join(400) }   // a stuck connection must not keep this phone busy
        if (overCable) UsbCable.detach(onCable)
        infoQueue?.shutdownNow()
        out = null
        runCatching { socket?.close() }
        record?.let { r -> record = null; runCatching { r.stop() }; runCatching { r.release() } }
        val e = encoder; encoder = null
        runCatching { drainThread?.join(500) }
        runCatching { e?.stop() }; runCatching { e?.release() }
        runCatching { display?.release() }; display = null
        runCatching { encoderSurface?.release() }
        runCatching { dm.unregisterDisplayListener(displayListener) }
        runCatching { projection.unregisterCallback(projectionCallback) }
        runCatching { projection.stop() }
        _state.value = State(phase, message)
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "MirrorSender"
        /** Used as the host to send through the USB cable. */
        const val CABLE = "usb-cable"
    }
}
