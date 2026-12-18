package app.halostudio.audio

import android.os.Process
import android.os.SystemClock
import app.halostudio.core.AudioFormat as Fmt
import app.halostudio.core.AudioInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.tanh

/**
 * Mixes the microphone with game sound (iPhone over AirPlay, or HDMI) in 10 ms blocks.
 * Per-channel gain and mute, peak meters, and a soft limiter so loud games don't clip.
 * Output goes to [onBlock] with a presentation time in microseconds (System.nanoTime base).
 */
class AudioMixer(private val onBlock: (pcm: ShortArray, ptsUs: Long) -> Unit) {

    data class Channel(val id: String, val label: String, val gain: Float = 1f, val muted: Boolean = false, val level: Float = 0f, val live: Boolean = false)

    private class Slot(val input: AudioInput, @Volatile var gain: Float, @Volatile var muted: Boolean) {
        val buf = ShortArray(Fmt.BLOCK_FRAMES * 2)
        var started = false
        var nextTryMs = 0L
        var peak = 0f
        var real = 0
    }

    private val slots = mutableListOf<Slot>()
    @Volatile private var thread: Thread? = null
    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    val channels: StateFlow<List<Channel>> = _channels

    @Synchronized fun add(input: AudioInput, gain: Float = 1f) {
        if (slots.any { it.input.id == input.id }) return
        slots += Slot(input, gain, false)
        publish()
    }

    @Synchronized fun remove(id: String) {
        slots.firstOrNull { it.input.id == id }?.let { if (it.started) it.input.stop(); slots.remove(it) }
        publish()
    }

    @Synchronized fun setGain(id: String, gain: Float) { slots.firstOrNull { it.input.id == id }?.gain = gain.coerceIn(0f, 2f); publish() }
    @Synchronized fun setMuted(id: String, muted: Boolean) { slots.firstOrNull { it.input.id == id }?.muted = muted; publish() }

    fun start() {
        if (thread != null) return
        thread = Thread(::loop, "AudioMixer").apply { start() }
    }

    fun stop() {
        val t = thread ?: return
        thread = null
        t.join(500)
        synchronized(this) { slots.forEach { if (it.started) { it.input.stop(); it.started = false } } }
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val n = Fmt.BLOCK_FRAMES * 2
        val acc = FloatArray(n)
        var blockIndex = 0L
        val startNs = System.nanoTime()
        var meterTick = 0
        while (thread != null) {
            val active = synchronized(this) {
                val nowMs = SystemClock.elapsedRealtime()
                slots.forEach {
                    if (!it.started && nowMs >= it.nextTryMs) {
                        it.started = it.input.start()
                        if (!it.started) it.nextTryMs = nowMs + 2000   // e.g. capture card not plugged in yet
                    }
                }
                slots.filter { it.started }.toList()
            }
            val clock = active.firstOrNull { it.input.isClock }
            // read the clock input first: its blocking read paces the whole loop
            clock?.let { it.real = it.input.read(it.buf, Fmt.BLOCK_FRAMES) }
            if (clock == null) {   // no microphone: pace with the system clock
                val due = startNs + (blockIndex + 1) * 10_000_000L
                val wait = (due - System.nanoTime()) / 1_000_000L
                if (wait > 0) SystemClock.sleep(wait)
            }
            val ptsUs = System.nanoTime() / 1000 - 10_000   // block started 10 ms ago
            java.util.Arrays.fill(acc, 0f)
            for (s in active) {
                if (s !== clock) s.real = s.input.read(s.buf, Fmt.BLOCK_FRAMES)
                var pk = 0f
                val g = if (s.muted) 0f else s.gain
                for (i in 0 until n) {
                    val v = s.buf[i] / 32768f
                    pk = max(pk, abs(v))
                    acc[i] += v * g
                }
                s.peak = max(pk, s.peak * 0.85f)   // meter falls back smoothly
            }
            val out = ShortArray(n)
            for (i in 0 until n) {
                val x = acc[i]
                // soft limiter: linear below 0.8, tanh knee above
                val y = if (abs(x) <= 0.8f) x else Math.signum(x) * (0.8f + 0.2f * tanh((abs(x) - 0.8f) / 0.2f))
                out[i] = (y * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
            onBlock(out, ptsUs)
            blockIndex++
            if (++meterTick >= 5) { meterTick = 0; publish() }  // meters at 20 Hz
        }
    }

    @Synchronized private fun publish() {
        _channels.value = slots.map { Channel(it.input.id, it.input.label, it.gain, it.muted, it.peak, it.started && it.real > 0) }
    }
}
