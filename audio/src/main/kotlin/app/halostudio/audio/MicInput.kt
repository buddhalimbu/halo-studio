package app.halostudio.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import app.halostudio.core.AudioInput
import app.halostudio.core.PcmFormat

/**
 * The phone's microphone (or a wired/USB mic Android routes to). It reads in real time, so
 * it is the mixer's clock while it runs.
 */
class MicInput(private val noiseSuppression: Boolean = true) : AudioInput {
    override val id = "mic"
    override val label = "Microphone"
    override val isClock = true

    /**
     * Speaker mode: record everything in the room (a game phone playing out loud, teammates and
     * you) instead of cleaning the sound up for one voice. Can change at any time.
     */
    @Volatile var room = false
    private var roomNow = false

    private var record: AudioRecord? = null
    private var mono = ShortArray(0)
    private var stereoIn = false
    private var ns: NoiseSuppressor? = null
    private var aec: AcousticEchoCanceler? = null

    @SuppressLint("MissingPermission") // the app asks for RECORD_AUDIO before it starts the mixer
    override fun start(): Boolean {
        if (record != null) return true
        roomNow = room
        val voice = noiseSuppression && !roomNow
        val source = if (roomNow) MediaRecorder.AudioSource.CAMCORDER
            else if (noiseSuppression) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
        // most phone mics are mono; ask for stereo first and fall back
        for (channels in intArrayOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)) {
            val min = AudioRecord.getMinBufferSize(PcmFormat.SAMPLE_RATE, channels, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val r = runCatching {
                AudioRecord(source, PcmFormat.SAMPLE_RATE, channels, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, PcmFormat.BLOCK_FRAMES * 4 * 4))
            }.getOrNull() ?: continue
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); continue }
            stereoIn = channels == AudioFormat.CHANNEL_IN_STEREO
            record = r
            break
        }
        val r = record ?: return false
        if (voice) {
            if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(r.audioSessionId)?.apply { enabled = true }
            if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(r.audioSessionId)?.apply { enabled = true }
        }
        r.startRecording()
        return r.recordingState == AudioRecord.RECORDSTATE_RECORDING
    }

    override fun read(dst: ShortArray, frames: Int): Int {
        if (record != null && room != roomNow) { stop(); start() }
        val r = record ?: run { dst.fill(0, 0, frames * 2); return 0 }
        if (stereoIn) {
            var got = 0
            while (got < frames * 2) {
                val n = r.read(dst, got, frames * 2 - got)
                if (n <= 0) break
                got += n
            }
            if (got < frames * 2) dst.fill(0, got, frames * 2)
            return got / 2
        }
        if (mono.size < frames) mono = ShortArray(frames)
        var got = 0
        while (got < frames) {
            val n = r.read(mono, got, frames - got)
            if (n <= 0) break
            got += n
        }
        for (i in 0 until frames) {
            val s = if (i < got) mono[i] else 0
            dst[2 * i] = s; dst[2 * i + 1] = s
        }
        return got
    }

    override fun stop() {
        ns?.release(); ns = null
        aec?.release(); aec = null
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
    }
}
