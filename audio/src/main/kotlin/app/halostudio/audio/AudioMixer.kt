package app.halostudio.audio

import android.os.Process
import android.os.SystemClock
import app.halostudio.core.AudioInput
import app.halostudio.core.PcmFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.tanh

/**
 * Mixes the microphone and the game audio (AirPlay, USB capture audio) into one 44.1 kHz
 * stereo stream for the AAC encoder and the recorder.
 *
 * Timing: a clock input (the mic) paces the loop because its read blocks in real time. With no
 * clock input running the loop paces itself on the system clock, so the stream never stalls
 * when the mic is muted or missing.
 */
class AudioMixer {

    data class Channel(val id: String, val label: String, val gain: Float = 1f, val muted: Boolean = false,
                       /** Peak level of the last block, 0..1, before gain. */
                       val level: Float = 0f, val active: Boolean = false)

    fun interface Output {
        /** [pcm] holds [frames] interleaved stereo frames; [ptsUs] is the capture time of the first one. */
        fun onPcm(pcm: ShortArray, frames: Int, ptsUs: Long)
    }

    private class Slot(val input: AudioInput) {
        @Volatile var gain = 1f
        @Volatile var muted = false
        /** Hold this input back by this many frames (the voice delay that matches the game picture). */
        @Volatile var delayFrames = 0
        var running = false
        var peak = 0f
        val buf = ShortArray(PcmFormat.BLOCK_FRAMES * PcmFormat.CHANNELS)
        // delay line: written with every block, read [delayFrames] behind
        private var line = ShortArray(0)
        private var writePos = 0   // in samples
        private var lineFrames = 0

        /** Replaces [buf]'s contents with the audio from [delayFrames] ago (silence until the line fills). */
        fun delay(frames: Int) {
            val d = delayFrames
            val ch = PcmFormat.CHANNELS
            if (d <= 0) { if (line.isNotEmpty()) { line = ShortArray(0); lineFrames = 0; writePos = 0 }; return }
            val need = d + frames
            if (lineFrames != need) { line = ShortArray(need * ch); lineFrames = need; writePos = 0 }
            val n = frames * ch
            val size = line.size
            // write the new block, then read the block that is d frames older
            for (i in 0 until n) line[(writePos + i) % size] = buf[i]
            val readPos = ((writePos - d * ch) % size + size) % size
            for (i in 0 until n) buf[i] = line[(readPos + i) % size]
            writePos = (writePos + n) % size
        }
    }

    private val slots = java.util.concurrent.CopyOnWriteArrayList<Slot>()
    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    val channels: StateFlow<List<Channel>> = _channels
    @Volatile private var output: Output? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    /** Master gain applied after mixing. */
    @Volatile var masterGain = 1f

    fun add(input: AudioInput, gain: Float = 1f) {
        if (slots.any { it.input.id == input.id }) return
        slots += Slot(input).also { sl ->
            sl.gain = gain
            pendingDelay[input.id]?.let { ms -> sl.delayFrames = (ms * PcmFormat.SAMPLE_RATE / 1000L).toInt() }
        }
        publish()
    }

    private val retired = java.util.concurrent.ConcurrentLinkedQueue<Slot>()

    fun remove(id: String) {
        slots.filter { it.input.id == id }.forEach { slots -= it; retired += it }
        if (!running) drainRetired()
        publish()
    }

    private fun drainRetired() {
        while (true) { val s = retired.poll() ?: break; if (s.running) { s.input.stop(); s.running = false } }
    }

    fun setGain(id: String, gain: Float) { slots.find { it.input.id == id }?.gain = gain.coerceIn(0f, 4f); publish() }
    fun setMuted(id: String, muted: Boolean) { slots.find { it.input.id == id }?.muted = muted; publish() }

    /** Holds one input back by [ms] milliseconds (0 = live). */
    fun setDelay(id: String, ms: Int) {
        pendingDelay[id] = ms
        slots.find { it.input.id == id }?.delayFrames = (ms.coerceIn(0, 1000) * PcmFormat.SAMPLE_RATE / 1000L).toInt()
    }
    private val pendingDelay = java.util.concurrent.ConcurrentHashMap<String, Int>()
    fun setOutput(out: Output?) { output = out }

    fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "AudioMixer").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val frames = PcmFormat.BLOCK_FRAMES
        val n = frames * PcmFormat.CHANNELS
        val acc = FloatArray(n)
        val out = ShortArray(n)
        val blockNs = frames * 1_000_000_000L / PcmFormat.SAMPLE_RATE
        var nextNs = SystemClock.elapsedRealtimeNanos()
        var framesOut = 0L
        var startUs = -1L
        var lastPtsUs = Long.MIN_VALUE
        var lastPublish = 0L

        while (running) {
            // start or stop inputs as they're added or removed
            drainRetired()
            for (s in slots) if (!s.running) s.running = s.input.start()
            val clock = slots.firstOrNull { it.running && it.input.isClock && !it.muted }

            acc.fill(0f)
            for (s in slots) {
                if (!s.running) continue
                // a muted clock input is still read so the loop keeps its pace and the mic buffer doesn't overflow
                s.input.read(s.buf, frames)
                s.delay(frames)
                var peak = 0
                for (i in 0 until n) peak = max(peak, abs(s.buf[i].toInt()))
                s.peak = peak / 32768f
                if (s.muted) continue
                val g = s.gain
                for (i in 0 until n) acc[i] += s.buf[i] * g
            }
            val mg = masterGain
            for (i in 0 until n) out[i] = softClip(acc[i] * mg)

            if (clock == null && slots.none { it.running && it.input.isClock }) {
                // free-running: wait for the next 10 ms slot on the system clock
                nextNs += blockNs
                val wait = nextNs - SystemClock.elapsedRealtimeNanos()
                if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                else if (wait < -200_000_000L) nextNs = SystemClock.elapsedRealtimeNanos() // fell far behind: resync
            } else nextNs = SystemClock.elapsedRealtimeNanos()

            // Timestamps come from a sample counter so they never jitter, tied to the real clock:
            // this block was captured about one block ago. If the count drifts more than 40 ms from
            // the clock (a hiccup, or the mic's own clock running slightly fast or slow), it is
            // re-anchored, so sound never slowly slides away from the picture.
            val realUs = System.nanoTime() / 1000 - blockNs / 1000
            if (startUs < 0) startUs = realUs
            var ptsUs = startUs + framesOut * 1_000_000L / PcmFormat.SAMPLE_RATE
            if (abs(ptsUs - realUs) > 40_000L) {
                startUs = realUs - framesOut * 1_000_000L / PcmFormat.SAMPLE_RATE
                ptsUs = realUs
            }
            // never step back in time (the encoder and the recording need rising timestamps)
            if (ptsUs <= lastPtsUs) ptsUs = lastPtsUs + 1000
            lastPtsUs = ptsUs
            framesOut += frames
            output?.onPcm(out, frames, ptsUs)

            val now = SystemClock.elapsedRealtime()
            if (now - lastPublish > 100) { lastPublish = now; publish() }
        }
        drainRetired()
        for (s in slots) if (s.running) { s.input.stop(); s.running = false }
        publish()
    }

    private fun softClip(x: Float): Short {
        // linear up to ~-3 dBFS, then a smooth knee instead of hard clipping
        val v = x / 32768f
        val knee = 0.7f
        val y = if (abs(v) <= knee) v else Math.copySign(knee + (1 - knee) * tanh((abs(v) - knee) / (1 - knee)), v)
        return (y * 32767f).toInt().coerceIn(-32768, 32767).toShort()
    }

    private fun publish() {
        _channels.value = slots.map { Channel(it.input.id, it.input.label, it.gain, it.muted, it.peak, it.running) }
    }
}
