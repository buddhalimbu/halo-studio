package app.halostudio.capture.mirror

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.halostudio.core.AudioInput
import app.halostudio.core.AudioState
import app.halostudio.core.ConnectionState
import app.halostudio.core.FrameSink
import app.halostudio.core.PcmFormat
import app.halostudio.core.SourceIds
import app.halostudio.core.SourceStatus
import app.halostudio.core.Trail
import app.halostudio.core.VideoSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer

/**
 * A second Android phone's screen (sent by "Halo Send") as the Game screen. Listens on the
 * local network, decodes H.264 into the compositor's sink and keeps the sender's game sound
 * for the mixer. Runs on its own threads, so it keeps going while the app is in the background.
 */
class MirrorReceiver(context: Context, val deviceName: String) : VideoSource {

    override val id = SourceIds.GAME
    override val label = "Phone (Wi-Fi)"
    private val _status = MutableStateFlow(SourceStatus(message = "Phone mirroring is off"))
    override val status: StateFlow<SourceStatus> = _status

    private val ctx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var sink: FrameSink? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var client: Socket? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    @Volatile private var running = false

    // decoder, touched only by the reader thread
    private var decoder: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()
    @Volatile private var width = 0
    @Volatile private var height = 0
    @Volatile private var sender = ""
    @Volatile private var frames = 0
    @Volatile private var bytes = 0L
    @Volatile private var fps = 0
    @Volatile private var kbps = 0
    @Volatile private var lastAudioMs = 0L
    /** When the game sound was last really audible, not just arriving. */
    @Volatile var lastLoudMs = 0L; private set
    /** What the game phone says about its sound: on, silent, off, old, permission, failed; empty = an older build. */
    @Volatile var soundNote = ""; private set

    // game sound: a one-second ring of interleaved stereo samples
    private val ring = ShortArray(PcmFormat.SAMPLE_RATE * 2)
    private var ringRead = 0
    private var ringWrite = 0
    private var ringFill = 0
    private val ringLock = Any()

    val audioInput: AudioInput = object : AudioInput {
        override val id = "mirror_audio"
        override val label = "Game phone sound"
        override fun start() = true
        override fun stop() {}
        override fun read(dst: ShortArray, frames: Int): Int = synchronized(ringLock) {
            val want = frames * 2
            // keep latency low: if more than a quarter second waits, skip ahead
            if (ringFill > PcmFormat.SAMPLE_RATE / 2) { val drop = ringFill - want * 2; ringRead = (ringRead + drop) % ring.size; ringFill -= drop }
            val n = minOf(want, ringFill)
            for (i in 0 until n) { dst[i] = ring[ringRead]; ringRead = (ringRead + 1) % ring.size }
            ringFill -= n
            for (i in n until want) dst[i] = 0
            n / 2
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            fps = frames; frames = 0
            kbps = (bytes * 8 / 1000).toInt(); bytes = 0
            publish()
            main.postDelayed(this, 1000)
        }
    }

    override fun bind(sink: FrameSink) {
        this.sink = sink
        if (width > 0) sink.setContentSize(width, height)
        if (!running) start()
        main.removeCallbacks(ticker); main.post(ticker)
    }

    override fun unbind() {
        main.removeCallbacks(ticker)
        stop()
        sink?.clearFrame()
        sink = null
        _status.value = SourceStatus(message = "Phone mirroring is off")
    }

    override fun restart() {
        // drop the current sender; it reconnects by itself
        runCatching { client?.close() }
    }

    override fun release() = unbind()

    private fun start() {
        running = true
        Thread({ serve() }, "MirrorServer").start()
    }

    private fun stop() {
        running = false
        unregister()
        runCatching { client?.close() }
        runCatching { server?.close() }
        client = null; server = null
    }

    private fun serve() {
        try {
            val ss = ServerSocket(PORT_HINT).also { server = it }
            register(ss.localPort)
            Trail.mark("Mirror: listening on ${ss.localPort}")
            publish()
            while (running) {
                val s = ss.accept()
                runCatching { client?.close() }
                client = s
                Thread({ handle(s) }, "MirrorReader").start()
            }
        } catch (e: java.net.BindException) {
            // the usual port is taken: take any free one
            if (running) runCatching {
                val ss = ServerSocket(0).also { server = it }
                register(ss.localPort)
                publish()
                while (running) {
                    val s = ss.accept()
                    runCatching { client?.close() }
                    client = s
                    Thread({ handle(s) }, "MirrorReader").start()
                }
            }
        } catch (e: Exception) {
            if (running) {
                Log.w(TAG, "server", e)
                _status.value = SourceStatus(ConnectionState.ERROR, message = "Phone mirroring stopped: ${e.message}")
            }
        }
    }

    private fun handle(s: Socket) {
        try {
            s.tcpNoDelay = true
            s.soTimeout = 15_000   // nothing for 15 s: the sender is gone
            val inp = DataInputStream(BufferedInputStream(s.getInputStream(), 1 shl 16))
            MirrorProtocol.readHeader(inp)
            publish()
            while (running && client === s) {
                val p = MirrorProtocol.read(inp)
                when (p.type) {
                    MirrorProtocol.HELLO -> { sender = String(p.data, Charsets.UTF_8).take(40); publish() }
                    MirrorProtocol.CONFIG -> configure(p.data)
                    MirrorProtocol.FRAME -> decode(p)
                    MirrorProtocol.AUDIO -> audio(p.data)
                    MirrorProtocol.INFO -> soundNote = String(p.data, Charsets.UTF_8).substringAfter("sound=", "").substringBefore('\n')
                    MirrorProtocol.BYE -> break
                }
            }
        } catch (e: Exception) {
            if (running && client === s) Log.i(TAG, "sender left: $e")
        } finally {
            runCatching { s.close() }
            if (client === s) {
                client = null
                releaseDecoder()
                sink?.clearFrame()
                sender = ""
                soundNote = ""
                publish()
            }
        }
    }

    private fun configure(d: ByteArray) {
        val b = ByteBuffer.wrap(d)
        val w = b.int; val h = b.int; val spsLen = b.int
        val sps = ByteArray(spsLen).also { b.get(it) }
        val pps = ByteArray(b.remaining()).also { b.get(it) }
        releaseDecoder()
        val target = sink ?: return
        width = w; height = h
        target.setContentSize(w, h)
        // some phones' decoders refuse to start when asked for low latency; those get the plain settings
        if (Build.VERSION.SDK_INT < 30 || !runCatching { open(w, h, sps, pps, target, true) }
                .onFailure { Log.i(TAG, "no low latency decoding: $it") }.isSuccess) open(w, h, sps, pps, target, false)
        Trail.mark("Mirror: decoding ${w}x$h")
    }

    private fun open(w: Int, h: Int, sps: ByteArray, pps: ByteArray, target: FrameSink, lowLatency: Boolean) {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(sps))
            setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            if (lowLatency) setInteger("low-latency", 1)
        }
        val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            c.configure(f, target.surface, null, 0)
            c.start()
            decoder = c
        } catch (e: Exception) {
            runCatching { c.release() }
            throw e
        }
    }

    private fun decode(p: MirrorProtocol.Packet) {
        val c = decoder ?: return
        bytes += p.data.size
        val idx = c.dequeueInputBuffer(30_000)
        if (idx >= 0) {
            val buf = c.getInputBuffer(idx)
            if (buf != null && buf.capacity() >= p.data.size) {
                buf.clear(); buf.put(p.data)
                c.queueInputBuffer(idx, 0, p.data.size, p.ptsUs, 0)
            } else c.queueInputBuffer(idx, 0, 0, p.ptsUs, 0)
        }
        while (true) {
            val out = c.dequeueOutputBuffer(info, 0)
            if (out >= 0) { c.releaseOutputBuffer(out, true); frames++ } else break
        }
    }

    private fun audio(d: ByteArray) {
        lastAudioMs = System.currentTimeMillis()
        val n = d.size / 2
        for (i in 0 until n) {
            val v = (d[2 * i].toInt() and 0xFF) or (d[2 * i + 1].toInt() shl 8)
            if (v > 60 || v < -60) { lastLoudMs = lastAudioMs; break }
        }
        synchronized(ringLock) {
            for (i in 0 until n) {
                val v = ((d[2 * i].toInt() and 0xFF) or (d[2 * i + 1].toInt() shl 8)).toShort()
                if (ringFill == ring.size) { ringRead = (ringRead + 1) % ring.size; ringFill-- }
                ring[ringWrite] = v; ringWrite = (ringWrite + 1) % ring.size; ringFill++
            }
        }
    }

    private fun releaseDecoder() {
        val c = decoder ?: return
        decoder = null
        runCatching { c.stop() }
        runCatching { c.release() }
    }

    private fun register(port: Int) {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { Log.w(TAG, "register failed $code") }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        val info = NsdServiceInfo().apply { serviceName = deviceName; serviceType = MirrorProtocol.SERVICE_TYPE; this.port = port }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); nsdListener = l }
    }

    private fun unregister() {
        val l = nsdListener ?: return
        nsdListener = null
        runCatching { (ctx.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(l) }
    }

    private fun publish() {
        val connected = client != null
        val streaming = connected && decoder != null
        val port = server?.localPort ?: 0
        val addr = MirrorProtocol.localAddress()
        val audio = when {
            !streaming -> AudioState.NONE
            System.currentTimeMillis() - lastAudioMs < 1500 -> AudioState.RECEIVING
            else -> AudioState.WAITING
        }
        _status.value = when {
            !running -> SourceStatus(message = "Phone mirroring is off")
            streaming -> SourceStatus(ConnectionState.CONNECTED, sender.ifEmpty { "Game phone" }, width, height,
                sink?.fps?.takeIf { it > 0f } ?: fps.toFloat(), "H.264", kbps, audio, "Mirroring ${sender.ifEmpty { "the game phone" }}")
            connected -> SourceStatus(ConnectionState.CONNECTING, sender, message = "Game phone connected, waiting for its screen")
            else -> SourceStatus(ConnectionState.WAITING, deviceName, message =
                "On the game phone open Sajilo Live, tap Send this phone's screen and pick \"$deviceName\". Both phones must be on the same Wi-Fi" +
                    (if (addr != null && port > 0) ". If it isn't listed, type $addr:$port" else ""))
        }
    }

    private companion object {
        const val TAG = "MirrorReceiver"
        const val PORT_HINT = 47_800
    }
}
