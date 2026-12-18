package app.halostudio.capture

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import app.halostudio.core.AudioFormat as Fmt
import app.halostudio.core.AudioInput
import android.media.AudioFormat

/**
 * Sound from the HDMI capture card. Most HDMI-to-USB dongles are also USB audio devices;
 * Android records from them like a microphone. Non-blocking: the mixer clock comes from elsewhere.
 */
class UsbAudioInput(private val context: Context) : AudioInput {
    override val id = "hdmi-audio"
    override val label = "HDMI sound"
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    override fun start(): Boolean {
        val dev = findDevice(context) ?: return false
        val min = AudioRecord.getMinBufferSize(Fmt.SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        return runCatching {
            val r = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.UNPROCESSED)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(Fmt.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, Fmt.BLOCK_FRAMES * 4 * 8))
                .build()
            r.setPreferredDevice(dev)
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            record = r
            true
        }.getOrDefault(false)
    }

    override fun read(dst: ShortArray, frames: Int): Int {
        val n = frames * 2
        val got = record?.read(dst, 0, n, AudioRecord.READ_NON_BLOCKING)?.coerceAtLeast(0) ?: 0
        if (got < n) java.util.Arrays.fill(dst, got, n, 0)
        return got / 2
    }

    override fun stop() { runCatching { record?.stop() }; record?.release(); record = null }

    companion object {
        fun findDevice(context: Context): AudioDeviceInfo? =
            context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
    }
}
