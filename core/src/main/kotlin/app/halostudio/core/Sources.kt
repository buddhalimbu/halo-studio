package app.halostudio.core

import android.view.Surface
import kotlinx.coroutines.flow.StateFlow

/** Well-known source ids used by presets. */
object SourceIds {
    const val GAME = "game"        // whichever game input is selected (AirPlay, HDMI, screen)
    const val FACECAM = "facecam"
    const val BANNER = "banner"
}

enum class ConnectionState { OFF, WAITING, CONNECTING, CONNECTED, ERROR }

enum class AudioState { NONE, WAITING, RECEIVING, MUTED, BLOCKED }

data class SourceStatus(
    val state: ConnectionState = ConnectionState.OFF,
    /** Device or input name, e.g. "Limbu's iPhone" or "USB3 HDMI capture". */
    val device: String = "",
    val width: Int = 0,
    val height: Int = 0,
    /** Frames actually arriving, measured over the last second. */
    val fps: Float = 0f,
    val codec: String = "",
    val bitrateKbps: Int = 0,
    val audio: AudioState = AudioState.NONE,
    val message: String = "",
)

/**
 * Where a video source delivers frames: a Surface backed by a GPU texture in the compositor.
 * The source must call [setContentSize] whenever its picture size changes, so crop/fill maths
 * use the real aspect ratio. width/height are the buffer size; [rotationDegrees] (0/90/180/270,
 * clockwise) turns the buffer upright, e.g. for camera sensors.
 */
interface FrameSink {
    val surface: Surface
    fun setContentSize(width: Int, height: Int, rotationDegrees: Int = 0)
}

interface VideoSource {
    val id: String
    val label: String
    val status: StateFlow<SourceStatus>
    /** Start delivering frames into [sink]. Called on the main thread. */
    fun bind(sink: FrameSink)
    fun unbind()
    /** Drop and re-establish the connection (reconnect button). */
    fun restart() {}
}

/** Pull-based PCM input for the mixer: 44.1 kHz, stereo, interleaved int16. */
interface AudioInput {
    val id: String
    val label: String
    /** True if [read] blocks in real time and can drive the mixer clock (a microphone). */
    val isClock: Boolean get() = false
    fun start(): Boolean
    /** Fills [dst] with [frames] frames. Never returns fewer; pads silence. Returns frames of real audio. */
    fun read(dst: ShortArray, frames: Int): Int
    fun stop()
}

object AudioFormat {
    const val SAMPLE_RATE = 44_100
    const val CHANNELS = 2
    /** 10 ms blocks. */
    const val BLOCK_FRAMES = 441
}
