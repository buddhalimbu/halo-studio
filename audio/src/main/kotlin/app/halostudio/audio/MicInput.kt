package app.halostudio.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import app.halostudio.core.AudioFormat as Fmt
import app.halostudio.core.AudioInput

/** Phone microphone. Blocking reads at real-time rate, so it drives the mixer clock. */
class MicInput(private val voiceProcessing: Boolean = true) : AudioInput {
    override val id = "mic"
    override val label = "Microphone"
    override val isClock = true
    private var record: AudioRecord? = null
    private var mono = ShortArray(Fmt.BLOCK_FRAMES)

    @SuppressLint("MissingPermission")
    override fun start(): Boolean = runCatching {
        val min = AudioRecord.getMinBufferSize(Fmt.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(
            if (voiceProcessing) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC,
            Fmt.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, Fmt.BLOCK_FRAMES * 2 * 6))
        check(r.state == AudioRecord.STATE_INITIALIZED)
        if (voiceProcessing) {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.enabled = true
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.enabled = true
        }
        r.startRecording()
        record = r
        true
    }.getOrDefault(false)

    override fun read(dst: ShortArray, frames: Int): Int {
        if (mono.size < frames) mono = ShortArray(frames)
        val r = record
        var got = 0
        if (r != null) {
            while (got < frames) {
                val n = r.read(mono, got, frames - got)   // blocking
                if (n <= 0) break
                got += n
            }
        }
        for (i in 0 until frames) {
            val s = if (i < got) mono[i] else 0
            dst[2 * i] = s; dst[2 * i + 1] = s
        }
        return got
    }

    override fun stop() { runCatching { record?.stop() }; record?.release(); record = null }
}
