package app.halostudio.capture.mirror

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Two Android phones on one USB cable. The studio phone supplies the USB port (host) and asks the
 * game phone to become an "accessory", a mode every Android phone has. No network, tethering or
 * mobile data is involved. The same packets as over Wi-Fi then go through the cable.
 *
 * The studio sends [READY] whenever it starts listening; the game phone answers with [MARK] and a
 * fresh start of the stream, so leftovers from an earlier connection are skipped.
 */
object UsbCable {
    const val MAKER = "SajiloLive"
    const val MODEL = "StudioBeta"
    val READY = "SJLREADY".toByteArray(Charsets.US_ASCII)
    val MARK = "SajiloLiveUSB/1\n".toByteArray(Charsets.US_ASCII)
    internal const val CHUNK = 16_384
    private const val TAG = "UsbCable"

    internal fun permission(ctx: Context, code: Int): PendingIntent {
        val i = Intent(ctx.packageName + ".USB_ANSWER").setPackage(ctx.packageName)
        // the system adds its answer to this intent, so it has to be changeable
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(ctx, code, i, flags)
    }

    /** Reads on until [mark] has gone by. */
    fun skipTo(mark: ByteArray, input: InputStream, limit: Long = 64L * 1024 * 1024) {
        val last = ByteArray(mark.size)
        var n = 0L
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException()
            System.arraycopy(last, 1, last, 0, last.size - 1)
            last[last.size - 1] = b.toByte()
            if (++n >= mark.size && last.contentEquals(mark)) return
            if (n > limit) throw IOException("the other phone didn't answer")
        }
    }

    // ------------------------------------------------------------------ studio phone (host)

    /** An open cable to a game phone. */
    class Host internal constructor(private val c: UsbDeviceConnection, private val i: UsbInterface, private val inp: UsbEndpoint, private val out: UsbEndpoint,
                                    private val here: () -> Boolean) {
        @Volatile private var closed = false

        fun ready(): Boolean = c.bulkTransfer(out, READY, READY.size, 1000) == READY.size

        /** Ends with an error when nothing came for [quietMs]; a sending phone says something every second. */
        fun input(quietMs: Long): InputStream = object : InputStream() {
            private val buf = ByteArray(CHUNK)
            private var pos = 0
            private var end = 0
            private fun fill() {
                val since = System.nanoTime()
                while (true) {
                    if (closed) throw EOFException()
                    val n = c.bulkTransfer(inp, buf, buf.size, 1000)
                    if (n > 0) { pos = 0; end = n; return }
                    if (!here()) throw IOException("cable unplugged")
                    if (System.nanoTime() - since > quietMs * 1_000_000) throw IOException("the game phone went quiet")
                    if (n < 0) Thread.sleep(5)
                }
            }
            override fun read(): Int { if (pos >= end) fill(); return buf[pos++].toInt() and 255 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (pos >= end) fill()
                val n = minOf(len, end - pos)
                System.arraycopy(buf, pos, b, off, n); pos += n
                return n
            }
        }

        fun close() {
            if (closed) return
            closed = true
            runCatching { c.releaseInterface(i) }
            runCatching { c.close() }
        }
    }

    private fun isAccessory(d: UsbDevice) = d.vendorId == 0x18D1 && d.productId in 0x2D00..0x2D05

    /** A phone, not a capture card, webcam, headset, mouse, drive or hub. */
    private fun maybePhone(d: UsbDevice): Boolean {
        if (d.deviceClass == UsbConstants.USB_CLASS_HUB) return false
        val kinds = (0 until d.interfaceCount).map { d.getInterface(it).interfaceClass }
        return kinds.none { it == UsbConstants.USB_CLASS_VIDEO || it == UsbConstants.USB_CLASS_MASS_STORAGE || it == UsbConstants.USB_CLASS_HUB } &&
            (kinds.isEmpty() || kinds.any { it == UsbConstants.USB_CLASS_VENDOR_SPEC || it == UsbConstants.USB_CLASS_STILL_IMAGE || it == UsbConstants.USB_CLASS_COMM })
    }

    /** One look at the cable. [asked] remembers which phones the user was already asked about. */
    fun look(ctx: Context, asked: MutableSet<String>, say: (String) -> Unit): Host? {
        val usb = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: run { say("This phone can't connect USB devices"); return null }
        val all = usb.deviceList.values.toList()
        val d = all.firstOrNull(::isAccessory) ?: all.firstOrNull(::maybePhone)
        if (d == null) {
            asked.clear()
            say(WAITING)
            return null
        }
        if (!usb.hasPermission(d)) {
            val key = "${d.deviceName} ${d.productId}"
            if (asked.add(key)) usb.requestPermission(d, permission(ctx, 71))
            say("Game phone found. Tap OK on this phone to allow it. If no question shows, tap Reconnect")
            return null
        }
        val c = usb.openDevice(d) ?: run { say("The cable couldn't be opened. Unplug it and plug it in again"); return null }
        if (!isAccessory(d)) {
            val ok = runCatching { becomeAccessory(c) }.getOrDefault(false)
            c.close()
            say(if (ok) "Setting up the cable" else "This device doesn't answer like an Android phone")
            Thread.sleep(1500)   // it unplugs itself and comes back in accessory mode
            return null
        }
        val i = d.getInterface(0)
        val ends = (0 until i.endpointCount).map { i.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val inp = ends.firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
        val out = ends.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
        if (inp == null || out == null || !c.claimInterface(i, true)) {
            c.close(); say("The cable is busy. Unplug it and plug it in again"); return null
        }
        return Host(c, i, inp, out) { usb.deviceList.containsKey(d.deviceName) }
    }

    /** True when nothing that could be a phone is plugged in. */
    fun gone(ctx: Context) = (ctx.getSystemService(Context.USB_SERVICE) as? UsbManager)?.deviceList?.values?.none { isAccessory(it) } ?: true

    const val WAITING = "Connect the two phones with a USB cable. If nothing happens, open the USB notification on either phone and let this phone control the USB connection"

    private fun becomeAccessory(c: UsbDeviceConnection): Boolean {
        val v = ByteArray(2)
        if (c.controlTransfer(0xC0, 51, 0, 0, v, 2, 1000) != 2 || (v[0].toInt() or (v[1].toInt() shl 8)) < 1) return false
        listOf(MAKER, MODEL, "Sends this phone's game to Sajilo Live", "1", "https://buddhalimbu.github.io", "1").forEachIndexed { n, s ->
            val b = (s + "\u0000").toByteArray(Charsets.UTF_8)
            if (c.controlTransfer(0x40, 52, 0, n, b, b.size, 1000) < 0) return false
        }
        return c.controlTransfer(0x40, 53, 0, 0, null, 0, 1000) >= 0
    }

    // ------------------------------------------------------------------ game phone (accessory)

    /** The studio phone on the other end of the cable, or null. */
    fun studio(ctx: Context): UsbAccessory? =
        (ctx.getSystemService(Context.USB_SERVICE) as? UsbManager)?.accessoryList?.firstOrNull { it.manufacturer == MAKER && it.model == MODEL }

    fun allowed(ctx: Context, a: UsbAccessory) = (ctx.getSystemService(Context.USB_SERVICE) as UsbManager).hasPermission(a)
    fun askFor(ctx: Context, a: UsbAccessory) = (ctx.getSystemService(Context.USB_SERVICE) as UsbManager).requestPermission(a, permission(ctx, 72))

    /** Shared by all sendings, so a leftover write can never land in the middle of the next one. */
    internal val writeLock = Any()
    private val lock = Any()
    private var fd: ParcelFileDescriptor? = null
    private var output: OutputStream? = null
    private var studioWaits = false
    private var user: ((OutputStream?) -> Unit)? = null

    /**
     * Starts using the cable for sending. [onLink] gets the stream each time the studio is ready for a
     * fresh start, and null when the cable is gone. Android lets the cable be opened only once and
     * can't give it back while something waits on it, so it stays open between two sendings.
     */
    @SuppressLint("Recycle")
    fun attach(ctx: Context, onLink: (OutputStream?) -> Unit) {
        var now: OutputStream? = null
        synchronized(lock) {
            user = onLink
            if (fd == null) {
                val a = studio(ctx) ?: throw IOException("the USB cable isn't connected")
                val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
                if (!usb.hasPermission(a)) throw IOException("the USB connection isn't allowed yet")
                val f = usb.openAccessory(a) ?: throw IOException("the USB cable is busy, unplug it and plug it in again")
                fd = f
                output = FileOutputStream(f.fileDescriptor)
                studioWaits = false
                Thread({ listen(f) }, "UsbCable").apply { isDaemon = true }.start()
            } else if (studioWaits) { studioWaits = false; now = output }
        }
        now?.let(onLink)
    }

    fun detach(onLink: (OutputStream?) -> Unit) = synchronized(lock) { if (user === onLink) user = null }

    private fun listen(f: ParcelFileDescriptor) {
        val inp = FileInputStream(f.fileDescriptor)
        val buf = ByteArray(CHUNK)
        try {
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                if (n < READY.size || !buf.copyOf(READY.size).contentEquals(READY)) continue
                var to: ((OutputStream?) -> Unit)?
                var o: OutputStream?
                synchronized(lock) { to = user; o = output; studioWaits = to == null }
                to?.invoke(o)
            }
        } catch (e: IOException) {
            Log.i(TAG, "cable closed: $e")
        }
        val to = synchronized(lock) { fd = null; output = null; studioWaits = false; user }
        runCatching { f.close() }
        to?.invoke(null)
    }
}
