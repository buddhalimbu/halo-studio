package app.halostudio.streaming

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * Encodes the composited scene and the mixed audio once, and sends the same encoded stream to
 * every destination (multistream) and, if asked, to a local MP4.
 */
class BroadcastEngine {

    data class Settings(
        val width: Int, val height: Int, val fps: Int,
        val videoBitrate: Int = 4_500_000,
        val audioBitrate: Int = 128_000,
        val sampleRate: Int = 44_100,
        val channels: Int = 2,
        /** Lower the bitrate when the network can't keep up, and raise it again when it recovers. */
        val adaptiveBitrate: Boolean = true,
    )

    data class State(val live: Boolean = false, val recording: Boolean = false, val videoKbps: Int = 0,
                     val outputs: List<Pair<Destination, RtmpOutput.Status>> = emptyList(), val error: String = "")

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    @Volatile private var video: VideoEncoder? = null
    private var audio: AudioEncoder? = null
    private var outputs: List<RtmpOutput> = emptyList()
    private var recorder: Mp4Recorder? = null
    private var settings: Settings? = null
    @Volatile private var baseUs = -1L
    private val baseLock = Any()
    private var sps: ByteBuffer? = null
    private var pps: ByteBuffer? = null
    private val monitorThread = HandlerThread("BroadcastMonitor").apply { start() }
    private val monitor = Handler(monitorThread.looper)

    private var encoded = 0; private var keys = 0
    val isRunning get() = video != null
    /** Set while stopping: encoded samples that still arrive are dropped. */
    @Volatile private var stopping = false
    /** When the current stream started, for the on-screen timer; 0 when not live. */
    @Volatile var startedAtMs = 0L; private set

    /**
     * Starts encoders, connects to [destinations] and opens [recordTo] (or [recordPath]) if given.
     * Returns the Surface the compositor must render into. Throws if the encoder can't start;
     * everything already opened is closed again first.
     */
    @Synchronized
    fun start(s: Settings, destinations: List<Destination>, recordTo: FileDescriptor?, recordPath: String? = null): Surface {
        check(video == null) { "already running" }
        stopping = false
        settings = s
        baseUs = -1L
        sps = null; pps = null
        try {
            outputs = destinations.filter { it.enabled }.map { RtmpOutput(it) }
            outputs.forEach {
                it.configure(s.width, s.height, s.fps, s.sampleRate, s.channels == 2)
                it.onLive = { runCatching { video?.requestKeyFrame() }; monitor.post { publish() } }
            }
            recorder = when {
                recordTo != null && android.os.Build.VERSION.SDK_INT >= 26 -> Mp4Recorder(recordTo)
                recordPath != null -> Mp4Recorder(recordPath)
                else -> null
            }
            recorder?.onReady = { video?.requestKeyFrame() }
            val v = VideoEncoder(s.width, s.height, s.fps, s.videoBitrate, videoSink)
            v.start()
            video = v
            audio = AudioEncoder(s.sampleRate, s.channels, s.audioBitrate, audioSink).also { it.start() }
            outputs.forEach { it.connect() }
            startedAtMs = System.currentTimeMillis()
            monitor.post(watch)
            publish()
            return v.inputSurface
        } catch (t: Throwable) {
            stop()
            throw t
        }
    }

    /** From the audio mixer thread. */
    fun onPcm(pcm: ShortArray, frames: Int, ptsUs: Long) { if (!stopping) audio?.encode(pcm, frames, ptsUs) }

    /** Ends the stream. Safe to call twice, and from any thread. Going live again afterwards starts fresh. */
    @Synchronized
    fun stop() {
        stopping = true
        monitor.removeCallbacks(watch)
        // encoders first, so no sample reaches a closed connection or recorder
        val v = video; video = null
        runCatching { v?.stop() }
        if (v != null) android.util.Log.i("Broadcast", "$encoded pictures encoded, $keys key frames")
        encoded = 0; keys = 0
        val a = audio; audio = null
        runCatching { a?.stop() }
        outputs.forEach { o -> runCatching { o.disconnect() } }
        runCatching { recorder?.stop() }; recorder = null
        outputs = emptyList()
        sps = null; pps = null
        startedAtMs = 0L
        publish()
    }

    fun release() { stop(); monitorThread.quitSafely() }

    // All tracks share one time base: both clocks are System.nanoTime(), rebased to the first sample.
    private fun rebase(info: MediaCodec.BufferInfo): Boolean {
        synchronized(baseLock) { if (baseUs < 0) baseUs = info.presentationTimeUs }
        val t = info.presentationTimeUs - baseUs
        if (t < 0) return false
        info.presentationTimeUs = t
        return true
    }

    private val videoSink = object : EncodedSink {
        override fun onFormat(format: MediaFormat) {
            if (stopping) return
            val s = format.getByteBuffer("csd-0") ?: return
            val p = format.getByteBuffer("csd-1") ?: return
            sps = s; pps = p
            outputs.forEach { o -> runCatching { o.setVideoInfo(s.duplicate(), p.duplicate()) } }
            recorder?.addVideoFormat(format)
        }
        override fun onSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            encoded++; if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) keys++
            if (stopping || !rebase(info)) return
            recorder?.writeVideo(buffer, info)
            for (o in outputs) runCatching { o.sendVideo(buffer.duplicate(), info) }
        }
    }

    private val audioSink = object : EncodedSink {
        override fun onFormat(format: MediaFormat) { recorder?.addAudioFormat(format) }
        override fun onSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            if (stopping || !rebase(info)) return
            recorder?.writeAudio(buffer, info)
            for (o in outputs) runCatching { o.sendAudio(buffer.duplicate(), info) }
        }
    }

    private val watch = object : Runnable {
        override fun run() {
            val s = settings ?: return
            val v = video ?: return
            if (stopping) return
            if (s.adaptiveBitrate) {
                val target = if (outputs.any { it.congested() }) (v.bitrate * 0.8).toInt()
                             else minOf(s.videoBitrate, (v.bitrate * 1.05).toInt() + 50_000)
                val clamped = target.coerceIn(s.videoBitrate * 4 / 10, s.videoBitrate)
                if (clamped != v.bitrate) v.updateBitrate(clamped)
            }
            publish()
            monitor.postDelayed(this, 2000)
        }
    }

    private fun publish() {
        _state.value = State(
            live = video != null && outputs.isNotEmpty(),
            recording = recorder != null,
            videoKbps = (video?.bitrate ?: 0) / 1000,
            outputs = outputs.map { it.destination to it.status.value },
        )
    }
}
