package app.halostudio.capture.mirror

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Halo's own phone-to-phone mirroring over local Wi-Fi: a plain TCP stream of packets.
 * The studio phone listens and announces itself with Android's network service discovery;
 * the game phone (the "Halo Send" app) finds it, connects and sends its screen as H.264
 * plus, on Android 10 and newer, the game's sound as raw PCM.
 *
 * Packet: type (1 byte), flags (1 byte), presentation time in µs (8 bytes), length (4 bytes), payload.
 */
object MirrorProtocol {
    const val SERVICE_TYPE = "_halomirror._tcp."
    const val MAGIC = 0x48414C4D   // "HALM"
    const val VERSION = 1

    const val HELLO = 0     // payload: UTF-8 sender name
    const val CONFIG = 1    // payload: width, height (ints), SPS length (int), SPS, PPS
    const val FRAME = 2     // payload: one H.264 access unit with start codes; flag bit 0 = keyframe
    const val AUDIO = 3     // payload: 44.1 kHz stereo 16-bit little-endian PCM
    const val BYE = 4
    /** payload: UTF-8 "sound=on|silent|off|old|permission|failed". Older builds skip it. */
    const val INFO = 5

    const val FLAG_KEY = 1
    const val MAX_PACKET = 8 * 1024 * 1024

    class Packet(val type: Int, val flags: Int, val ptsUs: Long, val data: ByteArray)

    fun writeHeader(out: DataOutputStream) { out.writeInt(MAGIC); out.writeInt(VERSION) }

    fun readHeader(inp: DataInputStream) {
        if (inp.readInt() != MAGIC) throw IOException("not a Sajilo Live screen stream")
        val v = inp.readInt()
        if (v != VERSION) throw IOException("Sajilo Live on the other phone is a different version ($v); install the same build on both phones")
    }

    fun write(out: DataOutputStream, type: Int, flags: Int, ptsUs: Long, data: ByteArray, off: Int = 0, len: Int = data.size) {
        out.writeByte(type); out.writeByte(flags); out.writeLong(ptsUs); out.writeInt(len)
        out.write(data, off, len)
    }

    fun read(inp: DataInputStream): Packet {
        val type = inp.readUnsignedByte()
        val flags = inp.readUnsignedByte()
        val pts = inp.readLong()
        val len = inp.readInt()
        if (len < 0 || len > MAX_PACKET) throw IOException("bad packet size $len")
        val data = ByteArray(len)
        inp.readFully(data)
        return Packet(type, flags, pts, data)
    }

    /** This phone's Wi-Fi address, to type on the other phone when discovery is blocked by the router. */
    fun localAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
}
