package app.halostudio.core

import android.view.Surface
import kotlinx.coroutines.flow.StateFlow

/** Well-known source ids used by layouts. */
object SourceIds {
    /** Whichever game input is selected: AirPlay, HDMI capture or this phone's screen. */
    const val GAME = "game"
    const val FACECAM = "facecam"
    const val BANNER = "banner"
    /** The playing video of a moving banner; the still picture stays under [BANNER]. */
    const val BANNER_MOVING = "banner-moving"
    /** Photo shown in the facecam box while the facecam is hidden or the camera is off. */
    const val FACECAM_PHOTO = "facecam-photo"
    /** The user's own facecam frame picture. */
    const val FACECAM_FRAME = "facecam-frame"
    /** Viewer chat drawn on the stream. */
    const val CHAT = "chat"
}

enum class ConnectionState { OFF, WAITING, CONNECTING, CONNECTED, ERROR }

enum class AudioState { NONE, WAITING, RECEIVING, MUTED, UNSUPPORTED }

/** What a status card shows for one input. */
data class SourceStatus(
    val state: ConnectionState = ConnectionState.OFF,
    /** Name of the sender or device, e.g. "Limbu's iPhone" or "USB3 HDMI capture". */
    val device: String = "",
    /** Picture size actually being received. */
    val width: Int = 0,
    val height: Int = 0,
    /** Frames per second reaching the compositor, measured over the last second. */
    val fps: Float = 0f,
    val codec: String = "",
    val bitrateKbps: Int = 0,
    val audio: AudioState = AudioState.NONE,
    /** One line for the user: what is happening or what to do next. */
    val message: String = "",
)

/**
 * Where a video source delivers its frames: a Surface backed by a GPU texture inside the
 * compositor. Sources call [setContentSize] whenever their picture size changes so crop,
 * fit and fill use the real aspect ratio.
 */
interface FrameSink {
    val surface: Surface
    /**
     * [width] x [height] = the upright picture as it should look. [bufferWidth] x [bufferHeight] =
     * the size of the buffers the producer writes, when it differs (a camera sensor on its side).
     */
    fun setContentSize(width: Int, height: Int, bufferWidth: Int = width, bufferHeight: Int = height)
    /** A 4:3 camera picture of which layouts use the 16:9 middle; only a full facecam shows more. */
    fun setWide(wide: Boolean) {}
    /**
     * The next picture handed to [surface] is to be shown at [dueNs] (System.nanoTime), and carries that
     * as its timestamp. Sources that never call this have each picture shown as soon as it is there.
     */
    fun paced(dueNs: Long) {}
    /** Frames that reached the compositor in the last second. */
    val fps: Float
    /** Stops drawing the last frame (source disconnected). */
    fun clearFrame()
}

interface VideoSource {
    val id: String
    val label: String
    val status: StateFlow<SourceStatus>
    /** Starts delivering frames into [sink]. Main thread. */
    fun bind(sink: FrameSink)
    /** Stops delivering frames. Main thread. */
    fun unbind()
    /** Drops and re-establishes the connection (the Reconnect button). */
    fun restart() {}
    fun release() = unbind()
}

/** Pull-based PCM input for the mixer: 44.1 kHz, stereo, interleaved int16. */
interface AudioInput {
    val id: String
    val label: String
    /** True if [read] blocks in real time and can drive the mixer clock (a microphone). */
    val isClock: Boolean get() = false
    fun start(): Boolean
    /** Fills [dst] with exactly [frames] frames, padding silence. Returns frames of real audio. */
    fun read(dst: ShortArray, frames: Int): Int
    fun stop()
}

object PcmFormat {
    const val SAMPLE_RATE = 44_100
    const val CHANNELS = 2
    /** 10 ms blocks. */
    const val BLOCK_FRAMES = 441
}
