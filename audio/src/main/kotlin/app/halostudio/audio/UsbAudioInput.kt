package app.halostudio.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import app.halostudio.core.AudioInput
import app.halostudio.core.PcmFormat

/**
 * Game sound from an HDMI capture card: most cards also show up as a USB audio input.
 * Read without blocking, so it never fights the microphone for the mixer's clock.
 *
 * Not every phone lets one app record the mic and a USB input at the same time; if the
 * second recording can't start, [start] returns false and the card's audio stays off.
 */
class UsbAudioInput(private val context: Context) : AudioInput {
    override val id = "usb_audio"
    override val label = "Capture card audio"

    private var record: AudioRecord? = null
    private var mono = false
    private var tmp = ShortArray(0)

    fun findDevice(): AudioDeviceInfo? =
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }

    @SuppressLint("MissingPermission")
    override fun start(): Boolean {
        if (record != null) return true
        val dev = findDevice() ?: return false
        mono = dev.channelCounts.isNotEmpty() && dev.channelCounts.all { it == 1 }
        val mask = if (mono) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val min = AudioRecord.getMinBufferSize(PcmFormat.SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val r = runCatching {
            AudioRecord.Builder()
                .setAudioSource(if (android.os.Build.VERSION.SDK_INT >= 24) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.MIC)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(PcmFormat.SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build())
                .setBufferSizeInBytes(maxOf(min, PcmFormat.BLOCK_FRAMES * 4 * 8))
                .build()
        }.getOrNull() ?: return false
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        r.setPreferredDevice(dev)
        r.startRecording()
        if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { r.release(); return false }
        record = r
        return true
    }

    override fun read(dst: ShortArray, frames: Int): Int {
        val r = record ?: run { dst.fill(0, 0, frames * 2); return 0 }
        if (!mono) {
            val n = r.read(dst, 0, frames * 2, AudioRecord.READ_NON_BLOCKING).coerceAtLeast(0)
            if (n < frames * 2) dst.fill(0, n, frames * 2)
            return n / 2
        }
        if (tmp.size < frames) tmp = ShortArray(frames)
        val n = r.read(tmp, 0, frames, AudioRecord.READ_NON_BLOCKING).coerceAtLeast(0)
        for (i in 0 until frames) { val s = if (i < n) tmp[i] else 0; dst[2 * i] = s; dst[2 * i + 1] = s }
        return n
    }

    override fun stop() {
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
    }
}
